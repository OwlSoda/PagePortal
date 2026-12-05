package com.owlsoda.pageportal.features.reader.foliate

import android.app.Activity
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.owlsoda.pageportal.core.database.entity.ReadingVisitEntity
import com.owlsoda.pageportal.features.reader.ReadAloudPlaybackState
import com.owlsoda.pageportal.features.reader.ReaderTheme
import com.owlsoda.pageportal.ui.adaptive.FoldPosture
import com.owlsoda.pageportal.ui.adaptive.LocalFoldableState
import kotlinx.coroutines.flow.collectLatest
import java.text.DateFormat
import java.util.Date

private enum class ReaderSheet {
    NONE,
    APPEARANCE,
    TOC,
    SEARCH,
    TIMELINE
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FoliateReaderScreen(
    bookId: String,
    isReadAloud: Boolean = false,
    onBack: () -> Unit,
    viewModel: FoliateReaderViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsState()
    val foldableState = LocalFoldableState.current
    val density = LocalDensity.current.density
    val context = LocalContext.current

    val controller = remember { FoliateReaderController() }
    val snackbarHostState = remember { SnackbarHostState() }

    var chromeVisible by remember { mutableStateOf(false) }
    var activeSheet by remember { mutableStateOf(ReaderSheet.NONE) }
    var searchQuery by remember { mutableStateOf("") }

    // Load the book once for this route
    LaunchedEffect(bookId, isReadAloud) {
        viewModel.loadBook(bookId, preferReadAloud = isReadAloud)
    }

    // Keep screen awake when user enabled keep-screen-on or during active ReadAloud playback
    DisposableEffect(state.keepScreenOn, state.playback.isPlaying) {
        val window = (context as? Activity)?.window
        val keepAwake = state.keepScreenOn || state.playback.isPlaying
        if (keepAwake) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // Persist reading visit when exiting
    DisposableEffect(Unit) {
        onDispose {
            viewModel.onLeaveReader()
        }
    }

    // Consume one-shot commands (GoTo, HighlightSpan, Undo Jump Snackbar)
    LaunchedEffect(viewModel, controller) {
        viewModel.effects.collectLatest { effect ->
            when (effect) {
                is FoliateReaderEffect.GoToTarget -> controller.goTo(effect.target)
                is FoliateReaderEffect.HighlightSpan -> {
                    controller.highlightSpan(
                        href = effect.href,
                        fragmentId = effect.fragmentId,
                        autoTurnPage = effect.autoTurnPage
                    )
                }
                FoliateReaderEffect.ClearHighlight -> controller.clearHighlight()
                is FoliateReaderEffect.ShowUndoJumpSnackbar -> {
                    val result = snackbarHostState.showSnackbar(
                        message = effect.message,
                        actionLabel = "Undo Jump",
                        duration = SnackbarDuration.Long
                    )
                    if (result == SnackbarResult.ActionPerformed) {
                        viewModel.restoreVisit(effect.undoVisitId)
                    }
                }
                is FoliateReaderEffect.ShowToast -> {
                    snackbarHostState.showSnackbar(
                        message = effect.message,
                        duration = SnackbarDuration.Short
                    )
                }
            }
        }
    }

    val layoutMetrics = remember(foldableState, density, state.isVerticalScroll) {
        deriveFoliateLayout(
            foldableState = foldableState,
            density = density,
            forceSingleColumn = state.isVerticalScroll
        )
    }

    val styleConfig = remember(
        state.theme,
        state.fontFamily,
        state.fontSizeScale,
        state.lineHeight,
        state.marginLevel,
        state.textAlignment,
        state.isVerticalScroll,
        state.highlightStyle,
        state.highlightColor,
        state.underlineColor,
        layoutMetrics
    ) {
        FoliateStyleConfig.fromPreferences(
            theme = state.theme,
            fontFamily = state.fontFamily,
            fontSizeScale = state.fontSizeScale,
            lineHeight = state.lineHeight,
            marginLevel = state.marginLevel,
            textAlign = state.textAlignment,
            isVerticalScroll = state.isVerticalScroll,
            highlightStyle = state.highlightStyle,
            highlightColor = state.highlightColor,
            underlineColor = state.underlineColor,
            layoutMetrics = layoutMetrics
        )
    }

    val readerBgColor = remember(state.theme) {
        Color(android.graphics.Color.parseColor(state.theme.backgroundColor))
    }

    Scaffold(
        containerColor = readerBgColor,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(readerBgColor)
        ) {
            when {
                state.isLoading -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator()
                        Text(
                            text = "Opening book...",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }

                state.error != null -> {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = state.error ?: "Unable to open book",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.error
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (state.bookFile != null) {
                                FilledTonalButton(onClick = viewModel::retryEngineLoad) {
                                    Text("Retry")
                                }
                            }
                            Button(onClick = onBack) {
                                Text("Go Back")
                            }
                        }
                    }
                }

                state.bookFile != null -> {
                    val bookFile = state.bookFile!!
                    val handleTapZone: (String) -> Unit = { zone ->
                        val action = when (zone) {
                            "LEFT" -> state.gestureTapLeft
                            "RIGHT" -> state.gestureTapRight
                            else -> state.gestureTapCenter
                        }
                        when (action.uppercase()) {
                            "PREV" -> controller.prevPage()
                            "NEXT" -> controller.nextPage()
                            "MENU" -> chromeVisible = !chromeVisible
                            else -> Unit
                        }
                    }

                    // Watchdog: never allow the reader to stay silently blank if the WebView engine stalls
                    LaunchedEffect(bookFile, state.reloadNonce, state.isEngineRendered) {
                        if (!state.isEngineRendered) {
                            kotlinx.coroutines.delay(12_000L)
                            if (!state.isEngineRendered && state.error == null) {
                                viewModel.onWebViewError(
                                    "Timed out rendering ${bookFile.name}. Check App Logs in Settings for details."
                                )
                            }
                        }
                    }

                    androidx.compose.runtime.key(bookFile.absolutePath, state.reloadNonce) {
                        if (foldableState.isTabletop) {
                            // Foldable Tabletop Posture: top pane renders foliate-js text,
                            // bottom pane below the hinge renders hands-free ReadAloud controls.
                            val hingeHeightDp = (foldableState.posture as? FoldPosture.TabletopPosture)?.hingeHeightDp ?: 16.dp
                            Column(modifier = Modifier.fillMaxSize()) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f)
                                ) {
                                    FoliateReaderWebView(
                                        bookFile = bookFile,
                                        initialTarget = state.initialTarget,
                                        styleConfig = styleConfig,
                                        controller = controller,
                                        onBookReady = viewModel::onBookReady,
                                        onRelocate = viewModel::onRelocate,
                                        onTapZone = handleTapZone,
                                        onSpanTapped = viewModel::onSpanTapped,
                                        onSearchResults = viewModel::onSearchResults,
                                        onTextSelected = viewModel::onTextSelected,
                                        onError = viewModel::onWebViewError,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                                Spacer(modifier = Modifier.height(hingeHeightDp.coerceAtLeast(8.dp)))
                                TabletopControlDeck(
                                    state = state,
                                    onBack = {
                                        viewModel.onLeaveReader()
                                        onBack()
                                    },
                                    onPrevPage = controller::prevPage,
                                    onNextPage = controller::nextPage,
                                    onTogglePlay = viewModel::toggleReadAloudPlayPause,
                                    onSeekBack = viewModel::seekBack,
                                    onSeekForward = viewModel::seekForward,
                                    onCycleSpeed = viewModel::cyclePlaybackSpeed,
                                    onToggleVoiceBoost = viewModel::toggleVoiceBoost,
                                    onToggleSleepChapter = viewModel::toggleSleepEndOfChapter,
                                    onReturnToNarration = viewModel::returnToNarration,
                                    onOpenToc = { activeSheet = ReaderSheet.TOC },
                                    onOpenAppearance = { activeSheet = ReaderSheet.APPEARANCE },
                                    onOpenTimeline = { activeSheet = ReaderSheet.TIMELINE },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f)
                                )
                            }
                        } else {
                            FoliateReaderWebView(
                                bookFile = bookFile,
                                initialTarget = state.initialTarget,
                                styleConfig = styleConfig,
                                controller = controller,
                                onBookReady = viewModel::onBookReady,
                                onRelocate = viewModel::onRelocate,
                                onTapZone = handleTapZone,
                                onSpanTapped = viewModel::onSpanTapped,
                                onSearchResults = viewModel::onSearchResults,
                                onTextSelected = viewModel::onTextSelected,
                                onError = viewModel::onWebViewError,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }

                    // Show themed loading overlay until foliate-js renders the first page
                    AnimatedVisibility(
                        visible = !state.isEngineRendered,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(readerBgColor)
                        ) {
                            IconButton(
                                onClick = onBack,
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back",
                                    tint = Color(android.graphics.Color.parseColor(state.theme.textColor))
                                )
                            }
                            Column(
                                modifier = Modifier.align(Alignment.Center),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                CircularProgressIndicator()
                                Text(
                                    text = "Rendering ${state.bookTitle.ifBlank { "book" }}...",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color(android.graphics.Color.parseColor(state.theme.textColor))
                                )
                            }
                        }
                    }
                }
            }

            // Persistent docked ReadAloud player bar (visible by default whenever ReadAloud is available
            // and full chrome is hidden, with a collapse toggle down to a compact floating play pill)
            var playerBarCollapsed by remember { mutableStateOf(false) }
            if (state.isReadAloudAvailable && !chromeVisible && !foldableState.isTabletop && state.isEngineRendered) {
                if (playerBarCollapsed) {
                    Surface(
                        shape = RoundedCornerShape(28.dp),
                        tonalElevation = 6.dp,
                        shadowElevation = 8.dp,
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(16.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            FilledIconButton(
                                onClick = viewModel::toggleReadAloudPlayPause,
                                modifier = Modifier.size(40.dp)
                            ) {
                                Icon(
                                    imageVector = if (state.playback.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = if (state.playback.isPlaying) "Pause" else "Play"
                                )
                            }
                            TextButton(onClick = { playerBarCollapsed = false }) {
                                Text("Controls")
                            }
                        }
                    }
                } else {
                    Surface(
                        tonalElevation = 6.dp,
                        shadowElevation = 10.dp,
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = formatReadAloudTime(state.playback.globalPositionMs, state.playback.totalDurationMs),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    TextButton(
                                        onClick = { chromeVisible = true },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                    ) {
                                        Text("Menu", style = MaterialTheme.typography.labelMedium)
                                    }
                                    TextButton(
                                        onClick = { playerBarCollapsed = true },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                    ) {
                                        Text("Hide", style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            }
                            state.playback.playbackError?.let { err ->
                                Text(
                                    text = "Audio error: $err",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            ReadAloudTransportRow(
                                playback = state.playback,
                                onSeekBack = viewModel::seekBack,
                                onTogglePlay = viewModel::toggleReadAloudPlayPause,
                                onSeekForward = viewModel::seekForward,
                                onCycleSpeed = viewModel::cyclePlaybackSpeed,
                                onToggleVoiceBoost = viewModel::toggleVoiceBoost,
                                onToggleSleepEndOfChapter = viewModel::toggleSleepEndOfChapter
                            )
                        }
                    }
                }
            }

            // Helpful notice if the user explicitly opened ReadAloud mode on a file without SMIL audio
            val notice = state.readAloudNotice
            if (notice != null && !state.isReadAloudAvailable && !chromeVisible && !foldableState.isTabletop && state.isEngineRendered) {
                Surface(
                    tonalElevation = 6.dp,
                    shadowElevation = 8.dp,
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(12.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = notice,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { chromeVisible = true }) {
                            Text("Menu")
                        }
                    }
                }
            }

            // Floating "Return to Narration" pill when user freely browses ahead/back during ReadAloud
            AnimatedVisibility(
                visible = state.isFreeBrowsing && state.playback.isPlaying && !foldableState.isTabletop,
                enter = fadeIn() + slideInVertically { it },
                exit = fadeOut() + slideOutVertically { it },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = if (chromeVisible || state.isReadAloudAvailable) 136.dp else 28.dp)
            ) {
                FilledTonalButton(
                    onClick = viewModel::returnToNarration,
                    shape = RoundedCornerShape(24.dp)
                ) {
                    Icon(Icons.Default.MyLocation, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Return to Narration")
                }
            }

            // Floating text-selection highlight action bar
            val selection = state.selectedText
            AnimatedVisibility(
                visible = selection != null,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 72.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    tonalElevation = 6.dp,
                    shadowElevation = 6.dp
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TextButton(onClick = { viewModel.saveHighlightFromSelection() }) {
                            Text("Save Highlight")
                        }
                        IconButton(onClick = viewModel::clearSelectedText) {
                            Icon(Icons.Default.Close, contentDescription = "Dismiss selection")
                        }
                    }
                }
            }

            // Top chrome bar (non-tabletop)
            AnimatedVisibility(
                visible = chromeVisible && !foldableState.isTabletop,
                enter = fadeIn() + slideInVertically { -it },
                exit = fadeOut() + slideOutVertically { -it },
                modifier = Modifier.align(Alignment.TopCenter)
            ) {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text = state.bookTitle.ifBlank { "Reader" },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleMedium
                            )
                            if (state.currentChapterTitle.isNotBlank()) {
                                Text(
                                    text = state.currentChapterTitle,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = {
                            viewModel.onLeaveReader()
                            onBack()
                        }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    },
                    actions = {
                        IconButton(onClick = { activeSheet = ReaderSheet.SEARCH }) {
                            Icon(Icons.Default.Search, contentDescription = "Search in book")
                        }
                        IconButton(onClick = { activeSheet = ReaderSheet.TOC }) {
                            Icon(Icons.AutoMirrored.Filled.FormatListBulleted, contentDescription = "Table of Contents")
                        }
                        IconButton(onClick = { activeSheet = ReaderSheet.TIMELINE }) {
                            Icon(Icons.Default.History, contentDescription = "Reading Timeline")
                        }
                        IconButton(onClick = viewModel::addCurrentBookmark) {
                            Icon(Icons.Default.BookmarkAdd, contentDescription = "Add Bookmark")
                        }
                        IconButton(onClick = { activeSheet = ReaderSheet.APPEARANCE }) {
                            Icon(Icons.Default.FormatSize, contentDescription = "Typography & Style")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f)
                    )
                )
            }

            // Bottom progress & ReadAloud transport bar (non-tabletop)
            AnimatedVisibility(
                visible = chromeVisible && !foldableState.isTabletop,
                enter = fadeIn() + slideInVertically { it },
                exit = fadeOut() + slideOutVertically { it },
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                Surface(
                    tonalElevation = 4.dp,
                    shadowElevation = 8.dp,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "${(state.progression * 100).toInt()}% • Section ${state.currentSectionIndex + 1}/${state.totalSections}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (layoutMetrics.maxColumnCount >= 2) {
                                Text(
                                    text = "2-Page Spread",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }

                        Slider(
                            value = state.progression.toFloat().coerceIn(0f, 1f),
                            onValueChange = { fraction ->
                                controller.goToFraction(fraction.toDouble())
                            },
                            modifier = Modifier.fillMaxWidth()
                        )

                        if (state.isReadAloudAvailable) {
                            state.playback.playbackError?.let { err ->
                                Text(
                                    text = "Audio error: $err",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            ReadAloudTransportRow(
                                playback = state.playback,
                                onSeekBack = viewModel::seekBack,
                                onTogglePlay = viewModel::toggleReadAloudPlayPause,
                                onSeekForward = viewModel::seekForward,
                                onCycleSpeed = viewModel::cyclePlaybackSpeed,
                                onToggleVoiceBoost = viewModel::toggleVoiceBoost,
                                onToggleSleepEndOfChapter = viewModel::toggleSleepEndOfChapter
                            )
                        }
                    }
                }
            }
        }
    }

    // Modal Bottom Sheets
    when (activeSheet) {
        ReaderSheet.APPEARANCE -> {
            ModalBottomSheet(onDismissRequest = { activeSheet = ReaderSheet.NONE }) {
                AppearanceSettingsSheet(
                    state = state,
                    onThemeSelected = viewModel::setTheme,
                    onFontFamilySelected = viewModel::setFontFamily,
                    onFontSizeChanged = viewModel::setFontSizeScale,
                    onLineHeightChanged = viewModel::setLineHeight,
                    onMarginChanged = viewModel::setMarginLevel,
                    onAlignmentSelected = viewModel::setTextAlignment,
                    onVerticalScrollChanged = viewModel::setVerticalScroll,
                    onHighlightStyleSelected = viewModel::setHighlightStyle
                )
            }
        }

        ReaderSheet.TOC -> {
            ModalBottomSheet(onDismissRequest = { activeSheet = ReaderSheet.NONE }) {
                TocSheet(
                    toc = state.toc,
                    currentHref = state.currentHref,
                    onSelect = { item ->
                        activeSheet = ReaderSheet.NONE
                        chromeVisible = false
                        viewModel.navigateToTocItem(item)
                    }
                )
            }
        }

        ReaderSheet.SEARCH -> {
            ModalBottomSheet(onDismissRequest = { activeSheet = ReaderSheet.NONE }) {
                InBookSearchSheet(
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    onSearch = {
                        if (searchQuery.trim().length >= 2) {
                            viewModel.onSearchStarted()
                            controller.searchBook(searchQuery.trim())
                        }
                    },
                    isSearching = state.isSearching,
                    results = state.searchResults,
                    onSelect = { match ->
                        activeSheet = ReaderSheet.NONE
                        chromeVisible = false
                        viewModel.navigateToSearchMatch(match)
                    }
                )
            }
        }

        ReaderSheet.TIMELINE -> {
            ModalBottomSheet(onDismissRequest = { activeSheet = ReaderSheet.NONE }) {
                ReadingTimelineSheet(
                    visits = state.readingVisits,
                    onRestoreVisit = { visit ->
                        activeSheet = ReaderSheet.NONE
                        chromeVisible = false
                        viewModel.restoreVisit(visit.id)
                    }
                )
            }
        }

        ReaderSheet.NONE -> Unit
    }
}

