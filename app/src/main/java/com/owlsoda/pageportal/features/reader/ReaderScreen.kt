package com.owlsoda.pageportal.features.reader

import com.owlsoda.pageportal.core.extensions.escapeForJs
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.zIndex
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.hilt.navigation.compose.hiltViewModel
import com.owlsoda.pageportal.R
import androidx.compose.foundation.verticalScroll
import com.owlsoda.pageportal.reader.epub.EpubBook
import com.owlsoda.pageportal.features.reader.pdf.PdfViewer
import androidx.compose.ui.platform.LocalConfiguration
import android.webkit.WebSettings

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(
    bookId: String,
    onBack: () -> Unit,
    isReadAloud: Boolean = false,
    viewModel: ReaderViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()
    val isSyncingMap by viewModel.isSyncing.collectAsState()
    val isSyncing = isSyncingMap[bookId.toLongOrNull() ?: 0L] == true
    val context = LocalContext.current
    val view = androidx.compose.ui.platform.LocalView.current
    
    // Load book on entry
    LaunchedEffect(bookId) {
        viewModel.loadBook(bookId, context, isReadAloud)
    }

    // UI State for Controls
    var showControls by remember { mutableStateOf(false) } // Default false for immersion
    var showSettings by remember { mutableStateOf(false) }
    
    // Selection State
    var selectedText by remember { mutableStateOf<String?>(null) }
    var selectedRange by remember { mutableStateOf<String?>(null) }
    var showSelectionMenu by remember { mutableStateOf(false) }
    
    // Search State
    var showSearch by remember { mutableStateOf(false) }
    
    // Equalizer State  
    var showEqualizerSheet by remember { mutableStateOf(false) }
    
    // Bookmarks State
    var showBookmarkDialog by remember { mutableStateOf(false) }
    var bookmarkNote by remember { mutableStateOf("") }
    var showBookmarksSheet by remember { mutableStateOf(false) }
    
    // TOC State
    var showTocSheet by remember { mutableStateOf(false) }

    // WebView reference
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    // JS Interface
    val jsInterface = remember {
        object {
            @android.webkit.JavascriptInterface
            fun onSelection(text: String, range: String) {
                selectedText = text
                selectedRange = range
                showSelectionMenu = true
            }
            @android.webkit.JavascriptInterface
            fun nextChapter() { viewModel.nextChapter() }
            @android.webkit.JavascriptInterface
            fun prevChapter() { viewModel.previousChapter() }
            @android.webkit.JavascriptInterface
            fun onProgressChanged(progress: Float) {
                viewModel.onProgressChanged(uiState.currentChapterIndex, progress)
            }
        }
    }
    
    
    // Style injection re-enabled and triggered on configuration changes
    val configuration = LocalConfiguration.current
    LaunchedEffect(uiState.theme, uiState.fontSize, uiState.fontFamily, 
                   uiState.lineHeight, uiState.margin, uiState.isVerticalScroll,
                   uiState.textAlignment, uiState.paragraphSpacing, 
                   uiState.brightness, configuration.screenWidthDp, configuration.screenHeightDp, webViewRef) {
        webViewRef?.let { injectStyles(it, uiState) }
    }

    LaunchedEffect(uiState.book?.title, uiState.currentChapterIndex) {
        if (uiState.book != null && webViewRef != null) {
            val chapter = uiState.book!!.chapters.getOrNull(uiState.currentChapterIndex)
            if (chapter != null) {
                val rawHtml = viewModel.getChapterHtml(uiState.currentChapterIndex)
                android.util.Log.d("ReaderScreen", "Loading chapter ${uiState.currentChapterIndex}: HTML ${if (rawHtml != null) "${rawHtml.length} chars" else "NULL"}")
                
                if (rawHtml != null) {
                    // Inject CSS to fix layout issues while preserving EPUB styling
                    // We use an id-based wrapper to isolate column layout from the body background
                    val cssOverride = """
                        <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no">
                        <style>
                            /* Base resets that don't interfere with column layout */
                            * { 
                                max-width: 100% !important; 
                                box-sizing: border-box !important; 
                                -webkit-tap-highlight-color: transparent !important;
                            }
                            html, body {
                                margin: 0 !important;
                                padding: 0 !important;
                                width: 100%;
                                height: 100%;
                                background-color: ${uiState.theme.backgroundColor} !important;
                                color: ${uiState.theme.textColor} !important;
                                -webkit-text-size-adjust: 100%;
                                -webkit-font-smoothing: antialiased;
                                overflow: hidden; /* Critical: prevent body scroll */
                            }
                            #page-container {
                                width: 100% !important;
                                height: 100% !important;
                                margin: 0 !important;
                                padding: 0 !important;
                            }
                            img, video, svg {
                                max-width: 100% !important;
                                height: auto !important;
                                display: block;
                                margin-left: auto;
                                margin-right: auto;
                                break-inside: avoid !important;
                                -webkit-column-break-inside: avoid !important;
                            }
                            /* Prevent long URLs from breaking the layout */
                            a { word-break: break-all; }
                            
                            /* Cleanse aggressive EPUB styles */
                            [style*="width"], [style*="height"] {
                                max-width: 100% !important;
                            }
                            [style*="absolute"], [style*="fixed"] {
                                position: static !important;
                            }
                            [style*="float"] {
                                float: none !important;
                            }
                        </style>
                    """.trimIndent()
                    
                    // Wrap the body content in a container for better column control
                    val htmlWithCss = if (rawHtml.contains("<body", ignoreCase = true)) {
                        val bodyStart = rawHtml.indexOf("<body", ignoreCase = true)
                        val bodyEnd = rawHtml.lastIndexOf("</body>", ignoreCase = true)
                        if (bodyStart != -1 && bodyEnd != -1) {
                            val head = rawHtml.substring(0, bodyStart)
                            val bodyAttrEnd = rawHtml.indexOf(">", bodyStart) + 1
                            val bodyTag = rawHtml.substring(bodyStart, bodyAttrEnd)
                            val bodyContent = rawHtml.substring(bodyAttrEnd, bodyEnd)
                            val footer = rawHtml.substring(bodyEnd)
                            
                            val headWithMeta = if (head.contains("</head>", ignoreCase = true)) {
                                head.replace("</head>", "$cssOverride</head>", ignoreCase = true)
                            } else {
                                "<head>$cssOverride</head>$head"
                            }
                            
                            "$headWithMeta$bodyTag<div id=\"page-container\">$bodyContent</div>$footer"
                        } else {
                            rawHtml.replace("</head>", "$cssOverride</head>", ignoreCase = true)
                        }
                    } else {
                        "<html><head>$cssOverride</head><body><div id=\"page-container\">$rawHtml</div></body></html>"
                    }
                    
                    android.util.Log.d("ReaderScreen", "HTML with CSS: ${htmlWithCss.take(400)}")
                    val baseUrl = "http://localhost/${chapter.href.substringBeforeLast('/')}/"
                    webViewRef?.loadDataWithBaseURL(
                        baseUrl,
                        htmlWithCss,
                        "text/html",
                        "UTF-8",
                        null
                    )
                } else {
                    android.util.Log.e("ReaderScreen", "HTML is NULL for chapter ${uiState.currentChapterIndex}")
                }
            }
        }
    }
    LaunchedEffect(uiState.activeSmilHighlightId) {
        uiState.activeSmilHighlightId?.let { id ->
            // Small delay to ensure page is loaded and JS functions are injected
            kotlinx.coroutines.delay(50)
            webViewRef?.evaluateJavascript("if (typeof applySmilHighlight === 'function') { applySmilHighlight('${id.escapeForJs()}'); } else { console.warn('applySmilHighlight not yet available'); }", null)
        }
    }

    // Animation States
    val contentScale by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (showControls) 0.85f else 1f,
        label = "contentScale"
    )
    val contentRadius by androidx.compose.animation.core.animateDpAsState(
        targetValue = if (showControls) 16.dp else 0.dp,
        label = "contentRadius"
    )
    val chromeAlpha by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (showControls) 1f else 0f,
        label = "chromeAlpha"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(android.graphics.Color.parseColor(uiState.theme.backgroundColor))) // Match Stage to Theme
    ) {
        // --- 0. Ghost Engine (Remote Web Reader) ---
        if (uiState.isRemoteAudioActive && uiState.remoteReaderUrl != null) {
            WebReaderEngine(
                url = uiState.remoteReaderUrl!!,
                authToken = uiState.remoteAuthToken,
                isPlaying = uiState.isPlayingAudio,
                onPlaybackStatusChanged = { /* handled via native */ },
                onProgressUpdate = { _, _ -> /* handled via native */ },
                onHighlightUpdate = { viewModel.updateActiveSmil(it) },
                onLog = { android.util.Log.d("WebEngine", it) }
            )
        }

        // --- 1. Book Content Layer ---
        
        // Zero-Sync HUD Indicator (Top-Center Overlay)
        if (uiState.isZeroSyncActive) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 12.dp)
                    .zIndex(5f),
                color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.9f),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary),
                shadowElevation = 4.dp
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Sync, 
                        "Live Sync Active", 
                        modifier = Modifier.size(16.dp).graphicsLayer { 
                            // Subtle rotation or pulse could be added here
                        },
                        tint = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        "LIVE AUDIO SYNC", 
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        letterSpacing = 1.2.sp
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .graphicsLayer {
                    scaleX = contentScale
                    scaleY = contentScale
                    clip = true
                    shape = RoundedCornerShape(contentRadius)
                }
                .background(Color(android.graphics.Color.parseColor(uiState.theme.backgroundColor)))
        ) {
            // Error display only
            if (uiState.error != null) {
                Text(
                    text = uiState.error!!,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.align(Alignment.Center)
                )
            }
            
            if (uiState.isLoading) {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            } else if (uiState.error != null) {
                Text(
                    text = uiState.error!!,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.align(Alignment.Center)
                )
            } else {
                 AndroidView(
                     modifier = Modifier.fillMaxSize(),
                     factory = { ctx ->
                         WebView(ctx).apply {
                             settings.javaScriptEnabled = true
                             settings.domStorageEnabled = true
                             settings.allowFileAccess = false
                             settings.layoutAlgorithm = WebSettings.LayoutAlgorithm.NORMAL
                             settings.loadWithOverviewMode = false
                             settings.useWideViewPort = false
                             addJavascriptInterface(jsInterface, "Android")
                             
                             webViewClient = object : WebViewClient() {
                                 override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                                     val url = request?.url?.toString() ?: return null
                                     if (url.startsWith("http://localhost/")) {
                                         val stream = viewModel.getResource(url)
                                         if (stream != null) {
                                            val mimeType = when {
                                                url.endsWith(".css", true) -> "text/css"
                                                url.endsWith(".js", true) -> "text/javascript"
                                                else -> "application/octet-stream"
                                            }
                                            return WebResourceResponse(mimeType, "UTF-8", stream)
                                         }
                                     }
                                     return super.shouldInterceptRequest(view, request)
                                 }
                                 override fun onPageFinished(view: WebView?, url: String?) {
                                    injectStyles(view!!, uiState)
                                    injectSelectionScript(view)
                                    injectProgressScript(view, uiState)
                                }
                            }
                            
                            // Gesture detection: swipe for page navigation, tap for menu
                            val gestureDetector = android.view.GestureDetector(ctx, object : android.view.GestureDetector.SimpleOnGestureListener() {
                                override fun onSingleTapUp(e: android.view.MotionEvent): Boolean {
                                    val width = this@apply.width
                                    val x = e.x
                                    when {
                                        x < width * 0.25 -> {
                                            if (uiState.isVerticalScroll) {
                                                // In vertical scroll: left tap goes to previous chapter
                                                viewModel.previousChapter()
                                            } else {
                                                // In horizontal: left tap scrolls left or prev chapter
                                                webViewRef?.evaluateJavascript(
                                                    "if (Math.round(window.scrollX) > 0) { window.scrollTo({ left: Math.round((window.scrollX - window.innerWidth) / window.innerWidth) * window.innerWidth, behavior: 'smooth' }); } else { Android.prevChapter(); }", null
                                                )
                                            }
                                        }
                                        x > width * 0.75 -> {
                                            if (uiState.isVerticalScroll) {
                                                viewModel.nextChapter()
                                            } else {
                                                // In horizontal: right tap scrolls right or next chapter
                                                webViewRef?.evaluateJavascript(
                                                    "if (Math.ceil(window.scrollX + window.innerWidth) < document.body.scrollWidth - 5) { window.scrollTo({ left: Math.round((window.scrollX + window.innerWidth) / window.innerWidth) * window.innerWidth, behavior: 'smooth' }); } else { Android.nextChapter(); }", null
                                                )
                                            }
                                        }
                                        else -> showControls = !showControls // Center tap: toggle controls
                                    }
                                    return true
                                }
                                
                                override fun onFling(e1: android.view.MotionEvent?, e2: android.view.MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                                    val diffX = (e2.x - (e1?.x ?: e2.x))
                                    val diffY = (e2.y - (e1?.y ?: e2.y))
                                    if (Math.abs(diffX) > Math.abs(diffY) && Math.abs(diffX) > 100) {
                                        if (uiState.isVerticalScroll) {
                                            // In vertical scroll: swipe changes chapter directly
                                            if (diffX < 0) viewModel.nextChapter() else viewModel.previousChapter()
                                        } else {
                                            if (diffX < 0) {
                                                // Swipe left -> next page
                                                webViewRef?.evaluateJavascript(
                                                    "if (Math.ceil(window.scrollX + window.innerWidth) < document.body.scrollWidth - 5) { window.scrollTo({ left: Math.round((window.scrollX + window.innerWidth) / window.innerWidth) * window.innerWidth, behavior: 'smooth' }); } else { Android.nextChapter(); }", null
                                                )
                                            } else {
                                                // Swipe right -> previous page
                                                webViewRef?.evaluateJavascript(
                                                    "if (Math.round(window.scrollX) > 0) { window.scrollTo({ left: Math.round((window.scrollX - window.innerWidth) / window.innerWidth) * window.innerWidth, behavior: 'smooth' }); } else { Android.prevChapter(); }", null
                                                )
                                            }
                                        }
                                        return true
                                    }
                                    return false
                                }
                            })
                            setOnTouchListener { v, event ->
                                gestureDetector.onTouchEvent(event)
                                // In vertical scroll mode, let WebView handle all touch events natively
                                if (uiState.isVerticalScroll) false else {
                                    v.performClick()
                                    // In horizontal mode, we handle paging via gesture detector.
                                    // Returning true blocks WebView's native horizontal scrolling if any is left.
                                    true 
                                }
                            }
                        }
                    },
                    update = { webViewRef = it }
                )
            }
            
            // Interaction blocker DISABLED for debugging
        }

        // --- 2. Chrome Layer (Controls) ---
        if (showControls) {
             // Top Bar
             TopAppBar(
                 title = { Text(uiState.book?.title ?: "Reader") },
                 navigationIcon = {
                     IconButton(onClick = onBack) {
                         Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                     }
                 },
                 actions = {
                     if (isSyncing) {
                         CircularProgressIndicator(
                             modifier = Modifier.size(24.dp).padding(4.dp),
                             strokeWidth = 2.dp
                         )
                     } else {
                         Icon(
                             Icons.Default.CloudDone,
                             "Synced",
                             tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                             modifier = Modifier.size(20.dp)
                         )
                     }
                     Spacer(Modifier.width(8.dp))
                     IconButton(onClick = { showTocSheet = true }) {
                         Icon(Icons.AutoMirrored.Filled.List, "Table of Contents")
                     }
                     IconButton(onClick = { showSearch = true }) {
                         Icon(Icons.Default.Search, "Search")
                     }
                     IconButton(onClick = { showSettings = true }) {
                         Icon(Icons.Default.Settings, "Settings")
                     }
                 },
                 colors = TopAppBarDefaults.topAppBarColors(
                     containerColor = Color(android.graphics.Color.parseColor(uiState.theme.backgroundColor)).copy(alpha = 0.9f)
                 ),
                 modifier = Modifier
                     .align(Alignment.TopCenter)
                     .statusBarsPadding()
                     .zIndex(10f)
             )
             
             // Bottom Control Strip
             Column(
                 modifier = Modifier
                     .align(Alignment.BottomCenter)
                     .fillMaxWidth()
                     .navigationBarsPadding()
                     .padding(bottom = 24.dp)
                     .zIndex(10f),
                 horizontalAlignment = Alignment.CenterHorizontally
             ) {
                  // Playback Controls (if available) - Centered and prominent
                  androidx.compose.animation.AnimatedVisibility(
                      visible = uiState.isReadAloudAvailable,
                      enter = androidx.compose.animation.slideInVertically(
                          initialOffsetY = { it },
                          animationSpec = androidx.compose.animation.core.spring(
                              dampingRatio = androidx.compose.animation.core.Spring.DampingRatioMediumBouncy,
                              stiffness = androidx.compose.animation.core.Spring.StiffnessLow
                          )
                      ) + androidx.compose.animation.fadeIn(),
                      exit = androidx.compose.animation.slideOutVertically(
                          targetOffsetY = { it }
                      ) + androidx.compose.animation.fadeOut()
                  ) {
                      Card(
                          shape = RoundedCornerShape(50), // Pill shape
                          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                          modifier = Modifier.padding(bottom = 16.dp)
                      ) {
                          Row(
                              modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                              verticalAlignment = Alignment.CenterVertically,
                              horizontalArrangement = Arrangement.spacedBy(12.dp)
                          ) {
                              // Rewind button
                              TextButton(onClick = { 
                                  view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                                  viewModel.rewindAudio(uiState.rewindSeconds) 
                              }) {
                                  Text("-${uiState.rewindSeconds}s", style = MaterialTheme.typography.labelMedium)
                              }
                              
                              // Play/Pause button (larger, central)
                              IconButton(
                                  onClick = { 
                                      view.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                                      viewModel.toggleAudioPlay() 
                                  },
                                  modifier = Modifier
                                      .size(56.dp)
                                      .background(MaterialTheme.colorScheme.primary, androidx.compose.foundation.shape.CircleShape)
                              ) {
                                  Icon(
                                      if (uiState.isPlayingAudio) Icons.Default.Pause else Icons.Default.PlayArrow,
                                      "Toggle Audio",
                                      tint = MaterialTheme.colorScheme.onPrimary,
                                      modifier = Modifier.size(32.dp)
                                  )
                              }
                              
                              // Forward button
                              TextButton(onClick = { 
                                  view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                                  viewModel.forwardAudio(uiState.forwardSeconds) 
                              }) {
                                  Text("+${uiState.forwardSeconds}s", style = MaterialTheme.typography.labelMedium)
                              }
                              
                              Spacer(Modifier.width(8.dp))

                              // Playback Speed Dropdown
                              var showSpeedMenu by remember { mutableStateOf(false) }
                              Box {
                                  TextButton(onClick = { showSpeedMenu = true }) {
                                      Text("${String.format("%.1f", uiState.playbackSpeed)}x", 
                                           style = MaterialTheme.typography.labelLarge)
                                  }
                                  DropdownMenu(
                                      expanded = showSpeedMenu,
                                      onDismissRequest = { showSpeedMenu = false }
                                  ) {
                                      listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f).forEach { speed ->
                                          DropdownMenuItem(
                                              text = { Text("${String.format("%.1f", speed)}x") },
                                              onClick = {
                                                  viewModel.setPlaybackSpeed(speed)
                                                  showSpeedMenu = false
                                              },
                                              leadingIcon = if (uiState.playbackSpeed == speed) {
                                                  { Icon(Icons.Default.Check, null) }
                                              } else null
                                          )
                                      }
                                  }
                              }
                              
                              // Sleep Timer Button
                              var showSleepMenu by remember { mutableStateOf(false) }
                             Box {
                                 IconButton(onClick = { showSleepMenu = true }) {
                                     Icon(
                                         imageVector = Icons.Default.Timer ?: Icons.Default.Settings, 
                                         contentDescription = "Sleep Timer",
                                         tint = if (uiState.sleepTimerMinutes > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                     )
                                 }
                                 
                                 DropdownMenu(
                                     expanded = showSleepMenu,
                                     onDismissRequest = { showSleepMenu = false }
                                 ) {
                                     listOf(0, 15, 30, 45, 60).forEach { mins ->
                                         DropdownMenuItem(
                                             text = { Text(if (mins == 0) "Off" else "$mins min") },
                                             onClick = { 
                                                 viewModel.setSleepTimer(mins)
                                                 showSleepMenu = false
                                             },
                                             leadingIcon = if (uiState.sleepTimerMinutes == mins) {
                                                 { Icon(Icons.Default.Check, null) }
                                             } else null
                                         )
                                     }
                                  }
                              }
                              
                          }
                      }
                  }
                 
                 // Chapter indicator (no nav buttons - use swipe or TOC)
                 Box(
                     modifier = Modifier
                         .fillMaxWidth()
                         .padding(horizontal = 16.dp, vertical = 8.dp),
                     contentAlignment = Alignment.Center
                 ) {
                     Text(
                         text = uiState.book?.chapters?.getOrNull(uiState.currentChapterIndex)?.title 
                             ?: "Chapter ${uiState.currentChapterIndex + 1} of ${uiState.book?.chapters?.size ?: 0}",
                         style = MaterialTheme.typography.bodySmall,
                         color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                     )
                 }
             }
        }
        
         // Dialogs and Sheets (Overlay)
         if (uiState.isLoading.not() && uiState.error == null) {
             // Selection Dialog
             if (showSelectionMenu && selectedText != null) {
                  AlertDialog(
                      onDismissRequest = { showSelectionMenu = false },
                      title = { Text("Selected Text") },
                      text = { Text(selectedText!!) },
                      confirmButton = {
                          TextButton(onClick = {
                              viewModel.addHighlight(
                                  uiState.currentChapterIndex,
                                  selectedRange ?: "",
                                  selectedText!!,
                                  color = uiState.smilHighlightColor
                              )
                              showSelectionMenu = false
                              webViewRef?.evaluateJavascript("highlightSelection('${(selectedRange ?: "").escapeForJs()}', '${uiState.smilHighlightColor.escapeForJs()}');", null)
                          }) {
                              Text("Highlight")
                          }
                      },
                      dismissButton = {
                          TextButton(onClick = { showSelectionMenu = false }) {
                              Text("Cancel")
                          }
                      }
                  )
             }
             
             if (showSearch) {
                 SearchDialog(
                     onDismiss = { showSearch = false; viewModel.clearSearch() },
                     onSearch = { query -> viewModel.searchBook(query) },
                     results = uiState.searchResults,
                     isSearching = uiState.isSearching,
                     onResultClick = { result ->
                         showSearch = false
                     }
                 )
             }
             
             if (showSettings) {
                 ModalBottomSheet(
                     onDismissRequest = { showSettings = false },
                     containerColor = MaterialTheme.colorScheme.surface
                 ) {
                      ReaderSettingsSheet(
                          fontSize = uiState.fontSize,
                          currentTheme = uiState.theme,
                          fontFamily = uiState.fontFamily,
                          lineHeight = uiState.lineHeight,
                          margin = uiState.margin,
                          onFontSizeChanged = viewModel::setFontSize,
                          onThemeChanged = viewModel::setTheme,
                          onFontFamilyChanged = viewModel::setFontFamily,
                          onLineHeightChanged = viewModel::setLineHeight,
                          onMarginChanged = viewModel::setMargin,
                          textAlignment = uiState.textAlignment,
                          onTextAlignmentChanged = viewModel::setTextAlignment,
                          paragraphSpacing = uiState.paragraphSpacing,
                          onParagraphSpacingChanged = viewModel::setParagraphSpacing,
                          brightness = uiState.brightness,
                          onBrightnessChanged = viewModel::setBrightness,
                          isVerticalScroll = uiState.isVerticalScroll,
                          onScrollModeChanged = viewModel::setScrollMode,
                          rewindSeconds = uiState.rewindSeconds,
                          forwardSeconds = uiState.forwardSeconds,
                          onRewindSecondsChanged = viewModel::setRewindSeconds,
                          onForwardSecondsChanged = viewModel::setForwardSeconds,
                          smilHighlightColor = uiState.smilHighlightColor,
                          smilUnderlineColor = uiState.smilUnderlineColor,
                          onSmilHighlightColorChanged = viewModel::setSmilHighlightColor,
                          onSmilUnderlineColorChanged = viewModel::setSmilUnderlineColor,
                          isLiveSyncEnabled = uiState.isLiveSyncEnabled,
                          onLiveSyncChanged = viewModel::setLiveSyncEnabled
                      )
                  }
              }
              
              // Equalizer Bottom Sheet
              if (showEqualizerSheet) {
                  EqualizerBottomSheet(
                      currentPreset = uiState.currentEqualizerPreset,
                      onPresetSelected = { preset ->
                          viewModel.setEqualizerPreset(preset)
                      },
                      onDismiss = { showEqualizerSheet = false }
                  )
              }
              
              // Bookmark Dialog
              if (showBookmarkDialog) {
                  androidx.compose.material3.AlertDialog(
                      onDismissRequest = { showBookmarkDialog = false },
                      title = { Text("Add Bookmark") },
                      text = {
                          androidx.compose.material3.TextField(
                              value = bookmarkNote,
                              onValueChange = { bookmarkNote = it },
                              label = { Text("Note (optional)") },
                              singleLine = true
                          )
                      },
                      confirmButton = {
                          TextButton(onClick = {
                              viewModel.addBookmark(bookmarkNote.ifBlank { null })
                              bookmarkNote = ""
                              showBookmarkDialog = false
                          }) {
                              Text("Save")
                          }
                      },
                      dismissButton = {
                          TextButton(onClick = { showBookmarkDialog = false }) {
                              Text("Cancel")
                          }
                      }
                  )
              }
              
              // Bookmarks Bottom Sheet
              if (showBookmarksSheet && bookId.toLongOrNull() != null) {
                  val bookmarks by viewModel.getBookmarks(bookId.toLong()).collectAsState(initial = emptyList())
                  BookmarksBottomSheet(
                      bookmarks = bookmarks,
                      onBookmarkClick = { bookmark ->
                          viewModel.jumpToBookmark(bookmark)
                          showBookmarksSheet = false
                      },
                      onDeleteBookmark = { bookmark ->
                          viewModel.deleteBookmark(bookmark)
                      },
                      onDismiss = { showBookmarksSheet = false }
                  )
              }
              
              // Table of Contents Bottom Sheet
              if (showTocSheet) {
                  ModalBottomSheet(
                      onDismissRequest = { showTocSheet = false },
                      containerColor = MaterialTheme.colorScheme.surface
                  ) {
                      Column(modifier = Modifier.padding(16.dp)) {
                          Text(
                              "Table of Contents",
                              style = MaterialTheme.typography.titleLarge,
                              modifier = Modifier.padding(bottom = 16.dp)
                          )
                          LazyColumn(
                              modifier = Modifier.heightIn(max = 400.dp)
                          ) {
                              val chapters = uiState.book?.chapters ?: emptyList()
                              items(chapters.size) { index ->
                                  val chapter = chapters[index]
                                  val isCurrentChapter = index == uiState.currentChapterIndex
                                  val hasAudio = uiState.book?.smilData?.get(chapter.id)?.parList?.isNotEmpty() == true
                                  ListItem(
                                      headlineContent = {
                                          Text(
                                              text = chapter.title ?: "Chapter ${index + 1}",
                                              style = if (isCurrentChapter) MaterialTheme.typography.bodyLarge.copy(
                                                  fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                                              ) else MaterialTheme.typography.bodyLarge,
                                              color = if (isCurrentChapter) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                          )
                                      },
                                      trailingContent = {
                                          if (hasAudio) {
                                              Icon(
                                                  imageVector = Icons.Filled.VolumeUp,
                                                  contentDescription = "Has Audio",
                                                  modifier = Modifier.size(16.dp),
                                                  tint = MaterialTheme.colorScheme.onSurfaceVariant
                                              )
                                          }
                                      },
                                      modifier = Modifier.clickable {
                                          viewModel.jumpToChapter(index)
                                          showTocSheet = false
                                      },
                                      colors = ListItemDefaults.colors(
                                          containerColor = if (isCurrentChapter) 
                                              MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f) 
                                          else Color.Transparent
                                      )
                                  )
                                  if (index < chapters.size - 1) HorizontalDivider()
                              }
                          }
                      }
                  }
              }
         }
         Spacer(modifier = Modifier.height(32.dp)) // Padding for bottom nav bar
    }
}

