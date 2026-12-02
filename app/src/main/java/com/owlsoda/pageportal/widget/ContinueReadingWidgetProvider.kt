package com.owlsoda.pageportal.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.owlsoda.pageportal.MainActivity
import com.owlsoda.pageportal.R
import com.owlsoda.pageportal.core.database.dao.BookDao
import com.owlsoda.pageportal.core.database.dao.ProgressDao
import com.owlsoda.pageportal.player.AndroidAutoMediaTree
import com.owlsoda.pageportal.player.PlaybackService
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class WidgetBookSnapshot(
    val bookId: Long,
    val title: String,
    val author: String,
    val progressPercent: Int,
    val hasAudio: Boolean
)

/**
 * Material You Home Screen Widget ("Continue Reading") showing the user's active Storyteller
 * book, progress bar, and quick Open / Play-Pause controls.
 */
@OptIn(UnstableApi::class)
class ContinueReadingWidgetProvider : AppWidgetProvider() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface WidgetEntryPoint {
        fun bookDao(): BookDao
        fun progressDao(): ProgressDao
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val snapshot = loadLatestBookSnapshot(context)
                withContext(Dispatchers.Main) {
                    appWidgetIds.forEach { widgetId ->
                        val views = buildRemoteViews(context, snapshot)
                        appWidgetManager.updateAppWidget(widgetId, views)
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_TOGGLE_PLAYBACK) {
            PlaybackService.buildController(context.applicationContext) { controller ->
                if (controller.mediaItemCount > 0) {
                    if (controller.isPlaying) controller.pause() else controller.play()
                } else {
                    val launch = Intent(context, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    }
                    context.startActivity(launch)
                }
            }
        }
    }

    companion object {
        const val ACTION_TOGGLE_PLAYBACK = "com.owlsoda.pageportal.widget.ACTION_TOGGLE_PLAYBACK"

        fun requestUpdateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val component = ComponentName(context, ContinueReadingWidgetProvider::class.java)
            val ids = manager.getAppWidgetIds(component)
            if (ids.isNotEmpty()) {
                val intent = Intent(context, ContinueReadingWidgetProvider::class.java).apply {
                    action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
                }
                context.sendBroadcast(intent)
            }
        }

        internal suspend fun loadLatestBookSnapshot(context: Context): WidgetBookSnapshot? {
            return runCatching {
                val ep = EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    WidgetEntryPoint::class.java
                )
                resolveSnapshot(ep.bookDao(), ep.progressDao())
            }.getOrNull()
        }

        internal suspend fun resolveSnapshot(
            bookDao: BookDao,
            progressDao: ProgressDao
        ): WidgetBookSnapshot? {
            val allProgress = progressDao.getAllProgress()
            val latest = allProgress
                .filter { !it.isFinished && it.percentComplete > 0f }
                .maxByOrNull { it.lastUpdated }
                ?: allProgress.maxByOrNull { it.lastUpdated }
                ?: return null
            val book = bookDao.getBookById(latest.bookId) ?: return null
            return WidgetBookSnapshot(
                bookId = book.id,
                title = book.title,
                author = AndroidAutoMediaTree.formatAuthors(book.authors),
                progressPercent = latest.percentComplete.toInt().coerceIn(0, 100),
                hasAudio = book.hasAudiobook || book.hasReadAloud
            )
        }

        internal fun buildRemoteViews(
            context: Context,
            snapshot: WidgetBookSnapshot?
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_continue_reading)

            if (snapshot != null) {
                views.setTextViewText(R.id.widget_book_title, snapshot.title)
                views.setTextViewText(
                    R.id.widget_book_subtitle,
                    "${snapshot.author} • ${snapshot.progressPercent}%"
                )
                views.setProgressBar(R.id.widget_progress_bar, 100, snapshot.progressPercent, false)
            } else {
                views.setTextViewText(R.id.widget_book_title, "PagePortal")
                views.setTextViewText(R.id.widget_book_subtitle, "Tap to open your Storyteller library")
                views.setProgressBar(R.id.widget_progress_bar, 100, 0, false)
            }

            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                snapshot?.let { putExtra("widget_book_id", it.bookId) }
            }
            val openPi = PendingIntent.getActivity(
                context,
                100,
                openIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            views.setOnClickPendingIntent(R.id.widget_root, openPi)

            val playIntent = Intent(context, ContinueReadingWidgetProvider::class.java).apply {
                action = ACTION_TOGGLE_PLAYBACK
            }
            val playPi = PendingIntent.getBroadcast(
                context,
                101,
                playIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            views.setOnClickPendingIntent(R.id.widget_play_button, playPi)

            return views
        }
    }
}
