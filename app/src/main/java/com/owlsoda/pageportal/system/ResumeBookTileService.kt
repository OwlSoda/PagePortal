package com.owlsoda.pageportal.system

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.owlsoda.pageportal.MainActivity
import com.owlsoda.pageportal.core.database.dao.BookDao
import com.owlsoda.pageportal.core.database.dao.ProgressDao
import com.owlsoda.pageportal.player.PlaybackService
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Android Quick Settings Tile ("Resume Book") that displays the user's most recent Storyteller
 * book and toggles playback or launches PagePortal directly from the notification shade.
 */
@OptIn(UnstableApi::class)
class ResumeBookTileService : TileService() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface TileEntryPoint {
        fun bookDao(): BookDao
        fun progressDao(): ProgressDao
    }

    private val tileScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onStartListening() {
        super.onStartListening()
        refreshTileState()
    }

    override fun onClick() {
        super.onClick()
        tileScope.launch {
            val controllerFuture = PlaybackService.buildController(applicationContext) { controller ->
                if (controller.mediaItemCount > 0) {
                    if (controller.isPlaying) controller.pause() else controller.play()
                    refreshTileState(isPlayingOverride = !controller.isPlaying)
                } else {
                    launchMainActivity()
                }
            }
            // Fallback launch if service has no active queue
            runCatching { controllerFuture }
        }
    }

    private fun refreshTileState(isPlayingOverride: Boolean? = null) {
        val tile = qsTile ?: return
        tileScope.launch {
            val latest = withContext(Dispatchers.IO) {
                runCatching {
                    val ep = EntryPointAccessors.fromApplication(applicationContext, TileEntryPoint::class.java)
                    val recentProgress = ep.progressDao().getAllProgress()
                        .filter { !it.isFinished && it.percentComplete > 0f }
                        .maxByOrNull { it.lastUpdated }
                        ?: ep.progressDao().getAllProgress().maxByOrNull { it.lastUpdated }
                    val book = recentProgress?.let { ep.bookDao().getBookById(it.bookId) }
                    book to recentProgress
                }.getOrNull()
            }

            val book = latest?.first
            val progress = latest?.second
            tile.label = book?.title?.take(22) ?: "PagePortal"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.subtitle = when {
                    isPlayingOverride == true -> "Playing"
                    progress != null -> "${progress.percentComplete.toInt()}% • Resume"
                    else -> "Open Library"
                }
            }
            tile.state = when {
                isPlayingOverride == true -> Tile.STATE_ACTIVE
                book != null -> Tile.STATE_INACTIVE
                else -> Tile.STATE_UNAVAILABLE
            }
            tile.updateTile()
        }
    }

    private fun launchMainActivity() {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                this,
                0,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    override fun onDestroy() {
        tileScope.cancel()
        super.onDestroy()
    }
}
