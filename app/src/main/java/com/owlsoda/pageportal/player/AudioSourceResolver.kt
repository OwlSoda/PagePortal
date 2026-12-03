package com.owlsoda.pageportal.player

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import com.owlsoda.pageportal.core.database.dao.ServerDao
import com.owlsoda.pageportal.core.database.entity.BookEntity
import com.owlsoda.pageportal.reader.epub.SmilTimelineIndex
import com.owlsoda.pageportal.services.ServiceManager
import com.owlsoda.pageportal.util.DownloadUtils
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URLEncoder
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Singleton

data class ResolvedAudioPlaylist(
    val mediaItems: List<MediaItem>,
    val totalDurationMs: Long = 0L,
    val startTrackIndex: Int = 0,
    val startTrackPositionMs: Long = 0L
)

/**
 * Resolves playable Media3 [MediaItem] playlists for any Storyteller book — eliminating ExoPlayer
 * "Source error" crashes across all three playback modes:
 *
 * 1. **Downloaded Standalone Audiobook**: single audio file (`file://`) OR multi-track `.zip`/`.rpf`
 *    archive streamed directly via `epubzip://` (never feeding a raw `.zip` to ExoPlayer!).
 * 2. **Downloaded ReadAloud EPUB**: embedded audio tracks parsed via [SmilTimelineIndex] and
 *    streamed directly via `epubzip://`.
 * 3. **Remote Storyteller Streaming (non-downloaded books)**: fetches Storyteller's official
 *    Readium manifest (`GET /api/v2/books/{id}/listen/manifest.json`) so BOTH single-file and
 *    multi-file audiobooks stream track-by-track with HTTP 206 byte-range seeking instead of
 *    receiving a `.zip` archive from `/files?format=audiobook`!
 */
