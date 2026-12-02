package com.owlsoda.pageportal.services.storyteller.v3

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URI
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

data class TusUploadProgress(
    val bytesUploaded: Long,
    val totalBytes: Long,
    val uploadUrl: String
) {
    val fraction: Float
        get() = if (totalBytes > 0L) (bytesUploaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

data class TusUploadResult(
    val uploadUrl: String,
    val bytesUploaded: Long
)

/**
 * Tus v1.0.0 resumable upload client targeting Storyteller's `/api/v2/books/upload` endpoint.
 *
 * Supports:
 * - Creation (`POST`) with base64-encoded `Upload-Metadata` (`filename`, `filetype`, optional `bookUuid`).
 * - Offset probing (`HEAD`) so interrupted uploads resume cleanly from the last server-acked byte.
 * - Chunked `PATCH` streaming with `application/offset+octet-stream` and live progress callbacks.
 */
@Singleton
class TusUploadClient @Inject constructor(
    private val okHttpClient: OkHttpClient
) {
    /**
     * Uploads [file] to [baseServerUrl]`/api/v2/books/upload` (or resumes an existing [resumeUploadUrl]).
     */
    suspend fun uploadFile(
        baseServerUrl: String,
        file: File,
        filename: String = file.name,
        mimeType: String = guessMimeType(filename),
        bookUuid: String? = null,
        authToken: String? = null,
        resumeUploadUrl: String? = null,
        chunkSizeBytes: Int = DEFAULT_CHUNK_SIZE,
        onProgress: suspend (TusUploadProgress) -> Unit = {}
    ): TusUploadResult = withContext(Dispatchers.IO) {
        if (!file.exists() || !file.canRead()) {
            throw IOException("File does not exist or is unreadable: ${file.absolutePath}")
        }
        val totalBytes = file.length()
        if (totalBytes <= 0L) {
            throw IOException("Cannot upload empty file: $filename")
        }

        val endpointUrl = "${baseServerUrl.trimEnd('/')}/api/v2/books/upload"

        // 1. Either resume an existing Tus upload via HEAD offset probe or create a new one via POST
        val (uploadUrl, startOffset) = if (!resumeUploadUrl.isNullOrBlank()) {
            val probedOffset = probeServerOffset(resumeUploadUrl, authToken)
            if (probedOffset != null) {
                resumeUploadUrl to probedOffset
            } else {
                createUpload(endpointUrl, totalBytes, filename, mimeType, bookUuid, authToken) to 0L
            }
        } else {
            createUpload(endpointUrl, totalBytes, filename, mimeType, bookUuid, authToken) to 0L
        }

        // 2. Stream remaining bytes in resumable PATCH chunks
        var currentOffset = startOffset
        onProgress(TusUploadProgress(currentOffset, totalBytes, uploadUrl))

        val effectiveChunk = chunkSizeBytes.coerceIn(16 * 1024, 4 * 1024 * 1024)
        val buffer = ByteArray(effectiveChunk)

        RandomAccessFile(file, "r").use { raf ->
            while (currentOffset < totalBytes) {
                raf.seek(currentOffset)
                val toRead = minOf(effectiveChunk.toLong(), totalBytes - currentOffset).toInt()
                val bytesRead = raf.read(buffer, 0, toRead)
                if (bytesRead <= 0) break

                val nextOffset = patchChunk(
                    uploadUrl = uploadUrl,
                    offset = currentOffset,
                    chunk = buffer,
                    length = bytesRead,
                    authToken = authToken
                )
                currentOffset = nextOffset
                onProgress(TusUploadProgress(currentOffset, totalBytes, uploadUrl))
            }
        }

        TusUploadResult(uploadUrl = uploadUrl, bytesUploaded = currentOffset)
    }

    private fun createUpload(
        endpointUrl: String,
        totalBytes: Long,
        filename: String,
        mimeType: String,
        bookUuid: String?,
        authToken: String?
    ): String {
        val metadata = buildTusMetadataHeader(
            buildMap {
                put("filename", filename)
                put("filetype", mimeType)
                if (!bookUuid.isNullOrBlank()) {
                    put("bookUuid", bookUuid)
                }
            }
        )
        val request = Request.Builder()
            .url(endpointUrl)
            .addHeader("Tus-Resumable", TUS_VERSION)
            .addHeader("Upload-Length", totalBytes.toString())
            .addHeader("Upload-Metadata", metadata)
            .apply {
                if (!authToken.isNullOrBlank()) addHeader("Authorization", "Bearer $authToken")
            }
            .post(ByteArray(0).toRequestBody(null))
            .build()

        okHttpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("Tus creation failed with HTTP ${resp.code}: ${resp.message}")
            }
            val location = resp.header("Location")?.takeIf { it.isNotBlank() }
                ?: throw IOException("Tus creation succeeded without Location header")
            return resolveLocationUrl(endpointUrl, location)
        }
    }

    private fun probeServerOffset(uploadUrl: String, authToken: String?): Long? {
        val request = Request.Builder()
            .url(uploadUrl)
            .addHeader("Tus-Resumable", TUS_VERSION)
            .apply {
                if (!authToken.isNullOrBlank()) addHeader("Authorization", "Bearer $authToken")
            }
            .head()
            .build()

        return runCatching {
            okHttpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.header("Upload-Offset")?.toLongOrNull()
            }
        }.getOrNull()
    }

    private fun patchChunk(
        uploadUrl: String,
        offset: Long,
        chunk: ByteArray,
        length: Int,
        authToken: String?
    ): Long {
        val body = chunk.toRequestBody(OFFSET_OCTET_STREAM, 0, length)
        val request = Request.Builder()
            .url(uploadUrl)
            .addHeader("Tus-Resumable", TUS_VERSION)
            .addHeader("Upload-Offset", offset.toString())
            .apply {
                if (!authToken.isNullOrBlank()) addHeader("Authorization", "Bearer $authToken")
            }
            .patch(body)
            .build()

        okHttpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("Tus PATCH at offset $offset failed with HTTP ${resp.code}")
            }
            return resp.header("Upload-Offset")?.toLongOrNull() ?: (offset + length)
        }
    }

    companion object {
        const val TUS_VERSION = "1.0.0"
        const val DEFAULT_CHUNK_SIZE = 512 * 1024 // 512 KB chunks
        private val OFFSET_OCTET_STREAM = "application/offset+octet-stream".toMediaType()

        /**
         * Encodes key-value metadata per Tus 1.0.0 spec: `key <base64(value)>,key2 <base64(value2)>`.
         */
        internal fun buildTusMetadataHeader(entries: Map<String, String>): String {
            val encoder = Base64.getEncoder()
            return entries.entries.joinToString(",") { (k, v) ->
                "$k ${encoder.encodeToString(v.toByteArray(Charsets.UTF_8))}"
            }
        }

        internal fun resolveLocationUrl(endpointUrl: String, location: String): String {
            if (location.startsWith("http://") || location.startsWith("https://")) return location
            return URI.create(endpointUrl).resolve(location).toString()
        }

        internal fun guessMimeType(filename: String): String = when {
            filename.endsWith(".epub", ignoreCase = true) -> "application/epub+zip"
            filename.endsWith(".m4b", ignoreCase = true) -> "audio/mp4"
            filename.endsWith(".mp3", ignoreCase = true) -> "audio/mpeg"
            filename.endsWith(".opus", ignoreCase = true) -> "audio/opus"
            filename.endsWith(".zip", ignoreCase = true) -> "application/zip"
            else -> "application/octet-stream"
        }
    }
}
