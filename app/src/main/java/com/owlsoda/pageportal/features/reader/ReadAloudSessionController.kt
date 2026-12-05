package com.owlsoda.pageportal.features.reader

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import com.google.common.util.concurrent.ListenableFuture
import com.owlsoda.pageportal.player.AndroidAutoMediaTree
import com.owlsoda.pageportal.player.AutoArtworkProvider
import com.owlsoda.pageportal.player.PlaybackService
import com.owlsoda.pageportal.reader.epub.SmilSpan
import com.owlsoda.pageportal.reader.epub.SmilTimelineIndex
import com.owlsoda.pageportal.util.LogManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class ReadAloudPlaybackState(
    val isConnected: Boolean = false,
    val isLoaded: Boolean = false,
    val isPlaying: Boolean = false,
    val currentTrackIndex: Int = 0,
    val currentTrackPositionMs: Long = 0L,
    val globalPositionMs: Long = 0L,
    val totalDurationMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val activeSpan: SmilSpan? = null,
    val voiceBoostEnabled: Boolean = false,
    val sleepTimerMinutes: Int = 0,
    val sleepEndOfChapter: Boolean = false,
    val playbackError: String? = null
)

/**
 * Unifies ReadAloud audio playback with [PlaybackService] via Media3 [MediaController].
 *
 * Unlike the legacy reader's private ExoPlayer instance, this controller:
 * - Plays ReadAloud `epubzip://` tracks directly inside [PlaybackService] (zero archive extraction).
 * - Exposes canonical `book:<id>` metadata & [AutoArtworkProvider] artwork to Android Auto,
 *   lock screen, and notification controls.
 * - Keeps playing uninterrupted in the background when the user turns off the screen or leaves
 *   the reader, because [detachUi] only releases the UI [MediaController] handle.
 */
