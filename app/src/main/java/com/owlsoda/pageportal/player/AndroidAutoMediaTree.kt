package com.owlsoda.pageportal.player

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaConstants
import com.owlsoda.pageportal.core.database.dao.BookDao
import com.owlsoda.pageportal.core.database.dao.CollectionDao
import com.owlsoda.pageportal.core.database.dao.ProgressDao
import com.owlsoda.pageportal.core.database.dao.ShelfDao
import com.owlsoda.pageportal.core.database.entity.BookEntity
import com.owlsoda.pageportal.core.database.entity.ProgressEntity
import com.owlsoda.pageportal.services.ServiceManager
import com.owlsoda.pageportal.services.storyteller.StorytellerService
import kotlinx.coroutines.flow.first
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Resolved playback bundle for a book selected from Android Auto, Voice Search, or Playback Resumption.
 */
data class ResolvedBookPlayback(
    val bookId: Long,
    val mediaItems: List<MediaItem>,
    val startMediaItemIndex: Int = 0,
    val resumePositionMs: Long = 0L
)

/**
 * Complete Android Auto & MediaBrowser browse tree backed by PagePortal's offline-first Room cache.
 *
 * Hierarchy (follows Android Auto 4-tab root template):
 * ```
 * root
 * ├── tab_continue    (Continue Reading — in-progress audiobooks & readalouds)
 * ├── tab_downloaded  (Downloaded — offline-ready audiobooks & readalouds)
 * ├── tab_series      (Series -> series:<name> sorted numerically by seriesIndex)
 * └── tab_library     (Library)
 *     ├── folder_all_books    (All Audiobooks & ReadAlouds)
 *     ├── folder_shelves      (Storyteller v3 Personal Shelves -> shelf:<id>)
 *     └── folder_collections  (Storyteller Collections -> collection:<id>)
 * ```
 */
