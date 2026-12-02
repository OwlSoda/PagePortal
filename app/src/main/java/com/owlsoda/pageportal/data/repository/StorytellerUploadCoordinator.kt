package com.owlsoda.pageportal.data.repository

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.workDataOf
import com.owlsoda.pageportal.workers.TusUploadWorker
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Stages a picked or shared `content://` URI into app cache and enqueues a resumable
 * [TusUploadWorker] job to upload the book to Storyteller (`/api/v2/books/upload`).
 */
@Singleton
class StorytellerUploadCoordinator @Inject constructor(
    @ApplicationContext private val context: Context
) {
    /**
     * Copies [uri] to a temporary staging file and enqueues a foreground Tus upload.
     * Returns the resolved display filename on success.
     */
    suspend fun enqueueUriUpload(
        uri: Uri,
        serverId: Long = -1L,
        bookUuid: String? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val filename = resolveDisplayName(uri) ?: "upload_${System.currentTimeMillis()}.epub"
            val stagingDir = File(context.cacheDir, "tus_staging").apply { mkdirs() }
            val stagedFile = File(stagingDir, "${UUID.randomUUID()}_$filename")

            val input = context.contentResolver.openInputStream(uri)
                ?: throw IOException("Unable to open shared file URI")
            input.use { src ->
                stagedFile.outputStream().use { dst ->
                    src.copyTo(dst)
                }
            }
            if (stagedFile.length() <= 0L) {
                stagedFile.delete()
                throw IOException("Shared file is empty")
            }

            val workRequest = OneTimeWorkRequestBuilder<TusUploadWorker>()
                .setInputData(
                    workDataOf(
                        TusUploadWorker.KEY_FILE_PATH to stagedFile.absolutePath,
                        TusUploadWorker.KEY_SERVER_ID to serverId,
                        TusUploadWorker.KEY_FILENAME to filename,
                        TusUploadWorker.KEY_BOOK_UUID to bookUuid,
                        TusUploadWorker.KEY_DELETE_STAGED_FILE to true
                    )
                )
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    WorkRequest.MIN_BACKOFF_MILLIS,
                    TimeUnit.MILLISECONDS
                )
                .addTag(TAG_TUS_UPLOAD)
                .build()

            WorkManager.getInstance(context).enqueue(workRequest)
            filename
        }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return c.getString(idx)
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    companion object {
        const val TAG_TUS_UPLOAD = "storyteller_tus_upload"
    }
}