@Composable
private fun ReadAloudTransportRow(
    playback: ReadAloudPlaybackState,
    onSeekBack: () -> Unit,
    onTogglePlay: () -> Unit,
    onSeekForward: () -> Unit,
    onCycleSpeed: () -> Unit,
    onToggleVoiceBoost: () -> Unit,
    onToggleSleepEndOfChapter: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        AssistChip(
            onClick = onCycleSpeed,
            label = { Text("${"%.2g".format(playback.playbackSpeed)}x") },
            leadingIcon = { Icon(Icons.Default.Speed, contentDescription = null, modifier = Modifier.size(16.dp)) }
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            IconButton(onClick = onSeekBack) {
                Icon(Icons.Default.FastRewind, contentDescription = "Rewind")
            }
            FilledIconButton(onClick = onTogglePlay, modifier = Modifier.size(44.dp)) {
                Icon(
                    imageVector = if (playback.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = if (playback.isPlaying) "Pause" else "Play"
                )
            }
            IconButton(onClick = onSeekForward) {
                Icon(Icons.Default.FastForward, contentDescription = "Forward")
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            IconButton(onClick = onToggleVoiceBoost) {
                Icon(
                    imageVector = Icons.Default.GraphicEq,
                    contentDescription = "Voice Boost",
                    tint = if (playback.voiceBoostEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onToggleSleepEndOfChapter) {
                Icon(
                    imageVector = Icons.Default.Bedtime,
                    contentDescription = "Sleep at end of chapter",
                    tint = if (playback.sleepEndOfChapter) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun formatReadAloudTime(positionMs: Long, durationMs: Long): String {
    fun fmt(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val hours = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        return if (hours > 0) "%d:%02d:%02d".format(hours, mins, secs) else "%d:%02d".format(mins, secs)
    }
    return if (durationMs > 0L) {
        "${fmt(positionMs)} / ${fmt(durationMs)}"
    } else {
        "ReadAloud"
    }
}

/**
 * Hands-free control deck rendered in the lower half of a foldable device when folded into
 * [FoldPosture.TabletopPosture] (horizontal half-opened hinge).
 */
@Composable
private fun TabletopControlDeck(
    state: FoliateReaderUiState,
    onBack: () -> Unit,
    onPrevPage: () -> Unit,
    onNextPage: () -> Unit,
    onTogglePlay: () -> Unit,
    onSeekBack: () -> Unit,
    onSeekForward: () -> Unit,
    onCycleSpeed: () -> Unit,
    onToggleVoiceBoost: () -> Unit,
    onToggleSleepChapter: () -> Unit,
    onReturnToNarration: () -> Unit,
    onOpenToc: () -> Unit,
    onOpenAppearance: () -> Unit,
    onOpenTimeline: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 2.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                    Column {
                        Text(
                            text = state.bookTitle,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${state.currentChapterTitle.ifBlank { "Reading" }} • ${(state.progression * 100).toInt()}%",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Row {
                    IconButton(onClick = onOpenToc) {
                        Icon(Icons.AutoMirrored.Filled.FormatListBulleted, contentDescription = "TOC")
                    }
                    IconButton(onClick = onOpenTimeline) {
                        Icon(Icons.Default.History, contentDescription = "Timeline")
                    }
                    IconButton(onClick = onOpenAppearance) {
                        Icon(Icons.Default.FormatSize, contentDescription = "Appearance")
                    }
                }
            }

            LinearProgressIndicator(
                progress = { state.progression.toFloat().coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth()
            )

            if (state.isReadAloudAvailable) {
                if (state.isFreeBrowsing && state.playback.isPlaying) {
                    FilledTonalButton(
                        onClick = onReturnToNarration,
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    ) {
                        Icon(Icons.Default.MyLocation, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Return to Narration")
                    }
                }
                ReadAloudTransportRow(
                    playback = state.playback,
                    onSeekBack = onSeekBack,
                    onTogglePlay = onTogglePlay,
                    onSeekForward = onSeekForward,
                    onCycleSpeed = onCycleSpeed,
                    onToggleVoiceBoost = onToggleVoiceBoost,
                    onToggleSleepEndOfChapter = onToggleSleepChapter
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalButton(onClick = onPrevPage) { Text("Previous Page") }
                    FilledTonalButton(onClick = onNextPage) { Text("Next Page") }
                }
            }
        }
    }
}

@Composable
private fun AppearanceSettingsSheet(
    state: FoliateReaderUiState,
    onThemeSelected: (ReaderTheme) -> Unit,
    onFontFamilySelected: (String) -> Unit,
    onFontSizeChanged: (Float) -> Unit,
    onLineHeightChanged: (Float) -> Unit,
    onMarginChanged: (Int) -> Unit,
    onAlignmentSelected: (String) -> Unit,
    onVerticalScrollChanged: (Boolean) -> Unit,
    onHighlightStyleSelected: (ReadAloudHighlightStyle) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("Reader Appearance", style = MaterialTheme.typography.titleLarge)

        // Theme swatches
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ReaderTheme.entries.forEach { theme ->
                val bg = Color(android.graphics.Color.parseColor(theme.backgroundColor))
                val fg = Color(android.graphics.Color.parseColor(theme.textColor))
                val selected = state.theme == theme
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(bg)
                        .border(
                            width = if (selected) 3.dp else 1.dp,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            shape = CircleShape
                        )
                        .clickable { onThemeSelected(theme) },
                    contentAlignment = Alignment.Center
                ) {
                    Text("Aa", color = fg, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                }
            }
        }

        // Font Family
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Serif", "Sans", "Georgia", "Mono").forEach { fam ->
                FilterChip(
                    selected = state.fontFamily.equals(fam, ignoreCase = true),
                    onClick = { onFontFamilySelected(fam) },
                    label = { Text(fam) }
                )
            }
        }

        // Font Size
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Font Size (${(state.fontSizeScale * 100).toInt()}%)")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { onFontSizeChanged(state.fontSizeScale - 0.1f) }) { Text("A-") }
                FilledTonalButton(onClick = { onFontSizeChanged(state.fontSizeScale + 0.1f) }) { Text("A+") }
            }
        }

        // Line Height
        Column {
            Text("Line Spacing (${"%.1f".format(state.lineHeight)}x)", style = MaterialTheme.typography.labelLarge)
            Slider(
                value = state.lineHeight,
                onValueChange = onLineHeightChanged,
                valueRange = 1.1f..2.2f
            )
        }

        // Margin & Alignment
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("LEFT" to "Left", "JUSTIFY" to "Justify").forEach { (key, label) ->
                FilterChip(
                    selected = state.textAlignment.equals(key, ignoreCase = true),
                    onClick = { onAlignmentSelected(key) },
                    label = { Text(label) }
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            listOf(0 to "Tight", 1 to "Normal", 2 to "Wide").forEach { (lvl, label) ->
                FilterChip(
                    selected = state.marginLevel == lvl,
                    onClick = { onMarginChanged(lvl) },
                    label = { Text(label) }
                )
            }
        }

        // Continuous Scroll toggle
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Continuous Vertical Scroll")
            Switch(
                checked = state.isVerticalScroll,
                onCheckedChange = onVerticalScrollChanged
            )
        }

        // ReadAloud Highlight Style selector
        if (state.isReadAloudAvailable) {
            HorizontalDivider()
            Text("ReadAloud Highlight Style", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ReadAloudHighlightStyle.entries.forEach { style ->
                    FilterChip(
                        selected = state.highlightStyle == style,
                        onClick = { onHighlightStyleSelected(style) },
                        label = { Text(style.label) }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun TocSheet(
    toc: List<FoliateTocItem>,
    currentHref: String,
    onSelect: (FoliateTocItem) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
    ) {
        Text(
            text = "Table of Contents",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(bottom = 12.dp)
        )
        if (toc.isEmpty()) {
            Text(
                text = "No table of contents entries found.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 24.dp)
            )
        } else {
            LazyColumn(
                contentPadding = PaddingValues(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                items(toc) { item ->
                    val isCurrent = currentHref.isNotBlank() &&
                        item.href.substringBefore('#').endsWith(currentHref.substringBefore('#'))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                if (isCurrent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                                else Color.Transparent
                            )
                            .clickable { onSelect(item) }
                            .padding(
                                start = (12 + item.depth.coerceAtMost(4) * 16).dp,
                                end = 12.dp,
                                top = 12.dp,
                                bottom = 12.dp
                            )
                    ) {
                        Text(
                            text = item.label.ifBlank { item.href },
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InBookSearchSheet(
    query: String,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    isSearching: Boolean,
    results: List<FoliateSearchMatch>,
    onSelect: (FoliateSearchMatch) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Search in Book", style = MaterialTheme.typography.titleLarge)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text("Search phrases or words...") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Button(onClick = onSearch, enabled = query.trim().length >= 2) {
                Text("Find")
            }
        }
        if (isSearching) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        LazyColumn(
            contentPadding = PaddingValues(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(results) { match ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    tonalElevation = 1.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(match) }
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        if (match.chapterTitle.isNotBlank()) {
                            Text(
                                text = match.chapterTitle,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Text(
                            text = match.excerpt.trim(),
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReadingTimelineSheet(
    visits: List<ReadingVisitEntity>,
    onRestoreVisit: (ReadingVisitEntity) -> Unit
) {
    val formatter = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("Reading Timeline", style = MaterialTheme.typography.titleLarge)
        Text(
            text = "Jump back to any previous reading or sync position.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (visits.isEmpty()) {
            Text(
                text = "No reading history recorded for this book yet.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 24.dp)
            )
        } else {
            LazyColumn(
                contentPadding = PaddingValues(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(visits, key = { it.id }) { visit ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        tonalElevation = 2.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onRestoreVisit(visit) }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = visit.chapterTitle?.ifBlank { null }
                                        ?: visit.endHref?.substringAfterLast('/')
                                        ?: "Reading Position",
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${(visit.endProgression * 100).toInt()}% • ${visit.source} • ${formatter.format(Date(visit.endedAt))}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            TextButton(onClick = { onRestoreVisit(visit) }) {
                                Text("Restore")
                            }
                        }
                    }
                }
            }
        }
    }
}
