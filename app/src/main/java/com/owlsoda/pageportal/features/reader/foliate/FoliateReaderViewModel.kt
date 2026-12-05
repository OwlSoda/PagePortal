package com.owlsoda.pageportal.features.reader.foliate

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.owlsoda.pageportal.core.database.dao.BookDao
import com.owlsoda.pageportal.core.database.dao.BookmarkDao
import com.owlsoda.pageportal.core.database.dao.HighlightDao
import com.owlsoda.pageportal.core.database.dao.ProgressDao
import com.owlsoda.pageportal.core.database.dao.ReadingVisitDao
import com.owlsoda.pageportal.core.database.entity.BookEntity
import com.owlsoda.pageportal.core.database.entity.BookmarkEntity
import com.owlsoda.pageportal.core.database.entity.HighlightEntity
import com.owlsoda.pageportal.core.database.entity.ProgressEntity
import com.owlsoda.pageportal.core.database.entity.ReadingVisitEntity
import com.owlsoda.pageportal.data.preferences.PreferencesRepository
import com.owlsoda.pageportal.data.repository.StorytellerProgressSyncEngine
import com.owlsoda.pageportal.features.reader.ReadAloudPlaybackState
import com.owlsoda.pageportal.features.reader.ReadAloudSessionController
import com.owlsoda.pageportal.features.reader.ReaderTheme
import com.owlsoda.pageportal.reader.epub.SmilSpan
import com.owlsoda.pageportal.reader.epub.SmilTimelineIndex
import com.owlsoda.pageportal.util.DownloadUtils
import com.owlsoda.pageportal.util.LogManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

/**
 * One-shot navigation or feedback commands emitted by [FoliateReaderViewModel] to [FoliateReaderScreen].
 */
sealed interface FoliateReaderEffect {
    data class GoToTarget(val target: String) : FoliateReaderEffect
    data class HighlightSpan(val href: String, val fragmentId: String, val autoTurnPage: Boolean) : FoliateReaderEffect
    data object ClearHighlight : FoliateReaderEffect
    data class ShowUndoJumpSnackbar(val message: String, val undoVisitId: Long) : FoliateReaderEffect
    data class ShowToast(val message: String) : FoliateReaderEffect
}

data class FoliateReaderUiState(
    val isLoading: Boolean = true,
    val isEngineRendered: Boolean = false,
    val reloadNonce: Int = 0,
    val error: String? = null,
    val bookId: Long? = null,
    val bookTitle: String = "",
    val bookAuthor: String = "",
    val bookFile: File? = null,
    val initialTarget: String? = null,
    val toc: List<FoliateTocItem> = emptyList(),
    val currentHref: String = "",
    val currentCfi: String = "",
    val currentChapterTitle: String = "",
    val currentSectionIndex: Int = 0,
    val totalSections: Int = 1,
    val progression: Double = 0.0,
    val isReadAloudRequested: Boolean = false,
    val isReadAloudAvailable: Boolean = false,
    val readAloudNotice: String? = null,
    val isFreeBrowsing: Boolean = false,
    val playback: ReadAloudPlaybackState = ReadAloudPlaybackState(),
    val readingVisits: List<ReadingVisitEntity> = emptyList(),
    val bookmarks: List<BookmarkEntity> = emptyList(),
    val highlights: List<HighlightEntity> = emptyList(),
    val searchResults: List<FoliateSearchMatch> = emptyList(),
    val isSearching: Boolean = false,
    val selectedText: FoliateSelectionEvent? = null,

    // Typography & theme settings
    val theme: ReaderTheme = ReaderTheme.SEPIA,
    val fontFamily: String = "Serif",
    val fontSizeScale: Float = 1.0f,
    val lineHeight: Float = 1.5f,
    val marginLevel: Int = 1,
    val textAlignment: String = "LEFT",
    val isVerticalScroll: Boolean = false,
    val highlightStyle: ReadAloudHighlightStyle = ReadAloudHighlightStyle.HIGHLIGHT,
    val highlightColor: String = "#FFF176",
    val underlineColor: String = "#FF6D00",
    val gestureTapLeft: String = "PREV",
    val gestureTapCenter: String = "MENU",
    val gestureTapRight: String = "NEXT",
    val keepScreenOn: Boolean = false
)