@OptIn(UnstableApi::class)
@Singleton
class AudioSourceResolver @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val serverDao: ServerDao,
    private val serviceManager: ServiceManager,
    private val okHttpClient: OkHttpClient
) {
    suspend fun resolvePlaylist(
        book: BookEntity,
        resumeGlobalPositionMs: Long = 0L
    ): ResolvedAudioPlaylist? = withContext(Dispatchers.IO) {
        val canonicalId = AndroidAutoMediaTree.mediaIdForBook(book.id)
        val authorLabel = AndroidAutoMediaTree.formatAuthors(book.authors)
        val artworkUri = AutoArtworkProvider.uriForBook(book.id)

        fun buildItem(uri: Uri, trackTitle: String? = null): MediaItem {
            val metadata = MediaMetadata.Builder()
                .setTitle(book.title)
                .setSubtitle(trackTitle)
                .setArtist(authorLabel)
                .setArtworkUri(artworkUri)
                .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK)
                .build()
            return MediaItem.Builder()
                .setMediaId(canonicalId)
                .setUri(uri)
                .setMediaMetadata(metadata)
                .build()
        }

        // 1. Downloaded standalone audiobook (single file OR RPF/ZIP archive)
        if (book.isAudiobookDownloaded) {
            val candidates = listOfNotNull(
                book.localFilePath?.let { File(it) },
                DownloadUtils.getFilePath(appContext.filesDir, book, DownloadUtils.DownloadFormat.AUDIOBOOK_RPF),
                DownloadUtils.getFilePath(appContext.filesDir, book, DownloadUtils.DownloadFormat.AUDIO)
            ).filter { it.exists() && it.length() > 0L }

            val audioFile = candidates.firstOrNull { !it.name.endsWith(".epub", ignoreCase = true) }
            if (audioFile != null) {
                if (isZipArchive(audioFile)) {
                    resolveZipAudiobook(audioFile, resumeGlobalPositionMs, ::buildItem)?.let { return@withContext it }
                } else {
                    return@withContext ResolvedAudioPlaylist(
                        mediaItems = listOf(buildItem(Uri.fromFile(audioFile))),
                        totalDurationMs = (book.duration ?: 0L) * 1_000L,
                        startTrackIndex = 0,
                        startTrackPositionMs = resumeGlobalPositionMs.coerceAtLeast(0L)
                    )
                }
            }
        }

        // 2. Downloaded ReadAloud EPUB (play its embedded SMIL audio tracks directly via epubzip://)
        val readAloudFile = listOfNotNull(
            DownloadUtils.getFilePath(appContext.filesDir, book, DownloadUtils.DownloadFormat.READALOUD),
            book.localFilePath?.let { File(it) }?.takeIf { it.name.endsWith(".epub", ignoreCase = true) }
        ).firstOrNull { it.exists() && it.length() > 0L }

        if (readAloudFile != null) {
            val smil = runCatching { SmilTimelineIndex.parseFromEpub(readAloudFile) }.getOrNull()
            if (smil != null && !smil.isEmpty) {
                val items = smil.tracks.map { track ->
                    buildItem(
                        uri = Uri.parse(track.buildEpubZipUri(smil.archivePath)),
                        trackTitle = track.title
                    )
                }
                val (startIdx, startPos) = smil.fromGlobalPositionMs(resumeGlobalPositionMs)
                return@withContext ResolvedAudioPlaylist(
                    mediaItems = items,
                    totalDurationMs = smil.totalDurationMs,
                    startTrackIndex = startIdx,
                    startTrackPositionMs = startPos
                )
            }
        }

        // 3. Remote Storyteller Streaming via /api/v2/books/{id}/listen/manifest.json
        val server = serverDao.getServerById(book.serverId)
        if (server != null) {
            val cleanBase = server.serverUrl.trimEnd('/')
            resolveRemoteListenManifest(
                baseUrl = cleanBase,
                serviceBookId = book.serviceBookId,
                resumeGlobalPositionMs = resumeGlobalPositionMs,
                buildItem = ::buildItem
            )?.let { return@withContext it }
        }

        // 4. Legacy v2 fallback (only if single-file audio stream)
        val service = serviceManager.getService(book.serverId)
        val fallbackUrl = runCatching {
            service?.getBookDetails(book.serviceBookId)
                ?.files
                ?.firstOrNull { it.mimeType.startsWith("audio/") }
                ?.downloadUrl
        }.getOrNull()

        if (!fallbackUrl.isNullOrBlank()) {
            return@withContext ResolvedAudioPlaylist(
                mediaItems = listOf(buildItem(Uri.parse(fallbackUrl))),
                totalDurationMs = (book.duration ?: 0L) * 1_000L,
                startTrackIndex = 0,
                startTrackPositionMs = resumeGlobalPositionMs.coerceAtLeast(0L)
            )
        }

        null
    }

    private fun resolveZipAudiobook(
        archiveFile: File,
        resumeGlobalMs: Long,
        buildItem: (Uri, String?) -> MediaItem
    ): ResolvedAudioPlaylist? {
        // First try Readium manifest.json inside the ZIP
        val rpf = RpfManifestParser.parseFromArchive(archiveFile)
        if (rpf != null && rpf.tracks.isNotEmpty()) {
            val items = rpf.tracks.map { track ->
                buildItem(
                    EpubZipDataSource.buildUri(archiveFile.absolutePath, track.href),
                    track.title
                )
            }
            val (startIdx, startPos) = findTrackPosition(rpf.tracks, resumeGlobalMs)
            return ResolvedAudioPlaylist(
                mediaItems = items,
                totalDurationMs = rpf.totalDurationMs,
                startTrackIndex = startIdx,
                startTrackPositionMs = startPos
            )
        }

        // Fallback: enumerate audio entries inside a plain ZIP audiobook in natural order
        val audioEntries = runCatching {
            ZipFile(archiveFile).use { zip ->
                zip.entries().asSequence()
                    .filter { !it.isDirectory && isAudioFilename(it.name) }
                    .map { it.name }
                    .sorted()
                    .toList()
            }
        }.getOrDefault(emptyList())

        if (audioEntries.isEmpty()) return null
        val items = audioEntries.mapIndexed { idx, entryName ->
            buildItem(
                EpubZipDataSource.buildUri(archiveFile.absolutePath, entryName),
                entryName.substringAfterLast('/').substringBeforeLast('.').ifBlank { "Track ${idx + 1}" }
            )
        }
        return ResolvedAudioPlaylist(
            mediaItems = items,
            totalDurationMs = 0L,
            startTrackIndex = 0,
            startTrackPositionMs = resumeGlobalMs.coerceAtLeast(0L)
        )
    }

    internal fun resolveRemoteListenManifest(
        baseUrl: String,
        serviceBookId: String,
        resumeGlobalPositionMs: Long,
        buildItem: (Uri, String?) -> MediaItem
    ): ResolvedAudioPlaylist? {
        val manifestUrl = "$baseUrl/api/v2/books/$serviceBookId/listen/manifest.json"
        val request = Request.Builder().url(manifestUrl).get().build()

        return try {
            okHttpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "Listen manifest HTTP ${resp.code} for $manifestUrl")
                    return null
                }
                val body = resp.body?.string()?.takeIf { it.isNotBlank() } ?: return null
                val pkg = RpfManifestParser.parseManifestJson(body)
                if (pkg.tracks.isEmpty()) return null

                val items = pkg.tracks.map { track ->
                    val trackUrl = resolveListenTrackUrl(baseUrl, serviceBookId, track.href)
                    buildItem(Uri.parse(trackUrl), track.title)
                }
                val (startIdx, startPos) = findTrackPosition(pkg.tracks, resumeGlobalPositionMs)
                ResolvedAudioPlaylist(
                    mediaItems = items,
                    totalDurationMs = pkg.totalDurationMs,
                    startTrackIndex = startIdx,
                    startTrackPositionMs = startPos
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to fetch Storyteller listen manifest: ${e.message}")
            null
        }
    }

    companion object {
        private const val TAG = "AudioSourceResolver"

        internal fun resolveListenTrackUrl(
            baseUrl: String,
            serviceBookId: String,
            href: String
        ): String {
            val cleanBase = baseUrl.trimEnd('/')
            val trimmed = href.trim()
            if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                return trimmed
            }
            if (trimmed.startsWith("/api/")) {
                return "$cleanBase$trimmed"
            }
            val encodedPath = trimmed.trimStart('/')
                .split("/")
                .joinToString("/") { seg ->
                    URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
                }
            return "$cleanBase/api/v2/books/$serviceBookId/listen/$encodedPath"
        }

        internal fun findTrackPosition(
            tracks: List<RpfAudioTrack>,
            globalPositionMs: Long
        ): Pair<Int, Long> {
            if (tracks.isEmpty() || globalPositionMs <= 0L) return 0 to 0L
            for (i in tracks.indices.reversed()) {
                val track = tracks[i]
                if (globalPositionMs >= track.startOffsetMs) {
                    return i to (globalPositionMs - track.startOffsetMs).coerceAtLeast(0L)
                }
            }
            return 0 to globalPositionMs.coerceAtLeast(0L)
        }

        internal fun isZipArchive(file: File): Boolean {
            if (file.name.endsWith(".zip", ignoreCase = true) ||
                file.name.endsWith(".rpf", ignoreCase = true) ||
                file.name.endsWith(".epub", ignoreCase = true)
            ) {
                return true
            }
            return runCatching {
                val header = ByteArray(4)
                file.inputStream().use { it.read(header) }
                header[0] == 0x50.toByte() && header[1] == 0x4B.toByte()
            }.getOrDefault(false)
        }

        private fun isAudioFilename(name: String): Boolean {
            val lower = name.lowercase()
            return lower.endsWith(".mp3") ||
                lower.endsWith(".m4b") ||
                lower.endsWith(".m4a") ||
                lower.endsWith(".mp4") ||
                lower.endsWith(".opus") ||
                lower.endsWith(".ogg") ||
                lower.endsWith(".flac") ||
                lower.endsWith(".aac") ||
                lower.endsWith(".wav")
        }
    }
}