private fun injectProgressScript(webView: WebView, state: ReaderUiState) {
    val scrollThreshold = 0.01f // Only report every 1% change
    val verticalVal = state.isVerticalScroll
    val js = """
        (function() {
            var isVertical = $verticalVal;
            var lastReportedProgress = -1;
            
            function reportProgress() {
                var progress = 0;
                if (isVertical) {
                    var scrollHeight = document.documentElement.scrollHeight - window.innerHeight;
                    if (scrollHeight > 0) {
                        progress = window.scrollY / scrollHeight;
                    }
                } else {
                    var scrollWidth = document.documentElement.scrollWidth - window.innerWidth;
                    if (scrollWidth > 0) {
                        progress = window.scrollX / scrollWidth;
                    }
                }
                
                if (Math.abs(progress - lastReportedProgress) >= $scrollThreshold) {
                    lastReportedProgress = progress;
                    Android.onProgressChanged(progress);
                }
            }
            
            window.addEventListener('scroll', reportProgress);
            
            // Initial restoration
            var initialProgress = ${state.chapterProgress};
            if (initialProgress > 0) {
                setTimeout(function() {
                    if (isVertical) {
                        var target = (document.documentElement.scrollHeight - window.innerHeight) * initialProgress;
                        window.scrollTo(0, target);
                    } else {
                        var target = (document.documentElement.scrollWidth - window.innerWidth) * initialProgress;
                        // Align to pages in horizontal mode
                        target = Math.round(target / window.innerWidth) * window.innerWidth;
                        window.scrollTo(target, 0);
                    }
                }, 100);
            }
        })();
    """.trimIndent()
    webView.evaluateJavascript(js, null)
}

