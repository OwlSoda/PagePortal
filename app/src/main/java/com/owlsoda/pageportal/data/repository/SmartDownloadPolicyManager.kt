package com.owlsoda.pageportal.data.repository

import com.owlsoda.pageportal.core.database.dao.BookDao
import com.owlsoda.pageportal.core.database.dao.ProgressDao
import com.owlsoda.pageportal.core.database.entity.BookEntity
import com.owlsoda.pageportal.util.DownloadUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class EvictionReport(
    val evictedBookIds: List<Long>,
    val bytesFreed: Long
)

/**
 * Pure, testable smart download policy coordinator:
 * - **Format Upgrade (EPUB -> ReadAloud)**: cleans up the superseded plain EPUB while preserving
 *   `ProgressEntity` and `ReadingVisitEntity` history intact and switching `syncFormat` to `"readaloud"`.
 * - **Auto-Download Next-in-Series**: numerically finds the next volume in the same series.
 * - **Auto-Evict Finished Books**: removes local files for completed books beyond [keepLatest].
 */
@Singleton
class SmartDownloadPolicyManager @Inject constructor(
    private val bookDao: BookDao,
    private val progressDao: ProgressDao
) {

    /**
     * Finalizes an upgrade from plain Ebook to ReadAloud for [bookId]:
     * removes the superseded plain `.epub` to avoid duplicate storage while keeping all progress
     * and Reading Timeline visits intact.
     */
    suspend fun finalizeEbookToReadAloudUpgrade(
        bookId: Long,
        filesDir: File,
        readAloudFilePath: String
    ): Long = withContext(Dispatchers.IO) {
        val book = bookDao.getBookById(bookId) ?: return@withContext 0L
        var bytesFreed = 0L

        val plainEpub = DownloadUtils.getFilePath(filesDir, book, DownloadUtils.DownloadFormat.EBOOK)
        if (plainEpub.exists() && plainEpub.absolutePath != readAloudFilePath) {
            bytesFreed = plainEpub.length()
            if (plainEpub.delete()) {
                bookDao.updateEbookDownloaded(bookId, false, readAloudFilePath)
            }
        }

        // Preserve existing ProgressEntity while upgrading its syncFormat to readaloud
        val progress = progressDao.getProgressByBookId(bookId)
        if (progress != null && progress.syncFormat != "readaloud") {
            progressDao.insertProgress(progress.copy(syncFormat = "readaloud"))
        }

        bytesFreed
    }

    /**
     * Finds the immediate next book in the same series using numeric index ordering
     * (e.g. `1 -> 2 -> 2.5 -> 10`).
     */
    suspend fun findNextInSeries(completedBookId: Long): BookEntity? = withContext(Dispatchers.IO) {
        val completed = bookDao.getBookById(completedBookId) ?: return@withContext null
        val serverBooks = bookDao.getBooksByServer(completed.serverId).first()
        selectNextInSeries(completed, serverBooks)
    }

    /**
     * Evicts local downloaded files for finished books beyond [keepLatest] most recently updated.
     */
    suspend fun evictFinishedBooks(
        filesDir: File,
        keepLatest: Int = 3
    ): EvictionReport = withContext(Dispatchers.IO) {
        val allProgress = progressDao.getAllProgress()
        val finishedByRecency = allProgress
            .filter { it.isFinished || it.percentComplete >= 99.5f }
            .sortedByDescending { it.lastUpdated }

        val candidates = finishedByRecency.drop(keepLatest.coerceAtLeast(0))
        val evictedIds = mutableListOf<Long>()
        var bytesFreed = 0L

        for (prog in candidates) {
            val book = bookDao.getBookById(prog.bookId) ?: continue
            if (!book.isAudiobookDownloaded && !book.isEbookDownloaded && !book.isReadAloudDownloaded) {
                continue
            }

            val filesToCheck = listOfNotNull(
                book.localFilePath?.let { File(it) },
                DownloadUtils.getFilePath(filesDir, book, DownloadUtils.DownloadFormat.AUDIO),
                DownloadUtils.getFilePath(filesDir, book, DownloadUtils.DownloadFormat.AUDIOBOOK_RPF),
                DownloadUtils.getFilePath(filesDir, book, DownloadUtils.DownloadFormat.EBOOK),
                DownloadUtils.getFilePath(filesDir, book, DownloadUtils.DownloadFormat.READALOUD)
            ).distinctBy { it.absolutePath }

            var removedAny = false
            for (f in filesToCheck) {
                if (f.exists()) {
                    val size = f.length()
                    if (f.delete()) {
                        bytesFreed += size
                        removedAny = true
                    }
                }
            }

            if (removedAny || book.isAudiobookDownloaded || book.isEbookDownloaded || book.isReadAloudDownloaded) {
                bookDao.updateAudiobookDownloaded(book.id, false, null)
                bookDao.updateEbookDownloaded(book.id, false, null)
                bookDao.updateReadAloudDownloaded(book.id, false, null)
                bookDao.updateDownloadStatus(book.id, "NONE", 0f, null, error = null)
                evictedIds.add(book.id)
            }
        }

        EvictionReport(evictedBookIds = evictedIds, bytesFreed = bytesFreed)
    }

    companion object {
        internal fun selectNextInSeries(
            completed: BookEntity,
            candidates: List<BookEntity>
        ): BookEntity? {
            val seriesName = completed.series?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val currentIdx = parseSeriesNumber(completed.seriesIndex) ?: return null

            return candidates
                .asSequence()
                .filter { it.id != completed.id }
                .filter { it.series?.trim().equals(seriesName, ignoreCase = true) }
                .mapNotNull { book ->
                    val idx = parseSeriesNumber(book.seriesIndex) ?: return@mapNotNull null
                    if (idx > currentIdx) idx to book else null
                }
                .minByOrNull { it.first }
                ?.second
        }

        internal fun parseSeriesNumber(raw: String?): Double? {
            val clean = raw?.trim()?.removePrefix("#") ?: return null
            return clean.toDoubleOrNull()
        }
    }
}
