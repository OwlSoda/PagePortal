package com.owlsoda.pageportal.features.reader.foliate

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader
import com.owlsoda.pageportal.ui.adaptive.LocalFoldableState
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.CopyOnWriteArrayList

/**
 * [WebViewAssetLoader.PathHandler] that streams a local EPUB / ReadAloud archive directly to
 * `foliate-js` over `https://appassets.androidplatform.net/book/book.epub` with zero file-URI hacks.
 */
class BookFilePathHandler(
    private val bookFileProvider: () -> File?
) : WebViewAssetLoader.PathHandler {

    override fun handle(path: String): WebResourceResponse? {
        val file = bookFileProvider() ?: return null
        if (!file.exists() || !file.canRead()) return null
        return try {
            val stream = FileInputStream(file)
            val headers = mapOf(
                "Access-Control-Allow-Origin" to "*",
                "Content-Length" to file.length().toString(),
                "Cache-Control" to "no-store"
            )
            WebResourceResponse(
                "application/epub+zip",
                null,
                200,
                "OK",
                headers,
                stream
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to serve local EPUB file: ${file.absolutePath}", e)
            null
        }
    }

    companion object {
        private const val TAG = "BookFilePathHandler"
        const val BOOK_ASSET_URL = "https://appassets.androidplatform.net/book/book.epub"
        const val READER_INDEX_URL = "https://appassets.androidplatform.net/assets/reader/index.html"
    }
}

/**
 * Thread-safe command bridge to the `window.PagePortalReader` JS API inside [FoliateReaderWebView].
 * Queues commands emitted before `onEngineReady` fires so initial `openBook` / `applyStyle` calls never race.
 */
@Stable
class FoliateReaderController {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val pendingScripts = CopyOnWriteArrayList<String>()

    @Volatile
    private var webView: WebView? = null

    @Volatile
    private var engineReady: Boolean = false

    internal fun attach(view: WebView) {
        webView = view
    }

    internal fun detach() {
        engineReady = false
        webView = null
        pendingScripts.clear()
    }

    internal fun markEngineReady() {
        engineReady = true
        val queued = pendingScripts.toList()
        pendingScripts.clear()
        queued.forEach { evaluateJs(it) }
    }

    fun openBook(bookUrl: String = BookFilePathHandler.BOOK_ASSET_URL, initialTarget: String? = null) {
        val urlArg = json.encodeToString(bookUrl)
        val targetArg = if (initialTarget.isNullOrBlank()) "null" else json.encodeToString(initialTarget)
        dispatch("window.PagePortalReader && window.PagePortalReader.openBook($urlArg, $targetArg);")
    }

    fun applyStyle(config: FoliateStyleConfig) {
        val payload = json.encodeToString(config)
        dispatch("window.PagePortalReader && window.PagePortalReader.applyStyle(${json.encodeToString(payload)});")
    }

    fun setFoldableLayout(maxColumnCount: Int, hingeGapPx: Int) {
        dispatch("window.PagePortalReader && window.PagePortalReader.setFoldableLayout($maxColumnCount, $hingeGapPx);")
    }

    fun nextPage() {
        dispatch("window.PagePortalReader && window.PagePortalReader.nextPage();")
    }

    fun prevPage() {
        dispatch("window.PagePortalReader && window.PagePortalReader.prevPage();")
    }

    fun goTo(target: String) {
        if (target.isBlank()) return
        dispatch("window.PagePortalReader && window.PagePortalReader.goTo(${json.encodeToString(target)});")
    }

    fun goToFraction(fraction: Double) {
        val clamped = fraction.coerceIn(0.0, 1.0)
        dispatch("window.PagePortalReader && window.PagePortalReader.goToFraction($clamped);")
    }

    fun highlightSpan(href: String, fragmentId: String, autoTurnPage: Boolean = true) {
        if (fragmentId.isBlank()) return
        dispatch(
            "window.PagePortalReader && window.PagePortalReader.highlightSpan(" +
                "${json.encodeToString(href)}, ${json.encodeToString(fragmentId)}, $autoTurnPage);"
        )
    }

    fun clearHighlight() {
        dispatch("window.PagePortalReader && window.PagePortalReader.clearHighlight();")
    }

    fun searchBook(query: String) {
        dispatch("window.PagePortalReader && window.PagePortalReader.searchBook(${json.encodeToString(query)});")
    }

    private fun dispatch(script: String) {
        if (!engineReady || webView == null) {
            pendingScripts.add(script)
            return
        }
        evaluateJs(script)
    }

    private fun evaluateJs(script: String) {
        mainHandler.post {
            webView?.evaluateJavascript(script, null)
        }
    }
}

/**
 * Embedded `foliate-js` WebView composable backed by [WebViewAssetLoader] with live foldable
 * hinge-aware layout synchronization (`BookPosture`, `FlatUnfolded`, `TabletopPosture`).
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun FoliateReaderWebView(
    bookFile: File,
    initialTarget: String?,
    styleConfig: FoliateStyleConfig,
    controller: FoliateReaderController,
    onBookReady: (FoliateBookReadyEvent) -> Unit,
    onRelocate: (FoliateRelocationEvent) -> Unit,
    onTapZone: (String) -> Unit,
    onSpanTapped: (FoliateSpanTapEvent) -> Unit,
    onSearchResults: (List<FoliateSearchMatch>) -> Unit,
    onTextSelected: (FoliateSelectionEvent) -> Unit,
    onError: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val json = remember { Json { ignoreUnknownKeys = true } }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val foldableState = LocalFoldableState.current
    val density = LocalDensity.current.density

    val bookFileRef = rememberUpdatedState(bookFile)
    val initialTargetRef = rememberUpdatedState(initialTarget)
    val styleConfigRef = rememberUpdatedState(styleConfig)
    val onBookReadyRef = rememberUpdatedState(onBookReady)
    val onRelocateRef = rememberUpdatedState(onRelocate)
    val onTapZoneRef = rememberUpdatedState(onTapZone)
    val onSpanTappedRef = rememberUpdatedState(onSpanTapped)
    val onSearchResultsRef = rememberUpdatedState(onSearchResults)
    val onTextSelectedRef = rememberUpdatedState(onTextSelected)
    val onErrorRef = rememberUpdatedState(onError)

    // Reactively update typography & theme whenever preferences change
    LaunchedEffect(styleConfig) {
        controller.applyStyle(styleConfig)
    }

    // Reactively update 2-page spread & hinge gutter on fold/unfold without reloading the EPUB
    val layoutMetrics = remember(foldableState, density, styleConfig.flow) {
        deriveFoliateLayout(
            foldableState = foldableState,
            density = density,
            forceSingleColumn = styleConfig.flow == "scrolled"
        )
    }
    LaunchedEffect(layoutMetrics) {
        controller.setFoldableLayout(layoutMetrics.maxColumnCount, layoutMetrics.hingeGapPx)
    }

    val bridge = remember(controller) {
        object {
            @JavascriptInterface
            fun onEngineReady() {
                mainHandler.post {
                    controller.markEngineReady()
                    controller.applyStyle(styleConfigRef.value)
                    controller.openBook(
                        bookUrl = BookFilePathHandler.BOOK_ASSET_URL,
                        initialTarget = initialTargetRef.value
                    )
                }
            }

            @JavascriptInterface
            fun onBookReady(payloadJson: String) {
                val parsed = runCatching {
                    json.decodeFromString<FoliateBookReadyEvent>(payloadJson)
                }.getOrNull() ?: return
                mainHandler.post { onBookReadyRef.value(parsed) }
            }

            @JavascriptInterface
            fun onRelocate(payloadJson: String) {
                val parsed = runCatching {
                    json.decodeFromString<FoliateRelocationEvent>(payloadJson)
                }.getOrNull() ?: return
                mainHandler.post { onRelocateRef.value(parsed) }
            }

            @JavascriptInterface
            fun onTapZone(zone: String) {
                mainHandler.post { onTapZoneRef.value(zone) }
            }

            @JavascriptInterface
            fun onSpanTapped(payloadJson: String) {
                val parsed = runCatching {
                    json.decodeFromString<FoliateSpanTapEvent>(payloadJson)
                }.getOrNull() ?: return
                mainHandler.post { onSpanTappedRef.value(parsed) }
            }

            @JavascriptInterface
            fun onSearchResults(payloadJson: String) {
                val parsed = runCatching {
                    json.decodeFromString<List<FoliateSearchMatch>>(payloadJson)
                }.getOrDefault(emptyList())
                mainHandler.post { onSearchResultsRef.value(parsed) }
            }

            @JavascriptInterface
            fun onTextSelected(payloadJson: String) {
                val parsed = runCatching {
                    json.decodeFromString<FoliateSelectionEvent>(payloadJson)
                }.getOrNull() ?: return
                mainHandler.post { onTextSelectedRef.value(parsed) }
            }

            @JavascriptInterface
            fun onError(message: String) {
                mainHandler.post { onErrorRef.value(message) }
            }
        }
    }

    DisposableEffect(controller) {
        onDispose {
            controller.detach()
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { context ->
            val assetLoader = WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
                .addPathHandler("/book/", BookFilePathHandler { bookFileRef.value })
                .build()

            WebView(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    allowFileAccess = false
                    allowContentAccess = false
                    cacheMode = WebSettings.LOAD_NO_CACHE
                    mediaPlaybackRequiresUserGesture = false
                    builtInZoomControls = false
                    displayZoomControls = false
                }
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                setBackgroundColor(android.graphics.Color.TRANSPARENT)

                addJavascriptInterface(bridge, "PagePortalNative")

                webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                        if (consoleMessage != null && consoleMessage.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                            Log.e(
                                "FoliateWebView",
                                "${consoleMessage.message()} (${consoleMessage.sourceId()}:${consoleMessage.lineNumber()})"
                            )
                        }
                        return true
                    }
                }

                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView,
                        request: WebResourceRequest
                    ): WebResourceResponse? = assetLoader.shouldInterceptRequest(request.url)
                }

                controller.attach(this)
                loadUrl(BookFilePathHandler.READER_INDEX_URL)
            }
        }
    )
}