private fun injectStyles(webView: WebView, state: ReaderUiState) {
    val marginVal = if (state.margin == 0) "10px" else "${state.margin}rem"
    
    val containerCss = if (state.isVerticalScroll) {
        // Vertical Scroll Mode
        """
        var container = document.getElementById('page-container') || document.body;
        container.style.height = 'auto';
        container.style.width = '100vw';
        container.style.overflowX = 'hidden';
        container.style.overflowY = 'visible';
        container.style.display = 'block';
        container.style.columnWidth = 'auto';
        
        document.documentElement.style.overflowY = 'auto';
        document.body.style.overflowY = 'auto';
        """
    } else {
        // Horizontal Pagination Mode (Optimized CSS Columns on Container)
        """
        var container = document.getElementById('page-container') || document.body;
        container.style.height = '100vh';
        container.style.width = '100vw';
        container.style.display = 'block';
        container.style.columnWidth = '100vw';
        container.style.columnGap = '0px';
        container.style.columnFill = 'auto';
        container.style.webkitColumnFill = 'auto';
        container.style.overflowX = 'auto';
        container.style.overflowY = 'hidden';
        
        document.documentElement.style.overflow = 'hidden';
        document.body.style.overflow = 'hidden';
        """
    }

    // Paragraph Spacing CSS
    val paragraphSpacingCss = if (state.paragraphSpacing != 1.0f) {
        // Default is usually 1em or so. We scale it.
        "p { margin-bottom: ${state.paragraphSpacing}em !important; }"
    } else ""
    
    // Brightness Filter
    val brightnessFilter = if (state.brightness >= 0) {
        "html { filter: brightness(${state.brightness}); background-color: ${state.theme.backgroundColor} !important; } body { background-color: transparent !important; }"
    } else {
        "html { filter: none; } body { background-color: ${state.theme.backgroundColor} !important; }"
    }

    val js = """
        $containerCss
        var styleTag = document.getElementById('reader-style');
        if (!styleTag) {
            styleTag = document.createElement('style');
            styleTag.id = 'reader-style';
            document.head.appendChild(styleTag);
        }
        styleTag.innerHTML = `
            * {
                box-sizing: border-box !important;
                -webkit-tap-highlight-color: transparent !important;
            }
            #page-container {
                font-size: ${state.fontSize}% !important;
                color: ${state.theme.textColor} !important;
                line-height: ${state.lineHeight} !important;
                margin: 0 !important;
                padding: 40px $marginVal !important;
                font-family: '${state.fontFamily}', serif !important;
                text-align: ${state.textAlignment.lowercase()} !important;
                column-fill: auto !important;
                -webkit-hyphens: auto;
                hyphens: auto;
                /* Avoid content leaking outside of viewport */
                overflow-wrap: break-word !important;
            }
            img, svg, video, table {
                max-width: 100% !important;
                /* Precise height scaling to prevent page overflows */
                ${if (!state.isVerticalScroll) "max-height: calc(100vh - 100px - (2 * $marginVal)) !important;" else ""}
                height: auto !important;
                break-inside: avoid !important;
                -webkit-column-break-inside: avoid !important;
                margin: 1em auto !important;
            }
            h1, h2, h3, h4, h5, h6 {
                break-after: avoid !important;
                -webkit-column-break-after: avoid !important;
            }
            p, blockquote {
                orphans: 2;
                widows: 2;
                break-inside: auto !important;
                -webkit-column-break-inside: auto !important;
            }
            p, div, span, h1, h2, h3, h4, h5, h6, li, td, th, a, em, strong, b, i, blockquote {
                color: inherit !important;
            }
            $paragraphSpacingCss
            $brightnessFilter
            .smil-active { 
                background: ${state.smilHighlightColor} !important;
                color: #000000 !important; 
                text-decoration: underline 3px ${state.smilUnderlineColor} !important;
                text-underline-offset: 4px !important;
                border-radius: 4px;
                padding: 1px 2px;
            }
        `;
    """.trimIndent()
    webView.evaluateJavascript(js, null)
}