@OptIn(UnstableApi::class)
class ReadAloudSessionController(
    private val appContext: Context,
    private val scope: CoroutineScope
) {
    private val _state = MutableStateFlow(ReadAloudPlaybackState())
    val state: StateFlow<ReadAloudPlaybackState> = _state.asStateFlow()

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null
    private var tickerJob: Job? = null

    private var timeline: SmilTimelineIndex? = null
    private var loadedBookId: Long? = null
    private var loadedTitle: String = ""
    private var loadedAuthor: String = ""
    private var pendingAutoPlay: Boolean = false
    private var pendingStartSpan: SmilSpan? = null

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            LogManager.log("ReadAloud", "onIsPlayingChanged=$isPlaying")
            _state.update { it.copy(isPlaying = isPlaying, playbackError = if (isPlaying) null else it.playbackError) }
            if (isPlaying) {
                startSyncTicker()
            } else {
                stopSyncTicker()
                syncCurrentPositionNow()
            }
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            val msg = error.cause?.message ?: error.message ?: error.errorCodeName
            Log.e(TAG, "ReadAloud playback error: $msg", error)
            LogManager.log("ReadAloud", "Playback error (${error.errorCodeName}): $msg")
            _state.update { it.copy(isPlaying = false, playbackError = msg) }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            syncCurrentPositionNow()
        }

        override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
            _state.update { it.copy(playbackSpeed = playbackParameters.speed) }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            syncCurrentPositionNow()
        }
    }

    /**
     * Connects to [PlaybackService] and prepares the book's SMIL audio playlist if not already active.
     */
    fun attachAndLoad(
        bookId: Long,
        bookTitle: String,
        bookAuthor: String,
        smilIndex: SmilTimelineIndex,
        initialSpan: SmilSpan? = null,
        autoPlay: Boolean = false
    ) {
        timeline = smilIndex
        loadedBookId = bookId
        loadedTitle = bookTitle
        loadedAuthor = bookAuthor
        pendingStartSpan = initialSpan
        pendingAutoPlay = autoPlay

        LogManager.log(
            "ReadAloud",
            "attachAndLoad(bookId=$bookId, tracks=${smilIndex.tracks.size}, spans=${smilIndex.allSpans.size}, autoPlay=$autoPlay)"
        )
        _state.update { it.copy(totalDurationMs = smilIndex.totalDurationMs, playbackError = null) }

        val existing = mediaController
        if (existing != null) {
            loadPlaylistIfNeeded(existing)
            return
        }

        controllerFuture = PlaybackService.buildController(appContext) { controller ->
            LogManager.log("ReadAloud", "MediaController connected to PlaybackService")
            mediaController = controller
            controller.addListener(playerListener)
            _state.update {
                it.copy(
                    isConnected = true,
                    isPlaying = controller.isPlaying,
                    playbackSpeed = controller.playbackParameters.speed
                )
            }
            loadPlaylistIfNeeded(controller)
        }
    }

    private fun loadPlaylistIfNeeded(controller: MediaController) {
        val index = timeline ?: return
        val bookId = loadedBookId ?: return
        if (index.isEmpty) return

        val canonicalId = AndroidAutoMediaTree.mediaIdForBook(bookId)
        val alreadyPlayingThisBook =
            controller.mediaItemCount == index.tracks.size &&
                controller.currentMediaItem?.mediaId == canonicalId

        if (!alreadyPlayingThisBook) {
            val artworkUri = AutoArtworkProvider.uriForBook(bookId)
            val mediaItems = index.tracks.map { track ->
                val metadata = MediaMetadata.Builder()
                    .setTitle(loadedTitle)
                    .setSubtitle(track.title)
                    .setArtist(loadedAuthor)
                    .setArtworkUri(artworkUri)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .build()

                MediaItem.Builder()
                    .setMediaId(canonicalId)
                    .setUri(Uri.parse(track.buildEpubZipUri(index.archivePath)))
                    .setMediaMetadata(metadata)
                    .build()
            }

            val startTrack = pendingStartSpan?.trackIndex ?: 0
            val startPosMs = pendingStartSpan?.clipBeginMs ?: 0L
            LogManager.log(
                "ReadAloud",
                "Preparing ${mediaItems.size} epubzip tracks (startTrack=$startTrack, startPosMs=$startPosMs, firstEntry=${index.tracks.firstOrNull()?.audioEntryPath})"
            )
            controller.setMediaItems(mediaItems, startTrack, startPosMs)
            controller.prepare()
            if (pendingAutoPlay) {
                controller.play()
            }
        } else if (pendingAutoPlay && !controller.isPlaying) {
            controller.play()
        }

        _state.update { it.copy(isLoaded = true, isPlaying = controller.isPlaying) }
        syncCurrentPositionNow()
        if (controller.isPlaying) {
            startSyncTicker()
        }
    }

    fun play() {
        val controller = mediaController
        if (controller == null) {
            pendingAutoPlay = true
            return
        }
        _state.update { it.copy(playbackError = null) }
        if (!state.value.isLoaded) {
            pendingAutoPlay = true
            loadPlaylistIfNeeded(controller)
        } else {
            controller.play()
        }
    }

    fun pause() {
        pendingAutoPlay = false
        mediaController?.pause()
    }

    fun togglePlayPause() {
        val controller = mediaController
        if (controller == null) {
            pendingAutoPlay = !pendingAutoPlay
            return
        }
        if (controller.isPlaying) pause() else play()
    }

    fun seekToSpan(span: SmilSpan, playAfterSeek: Boolean = true) {
        val controller = mediaController ?: return
        if (!state.value.isLoaded) {
            pendingStartSpan = span
            pendingAutoPlay = playAfterSeek
            loadPlaylistIfNeeded(controller)
            return
        }
        val safeTrack = span.trackIndex.coerceIn(0, (controller.mediaItemCount - 1).coerceAtLeast(0))
        controller.seekTo(safeTrack, span.clipBeginMs.coerceAtLeast(0L))
        if (playAfterSeek && !controller.isPlaying) {
            controller.play()
        }
        _state.update {
            it.copy(
                currentTrackIndex = safeTrack,
                currentTrackPositionMs = span.clipBeginMs,
                globalPositionMs = span.globalStartMs,
                activeSpan = span
            )
        }
    }

    fun seekBack() {
        mediaController?.seekBack()
        syncCurrentPositionNow()
    }

    fun seekForward() {
        mediaController?.seekForward()
        syncCurrentPositionNow()
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 3.0f)
        mediaController?.setPlaybackSpeed(clamped)
        _state.update { it.copy(playbackSpeed = clamped) }
    }

    fun cycleSpeed(): Float {
        val next = PlaybackService.nextSpeedPreset(_state.value.playbackSpeed)
        setPlaybackSpeed(next)
        return next
    }

    fun setSleepTimer(minutes: Int) {
        val args = Bundle().apply { putInt(PlaybackService.ARG_MINUTES, minutes) }
        mediaController?.sendCustomCommand(
            SessionCommand(PlaybackService.COMMAND_SLEEP_TIMER, Bundle.EMPTY),
            args
        )
        _state.update { it.copy(sleepTimerMinutes = minutes, sleepEndOfChapter = false) }
    }

    fun toggleSleepEndOfChapter() {
        val next = !_state.value.sleepEndOfChapter
        val args = Bundle().apply { putBoolean(PlaybackService.ARG_ENABLED, next) }
        mediaController?.sendCustomCommand(
            SessionCommand(PlaybackService.COMMAND_SLEEP_END_OF_CHAPTER, Bundle.EMPTY),
            args
        )
        _state.update { it.copy(sleepEndOfChapter = next, sleepTimerMinutes = if (next) 0 else it.sleepTimerMinutes) }
    }

    fun toggleVoiceBoost() {
        val next = !_state.value.voiceBoostEnabled
        val args = Bundle().apply { putBoolean(PlaybackService.ARG_ENABLED, next) }
        mediaController?.sendCustomCommand(
            SessionCommand(PlaybackService.COMMAND_VOICE_BOOST, Bundle.EMPTY),
            args
        )
        _state.update { it.copy(voiceBoostEnabled = next) }
    }

    private fun startSyncTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch {
            while (isActive) {
                syncCurrentPositionNow()
                delay(SYNC_TICK_MS)
            }
        }
    }

    private fun stopSyncTicker() {
        tickerJob?.cancel()
        tickerJob = null
    }

    private fun syncCurrentPositionNow() {
        val controller = mediaController ?: return
        val index = timeline ?: return
        val trackIdx = controller.currentMediaItemIndex.coerceAtLeast(0)
        val posMs = controller.currentPosition.coerceAtLeast(0L)
        val span = index.findSpanAt(trackIdx, posMs)
        val globalMs = index.toGlobalPositionMs(trackIdx, posMs)

        _state.update { current ->
            if (current.activeSpan == span &&
                current.currentTrackIndex == trackIdx &&
                kotlin.math.abs(current.currentTrackPositionMs - posMs) < 50L
            ) {
                current
            } else {
                current.copy(
                    currentTrackIndex = trackIdx,
                    currentTrackPositionMs = posMs,
                    globalPositionMs = globalMs,
                    activeSpan = span
                )
            }
        }
    }

    /**
     * Releases ONLY the UI [MediaController] binding. [PlaybackService] continues playing
     * uninterrupted in the background / lock screen / Android Auto!
     */
    fun detachUi() {
        stopSyncTicker()
        try {
            mediaController?.removeListener(playerListener)
            controllerFuture?.let { MediaController.releaseFuture(it) }
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing MediaController future", e)
        } finally {
            mediaController = null
            controllerFuture = null
        }
    }

    companion object {
        private const val TAG = "ReadAloudSessionCtrl"
        private const val SYNC_TICK_MS = 80L
    }
}