@HiltViewModel
class FoliateReaderViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val bookDao: BookDao,
    private val progressDao: ProgressDao,
    private val readingVisitDao: ReadingVisitDao,
    private val bookmarkDao: BookmarkDao,
    private val highlightDao: HighlightDao,
    private val preferencesRepository: PreferencesRepository,
    private val progressSyncEngine: StorytellerProgressSyncEngine
) : ViewModel() {

    private val _uiState = MutableStateFlow(FoliateReaderUiState())
    val uiState: StateFlow<FoliateReaderUiState> = _uiState.asStateFlow()

    private val _effects = MutableSharedFlow<FoliateReaderEffect>(extraBufferCapacity = 32)
    val effects: SharedFlow<FoliateReaderEffect> = _effects.asSharedFlow()

    private val readAloudController = ReadAloudSessionController(appContext, viewModelScope)

    private var smilIndex: SmilTimelineIndex? = null
    private var loadedBookId: Long? = null
    private var sessionStartMs: Long = System.currentTimeMillis()
    private var sessionStartHref: String? = null
    private var sessionStartProgression: Float = 0f
    private var lastSyncedAtMs: Long = 0L
    private var lastHighlightedKey: String? = null
    private var debouncedSyncJob: Job? = null
    private var visitsJob: Job? = null
    private var bookmarksJob: Job? = null
    private var highlightsJob: Job? = null

    init {
        observePreferences()
        observeReadAloudState()
    }

    private fun observePreferences() {
        viewModelScope.launch {
            preferencesRepository.readerTheme.collect { theme ->
                _uiState.update { it.copy(theme = ReaderTheme.fromString(theme)) }
            }
        }
        viewModelScope.launch {
            preferencesRepository.readerFontFamily.collect { family ->
                _uiState.update { it.copy(fontFamily = family) }
            }
        }
        viewModelScope.launch {
            preferencesRepository.readerFontSize.collect { scale ->
                _uiState.update { it.copy(fontSizeScale = scale) }
            }
        }
        viewModelScope.launch {
            preferencesRepository.readerLineHeight.collect { lh ->
                _uiState.update { it.copy(lineHeight = lh) }
            }
        }
        viewModelScope.launch {
            preferencesRepository.readerMargin.collect { m ->
                _uiState.update { it.copy(marginLevel = m) }
            }
        }
        viewModelScope.launch {
            preferencesRepository.readerTextAlignment.collect { align ->
                _uiState.update { it.copy(textAlignment = align) }
            }
        }
        viewModelScope.launch {
            preferencesRepository.readerVerticalScroll.collect { vertical ->
                _uiState.update { it.copy(isVerticalScroll = vertical) }
            }
        }
        viewModelScope.launch {
            preferencesRepository.readerSmilHighlightStyle.collect { style ->
                _uiState.update { it.copy(highlightStyle = ReadAloudHighlightStyle.fromName(style)) }
            }
        }
        viewModelScope.launch {
            preferencesRepository.readerSmilHighlightColor.collect { color ->
                _uiState.update { it.copy(highlightColor = color) }
            }
        }
        viewModelScope.launch {
            preferencesRepository.readerSmilUnderlineColor.collect { color ->
                _uiState.update { it.copy(underlineColor = color) }
            }
        }
        viewModelScope.launch {
            preferencesRepository.gestureTapLeft.collect { g -> _uiState.update { it.copy(gestureTapLeft = g) } }
        }
        viewModelScope.launch {
            preferencesRepository.gestureTapCenter.collect { g -> _uiState.update { it.copy(gestureTapCenter = g) } }
        }
        viewModelScope.launch {
            preferencesRepository.gestureTapRight.collect { g -> _uiState.update { it.copy(gestureTapRight = g) } }
        }
        viewModelScope.launch {
            preferencesRepository.keepScreenOn.collect { keep -> _uiState.update { it.copy(keepScreenOn = keep) } }
        }
    }

    private fun observeReadAloudState() {
        viewModelScope.launch {
            readAloudController.state.collect { playback ->
                _uiState.update { it.copy(playback = playback) }
                val span = playback.activeSpan
                if (span != null) {
                    val key = "${span.textHref}#${span.fragmentId}"
                    if (key != lastHighlightedKey) {
                        lastHighlightedKey = key
                        val autoTurn = playback.isPlaying && !_uiState.value.isFreeBrowsing
                        _effects.tryEmit(
                            FoliateReaderEffect.HighlightSpan(
                                href = span.textHref,
                                fragmentId = span.fragmentId,
                                autoTurnPage = autoTurn
                            )
                        )
                    }
                    // Periodically persist & sync ReadAloud progress while listening
                    if (playback.isPlaying && System.currentTimeMillis() - lastSyncedAtMs > 15_000L) {
                        scheduleProgressSaveAndSync(immediate = false)
                    }
                }
            }
        }
    }

    fun loadBook(bookIdStr: String, preferReadAloud: Boolean) {
        val bookId = bookIdStr.toLongOrNull()
        if (bookId == null) {
            _uiState.update { it.copy(isLoading = false, error = "Invalid book ID: $bookIdStr") }
            return
        }
        if (loadedBookId == bookId && _uiState.value.bookFile != null) return
        loadedBookId = bookId

        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null, bookId = bookId) }

            val book = withContext(Dispatchers.IO) { bookDao.getBookById(bookId) }
            if (book == null) {
                _uiState.update { it.copy(isLoading = false, error = "Book not found in local library.") }
                return@launch
            }

            val resolvedFile = withContext(Dispatchers.IO) {
                resolveBookFile(book, preferReadAloud)
            }
            if (resolvedFile == null || !resolvedFile.exists()) {
                LogManager.log("FoliateReader", "loadBook($bookId): file not found (preferReadAloud=$preferReadAloud)")
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        error = "Book file is not downloaded yet. Download the Ebook or ReadAloud format from the book detail screen first."
                    )
                }
                return@launch
            }
            LogManager.log(
                "FoliateReader",
                "loadBook($bookId): opening ${resolvedFile.name} (${resolvedFile.length()} bytes, preferReadAloud=$preferReadAloud)"
            )

            // Parse SMIL Media Overlays directly from ZIP if present (zero extraction!)
            val parsedSmil = withContext(Dispatchers.IO) {
                runCatching { SmilTimelineIndex.parseFromEpub(resolvedFile) }.getOrNull()
            }
            smilIndex = parsedSmil?.takeUnless { it.isEmpty }
            val hasReadAloud = smilIndex != null
            LogManager.log("FoliateReader", "loadBook($bookId): SMIL readAloud=$hasReadAloud (tracks=${smilIndex?.tracks?.size ?: 0}, spans=${smilIndex?.allSpans?.size ?: 0})")

            // Load existing saved progress to construct initial foliate-js target
            val existingProgress = withContext(Dispatchers.IO) { progressDao.getProgressByBookId(bookId) }
            val initialTarget = buildInitialTarget(existingProgress)
            sessionStartMs = System.currentTimeMillis()
            sessionStartHref = existingProgress?.locatorHref
            sessionStartProgression = (existingProgress?.percentComplete ?: 0f) / 100f

            val cleanAuthors = parseAuthorsLabel(book.authors)
            val readAloudNotice = if (preferReadAloud && !hasReadAloud) {
                "No ReadAloud audio overlays found in ${resolvedFile.name}. Check App Logs or re-download ReadAloud."
            } else {
                null
            }

            _uiState.update {
                it.copy(
                    isLoading = false,
                    isEngineRendered = false,
                    bookId = bookId,
                    bookTitle = book.title,
                    bookAuthor = cleanAuthors,
                    bookFile = resolvedFile,
                    initialTarget = initialTarget,
                    isReadAloudRequested = preferReadAloud,
                    isReadAloudAvailable = hasReadAloud,
                    readAloudNotice = readAloudNotice,
                    progression = (existingProgress?.percentComplete?.toDouble() ?: 0.0) / 100.0
                )
            }

            observeBookMetadataStreams(bookId)

            // Connect ReadAloudSessionController to PlaybackService when SMIL audio is available
            val index = smilIndex
            if (index != null) {
                val startSpan = resolveInitialSmilSpan(index, existingProgress)
                readAloudController.attachAndLoad(
                    bookId = bookId,
                    bookTitle = book.title,
                    bookAuthor = cleanAuthors,
                    smilIndex = index,
                    initialSpan = startSpan,
                    autoPlay = preferReadAloud
                )
            }
        }
    }

    private fun observeBookMetadataStreams(bookId: Long) {
        visitsJob?.cancel()
        visitsJob = viewModelScope.launch {
            readingVisitDao.observeVisitsForBook(bookId).collectLatest { visits ->
                _uiState.update { it.copy(readingVisits = visits) }
            }
        }
        bookmarksJob?.cancel()
        bookmarksJob = viewModelScope.launch {
            bookmarkDao.getBookmarksForBook(bookId).collectLatest { list ->
                _uiState.update { it.copy(bookmarks = list) }
            }
        }
        highlightsJob?.cancel()
        highlightsJob = viewModelScope.launch {
            highlightDao.getHighlightsForBook(bookId).collectLatest { list ->
                _uiState.update { it.copy(highlights = list) }
            }
        }
    }

    fun onBookReady(event: FoliateBookReadyEvent) {
        LogManager.log("FoliateReader", "onBookReady: title=${event.title}, sections=${event.sectionCount}")
        _uiState.update {
            it.copy(
                isEngineRendered = true,
                bookTitle = event.title.ifBlank { it.bookTitle },
                toc = event.toc,
                totalSections = event.sectionCount.coerceAtLeast(1)
            )
        }
    }

    fun onRelocate(event: FoliateRelocationEvent) {
        val playback = _uiState.value.playback
        val enteredFreeBrowse = event.isUserInitiated && playback.isPlaying && _uiState.value.isReadAloudAvailable

        _uiState.update { state ->
            state.copy(
                isEngineRendered = true,
                currentHref = event.href.ifBlank { state.currentHref },
                currentCfi = event.cfi.ifBlank { state.currentCfi },
                currentChapterTitle = event.chapterTitle.ifBlank { state.currentChapterTitle },
                currentSectionIndex = event.sectionIndex,
                totalSections = event.totalSections.coerceAtLeast(1),
                progression = event.fraction.coerceIn(0.0, 1.0),
                isFreeBrowsing = if (enteredFreeBrowse) true else state.isFreeBrowsing
            )
        }

        if (sessionStartHref == null && event.href.isNotBlank()) {
            sessionStartHref = event.href
        }

        scheduleProgressSaveAndSync(immediate = false)
    }

    /**
     * Handles a tap on a sentence/paragraph span inside `foliate-js`: seeks ReadAloud audio
     * directly to that spoken sentence and exits Free-Browse mode!
     */
    fun onSpanTapped(event: FoliateSpanTapEvent) {
        val index = smilIndex ?: return
        val span = index.findSpanByFragment(event.href, event.fragmentId) ?: return
        _uiState.update { it.copy(isFreeBrowsing = false) }
        readAloudController.seekToSpan(span, playAfterSeek = true)
        _effects.tryEmit(
            FoliateReaderEffect.HighlightSpan(
                href = span.textHref,
                fragmentId = span.fragmentId,
                autoTurnPage = true
            )
        )
    }

    /**
     * Exits Free-Browse Lock and snaps the reader viewport right back to the active narration span.
     */
    fun returnToNarration() {
        val span = _uiState.value.playback.activeSpan ?: return
        _uiState.update { it.copy(isFreeBrowsing = false) }
        _effects.tryEmit(
            FoliateReaderEffect.HighlightSpan(
                href = span.textHref,
                fragmentId = span.fragmentId,
                autoTurnPage = true
            )
        )
    }

    fun toggleReadAloudPlayPause() {
        val state = _uiState.value
        val index = smilIndex ?: return
        if (!state.playback.isPlaying) {
            // If user navigated to a different chapter while paused, start narrating from current chapter
            val activeHref = state.playback.activeSpan?.textHref
            if (state.currentHref.isNotBlank() &&
                activeHref != null &&
                SmilTimelineIndex.normalizeLookupPath(activeHref) != SmilTimelineIndex.normalizeLookupPath(state.currentHref)
            ) {
                val chapterSpan = index.findFirstSpanForHref(state.currentHref)
                if (chapterSpan != null) {
                    _uiState.update { it.copy(isFreeBrowsing = false) }
                    readAloudController.seekToSpan(chapterSpan, playAfterSeek = true)
                    return
                }
            }
            _uiState.update { it.copy(isFreeBrowsing = false) }
        }
        readAloudController.togglePlayPause()
    }

    fun seekBack() = readAloudController.seekBack()

    fun seekForward() = readAloudController.seekForward()

    fun cyclePlaybackSpeed() {
        val next = readAloudController.cycleSpeed()
        viewModelScope.launch { preferencesRepository.setPlaybackSpeed(next) }
    }

    fun setPlaybackSpeed(speed: Float) {
        readAloudController.setPlaybackSpeed(speed)
        viewModelScope.launch { preferencesRepository.setPlaybackSpeed(speed) }
    }

    fun setSleepTimer(minutes: Int) {
        readAloudController.setSleepTimer(minutes)
        viewModelScope.launch { preferencesRepository.setSleepTimerMinutes(minutes) }
    }

    fun toggleSleepEndOfChapter() = readAloudController.toggleSleepEndOfChapter()

    fun toggleVoiceBoost() = readAloudController.toggleVoiceBoost()

    fun navigateToTocItem(item: FoliateTocItem) {
        if (item.href.isBlank()) return
        recordCurrentVisitSnapshot(openedByJump = true)
        _effects.tryEmit(FoliateReaderEffect.GoToTarget(item.href))
        // If ReadAloud is active, also align audio to the selected chapter if paused
        val index = smilIndex
        if (index != null && !_uiState.value.playback.isPlaying) {
            index.findFirstSpanForHref(item.href)?.let { span ->
                readAloudController.seekToSpan(span, playAfterSeek = false)
            }
        }
    }

    fun navigateToSearchMatch(match: FoliateSearchMatch) {
        if (match.cfi.isBlank()) return
        recordCurrentVisitSnapshot(openedByJump = true)
        _effects.tryEmit(FoliateReaderEffect.GoToTarget(match.cfi))
    }

    fun onSearchStarted() {
        _uiState.update { it.copy(isSearching = true, searchResults = emptyList()) }
    }

    fun onSearchResults(results: List<FoliateSearchMatch>) {
        _uiState.update { it.copy(isSearching = false, searchResults = results) }
    }

    fun onTextSelected(selection: FoliateSelectionEvent) {
        _uiState.update { it.copy(selectedText = selection) }
    }

    fun clearSelectedText() {
        _uiState.update { it.copy(selectedText = null) }
    }

    fun saveHighlightFromSelection(note: String? = null) {
        val bookId = loadedBookId ?: return
        val sel = _uiState.value.selectedText ?: return
        val state = _uiState.value
        viewModelScope.launch(Dispatchers.IO) {
            highlightDao.insertHighlight(
                HighlightEntity(
                    bookId = bookId,
                    chapterIndex = state.currentSectionIndex,
                    cfi = state.currentCfi.ifBlank { "${sel.href}#selection" },
                    selectedText = sel.text,
                    color = state.highlightColor,
                    note = note
                )
            )
            _uiState.update { it.copy(selectedText = null) }
            _effects.tryEmit(FoliateReaderEffect.ShowToast("Highlight saved"))
        }
    }

    fun addCurrentBookmark() {
        val bookId = loadedBookId ?: return
        val state = _uiState.value
        viewModelScope.launch(Dispatchers.IO) {
            bookmarkDao.insertBookmark(
                BookmarkEntity(
                    bookId = bookId,
                    chapterId = state.currentHref.ifBlank { "section_${state.currentSectionIndex}" },
                    fragmentId = state.playback.activeSpan?.fragmentId ?: state.currentCfi,
                    audioPosition = state.playback.globalPositionMs,
                    note = "${state.currentChapterTitle.ifBlank { "Bookmark" }} (${(state.progression * 100).toInt()}%)"
                )
            )
            _effects.tryEmit(FoliateReaderEffect.ShowToast("Bookmark added"))
        }
    }

    fun restoreVisit(visitId: Long) {
        val bookId = loadedBookId ?: return
        viewModelScope.launch {
            val restored = progressSyncEngine.restoreFromVisit(bookId, visitId) ?: return@launch
            val target = buildInitialTarget(restored)
            if (!target.isNullOrBlank()) {
                _effects.tryEmit(FoliateReaderEffect.GoToTarget(target))
            }
            val index = smilIndex
            if (index != null && restored.currentPosition > 0L) {
                val (trackIdx, trackPosMs) = index.fromGlobalPositionMs(restored.currentPosition)
                index.findSpanAt(trackIdx, trackPosMs)?.let { span ->
                    readAloudController.seekToSpan(span, playAfterSeek = _uiState.value.playback.isPlaying)
                }
            }
            // Push the restored position forward with its fresh timestamp
            progressSyncEngine.pushOrResolveConflict(
                bookId = bookId,
                localProgress = restored,
                audioHref = _uiState.value.playback.activeSpan?.audioEntryPath,
                chapterTitle = _uiState.value.currentChapterTitle.ifBlank { null }
            )
        }
    }

    // Typography & style setters
    fun setTheme(theme: ReaderTheme) = viewModelScope.launch { preferencesRepository.setReaderTheme(theme.name) }
    fun setFontFamily(family: String) = viewModelScope.launch { preferencesRepository.setReaderFontFamily(family) }
    fun setFontSizeScale(scale: Float) = viewModelScope.launch { preferencesRepository.setReaderFontSize(scale.coerceIn(0.75f, 2.2f)) }
    fun setLineHeight(lh: Float) = viewModelScope.launch { preferencesRepository.setReaderLineHeight(lh.coerceIn(1.1f, 2.2f)) }
    fun setMarginLevel(level: Int) = viewModelScope.launch { preferencesRepository.setReaderMargin(level.coerceIn(0, 3)) }
    fun setTextAlignment(align: String) = viewModelScope.launch { preferencesRepository.setReaderTextAlignment(align) }
    fun setVerticalScroll(vertical: Boolean) = viewModelScope.launch { preferencesRepository.setReaderVerticalScroll(vertical) }
    fun setHighlightStyle(style: ReadAloudHighlightStyle) = viewModelScope.launch {
        preferencesRepository.setReaderSmilHighlightStyle(style.name)
    }

    fun onWebViewError(message: String) {
        Log.e(TAG, "foliate-js error: $message")
        LogManager.log("FoliateReader", "Reader error: $message")
        _uiState.update { it.copy(error = "Reader engine error: $message") }
    }

    fun retryEngineLoad() {
        LogManager.log("FoliateReader", "Retrying reader engine load...")
        _uiState.update {
            it.copy(
                error = null,
                isEngineRendered = false,
                reloadNonce = it.reloadNonce + 1
            )
        }
    }

    fun onLeaveReader() {
        recordCurrentVisitSnapshot(openedByJump = false)
        scheduleProgressSaveAndSync(immediate = true)
    }

    private fun scheduleProgressSaveAndSync(immediate: Boolean) {
        val bookId = loadedBookId ?: return
        debouncedSyncJob?.cancel()
        debouncedSyncJob = viewModelScope.launch(Dispatchers.IO) {
            if (!immediate) delay(1_200L)
            val state = _uiState.value
            val existing = progressDao.getProgressByBookId(bookId)
            val now = System.currentTimeMillis()
            val activeSpan = state.playback.activeSpan
            val format = if (state.isReadAloudAvailable) "readaloud" else "ebook"

            val updated = ProgressEntity(
                id = existing?.id ?: 0L,
                bookId = bookId,
                currentPosition = if (state.playback.globalPositionMs > 0L) {
                    state.playback.globalPositionMs
                } else {
                    existing?.currentPosition ?: 0L
                },
                currentChapter = state.currentSectionIndex,
                percentComplete = (state.progression * 100.0).toFloat().coerceIn(0f, 100f),
                isFinished = state.progression >= 0.995,
                lastUpdated = now,
                syncedAt = existing?.syncedAt,
                locatorHref = state.currentHref.ifBlank { activeSpan?.textHref ?: existing?.locatorHref },
                locatorCfi = state.currentCfi.ifBlank { existing?.locatorCfi },
                fragmentId = activeSpan?.fragmentId ?: existing?.fragmentId,
                syncFormat = format
            )
            progressDao.insertProgress(updated)
            lastSyncedAtMs = now

            val outcome = progressSyncEngine.pushOrResolveConflict(
                bookId = bookId,
                localProgress = updated,
                audioHref = activeSpan?.audioEntryPath,
                chapterTitle = state.currentChapterTitle.ifBlank { null }
            )
            if (outcome is StorytellerProgressSyncEngine.SyncOutcome.PulledRemoteWithUndo) {
                val target = buildInitialTarget(outcome.remoteProgress)
                if (!target.isNullOrBlank()) {
                    _effects.tryEmit(FoliateReaderEffect.GoToTarget(target))
                }
                val deviceLabel = outcome.remoteDeviceName?.let { " from $it" } ?: ""
                _effects.tryEmit(
                    FoliateReaderEffect.ShowUndoJumpSnackbar(
                        message = "Synced newer position$deviceLabel (${outcome.remoteProgress.percentComplete.toInt()}%)",
                        undoVisitId = outcome.undoVisitId
                    )
                )
            }
        }
    }

    private fun recordCurrentVisitSnapshot(openedByJump: Boolean) {
        val bookId = loadedBookId ?: return
        val state = _uiState.value
        val now = System.currentTimeMillis()
        if (state.currentHref.isBlank() && state.currentCfi.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            readingVisitDao.insertVisit(
                ReadingVisitEntity(
                    bookId = bookId,
                    startedAt = sessionStartMs,
                    endedAt = now,
                    startHref = sessionStartHref,
                    endHref = state.currentHref.ifBlank { null },
                    endCfi = state.currentCfi.ifBlank { null },
                    endFragmentId = state.playback.activeSpan?.fragmentId,
                    endAudioMs = state.playback.globalPositionMs,
                    startProgression = sessionStartProgression,
                    endProgression = state.progression.toFloat(),
                    chapterTitle = state.currentChapterTitle.ifBlank { null },
                    source = if (state.isReadAloudAvailable) {
                        ReadingVisitEntity.SOURCE_READALOUD
                    } else {
                        ReadingVisitEntity.SOURCE_EBOOK
                    },
                    openedByJump = openedByJump
                )
            )
            readingVisitDao.pruneOldVisits(bookId)
            sessionStartMs = now
            sessionStartHref = state.currentHref
            sessionStartProgression = state.progression.toFloat()
        }
    }

    private fun resolveBookFile(book: BookEntity, preferReadAloud: Boolean): File? {
        val baseDir = appContext.filesDir
        val readAloudFile = DownloadUtils.getFilePath(baseDir, book, DownloadUtils.DownloadFormat.READALOUD)
        val ebookFile = DownloadUtils.getFilePath(baseDir, book, DownloadUtils.DownloadFormat.EBOOK)
        val savedLocal = book.localFilePath?.let { File(it) }?.takeIf { it.exists() }

        return if (preferReadAloud) {
            when {
                readAloudFile.exists() -> readAloudFile
                savedLocal != null && savedLocal.name.contains("readaloud", ignoreCase = true) -> savedLocal
                savedLocal != null && savedLocal.extension.equals("epub", ignoreCase = true) -> savedLocal
                ebookFile.exists() -> ebookFile
                else -> savedLocal
            }
        } else {
            when {
                readAloudFile.exists() -> readAloudFile
                ebookFile.exists() -> ebookFile
                savedLocal != null && savedLocal.extension.equals("epub", ignoreCase = true) -> savedLocal
                else -> savedLocal
            }
        }
    }

    private fun buildInitialTarget(progress: ProgressEntity?): String? {
        if (progress == null) return null
        if (!progress.locatorCfi.isNullOrBlank()) return progress.locatorCfi
        if (!progress.locatorHref.isNullOrBlank()) {
            return if (!progress.fragmentId.isNullOrBlank()) {
                "${progress.locatorHref}#${progress.fragmentId}"
            } else {
                progress.locatorHref
            }
        }
        return null
    }

    private fun resolveInitialSmilSpan(index: SmilTimelineIndex, progress: ProgressEntity?): SmilSpan? {
        if (progress == null) return index.allSpans.firstOrNull()
        if (!progress.fragmentId.isNullOrBlank()) {
            index.findSpanByFragment(progress.locatorHref, progress.fragmentId)?.let { return it }
        }
        if (progress.currentPosition > 0L) {
            val (trackIdx, trackPosMs) = index.fromGlobalPositionMs(progress.currentPosition)
            index.findSpanAt(trackIdx, trackPosMs)?.let { return it }
        }
        if (!progress.locatorHref.isNullOrBlank()) {
            index.findFirstSpanForHref(progress.locatorHref)?.let { return it }
        }
        return index.allSpans.firstOrNull()
    }

    private fun parseAuthorsLabel(rawAuthors: String): String {
        return rawAuthors
            .removePrefix("[")
            .removeSuffix("]")
            .split(",")
            .map { it.trim().trim('"') }
            .filter { it.isNotBlank() }
            .joinToString(", ")
    }

    override fun onCleared() {
        onLeaveReader()
        readAloudController.detachUi()
        super.onCleared()
    }

    companion object {
        private const val TAG = "FoliateReaderVM"
    }
}