private fun injectSelectionScript(webView: WebView) {
    val js = """
        document.addEventListener('mouseup', function() {
            var selection = window.getSelection();
            if (selection.toString().length > 0) {
                 var range = selection.getRangeAt(0);
                 // Simple serialization: we just use the text content plus a dummy range ID for now.
                 // In a real app we'd map this to a DOM path.
                 Android.onSelection(selection.toString(), "range_placeholder");
            }
        });
        
        
        var currentActiveId = null;
        var smilDebugDone = false;
        
        function applySmilHighlight(id) {
            console.log('SMIL highlight: ' + id);
            
            // Remove previous highlight
            if (currentActiveId) {
                 var oldEl = document.getElementById(currentActiveId);
                 if (!oldEl) oldEl = document.querySelector('[data-smil-id="' + currentActiveId + '"]');
                 if (!oldEl) oldEl = document.querySelector('.smil-active');
                 if (oldEl) oldEl.classList.remove('smil-active');
            }
            
            // Strategy 1: direct getElementById
            var el = document.getElementById(id);
            
            // Strategy 2: data-id attribute
            if (!el) el = document.querySelector('[data-id="' + id + '"]');
            
            // Strategy 3: name attribute
            if (!el) el = document.querySelector('[name="' + id + '"]');
            
            // Strategy 4: epub:type or data-smil-id
            if (!el) el = document.querySelector('[epub\\:type="' + id + '"]');
            if (!el) el = document.querySelector('[data-smil-id="' + id + '"]');
            
            // Strategy 5: partial ID match (e.g. 'para1' matches 'word_para1_3')
            if (!el) {
                var allEls = document.querySelectorAll('[id*="' + id + '"]');
                if (allEls.length > 0) el = allEls[0];
            }
            
            // Strategy 6: CSS class with the id name
            if (!el) el = document.querySelector('.' + id);
            
            if (el) {
                el.classList.add('smil-active');
                el.scrollIntoView({behavior: 'smooth', block: 'center'});
                currentActiveId = id;
                console.log('SMIL highlighted: ' + id + ' tag=' + el.tagName);
            } else {
                // Debug: log available IDs on first miss
                if (!smilDebugDone) {
                    smilDebugDone = true;
                    var ids = [];
                    var allElements = document.querySelectorAll('[id]');
                    allElements.forEach(function(e) { ids.push(e.id); });
                    console.warn('SMIL: element "' + id + '" not found. Available IDs (' + ids.length + '): ' + ids.slice(0, 20).join(', '));
                    // Also log elements with data-id
                    var dataIds = [];
                    document.querySelectorAll('[data-id]').forEach(function(e) { dataIds.push(e.getAttribute('data-id')); });
                    if (dataIds.length > 0) console.warn('SMIL: data-id attrs: ' + dataIds.slice(0, 20).join(', '));
                } else {
                    console.warn('SMIL element not found: ' + id);
                }
            }
        }
        
        function highlightSelection(rangeId, color) {
             var selection = window.getSelection();
             if (selection.rangeCount > 0) {
                 var range = selection.getRangeAt(0);
                 var span = document.createElement('span');
                 span.style.backgroundColor = color;
                 try {
                     range.surroundContents(span);
                     selection.removeAllRanges();
                 } catch(e) {
                     console.log(e);
                 }
             }
        }
    """
    webView.evaluateJavascript(js, null)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchDialog(
    onDismiss: () -> Unit,
    onSearch: (String) -> Unit,
    results: List<SearchResult>,
    isSearching: Boolean,
    onResultClick: (SearchResult) -> Unit
) {
    var query by remember { mutableStateOf("") }
    val focusManager = LocalFocusManager.current

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Search in Book") },
        text = {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = { 
                        query = it
                        if (it.length >= 3) onSearch(it)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Search...") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = {
                            if (query.length >= 3) onSearch(query)
                            focusManager.clearFocus()
                        }
                    ),
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Default.Close, "Clear")
                            }
                        }
                    }
                )
                
                Spacer(modifier = Modifier.height(16.dp))
                
                if (isSearching) {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.CenterHorizontally))
                } else {
                    LazyColumn(
                        modifier = Modifier.heightIn(max = 300.dp)
                    ) {
                        items(results) { result ->
                            ListItem(
                                headlineContent = { Text("Chapter ${result.chapterIndex + 1}") },
                                supportingContent = { 
                                    Text(
                                        result.previewText, 
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    ) 
                                },
                                modifier = Modifier.clickable { onResultClick(result) }
                            )
                            HorizontalDivider()
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReaderSettingsSheet(
    fontSize: Int,
    currentTheme: ReaderTheme,
    fontFamily: String,
    lineHeight: Float,
    margin: Int,
    textAlignment: String,
    paragraphSpacing: Float,
    brightness: Float,
    onFontSizeChanged: (Int) -> Unit,
    onThemeChanged: (ReaderTheme) -> Unit,
    onFontFamilyChanged: (String) -> Unit,
    onLineHeightChanged: (Float) -> Unit,
    onMarginChanged: (Int) -> Unit,
    onTextAlignmentChanged: (String) -> Unit,
    onParagraphSpacingChanged: (Float) -> Unit,
    onBrightnessChanged: (Float) -> Unit,
    isVerticalScroll: Boolean,
    onScrollModeChanged: (Boolean) -> Unit,
    rewindSeconds: Int,
    forwardSeconds: Int,
    onRewindSecondsChanged: (Int) -> Unit,
    onForwardSecondsChanged: (Int) -> Unit,
    smilHighlightColor: String,
    smilUnderlineColor: String,
    onSmilHighlightColorChanged: (String) -> Unit,
    onSmilUnderlineColorChanged: (String) -> Unit,
    isLiveSyncEnabled: Boolean,
    onLiveSyncChanged: (Boolean) -> Unit
) {
    Column(
        modifier = Modifier
            .padding(16.dp)
            .fillMaxWidth()
            .verticalScroll(androidx.compose.foundation.rememberScrollState())
    ) {
        Text("Appearance", style = MaterialTheme.typography.titleLarge)
        Spacer(modifier = Modifier.height(24.dp))
        
        // Theme
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ReaderTheme.entries.forEach { theme ->
                FilterChip(
                    selected = currentTheme == theme,
                    onClick = { onThemeChanged(theme) },
                    label = { Text(theme.name) }
                )
            }
        }
        
        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
        
        // Brightness
        Text("Brightness", style = MaterialTheme.typography.titleMedium)
        val isAuto = brightness < 0
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (isAuto) "System" else "${(brightness * 100).toInt()}%")
            Spacer(Modifier.weight(1f))
            Switch(
                checked = isAuto,
                onCheckedChange = { 
                     if (it) onBrightnessChanged(-1.0f) 
                     else onBrightnessChanged(0.5f)
                }
            )
        }
        if (!isAuto) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = { onBrightnessChanged((Math.round((brightness - 0.1f) * 10f) / 10f).coerceAtLeast(0.0f)) },
                    enabled = brightness > 0.0f
                ) {
                    Icon(Icons.Default.Remove, "Decrease brightness")
                }
                Slider(
                    value = brightness,
                    onValueChange = { onBrightnessChanged(it) },
                    valueRange = 0.0f..1.0f,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = { onBrightnessChanged((Math.round((brightness + 0.1f) * 10f) / 10f).coerceAtMost(1.0f)) },
                    enabled = brightness < 1.0f
                ) {
                    Icon(Icons.Default.Add, "Increase brightness")
                }
            }
        }
        
        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

        // Font Size
        Text("Font Size: $fontSize%", style = MaterialTheme.typography.bodyMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                onClick = { onFontSizeChanged(fontSize - 10) },
                enabled = fontSize > 50
            ) {
                Icon(Icons.Default.Remove, "Decrease font size")
            }
            Slider(
                value = fontSize.toFloat(),
                onValueChange = { onFontSizeChanged(it.toInt()) },
                valueRange = 50f..200f,
                steps = 14,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = { onFontSizeChanged(fontSize + 10) },
                enabled = fontSize < 200
            ) {
                Icon(Icons.Default.Add, "Increase font size")
            }
        }
        
        // Font Family
        Text("Font: $fontFamily", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Serif", "Sans-Serif", "Monospace").forEach { font ->
                FilterChip(
                    selected = fontFamily.equals(font, ignoreCase = true),
                    onClick = { onFontFamilyChanged(font) },
                    label = { Text(font) }
                )
            }
        }
        
        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
        
        // Formatting
        Text("Formatting", style = MaterialTheme.typography.titleMedium)
        
        Text("Alignment", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("LEFT", "JUSTIFY", "CENTER").forEach { align ->
                FilterChip(
                    selected = textAlignment == align,
                    onClick = { onTextAlignmentChanged(align) },
                    label = { Text(align.substring(0, 1) + align.substring(1).lowercase()) }
                )
            }
        }

        Text("Line Height: ${String.format("%.1f", lineHeight)}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                onClick = { onLineHeightChanged((Math.round((lineHeight - 0.1f) * 10f) / 10f).coerceAtLeast(1.0f)) },
                enabled = lineHeight > 1.0f
            ) {
                Icon(Icons.Default.Remove, "Decrease line height")
            }
            Slider(
                value = lineHeight,
                onValueChange = { onLineHeightChanged(it) },
                valueRange = 1.0f..2.5f,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = { onLineHeightChanged((Math.round((lineHeight + 0.1f) * 10f) / 10f).coerceAtMost(2.5f)) },
                enabled = lineHeight < 2.5f
            ) {
                Icon(Icons.Default.Add, "Increase line height")
            }
        }
        
        Text("Paragraph Spacing: ${String.format("%.1f", paragraphSpacing)}", style = MaterialTheme.typography.bodyMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                onClick = { onParagraphSpacingChanged((Math.round((paragraphSpacing - 0.1f) * 10f) / 10f).coerceAtLeast(0.0f)) },
                enabled = paragraphSpacing > 0.0f
            ) {
                Icon(Icons.Default.Remove, "Decrease paragraph spacing")
            }
            Slider(
                value = paragraphSpacing,
                onValueChange = { onParagraphSpacingChanged(it) },
                valueRange = 0.0f..2.0f,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = { onParagraphSpacingChanged((Math.round((paragraphSpacing + 0.1f) * 10f) / 10f).coerceAtMost(2.0f)) },
                enabled = paragraphSpacing < 2.0f
            ) {
                Icon(Icons.Default.Add, "Increase paragraph spacing")
            }
        }
        
        Text("Margin: $margin", style = MaterialTheme.typography.bodyMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                onClick = { onMarginChanged((margin - 1).coerceAtLeast(0)) },
                enabled = margin > 0
            ) {
                Icon(Icons.Default.Remove, "Decrease margins")
            }
            Slider(
                value = margin.toFloat(),
                onValueChange = { onMarginChanged(it.toInt()) },
                valueRange = 0f..10f,
                steps = 9,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = { onMarginChanged((margin + 1).coerceAtMost(10)) },
                enabled = margin < 10
            ) {
                Icon(Icons.Default.Add, "Increase margins")
            }
        }
        
        Spacer(modifier = Modifier.height(24.dp))
        
        // Scroll Mode Toggle
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Scroll Mode", style = MaterialTheme.typography.titleMedium)
            
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (isVerticalScroll) "Vertical" else "Pagination")
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = isVerticalScroll,
                    onCheckedChange = { onScrollModeChanged(it) }
                )
            }
        }
        
        Spacer(modifier = Modifier.height(32.dp)) 

        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
        
        // Audio Settings
        Text("Audio Settings", style = MaterialTheme.typography.titleMedium)
        
        Text("Rewind Duration: ${rewindSeconds}s", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(5, 10, 15, 30).forEach { seconds ->
                FilterChip(
                    selected = rewindSeconds == seconds,
                    onClick = { onRewindSecondsChanged(seconds) },
                    label = { Text("${seconds}s") }
                )
            }
        }

        Text("Forward Duration: ${forwardSeconds}s", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(10, 15, 30, 60).forEach { seconds ->
                FilterChip(
                    selected = forwardSeconds == seconds,
                    onClick = { onForwardSecondsChanged(seconds) },
                    label = { Text("${seconds}s") }
                )
            }
        }
        
        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

        // ReadAloud Colors
        Text("ReadAloud Style", style = MaterialTheme.typography.titleMedium)
        
        val presetColors = listOf(
            "#FFF176", "#FFD54F", "#FFB74D", "#FF8A65", 
            "#AED581", "#81C784", "#4DB6AC", "#4FC3F7",
            "#BA68C8", "#F06292", "#E57373", "#FF6D00"
        )

        Text("Highlight Color", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
        androidx.compose.foundation.layout.FlowRow(
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            presetColors.forEach { color ->
                val isSelected = smilHighlightColor.equals(color, ignoreCase = true)
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(androidx.compose.foundation.shape.CircleShape)
                        .background(Color(android.graphics.Color.parseColor(color)))
                        .clickable { onSmilHighlightColorChanged(color) }
                        .border(
                            width = if (isSelected) 2.dp else 0.dp,
                            color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent,
                            shape = androidx.compose.foundation.shape.CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (isSelected) {
                        Icon(
                            Icons.Default.Check, 
                            null, 
                            modifier = Modifier.size(16.dp),
                            tint = if (color.lowercase() == "#fff176") Color.Black else Color.White
                        )
                    }
                }
            }
        }

        Text("Underline Color", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
        androidx.compose.foundation.layout.FlowRow(
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            presetColors.forEach { color ->
                val isSelected = smilUnderlineColor.equals(color, ignoreCase = true)
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(androidx.compose.foundation.shape.CircleShape)
                        .background(Color(android.graphics.Color.parseColor(color)))
                        .clickable { onSmilUnderlineColorChanged(color) }
                        .border(
                            width = if (isSelected) 2.dp else 0.dp,
                            color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent,
                            shape = androidx.compose.foundation.shape.CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (isSelected) {
                        Icon(
                            Icons.Default.Check, 
                            null, 
                            modifier = Modifier.size(16.dp),
                            tint = if (color.lowercase() == "#fff176") Color.Black else Color.White
                        )
                    }
                }
            }
        }
        
        Spacer(modifier = Modifier.height(32.dp)) // Padding for bottom nav bar
    }
}
