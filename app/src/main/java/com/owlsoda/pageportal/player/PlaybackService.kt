package com.owlsoda.pageportal.player

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.media.audiofx.LoudnessEnhancer
import android.os.Bundle
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.AdtsExtractor
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaController
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import com.owlsoda.pageportal.MainActivity
import com.owlsoda.pageportal.core.database.dao.ProgressDao
import com.owlsoda.pageportal.core.database.entity.ProgressEntity
import com.owlsoda.pageportal.data.preferences.PreferencesRepository
import com.owlsoda.pageportal.data.repository.SyncRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import javax.inject.Inject

/**
 * Unified Media3 [MediaLibraryService] powering both in-app playback (Audiobooks & ReadAlouds)
 * and full browsable Android Auto head-unit integration.
 *
 * Key upgrades in Phase 2:
 * - `AUDIO_CONTENT_TYPE_SPEECH` for proper pause/resume on navigation & Assistant prompts.
 * - Custom `EpubZipDataSource` routing for zero-extraction ReadAloud & RPF playback.
 * - Dynamic Auto-Rewind scaling with pause duration.
 * - Voice Boost (`LoudnessEnhancer`) & End-of-Chapter / timed Sleep Timer with gentle fade-out.
 * - Full Android Auto browse tree, voice search, custom transport controls (skip/speed),
 *   playback resumption, and direct Room + Storyteller progress persistence.
 */
@UnstableApi
@AndroidEntryPoint
class PlaybackService : MediaLibraryService() {

    @Inject lateinit var okHttpClient: OkHttpClient
    @Inject lateinit var preferencesRepository: PreferencesRepository
    @Inject lateinit var autoMediaTree: AndroidAutoMediaTree
    @Inject lateinit var progressDao: ProgressDao
    @Inject lateinit var syncRepository: SyncRepository

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var exoPlayer: ExoPlayer? = null
    private var mediaLibrarySession: MediaLibrarySession? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null

    private var sleepTimerJob: Job? = null
    private var progressPersistJob: Job? = null
    private var sleepAtEndOfChapter: Boolean = false
    private var voiceBoostEnabled: Boolean = false

    // Dynamic auto-rewind & progress tracking state
    private var activeBookId: Long? = null
    private var lastPausedAtMs: Long? = null
    private var currentRewindMs: Long = 15_000L
    private var currentForwardMs: Long = 30_000L

