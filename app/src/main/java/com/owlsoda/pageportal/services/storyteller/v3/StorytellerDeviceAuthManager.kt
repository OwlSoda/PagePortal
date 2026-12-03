package com.owlsoda.pageportal.services.storyteller.v3

import com.owlsoda.pageportal.util.LogManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.async
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coordinates RFC 8628 Device Authorization Grant against Storyteller v3 (`/api/v2/device/` endpoints).
 *
 * Enables seamless Browser/OIDC/SSO/Passkey login in Chrome Custom Tabs or via manual
 * user code approval on another device without requiring password entry or custom
 * scheme hijacking.
 */
@Singleton
class StorytellerDeviceAuthManager @Inject constructor(
    private val clientFactory: StorytellerV3ClientFactory,
    private val baseOkHttpClient: OkHttpClient
) {
    sealed interface PollOutcome {
        data class Approved(
            val accessToken: String,
            val user: V3UserProfile
        ) : PollOutcome

        data object Denied : PollOutcome
        data object Expired : PollOutcome
        data class Failed(val message: String) : PollOutcome
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun log(message: String) {
        LogManager.log("DeviceAuth", message)
    }

    /**
     * Initiates a device authorization session on the target Storyteller server.
     *
     * Sends an explicit `Origin` header matching [serverUrl] so Storyteller servers behind Docker
     * or reverse proxies generate public verification URLs instead of `http://0.0.0.0:8001/...`,
     * and additionally normalizes returned verification URLs onto [serverUrl] as a safeguard.
     */
    suspend fun start(serverUrl: String): Result<DeviceAuthStartResponse> {
        return try {
            val cleanOrigin = extractOrigin(serverUrl)
            log("Starting device auth against $serverUrl (Origin=$cleanOrigin)")
            val originClient = baseOkHttpClient.newBuilder()
                .addInterceptor { chain ->
                    val req = chain.request().newBuilder()
                        .apply {
                            if (cleanOrigin != null) {
                                header("Origin", cleanOrigin)
                            }
                        }
                        .build()
                    chain.proceed(req)
                }
                .build()
            val api = clientFactory.forBaseUrl(serverUrl, originClient)
            val raw = api.startDeviceAuth()
            val normalized = raw.copy(
                verificationUri = normalizeVerificationUrl(raw.verificationUri, serverUrl),
                verificationUriComplete = raw.verificationUriComplete?.let {
                    normalizeVerificationUrl(it, serverUrl)
                },
                qrSvgUrl = raw.qrSvgUrl?.let { normalizeVerificationUrl(it, serverUrl) }
            )
            log(
                "Device auth started: code=${normalized.userCode}, interval=${normalized.interval}s, " +
                    "expiresIn=${normalized.expiresIn}s, url=${normalized.verificationUriComplete ?: normalized.verificationUri}"
            )
            Result.success(normalized)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("Device auth start failed: ${e.message}")
            Result.failure(e)
        }
    }

    /**
     * Polls `POST /api/v2/device/token` until approved, denied, expired, or cancelled.
     * Respects RFC 8628 `interval` and `slow_down` backoff directives, retries transient
     * network errors that happen while Chrome Custom Tabs are in the foreground, and optionally
     * wakes early on [nudgeFlow] (e.g., when returning from the browser).
     */
    suspend fun pollUntilComplete(
        serverUrl: String,
        deviceCode: String,
        initialIntervalSeconds: Int = 5,
        expiresInSeconds: Int = 600,
        safetyBufferMs: Long = DEFAULT_POLL_BUFFER_MS,
        nudgeFlow: Flow<Unit>? = null,
        delayFn: suspend (Long) -> Unit = { delay(it) }
    ): PollOutcome {
        val api = clientFactory.forBaseUrl(serverUrl)
        var intervalSec = initialIntervalSeconds.coerceAtLeast(1)
        val deadlineMs = System.currentTimeMillis() + (expiresInSeconds * 1000L)
        var lastPollAtMs = 0L

        while (System.currentTimeMillis() < deadlineMs) {
            val waitMs = (intervalSec * 1000L) + safetyBufferMs.coerceAtLeast(0L)
            if (nudgeFlow != null) {
                waitOrNudge(
                    waitMs = waitMs,
                    lastPollAtMs = lastPollAtMs,
                    minGapMs = waitMs,
                    nudgeFlow = nudgeFlow,
                    delayFn = delayFn
                )
            } else {
                delayFn(waitMs)
            }

            if (System.currentTimeMillis() >= deadlineMs) break

            lastPollAtMs = System.currentTimeMillis()
            val response = try {
                api.pollDeviceToken(DeviceAuthTokenRequest(deviceCode))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Backgrounded apps on Android frequently see transient socket resets while
                // Chrome Custom Tabs are in the foreground. Keep polling until expiry instead of aborting.
                log("Transient poll error (will retry): ${e.javaClass.simpleName}: ${e.message}")
                continue
            }

            if (response.isSuccessful) {
                val tokenBody = response.body()
                    ?: return PollOutcome.Failed("Server returned an empty token response")
                log("Device auth approved! Fetching user profile...")
                val user = fetchUserWithToken(serverUrl, tokenBody.accessToken)
                    ?: V3UserProfile(id = "", username = "reader")
                log("Device auth complete for user=${user.displayUsername}")
                return PollOutcome.Approved(
                    accessToken = tokenBody.accessToken,
                    user = user
                )
            }

            val rawError = response.errorBody()?.string()
            val errorCode = parseErrorCode(rawError)
            when {
                errorCode == "authorization_pending" -> continue
                errorCode == "slow_down" -> {
                    intervalSec += 5
                    log("Server requested slow_down; backing off to ${intervalSec}s")
                    continue
                }
                errorCode == "access_denied" -> {
                    log("Device auth denied by user")
                    return PollOutcome.Denied
                }
                errorCode == "expired_token" || errorCode == "invalid_grant" -> {
                    log("Device auth code expired ($errorCode)")
                    return PollOutcome.Expired
                }
                response.code() in 500..599 -> {
                    log("Server transient HTTP ${response.code()} during poll; will retry")
                    continue
                }
                else -> {
                    val detail = errorCode ?: "Device sign-in failed (HTTP ${response.code()})"
                    log("Device auth poll failed: $detail (body=${rawError?.take(120)})")
                    return PollOutcome.Failed(detail)
                }
            }
        }

        log("Device auth timed out after ${expiresInSeconds}s")
        return PollOutcome.Expired
    }

    private suspend fun waitOrNudge(
        waitMs: Long,
        lastPollAtMs: Long,
        minGapMs: Long,
        nudgeFlow: Flow<Unit>,
        delayFn: suspend (Long) -> Unit
    ) {
        val nudged = coroutineScope {
            val timerJob = async {
                delayFn(waitMs)
                false
            }
            val nudgeJob = async {
                nudgeFlow.first()
                true
            }
            val result = select<Boolean> {
                timerJob.onAwait { it }
                nudgeJob.onAwait { it }
            }
            timerJob.cancel()
            nudgeJob.cancel()
            result
        }
        if (nudged && lastPollAtMs > 0L) {
            val elapsed = System.currentTimeMillis() - lastPollAtMs
            val remaining = minGapMs - elapsed
            if (remaining > 0L) {
                delayFn(remaining)
            }
        }
    }

    /**
     * Validates a user-supplied Storyteller API Token or session token via `GET /api/v2/user`.
     */
    suspend fun validateApiToken(serverUrl: String, token: String): Result<V3UserProfile> {
        return try {
            val user = fetchUserWithToken(serverUrl, token)
                ?: return Result.failure(Exception("Invalid or expired API token"))
            Result.success(user)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun fetchUserWithToken(serverUrl: String, token: String): V3UserProfile? {
        return try {
            val authedClient = baseOkHttpClient.newBuilder()
                .addInterceptor { chain ->
                    val req = chain.request().newBuilder()
                        .header("Authorization", "Bearer $token")
                        .build()
                    chain.proceed(req)
                }
                .build()
            clientFactory.forBaseUrl(serverUrl, authedClient).getCurrentUser()
        } catch (e: Exception) {
            log("fetchUserWithToken fallback: ${e.message}")
            null
        }
    }

    private fun parseErrorCode(rawBody: String?): String? {
        if (rawBody.isNullOrBlank()) return null
        return try {
            json.decodeFromString<DeviceAuthErrorResponse>(rawBody).error
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        internal const val DEFAULT_POLL_BUFFER_MS = 600L

        private val INTERNAL_BIND_HOSTS = setOf(
            "",
            "0.0.0.0",
            "localhost",
            "127.0.0.1",
            "::",
            "::1",
            "[::]",
            "[::1]"
        )

        internal fun extractOrigin(serverUrl: String): String? = runCatching {
            val uri = URI(serverUrl.trim())
            val scheme = uri.scheme?.takeIf { it.isNotBlank() } ?: return@runCatching null
            val host = uri.host?.takeIf { it.isNotBlank() } ?: return@runCatching null
            val portPart = if (uri.port > 0) ":${uri.port}" else ""
            "$scheme://$host$portPart"
        }.getOrNull()

        /**
         * Rewrites unroutable server-generated URLs (e.g. `http://0.0.0.0:8001/v3/device/start?code=...`,
         * `http://localhost:8001/...`, or relative `/v3/device/start`) onto the user's [enteredBaseUrl]
         * while preserving the exact path and query parameters.
         */
        internal fun normalizeVerificationUrl(returnedUrl: String, enteredBaseUrl: String): String {
            val trimmedReturned = returnedUrl.trim()
            val cleanBase = enteredBaseUrl.trim().trimEnd('/')
            if (trimmedReturned.isBlank()) return "$cleanBase/v3/device/start"

            return runCatching {
                val parsed = URI(trimmedReturned)
                val host = parsed.host?.lowercase().orEmpty()
                val baseUri = URI(cleanBase)
                val baseHost = baseUri.host?.lowercase().orEmpty()

                val needsRewrite = !parsed.isAbsolute ||
                    host in INTERNAL_BIND_HOSTS ||
                    // If entered URL is a public/LAN host and server echoed an internal docker container name without dots
                    (!host.contains('.') && baseHost.contains('.'))

                if (needsRewrite) {
                    val baseOrigin = extractOrigin(cleanBase) ?: cleanBase
                    val basePath = baseUri.rawPath?.trimEnd('/').orEmpty()
                    val returnedPath = parsed.rawPath.orEmpty().let { p ->
                        if (p.startsWith("/")) p else "/$p"
                    }
                    val fullPath = if (basePath.isNotEmpty() && !returnedPath.startsWith(basePath)) {
                        "$basePath$returnedPath"
                    } else {
                        returnedPath
                    }
                    val query = parsed.rawQuery?.takeIf { it.isNotBlank() }?.let { "?$it" }.orEmpty()
                    "$baseOrigin$fullPath$query"
                } else {
                    trimmedReturned
                }
            }.getOrElse {
                if (trimmedReturned.startsWith("/")) "$cleanBase$trimmedReturned" else trimmedReturned
            }
        }
    }
}
