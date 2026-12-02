package com.owlsoda.pageportal.services.storyteller

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Runtime capability snapshot for a connected Storyteller server.
 *
 * Allows PagePortal to maximize performance on Storyteller v3 servers
 * (V3 Progression API, SSE events, Shelves, Alignment Reports, Device Auth)
 * while gracefully adapting to v2.6+ servers and per-user RBAC permissions.
 */
@Serializable
data class StorytellerCapabilities(
    val serverVersion: String? = null,
    val supportsV3Progress: Boolean = false,
    val supportsDeviceAuth: Boolean = false,
    val supportsSseEvents: Boolean = false,
    val supportsShelves: Boolean = false,
    val supportsAlignmentReports: Boolean = false,
    val permissions: StorytellerPermissions = StorytellerPermissions()
) {
    val isV3OrNewer: Boolean
        get() = supportsV3Progress || (serverVersion?.trimStart('v', 'V')?.startsWith("3.") == true)
}

@Serializable
data class StorytellerPermissions(
    val bookCreate: Boolean = false,
    val bookRead: Boolean = true,
    val bookProcess: Boolean = false,
    val bookDownload: Boolean = true,
    val bookList: Boolean = true,
    val bookDelete: Boolean = false,
    val bookUpdate: Boolean = false,
    val collectionCreate: Boolean = false,
    val settingsUpdate: Boolean = false
)

@Serializable
internal data class StorytellerServerInfoDto(
    val version: String? = null,
    @SerialName("apiVersion") val apiVersion: String? = null
)

@Serializable
internal data class StorytellerUserDto(
    val id: String? = null,
    val username: String? = null,
    val name: String? = null,
    val email: String? = null,
    val permissions: StorytellerPermissions? = null
)

/**
 * Probes a Storyteller server for its API generation (v2 vs v3), feature support,
 * and authenticated user permissions.
 */
@Singleton
class StorytellerCapabilityProber @Inject constructor(
    private val okHttpClient: OkHttpClient
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    suspend fun probe(baseUrl: String, bearerToken: String? = null): StorytellerCapabilities =
        withContext(Dispatchers.IO) {
            val cleanBase = baseUrl.trimEnd('/')

            val serverInfo = fetchJson<StorytellerServerInfoDto>(
                url = "$cleanBase/api/v2/server",
                bearerToken = bearerToken
            )

            val userDto = if (!bearerToken.isNullOrBlank()) {
                fetchJson<StorytellerUserDto>(
                    url = "$cleanBase/api/v2/user",
                    bearerToken = bearerToken
                )
            } else {
                null
            }

            // Probe v3 progress route with an invalid UUID:
            // - v3 servers return 400 (UUID validation error) or 401/403 (auth required)
            // - v2 servers without /api/v3 return 404
            val v3ProgressStatus = headOrGetStatus(
                url = "$cleanBase/api/v3/books/probe/progress?format=ebook",
                bearerToken = bearerToken
            )
            val supportsV3Progress = v3ProgressStatus != null && v3ProgressStatus != 404

            // Probe shelves endpoint (present on Storyteller v3)
            val shelvesStatus = if (!bearerToken.isNullOrBlank()) {
                headOrGetStatus("$cleanBase/api/v2/shelves", bearerToken)
            } else null
            val supportsShelves = shelvesStatus != null && shelvesStatus in 200..299

            // Probe device auth endpoint (OPTIONS/GET returns 405 on servers where POST route exists, 404 if absent)
            val deviceStatus = headOrGetStatus("$cleanBase/api/v2/device/start", bearerToken)
            val supportsDeviceAuth = deviceStatus != null && deviceStatus != 404

            val versionStr = serverInfo?.version
            val isV3 = supportsV3Progress || (versionStr?.trimStart('v', 'V')?.startsWith("3.") == true)

            StorytellerCapabilities(
                serverVersion = versionStr,
                supportsV3Progress = supportsV3Progress,
                supportsDeviceAuth = supportsDeviceAuth,
                supportsSseEvents = isV3,
                supportsShelves = supportsShelves || isV3,
                supportsAlignmentReports = isV3,
                permissions = userDto?.permissions ?: StorytellerPermissions()
            )
        }

    private inline fun <reified T> fetchJson(url: String, bearerToken: String?): T? {
        return try {
            val request = Request.Builder()
                .url(url)
                .apply {
                    if (!bearerToken.isNullOrBlank()) {
                        header("Authorization", "Bearer $bearerToken")
                    }
                }
                .get()
                .build()

            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body?.string() ?: return null
                json.decodeFromString<T>(body)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun headOrGetStatus(url: String, bearerToken: String?): Int? {
        return try {
            val request = Request.Builder()
                .url(url)
                .apply {
                    if (!bearerToken.isNullOrBlank()) {
                        header("Authorization", "Bearer $bearerToken")
                    }
                }
                .get()
                .build()

            okHttpClient.newCall(request).execute().use { response ->
                response.code
            }
        } catch (_: Exception) {
            null
        }
    }
}