    override fun onCreate() {
        super.onCreate()

        val renderersFactory = DefaultRenderersFactory(this).apply {
            setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
            setEnableDecoderFallback(true)
        }
        val trackSelector = DefaultTrackSelector(this)
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(20_000, 60_000, 2_000, 3_000)
            .build()

        // Routed DataSource supporting `epubzip://`, local files, content URIs, and authenticated HTTP(S)
        val okHttpFactory = OkHttpDataSource.Factory(okHttpClient)
        val defaultFactory = DefaultDataSource.Factory(this, okHttpFactory)
        val epubZipFactory = EpubZipDataSource.Factory()
        val routedDataSourceFactory = DataSource.Factory {
            SchemeRoutingDataSource(
                epubZipDataSource = epubZipFactory.createDataSource(),
                fallbackDataSource = defaultFactory.createDataSource()
            )
        }

        val extractorsFactory = DefaultExtractorsFactory()
            .setAdtsExtractorFlags(AdtsExtractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING)

        val speechAudioAttributes = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .setUsage(C.USAGE_MEDIA)
            .build()

        val player = ExoPlayer.Builder(this)
            .setRenderersFactory(renderersFactory)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(this, extractorsFactory)
                    .setDataSourceFactory(routedDataSourceFactory)
            )
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .setAudioAttributes(speechAudioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(currentRewindMs)
            .setSeekForwardIncrementMs(currentForwardMs)
            .build()
        exoPlayer = player

        val sessionPlayer = object : ForwardingPlayer(player) {
            override fun play() {
                applyDynamicAutoRewindIfNeeded(player)
                super.play()
            }

            override fun seekBack() {
                val target = (currentPosition - currentRewindMs).coerceAtLeast(0L)
                seekTo(target)
            }

            override fun seekForward() {
                val dur = duration.takeIf { it > 0L } ?: Long.MAX_VALUE
                val target = (currentPosition + currentForwardMs).coerceAtMost(dur)
                seekTo(target)
            }

            override fun getMediaMetadata(): MediaMetadata {
                val original = super.getMediaMetadata()
                return MediaMetadata.Builder()
                    .setTitle(original.title)
                    .setArtist(original.artist)
                    .setSubtitle(original.subtitle)
                    .setArtworkUri(original.artworkUri)
                    .setExtras(original.extras)
                    .build()
            }
        }

        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    startProgressPersistenceLoop()
                } else {
                    lastPausedAtMs = System.currentTimeMillis()
                    stopProgressPersistenceLoop()
                    persistCurrentPlaybackProgress(syncRemote = true)
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (sleepAtEndOfChapter && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                    sleepAtEndOfChapter = false
                    player.pause()
                    Log.d(TAG, "Sleep timer paused at end of chapter")
                }
                mediaItem?.mediaId?.let { id ->
                    AndroidAutoMediaTree.parseBookId(id)?.let { activeBookId = it }
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    persistCurrentPlaybackProgress(syncRemote = true, markFinished = true)
                }
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                if (voiceBoostEnabled && audioSessionId != C.AUDIO_SESSION_ID_UNSET) {
                    attachVoiceBoost(audioSessionId, enabled = true)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.e(TAG, "Playback error: ${error.errorCodeName} - ${error.message}", error)
            }
        })

        // Observe user playback preferences
        serviceScope.launch {
            preferencesRepository.playbackSpeed.collect { speed ->
                player.setPlaybackSpeed(speed.coerceIn(0.5f, 4.0f))
            }
        }
        serviceScope.launch {
            preferencesRepository.rewindSeconds.collect { sec ->
                currentRewindMs = (sec.coerceIn(5, 120)) * 1_000L
            }
        }
        serviceScope.launch {
            preferencesRepository.forwardSeconds.collect { sec ->
                currentForwardMs = (sec.coerceIn(5, 120)) * 1_000L
            }
        }

        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build())

        mediaLibrarySession = MediaLibrarySession.Builder(this, sessionPlayer, CustomLibrarySessionCallback())
            .setSessionActivity(createSessionActivity())
            .setCustomLayout(buildAndroidAutoCustomLayout())
            .build()
    }

    private fun buildAndroidAutoCustomLayout(): ImmutableList<CommandButton> {
        val skipBackButton = CommandButton.Builder(CommandButton.ICON_SKIP_BACK_15)
            .setDisplayName("Rewind")
            .setSessionCommand(SessionCommand(COMMAND_SKIP_BACK, Bundle.EMPTY))
            .build()
        val skipForwardButton = CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD_30)
            .setDisplayName("Forward")
            .setSessionCommand(SessionCommand(COMMAND_SKIP_FORWARD, Bundle.EMPTY))
            .build()
        val speedButton = CommandButton.Builder(CommandButton.ICON_PLAYBACK_SPEED)
            .setDisplayName("Speed")
            .setSessionCommand(SessionCommand(COMMAND_CYCLE_SPEED, Bundle.EMPTY))
            .build()
        return ImmutableList.of(skipBackButton, skipForwardButton, speedButton)
    }

    private fun applyDynamicAutoRewindIfNeeded(player: ExoPlayer) {
        val pausedAt = lastPausedAtMs ?: return
        lastPausedAtMs = null
        val pausedDurationMs = System.currentTimeMillis() - pausedAt
        val targetMs = DynamicAutoRewind.computeResumePositionMs(
            currentPositionMs = player.currentPosition,
            pausedDurationMs = pausedDurationMs
        )
        if (targetMs < player.currentPosition) {
            player.seekTo(targetMs)
        }
    }

    private fun attachVoiceBoost(audioSessionId: Int, enabled: Boolean) {
        voiceBoostEnabled = enabled
        try {
            loudnessEnhancer?.release()
            loudnessEnhancer = null
            if (enabled && audioSessionId != C.AUDIO_SESSION_ID_UNSET) {
                loudnessEnhancer = LoudnessEnhancer(audioSessionId).apply {
                    setTargetGain(650) // +6.5 dB vocal boost for narration / car road noise
                    setEnabled(true)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "LoudnessEnhancer unavailable: ${e.message}")
        }
    }

    private fun startProgressPersistenceLoop() {
        progressPersistJob?.cancel()
        progressPersistJob = serviceScope.launch {
            while (isActive) {
                delay(15_000L)
                persistCurrentPlaybackProgress(syncRemote = false)
            }
        }
    }

    private fun stopProgressPersistenceLoop() {
        progressPersistJob?.cancel()
        progressPersistJob = null
    }

    private fun persistCurrentPlaybackProgress(
        syncRemote: Boolean,
        markFinished: Boolean = false
    ) {
        val player = exoPlayer ?: return
        val bookId = activeBookId
            ?: player.currentMediaItem?.mediaId?.let { AndroidAutoMediaTree.parseBookId(it) }
            ?: return

        val posMs = player.currentPosition.coerceAtLeast(0L)
        val durMs = player.duration.takeIf { it > 0L } ?: 0L
        val percent = when {
            markFinished -> 100f
            durMs > 0L -> ((posMs.toFloat() / durMs.toFloat()) * 100f).coerceIn(0f, 100f)
            else -> 0f
        }
        val chapterIdx = player.currentMediaItemIndex.coerceAtLeast(0)

        serviceScope.launch(Dispatchers.IO) {
            try {
                val existing = progressDao.getProgressByBookId(bookId)
                val now = System.currentTimeMillis()
                progressDao.insertProgress(
                    ProgressEntity(
                        id = existing?.id ?: 0L,
                        bookId = bookId,
                        currentPosition = posMs,
                        currentChapter = chapterIdx,
                        percentComplete = if (percent > 0f) percent else (existing?.percentComplete ?: 0f),
                        isFinished = markFinished || (existing?.isFinished == true),
                        lastUpdated = now,
                        syncedAt = existing?.syncedAt
                    )
                )
                if (syncRemote) {
                    syncRepository.pushProgress(bookId)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to persist background playback progress: ${e.message}")
            }
        }
    }

    private inner class CustomLibrarySessionCallback : MediaLibrarySession.Callback {

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult {
            val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
                .buildUpon()
                .add(SessionCommand(COMMAND_SLEEP_TIMER, Bundle.EMPTY))
                .add(SessionCommand(COMMAND_SLEEP_END_OF_CHAPTER, Bundle.EMPTY))
                .add(SessionCommand(COMMAND_SKIP_BACK, Bundle.EMPTY))
                .add(SessionCommand(COMMAND_SKIP_FORWARD, Bundle.EMPTY))
                .add(SessionCommand(COMMAND_CYCLE_SPEED, Bundle.EMPTY))
                .add(SessionCommand(COMMAND_VOICE_BOOST, Bundle.EMPTY))
                .build()

            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(sessionCommands)
                .setCustomLayout(buildAndroidAutoCustomLayout())
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle
        ): ListenableFuture<SessionResult> {
            val future = SettableFuture.create<SessionResult>()
            when (customCommand.customAction) {
                COMMAND_SLEEP_TIMER -> {
                    sleepAtEndOfChapter = false
                    handleSleepTimer(args.getInt(ARG_MINUTES, 0))
                    future.set(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                COMMAND_SLEEP_END_OF_CHAPTER -> {
                    sleepTimerJob?.cancel()
                    sleepAtEndOfChapter = args.getBoolean(ARG_ENABLED, true)
                    future.set(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                COMMAND_SKIP_BACK -> {
                    session.player.seekBack()
                    future.set(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                COMMAND_SKIP_FORWARD -> {
                    session.player.seekForward()
                    future.set(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                COMMAND_CYCLE_SPEED -> {
                    serviceScope.launch {
                        val current = preferencesRepository.playbackSpeed.first()
                        val next = nextSpeedPreset(current)
                        preferencesRepository.setPlaybackSpeed(next)
                        exoPlayer?.setPlaybackSpeed(next)
                        future.set(SessionResult(SessionResult.RESULT_SUCCESS))
                    }
                }
                COMMAND_VOICE_BOOST -> {
                    val enabled = args.getBoolean(ARG_ENABLED, !voiceBoostEnabled)
                    val sessionId = exoPlayer?.audioSessionId ?: C.AUDIO_SESSION_ID_UNSET
                    attachVoiceBoost(sessionId, enabled)
                    future.set(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                else -> return super.onCustomCommand(session, controller, customCommand, args)
            }
            return future
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val future = SettableFuture.create<LibraryResult<MediaItem>>()
            future.set(LibraryResult.ofItem(autoMediaTree.getRootItem(), params))
            return future
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val future = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
            serviceScope.launch(Dispatchers.IO) {
                try {
                    val children = autoMediaTree.getChildren(parentId, page, pageSize)
                    future.set(LibraryResult.ofItemList(ImmutableList.copyOf(children), params))
                } catch (e: Exception) {
                    Log.e(TAG, "onGetChildren failed for $parentId", e)
                    future.set(LibraryResult.ofError(SessionError.ERROR_IO))
                }
            }
            return future
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val future = SettableFuture.create<LibraryResult<MediaItem>>()
            serviceScope.launch(Dispatchers.IO) {
                val item = autoMediaTree.getItem(mediaId)
                if (item != null) {
                    future.set(LibraryResult.ofItem(item, null))
                } else {
                    future.set(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
                }
            }
            return future
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<Void>> {
            val future = SettableFuture.create<LibraryResult<Void>>()
            serviceScope.launch(Dispatchers.IO) {
                val results = autoMediaTree.search(query)
                session.notifySearchResultChanged(browser, query, results.size, params)
                future.set(LibraryResult.ofVoid(params))
            }
            return future
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val future = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
            serviceScope.launch(Dispatchers.IO) {
                val results = autoMediaTree.search(query, page, pageSize)
                future.set(LibraryResult.ofItemList(ImmutableList.copyOf(results), params))
            }
            return future
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            serviceScope.launch(Dispatchers.IO) {
                val first = mediaItems.firstOrNull()
                val needsResolution = first != null && first.localConfiguration == null
                val bookId = first?.mediaId?.let { AndroidAutoMediaTree.parseBookId(it) }

                if (needsResolution && bookId != null) {
                    val resolved = autoMediaTree.resolvePlayableBook(bookId)
                    if (resolved != null && resolved.mediaItems.isNotEmpty()) {
                        activeBookId = resolved.bookId
                        lastPausedAtMs = null
                        future.set(
                            MediaSession.MediaItemsWithStartPosition(
                                resolved.mediaItems,
                                resolved.startMediaItemIndex,
                                resolved.resumePositionMs
                            )
                        )
                        return@launch
                    }
                }

                // In-app controller passing already-resolved MediaItems
                if (bookId != null) activeBookId = bookId
                future.set(
                    MediaSession.MediaItemsWithStartPosition(mediaItems, startIndex, startPositionMs)
                )
            }
            return future
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            serviceScope.launch(Dispatchers.IO) {
                val recent = autoMediaTree.getMostRecentPlayableBook()
                if (recent != null && recent.mediaItems.isNotEmpty()) {
                    activeBookId = recent.bookId
                    future.set(
                        MediaSession.MediaItemsWithStartPosition(
                            recent.mediaItems,
                            recent.startMediaItemIndex,
                            recent.resumePositionMs
                        )
                    )
                } else {
                    future.set(
                        MediaSession.MediaItemsWithStartPosition(emptyList(), C.INDEX_UNSET, C.TIME_UNSET)
                    )
                }
            }
            return future
        }
    }

    private fun handleSleepTimer(minutes: Int) {
        sleepTimerJob?.cancel()
        if (minutes <= 0) return

        sleepTimerJob = serviceScope.launch {
            delay(minutes * 60_000L)
            val player = mediaLibrarySession?.player ?: return@launch
            val startVolume = player.volume
            val steps = 20
            for (i in 1..steps) {
                player.volume = startVolume * (1f - (i.toFloat() / steps))
                delay(100)
            }
            player.pause()
            player.volume = startVolume
            sleepTimerJob = null
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? {
        return mediaLibrarySession
    }

    override fun onDestroy() {
        persistCurrentPlaybackProgress(syncRemote = true)
        sleepTimerJob?.cancel()
        stopProgressPersistenceLoop()
        loudnessEnhancer?.release()
        loudnessEnhancer = null
        mediaLibrarySession?.run {
            player.release()
            release()
        }
        mediaLibrarySession = null
        exoPlayer = null
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun createSessionActivity(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("notification_click", true)
        }
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaLibrarySession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    /**
     * Routes `epubzip://` URIs to [EpubZipDataSource] and all other URIs (`file://`, `http(s)://`,
     * `content://`) to Media3's [DefaultDataSource].
     */
    private class SchemeRoutingDataSource(
        private val epubZipDataSource: DataSource,
        private val fallbackDataSource: DataSource
    ) : DataSource {
        private var active: DataSource? = null

        override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {
            epubZipDataSource.addTransferListener(transferListener)
            fallbackDataSource.addTransferListener(transferListener)
        }

        override fun open(dataSpec: androidx.media3.datasource.DataSpec): Long {
            val target = if (dataSpec.uri.scheme == EpubZipDataSource.SCHEME) {
                epubZipDataSource
            } else {
                fallbackDataSource
            }
            active = target
            return target.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            active?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

        override fun getUri(): android.net.Uri? = active?.uri

        override fun close() {
            try {
                active?.close()
            } finally {
                active = null
            }
        }
    }

    companion object {
        private const val TAG = "PlaybackService"

        const val COMMAND_SLEEP_TIMER = "COMMAND_SLEEP_TIMER"
        const val COMMAND_SLEEP_END_OF_CHAPTER = "COMMAND_SLEEP_END_OF_CHAPTER"
        const val COMMAND_SKIP_BACK = "COMMAND_SKIP_BACK"
        const val COMMAND_SKIP_FORWARD = "COMMAND_SKIP_FORWARD"
        const val COMMAND_CYCLE_SPEED = "COMMAND_CYCLE_SPEED"
        const val COMMAND_VOICE_BOOST = "COMMAND_VOICE_BOOST"

        const val ARG_MINUTES = "ARG_MINUTES"
        const val ARG_ENABLED = "ARG_ENABLED"

        private val SPEED_PRESETS = listOf(0.8f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)

        internal fun nextSpeedPreset(current: Float): Float {
            val next = SPEED_PRESETS.firstOrNull { it > current + 0.05f }
            return next ?: SPEED_PRESETS.first()
        }

        fun buildController(
            context: android.content.Context,
            onConnected: (MediaController) -> Unit
        ): ListenableFuture<MediaController> {
            val sessionToken = SessionToken(
                context,
                ComponentName(context, PlaybackService::class.java)
            )
            val future = MediaController.Builder(context, sessionToken).buildAsync()
            future.addListener({
                try {
                    val controller = future.get()
                    onConnected(controller)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to connect controller", e)
                }
            }, MoreExecutors.directExecutor())
            return future
        }
    }
}
