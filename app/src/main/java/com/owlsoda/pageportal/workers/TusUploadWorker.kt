package com.owlsoda.pageportal.workers

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.owlsoda.pageportal.core.database.dao.ServerDao
import com.owlsoda.pageportal.services.ServiceManager
import com.owlsoda.pageportal.services.storyteller.v3.TusUploadClient
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.first
import java.io.File

/**
 * WorkManager foreground worker that uploads EPUB/M4B/ZIP book files to a Storyteller server
 * via Tus v1.0.0 resumable uploads (`/api/v2/books/upload`).
 */
class TusUploadWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface TusUploadEntryPoint {
        fun tusUploadClient(): TusUploadClient
        fun serverDao(): ServerDao
        fun serviceManager(): ServiceManager
    }

    override suspend fun doWork(): Result {
        val filePath = inputData.getString(KEY_FILE_PATH) ?: return Result.failure()
        val serverId = inputData.getLong(KEY_SERVER_ID, -1L)
        val filename = inputData.getString(KEY_FILENAME) ?: File(filePath).name
        val bookUuid = inputData.getString(KEY_BOOK_UUID)
        val resumeUrl = inputData.getString(KEY_RESUME_URL)
        val deleteAfterUpload = inputData.getBoolean(KEY_DELETE_STAGED_FILE, false)

        val file = File(filePath)
        if (!file.exists()) {
            Log.e(TAG, "Staged upload file missing: $filePath")
            return Result.failure()
        }

        val entryPoint = EntryPointAccessors.fromApplication(applicationContext, TusUploadEntryPoint::class.java)
        val server = if (serverId > 0L) {
            entryPoint.serverDao().getServerById(serverId)
        } else {
            entryPoint.serverDao().getActiveServers().first().firstOrNull {
                it.serviceType.equals("STORYTELLER", ignoreCase = true)
            }
        } ?: return Result.failure()

        val authToken = entryPoint.serviceManager().getAuthToken(server.id)
        setForeground(createForegroundInfo(0, filename))

        var lastPercent = -1
        return try {
            val result = entryPoint.tusUploadClient().uploadFile(
                baseServerUrl = server.serverUrl,
                file = file,
                filename = filename,
                bookUuid = bookUuid,
                authToken = authToken,
                resumeUploadUrl = resumeUrl,
                onProgress = { progress ->
                    val pct = (progress.fraction * 100f).toInt()
                    if (pct > lastPercent + 2 || pct == 100) {
                        lastPercent = pct
                        setForeground(createForegroundInfo(pct, filename))
                        setProgress(
                            workDataOf(
                                KEY_PROGRESS_FRACTION to progress.fraction,
                                KEY_RESUME_URL to progress.uploadUrl
                            )
                        )
                    }
                }
            )
            if (deleteAfterUpload) {
                runCatching { file.delete() }
            }
            Result.success(
                workDataOf(
                    KEY_RESUME_URL to result.uploadUrl,
                    KEY_BYTES_UPLOADED to result.bytesUploaded
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "Tus upload failed for $filename: ${e.message}", e)
            if (runAttemptCount < 4) Result.retry() else Result.failure()
        }
    }

    private fun createForegroundInfo(percent: Int, filename: String): ForegroundInfo {
        val channelId = "tus_uploads"
        val notificationId = 2200 + (filename.hashCode() and 0x03FF)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = applicationContext.getSystemService(NotificationManager::class.java)
            if (mgr?.getNotificationChannel(channelId) == null) {
                mgr?.createNotificationChannel(
                    NotificationChannel(channelId, "Storyteller Uploads", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
        val notification = NotificationCompat.Builder(applicationContext, channelId)
            .setContentTitle("Uploading to Storyteller")
            .setContentText("$filename ($percent%)")
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setOngoing(percent < 100)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent, false)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ForegroundInfo(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notificationId, notification)
        }
    }

    companion object {
        private const val TAG = "TusUploadWorker"
        const val KEY_FILE_PATH = "file_path"
        const val KEY_SERVER_ID = "server_id"
        const val KEY_FILENAME = "filename"
        const val KEY_BOOK_UUID = "book_uuid"
        const val KEY_RESUME_URL = "resume_url"
        const val KEY_DELETE_STAGED_FILE = "delete_staged_file"
        const val KEY_PROGRESS_FRACTION = "progress_fraction"
        const val KEY_BYTES_UPLOADED = "bytes_uploaded"
    }
}
