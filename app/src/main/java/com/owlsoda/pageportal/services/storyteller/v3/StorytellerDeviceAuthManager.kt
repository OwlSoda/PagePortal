package com.owlsoda.pageportal.services.storyteller.v3

import kotlinx.coroutines.delay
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
            Result.success(normalized)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Polls `POST /api/v2/device/token` until approved, denied, expired, or cancelled.
     * Respects RFC 8628 `interval` and `slow_down` backoff directives.
     */
    suspend fun pollUntilComplete(
        serverUrl: String,
        deviceCode: String,
        initialIntervalSeconds: Int = 5,
        expiresInSeconds: Int = 600,
        delayFn: suspend (Long) -> Unit = { delay(it) }
    ): PollOutcome {
        val api = clientFactory.forBaseUrl(serverUrl)
        var intervalSec = initialIntervalSeconds.coerceAtLeast(1)
        val deadlineMs = System.currentTimeMillis() + (expiresInSeconds * 1000L)

        while (System.currentTimeMillis() < deadlineMs) {
            delayFn(intervalSec * 1000L)

            val response = try {
                api.pollDeviceToken(DeviceAuthTokenRequest(deviceCode))
            } catch (e: Exception) {
                return PollOutcome.Failed(e.message ?: "Network error while checking approval")
            }

            if (response.isSuccessful) {
                val tokenBody = response.body()
                    ?: return PollOutcome.Failed("Server returned an empty token response")
                val user = fetchUserWithToken(serverUrl, tokenBody.accessToken)
                    ?: V3UserProfile(id = "", username = "reader")
                return PollOutcome.Approved(
                    accessToken = tokenBody.accessToken,
                    user = user
                )
            }

            val errorCode = parseErrorCode(response.errorBody()?.string())
            when (errorCode) {
                "authorization_pending" -> continue
                "slow_down" -> {
                    intervalSec += 5
                    continue
                }
                "access_denied" -> return PollOutcome.Denied
                "expired_token", "invalid_grant" -> return PollOutcome.Expired
                else -> return PollOutcome.Failed(
                    errorCode ?: "Device sign-in failed (HTTP ${response.code()})"
                )
            }
        }

        return PollOutcome.Expired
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
        } catch (_: Exception) {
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