@UnstableApi
@Singleton
class AndroidAutoMediaTree @Inject constructor(
    private val bookDao: BookDao,
    private val progressDao: ProgressDao,
    private val shelfDao: ShelfDao,
    private val collectionDao: CollectionDao,
    private val serviceManager: ServiceManager
) {
    fun getRootItem(): MediaItem {
        val extras = Bundle().apply {
            putInt(
                MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE,
                MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM
            )
            putInt(
                MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
                MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
            )
        }
        return MediaItem.Builder()
            .setMediaId(ROOT_ID)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("PagePortal")
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                    .setExtras(extras)
                    .build()
            )
            .build()
    }

    suspend fun getChildren(parentId: String, page: Int, pageSize: Int): List<MediaItem> {
        val allItems: List<MediaItem> = when {
            parentId == ROOT_ID -> buildRootTabs()
            parentId == TAB_CONTINUE -> buildContinueListening()
            parentId == TAB_DOWNLOADED -> buildDownloadedBooks()
            parentId == TAB_SERIES -> buildSeriesFolders()
            parentId == TAB_LIBRARY -> buildLibraryFolders()
            parentId == FOLDER_ALL_BOOKS -> buildAllPlayableBooks()
            parentId == FOLDER_SHELVES -> buildShelfFolders()
            parentId == FOLDER_COLLECTIONS -> buildCollectionFolders()
            parentId.startsWith(PREFIX_SERIES) -> {
                val seriesName = decodeSegment(parentId.removePrefix(PREFIX_SERIES))
                buildBooksInSeries(seriesName)
            }
            parentId.startsWith(PREFIX_COLLECTION) -> {
                val collectionId = parentId.removePrefix(PREFIX_COLLECTION).toLongOrNull()
                if (collectionId != null) buildBooksInCollection(collectionId) else emptyList()
            }
            parentId.startsWith(PREFIX_SHELF) -> {
                // Offline fallback: show playable books on that shelf's server until per-shelf membership cache expands
                val serverId = parentId.removePrefix(PREFIX_SHELF).substringBefore(':').toLongOrNull()
                if (serverId != null) buildBooksForServer(serverId) else emptyList()
            }
            else -> emptyList()
        }

        return paginate(allItems, page, pageSize)
    }

    suspend fun getItem(mediaId: String): MediaItem? {
        if (mediaId == ROOT_ID) return getRootItem()
        val bookId = parseBookId(mediaId) ?: return null
        val book = bookDao.getBookById(bookId) ?: return null
        val progress = progressDao.getProgressByBookId(bookId)
        return book.toAutoMediaItem(progress)
    }

    /**
     * Supports Google Assistant / Android Auto voice search ("Play Dune on PagePortal").
     */
    suspend fun search(query: String, page: Int = 0, pageSize: Int = 25): List<MediaItem> {
        val cleaned = query.trim()
        if (cleaned.isEmpty()) return emptyList()

        val progressByBook = progressDao.getAllProgress().associateBy { it.bookId }
        val matches = bookDao.searchBooks(cleaned).first()
            .filter { it.isAudioPlayable() }
            .sortedWith(
                compareByDescending<BookEntity> { it.isLocallyAudioReady() }
                    .thenByDescending { progressByBook[it.id]?.lastUpdated ?: 0L }
                    .thenBy { it.title.lowercase() }
            )
            .map { it.toAutoMediaItem(progressByBook[it.id]) }

        return paginate(matches, page, pageSize)
    }

    /**
     * Returns the most recently listened playable book for Android Auto playback resumption.
     */
    suspend fun getMostRecentPlayableBook(): ResolvedBookPlayback? {
        val allProgress = progressDao.getAllProgress()
        for (progress in allProgress) {
            if (progress.isFinished) continue
            val book = bookDao.getBookById(progress.bookId) ?: continue
            if (book.isAudioPlayable()) {
                return resolvePlayableBook(book.id)
            }
        }
        // Fallback: first downloaded playable book
        val downloaded = bookDao.getDownloadedBooks().first().firstOrNull { it.isLocallyAudioReady() }
        return downloaded?.let { resolvePlayableBook(it.id) }
    }

    /**
     * Resolves a book ID into concrete playable Media3 [MediaItem]s (local file, RPF multi-track
     * `epubzip://` playlist, or authenticated Storyteller streaming URL) plus saved resume position.
     */
    suspend fun resolvePlayableBook(bookId: Long): ResolvedBookPlayback? {
        val book = bookDao.getBookById(bookId) ?: return null
        val progress = progressDao.getProgressByBookId(bookId)
        val resumeMs = progress?.currentPosition?.coerceAtLeast(0L) ?: 0L
        val metadata = book.toAutoMediaMetadata(progress)

        // 1. Local downloaded file (M4B / MP3 / Opus / RPF ZIP / ReadAloud)
        val localFile = book.localFilePath?.takeIf { it.isNotBlank() }?.let { File(it) }
            ?.takeIf { it.exists() && it.isFile }

        if (localFile != null && (book.isAudiobookDownloaded || book.isReadAloudDownloaded)) {
            val rpfPackage = RpfManifestParser.parseFromArchive(localFile)
            if (rpfPackage != null && rpfPackage.tracks.isNotEmpty()) {
                val trackItems = rpfPackage.tracks.mapIndexed { index, track ->
                    val trackMeta = metadata.buildUpon()
                        .setSubtitle(track.title ?: metadata.subtitle)
                        .setTrackNumber(index + 1)
                        .setTotalTrackCount(rpfPackage.tracks.size)
                        .build()
                    MediaItem.Builder()
                        .setMediaId("${PREFIX_BOOK}${book.id}:track:$index")
                        .setUri(EpubZipDataSource.buildUri(localFile.absolutePath, track.href))
                        .setMediaMetadata(trackMeta)
                        .build()
                }
                val (startIdx, trackOffsetMs) = resolveTrackPosition(rpfPackage.tracks, resumeMs)
                return ResolvedBookPlayback(
                    bookId = book.id,
                    mediaItems = trackItems,
                    startMediaItemIndex = startIdx,
                    resumePositionMs = trackOffsetMs
                )
            }

            if (book.isAudiobookDownloaded) {
                val item = MediaItem.Builder()
                    .setMediaId(mediaIdForBook(book.id))
                    .setUri(Uri.fromFile(localFile))
                    .setMediaMetadata(metadata)
                    .build()
                return ResolvedBookPlayback(
                    bookId = book.id,
                    mediaItems = listOf(item),
                    resumePositionMs = resumeMs
                )
            }
        }

        // 2. Authenticated Storyteller streaming fallback
        val streamUrl = book.audiobookUrl?.takeIf { it.isNotBlank() }
            ?: run {
                val service = serviceManager.getService(book.serverId) as? StorytellerService
                service?.getAudiobookDownloadUrl(book.serviceBookId)?.takeIf { it.isNotBlank() }
            }
            ?: return null

        val remoteItem = MediaItem.Builder()
            .setMediaId(mediaIdForBook(book.id))
            .setUri(Uri.parse(streamUrl))
            .setMediaMetadata(metadata)
            .build()

        return ResolvedBookPlayback(
            bookId = book.id,
            mediaItems = listOf(remoteItem),
            resumePositionMs = resumeMs
        )
    }

    // ─── Tree Builders ───────────────────────────────────────────────────────

    private fun buildRootTabs(): List<MediaItem> = listOf(
        browsableFolder(
            mediaId = TAB_CONTINUE,
            title = "Continue Reading",
            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
            gridStyle = true
        ),
        browsableFolder(
            mediaId = TAB_DOWNLOADED,
            title = "Downloaded",
            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS,
            gridStyle = true
        ),
        browsableFolder(
            mediaId = TAB_SERIES,
            title = "Series",
            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS,
            gridStyle = false
        ),
        browsableFolder(
            mediaId = TAB_LIBRARY,
            title = "Library",
            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS,
            gridStyle = false
        )
    )

    private suspend fun buildContinueListening(): List<MediaItem> {
        val inProgress = progressDao.getInProgressBooks().first()
        val items = mutableListOf<MediaItem>()
        for (progress in inProgress) {
            val book = bookDao.getBookById(progress.bookId) ?: continue
            if (book.isAudioPlayable()) {
                items.add(book.toAutoMediaItem(progress))
            }
        }
        return items
    }

    private suspend fun buildDownloadedBooks(): List<MediaItem> {
        val progressByBook = progressDao.getAllProgress().associateBy { it.bookId }
        return bookDao.getDownloadedBooks().first()
            .filter { it.isLocallyAudioReady() }
            .map { it.toAutoMediaItem(progressByBook[it.id]) }
    }

    private suspend fun buildSeriesFolders(): List<MediaItem> {
        val playable = bookDao.getAllBooks().first().filter { it.isAudioPlayable() }
        val seriesMap = playable
            .filter { !it.series.isNullOrBlank() }
            .groupBy { it.series!!.trim() }

        return seriesMap.entries
            .sortedBy { it.key.lowercase() }
            .map { (seriesName, books) ->
                val firstCover = books.minByOrNull { it.seriesIndex?.toDoubleOrNull() ?: Double.MAX_VALUE }
                val artworkUri = firstCover?.let { AutoArtworkProvider.uriForBook(it.id) }
                MediaItem.Builder()
                    .setMediaId("$PREFIX_SERIES${encodeSegment(seriesName)}")
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(seriesName)
                            .setSubtitle("${books.size} ${if (books.size == 1) "book" else "books"}")
                            .setArtworkUri(artworkUri)
                            .setIsBrowsable(true)
                            .setIsPlayable(false)
                            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS)
                            .build()
                    )
                    .build()
            }
    }

    private suspend fun buildBooksInSeries(seriesName: String): List<MediaItem> {
        val progressByBook = progressDao.getAllProgress().associateBy { it.bookId }
        return bookDao.getBooksBySeries(seriesName).first()
            .filter { it.isAudioPlayable() }
            .sortedWith(
                compareBy<BookEntity>(
                    { it.seriesIndex?.toDoubleOrNull() ?: Double.MAX_VALUE },
                    { it.title.lowercase() }
                )
            )
            .map { it.toAutoMediaItem(progressByBook[it.id]) }
    }

    private suspend fun buildLibraryFolders(): List<MediaItem> {
        val folders = mutableListOf(
            browsableFolder(
                mediaId = FOLDER_ALL_BOOKS,
                title = "All Audiobooks",
                mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS,
                gridStyle = false
            )
        )
        if (shelfDao.observeAllShelves().first().isNotEmpty()) {
            folders.add(
                browsableFolder(
                    mediaId = FOLDER_SHELVES,
                    title = "Shelves",
                    mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
                    gridStyle = false
                )
            )
        }
        if (collectionDao.getAllCollections().first().isNotEmpty()) {
            folders.add(
                browsableFolder(
                    mediaId = FOLDER_COLLECTIONS,
                    title = "Collections",
                    mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
                    gridStyle = false
                )
            )
        }
        return folders
    }

    private suspend fun buildAllPlayableBooks(): List<MediaItem> {
        val progressByBook = progressDao.getAllProgress().associateBy { it.bookId }
        return bookDao.getAllBooks().first()
            .filter { it.isAudioPlayable() }
            .map { it.toAutoMediaItem(progressByBook[it.id]) }
    }

    private suspend fun buildShelfFolders(): List<MediaItem> {
        return shelfDao.observeAllShelves().first().map { shelf ->
            val subtitle = if (shelf.bookCount > 0) "${shelf.bookCount} books" else null
            MediaItem.Builder()
                .setMediaId("$PREFIX_SHELF${shelf.serverId}:${shelf.remoteUuid}")
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(shelf.name)
                        .setSubtitle(subtitle)
                        .setIsBrowsable(true)
                        .setIsPlayable(false)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
                        .build()
                )
                .build()
        }
    }

    private suspend fun buildCollectionFolders(): List<MediaItem> {
        return collectionDao.getAllCollections().first().map { col ->
            MediaItem.Builder()
                .setMediaId("$PREFIX_COLLECTION${col.id}")
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(col.name)
                        .setSubtitle(col.description)
                        .setIsBrowsable(true)
                        .setIsPlayable(false)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
                        .build()
                )
                .build()
        }
    }

    private suspend fun buildBooksInCollection(collectionId: Long): List<MediaItem> {
        val collection = collectionDao.getCollectionById(collectionId) ?: return emptyList()
        val serviceIds = parseJsonStringArray(collection.bookIds)
        if (serviceIds.isEmpty()) return emptyList()

        val progressByBook = progressDao.getAllProgress().associateBy { it.bookId }
        return bookDao.getBooksByServiceIds(collection.serverId, serviceIds).first()
            .filter { it.isAudioPlayable() }
            .map { it.toAutoMediaItem(progressByBook[it.id]) }
    }

    private suspend fun buildBooksForServer(serverId: Long): List<MediaItem> {
        val progressByBook = progressDao.getAllProgress().associateBy { it.bookId }
        return bookDao.getBooksByServer(serverId).first()
            .filter { it.isAudioPlayable() }
            .map { it.toAutoMediaItem(progressByBook[it.id]) }
    }

    // ─── Mapping Helpers ─────────────────────────────────────────────────────

    private fun browsableFolder(
        mediaId: String,
        title: String,
        mediaType: Int,
        gridStyle: Boolean
    ): MediaItem {
        val extras = Bundle().apply {
            putInt(
                MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
                if (gridStyle) MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM
                else MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
            )
        }
        return MediaItem.Builder()
            .setMediaId(mediaId)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(mediaType)
                    .setExtras(extras)
                    .build()
            )
            .build()
    }

    private fun BookEntity.toAutoMediaItem(progress: ProgressEntity?): MediaItem {
        return MediaItem.Builder()
            .setMediaId(mediaIdForBook(id))
            .setMediaMetadata(toAutoMediaMetadata(progress))
            .build()
    }

    private fun BookEntity.toAutoMediaMetadata(progress: ProgressEntity?): MediaMetadata {
        val authorDisplay = formatAuthors(authors)
        val pct = progress?.percentComplete?.toInt()?.coerceIn(0, 100) ?: 0
        val subtitleParts = buildList {
            if (pct > 0) add("$pct%")
            if (!series.isNullOrBlank()) {
                val idx = seriesIndex?.takeIf { it.isNotBlank() }?.let { " #$it" } ?: ""
                add("$series$idx")
            }
            if (isLocallyAudioReady()) add("Offline")
        }
        val extras = Bundle().apply {
            putLong(EXTRA_BOOK_ID, id)
            putBoolean(EXTRA_IS_DOWNLOADED, isLocallyAudioReady())
            if (pct > 0) {
                putDouble(MediaConstants.EXTRAS_KEY_COMPLETION_PERCENTAGE, pct / 100.0)
                putInt(
                    MediaConstants.EXTRAS_KEY_COMPLETION_STATUS,
                    if (progress?.isFinished == true) {
                        MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_FULLY_PLAYED
                    } else {
                        MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_PARTIALLY_PLAYED
                    }
                )
            }
        }

        return MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(authorDisplay)
            .setAlbumTitle(series ?: title)
            .setSubtitle(subtitleParts.joinToString(" · ").ifBlank { authorDisplay })
            .setArtworkUri(AutoArtworkProvider.uriForBook(id))
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK)
            .setExtras(extras)
            .build()
    }

    private fun BookEntity.isAudioPlayable(): Boolean =
        hasAudiobook || hasReadAloud || isAudiobookDownloaded || isReadAloudDownloaded

    private fun BookEntity.isLocallyAudioReady(): Boolean =
        isAudiobookDownloaded || isReadAloudDownloaded

    private fun resolveTrackPosition(tracks: List<RpfAudioTrack>, globalMs: Long): Pair<Int, Long> {
        if (tracks.isEmpty() || globalMs <= 0L) return 0 to 0L
        for (i in tracks.indices) {
            val track = tracks[i]
            val trackEnd = track.startOffsetMs + track.durationMs
            if (globalMs < trackEnd || i == tracks.lastIndex) {
                return i to (globalMs - track.startOffsetMs).coerceAtLeast(0L)
            }
        }
        return 0 to 0L
    }

    companion object {
        const val ROOT_ID = "root"
        const val TAB_CONTINUE = "tab_continue"
        const val TAB_DOWNLOADED = "tab_downloaded"
        const val TAB_SERIES = "tab_series"
        const val TAB_LIBRARY = "tab_library"
        const val FOLDER_ALL_BOOKS = "folder_all_books"
        const val FOLDER_SHELVES = "folder_shelves"
        const val FOLDER_COLLECTIONS = "folder_collections"

        const val PREFIX_BOOK = "book:"
        const val PREFIX_SERIES = "series:"
        const val PREFIX_SHELF = "shelf:"
        const val PREFIX_COLLECTION = "collection:"

        const val EXTRA_BOOK_ID = "com.owlsoda.pageportal.EXTRA_BOOK_ID"
        const val EXTRA_IS_DOWNLOADED = "com.owlsoda.pageportal.EXTRA_IS_DOWNLOADED"

        fun mediaIdForBook(bookId: Long): String = "$PREFIX_BOOK$bookId"

        fun parseBookId(mediaId: String): Long? {
            if (!mediaId.startsWith(PREFIX_BOOK)) return null
            val rest = mediaId.removePrefix(PREFIX_BOOK)
            return rest.substringBefore(':').toLongOrNull()
        }

        internal fun <T> paginate(items: List<T>, page: Int, pageSize: Int): List<T> {
            if (items.isEmpty() || page < 0 || pageSize <= 0) return emptyList()
            val fromIndex = page.toLong() * pageSize.toLong()
            if (fromIndex >= items.size) return emptyList()
            val toIndex = minOf(fromIndex + pageSize, items.size.toLong()).toInt()
            return items.subList(fromIndex.toInt(), toIndex)
        }

        internal fun formatAuthors(rawAuthors: String): String {
            val trimmed = rawAuthors.trim()
            if (trimmed.isEmpty()) return "Unknown Author"
            if (trimmed.startsWith("[")) {
                val parsed = parseJsonStringArray(trimmed)
                if (parsed.isNotEmpty()) return parsed.joinToString(", ")
            }
            return trimmed
        }

        private fun parseJsonStringArray(raw: String): List<String> {
            val cleaned = raw.trim().removePrefix("[").removeSuffix("]").trim()
            if (cleaned.isEmpty()) return emptyList()
            return cleaned.split(",")
                .map { it.trim().trim('"').replace("\\\"", "\"") }
                .filter { it.isNotBlank() }
        }

        private fun encodeSegment(value: String): String = URLEncoder.encode(value, "UTF-8")
        private fun decodeSegment(value: String): String = URLDecoder.decode(value, "UTF-8")
    }
}
