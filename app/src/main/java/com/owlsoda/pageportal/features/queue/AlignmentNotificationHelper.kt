package com.owlsoda.pageportal.features.queue

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Posts clean Android notifications when a Storyteller server ReadAloud alignment job completes
 * or fails (triggered live by SSE `job` events).
 */
@Singleton
class AlignmentNotificationHelper @Inject constructor(
    @ApplicationContext private val context: Context
) {
    fun notifyAlignmentCompleted(bookTitle: String, bookId: Long) {
        ensureChannel()
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("ReadAloud Ready")
            .setContentText("$bookTitle finished aligning on Storyteller.")
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .build()
        post(NOTIFICATION_BASE_ID + (bookId.toInt() and 0x0FFF), notification)
    }

    fun notifyAlignmentFailed(bookTitle: String, bookId: Long, reason: String?) {
        ensureChannel()
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("Alignment Failed")
            .setContentText(reason?.ifBlank { null } ?: "$bookTitle could not be aligned.")
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .build()
        post(NOTIFICATION_BASE_ID + (bookId.toInt() and 0x0FFF), notification)
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Storyteller Alignment Jobs",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Alerts when Storyteller finishes aligning a ReadAloud book"
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    private fun post(id: Int, notification: android.app.Notification) {
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager?.notify(id, notification)
        }
    }

    companion object {
        private const val CHANNEL_ID = "storyteller_alignments"
        private const val NOTIFICATION_BASE_ID = 4200
    }
}
