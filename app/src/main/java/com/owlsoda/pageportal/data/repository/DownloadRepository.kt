package com.owlsoda.pageportal.data.repository

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.workDataOf
import com.owlsoda.pageportal.core.database.dao.BookDao
import com.owlsoda.pageportal.data.preferences.PreferencesRepository
import com.owlsoda.pageportal.services.DownloadStatus
import com.owlsoda.pageportal.util.DownloadUtils
import com.owlsoda.pageportal.workers.DownloadWorker
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DownloadRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val bookDao: BookDao,
    private val preferencesRepository: PreferencesRepository,
    private val smartDownloadPolicyManager: SmartDownloadPolicyManager
) {
    private val workManager = WorkManager.getInstance(context)

    suspend fun startDownload(
        bookId: Long,
        serverId: Long,
        serviceBookId: String,
        downloadType: String? = null,
        bypassWifiOnly: Boolean = false
    ) {
        val wifiOnly = !bypassWifiOnly && preferencesRepository.wifiOnlyDownloads.first()
        val networkType = if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED

        val inputData = workDataOf(
            DownloadWorker.KEY_DB_BOOK_ID to bookId,
            DownloadWorker.KEY_SERVER_ID to serverId,
            DownloadWorker.KEY_SERVICE_BOOK_ID to serviceBookId,
            DownloadWorker.KEY_DOWNLOAD_TYPE to downloadType
        )

        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(inputData)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(networkType)
                    .build()
            )
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                WorkRequest.MIN_BACKOFF_MILLIS,
                TimeUnit.MILLISECONDS
            )
            .addTag("download_$bookId")
            .build()

        runCatching {
            val debugFile = File(context.filesDir, "download_debug.log")
            val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            debugFile.appendText(
                "[$timestamp] REPO: Enqueueing $downloadType for book $bookId (Server: $serverId, wifiOnly=$wifiOnly)\n"
            )
        }

        workManager.enqueueUniqueWork(
            "download_$bookId",
            ExistingWorkPolicy.REPLACE,
            request
        )

        bookDao.updateDownloadStatus(bookId, DownloadStatus.QUEUED.name, 0f, null)
    }

    /**
     * Upgrades a locally downloaded plain EPUB to Storyteller's aligned ReadAloud package while
     * preserving reading progress and Reading Timeline history.
     */
    suspend fun upgradeEbookToReadAloud(bookId: Long) {
        val book = bookDao.getBookById(bookId) ?: return
        startDownload(
            bookId = book.id,
            serverId = book.serverId,
            serviceBookId = book.serviceBookId,
            downloadType = "readaloud"
        )
    }

    /**
     * When a book finishes and the user enabled Auto-Download Next-in-Series, automatically queues
     * the next volume in the series (choosing ReadAloud > Audiobook > Ebook).
     */
    suspend fun enqueueNextInSeriesIfEnabled(completedBookId: Long): Long? {
        if (!preferencesRepository.autoDownloadNextInSeries.first()) return null
        val nextBook = smartDownloadPolicyManager.findNextInSeries(completedBookId) ?: return null
        if (nextBook.isReadAloudDownloaded || nextBook.isAudiobookDownloaded || nextBook.isEbookDownloaded) {
            return null
        }
        val preferredFormat = when {
            nextBook.hasReadAloud -> "readaloud"
            nextBook.hasAudiobook -> "audiobook-rpf"
            else -> "ebook"
        }
        startDownload(
            bookId = nextBook.id,
            serverId = nextBook.serverId,
            serviceBookId = nextBook.serviceBookId,
            downloadType = preferredFormat
        )
        return nextBook.id
    }

    /**
     * Runs automatic eviction of finished books if the policy is enabled.
     */
    suspend fun evictFinishedBooksIfEnabled(keepLatest: Int = 3): EvictionReport {
        if (!preferencesRepository.autoEvictFinishedBooks.first()) {
            return EvictionReport(emptyList(), 0L)
        }
        return smartDownloadPolicyManager.evictFinishedBooks(context.filesDir, keepLatest)
    }

    suspend fun cancelDownload(bookId: Long) {
        workManager.cancelUniqueWork("download_$bookId")
        bookDao.updateDownloadStatus(bookId, DownloadStatus.CANCELLED.name, 0f, null)
    }

    suspend fun deleteDownload(bookId: Long, type: String? = null) {
        val book = bookDao.getBookById(bookId) ?: return

        if (type == null || type == "audio" || type == "audiobook-rpf") {
            if (book.isAudiobookDownloaded) {
                listOfNotNull(
                    book.localFilePath?.let { File(it) },
                    DownloadUtils.getFilePath(context.filesDir, book, DownloadUtils.DownloadFormat.AUDIO),
                    DownloadUtils.getFilePath(context.filesDir, book, DownloadUtils.DownloadFormat.AUDIOBOOK_RPF)
                ).forEach { file ->
                    runCatching { if (file.exists()) file.delete() }
                }
                bookDao.updateAudiobookDownloaded(bookId, false, null)
            }
        }

        if (type == null || type == "ebook") {
            if (book.isEbookDownloaded) {
                runCatching {
                    val file = DownloadUtils.getFilePath(context.filesDir, book, DownloadUtils.DownloadFormat.EBOOK)
                    if (file.exists()) file.delete()
                }
                bookDao.updateEbookDownloaded(bookId, false, null)
            }
        }

        if (type == null || type == "readaloud") {
            if (book.isReadAloudDownloaded) {
                runCatching {
                    val file = DownloadUtils.getFilePath(context.filesDir, book, DownloadUtils.DownloadFormat.READALOUD)
                    if (file.exists()) file.delete()
                    val cacheDir = File(context.cacheDir, "readaloud/$bookId")
                    if (cacheDir.exists()) cacheDir.deleteRecursively()
                }
                bookDao.updateReadAloudDownloaded(bookId, false, null)
            }
        }

        val updatedBook = bookDao.getBookById(bookId)
        if (updatedBook != null &&
            !updatedBook.isAudiobookDownloaded &&
            !updatedBook.isEbookDownloaded &&
            !updatedBook.isReadAloudDownloaded
        ) {
            bookDao.updateDownloadStatus(bookId, "NONE", 0f, null)
        }
    }
}
