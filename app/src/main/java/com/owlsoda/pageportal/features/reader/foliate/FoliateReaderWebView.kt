package com.owlsoda.pageportal.features.reader.foliate

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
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
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipFile

/**
 * Wraps [WebViewAssetLoader.AssetsPathHandler] to guarantee strict MIME types for ES Modules
 * (`application/javascript` for `.js`/`.mjs`) and CORS headers across all Android WebView builds.
 */
internal class MimeFixingAssetsPathHandler(
    private val delegate: WebViewAssetLoader.PathHandler
) : WebViewAssetLoader.PathHandler {

    override fun handle(path: String): WebResourceResponse? {
        val original = delegate.handle(path) ?: return null
        val fixedMime = guessAssetMimeType(path) ?: original.mimeType
        val headers = LinkedHashMap<String, String>().apply {
            original.responseHeaders?.let { putAll(it) }
            put("Access-Control-Allow-Origin", "*")
        }
        return WebResourceResponse(
            fixedMime,
            original.encoding ?: "UTF-8",
            original.statusCode.takeIf { it in 100..599 } ?: 200,
            original.reasonPhrase ?: "OK",
            headers,
            original.data
        )
    }

    companion object {
        internal fun guessAssetMimeType(path: String): String? {
            val lower = path.substringBefore('?').lowercase()
            return when {
                lower.endsWith(".js") || lower.endsWith(".mjs") -> "application/javascript"
                lower.endsWith(".html") || lower.endsWith(".htm") -> "text/html"
                lower.endsWith(".xhtml") -> "application/xhtml+xml"
                lower.endsWith(".css") -> "text/css"
                lower.endsWith(".json") -> "application/json"
                lower.endsWith(".svg") -> "image/svg+xml"
                lower.endsWith(".xml") || lower.endsWith(".opf") || lower.endsWith(".ncx") || lower.endsWith(".smil") ->
                    "application/xml"
                lower.endsWith(".png") -> "image/png"
                lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
                lower.endsWith(".webp") -> "image/webp"
                lower.endsWith(".gif") -> "image/gif"
                lower.endsWith(".woff2") -> "font/woff2"
                lower.endsWith(".woff") -> "font/woff"
                lower.endsWith(".ttf") -> "font/ttf"
                lower.endsWith(".otf") -> "font/otf"
                else -> null
            }
        }
    }
}

/**
 * [WebViewAssetLoader.PathHandler] that serves a local EPUB / ReadAloud archive to `foliate-js`
 * over `https://appassets.androidplatform.net/book/` with ZERO full-file memory allocation:
 *
 * - `manifest.json` -> returns a lightweight JSON index of `{ "entries": { "<path>": <size> } }`
 * - `entry/<path>` -> streams ONLY the requested entry directly out of the `.epub` ZIP
 * - `book.epub` -> streams the full archive (legacy fallback)
 */
class BookFilePathHandler(
    private val bookFileProvider: () -> File?
) : WebViewAssetLoader.PathHandler {

    private val json = Json { encodeDefaults = true }

    override fun handle(path: String): WebResourceResponse? {
        val file = bookFileProvider() ?: return null
        if (!file.exists() || !file.canRead()) return null
        val cleanPath = path.trimStart('/').substringBefore('?')

        return when {
            cleanPath == "manifest.json" -> serveEntryManifest(file)
            cleanPath.startsWith("entry/") -> serveZipEntry(file, cleanPath.removePrefix("entry/"))
            else -> serveWholeFile(file)
        }
    }

    private fun serveEntryManifest(file: File): WebResourceResponse? {
        return try {
            val entries = LinkedHashMap<String, Long>()
            ZipFile(file).use { zip ->
                val enum = zip.entries()
                while (enum.hasMoreElements()) {
                    val e = enum.nextElement()
                    if (!e.isDirectory) {
                        entries[e.name] = e.size.coerceAtLeast(0L)
                    }
                }
            }
            val payload = json.encodeToString(mapOf("entries" to entries))
            val bytes = payload.toByteArray(Charsets.UTF_8)
            WebResourceResponse(
                "application/json",
                "UTF-8",
                200,
                "OK",
                mapOf(
                    "Access-Control-Allow-Origin" to "*",
                    "Content-Length" to bytes.size.toString(),
                    "Cache-Control" to "no-store"
                ),
                ByteArrayInputStream(bytes)
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read EPUB ZIP manifest: ${file.absolutePath}", e)
            null
        }
    }

    private fun serveZipEntry(file: File, encodedEntryPath: String): WebResourceResponse? {
        val decodedPath = runCatching {
            URLDecoder.decode(encodedEntryPath, "UTF-8")
        }.getOrDefault(encodedEntryPath).trimStart('/')

        return try {
            val zip = ZipFile(file)
            val entry = zip.getEntry(decodedPath)
                ?: zip.getEntry(encodedEntryPath.trimStart('/'))
                ?: run {
                    zip.close()
                    return WebResourceResponse(
                        "text/plain",
                        "UTF-8",
                        404,
                        "Not Found",
                        mapOf("Access-Control-Allow-Origin" to "*"),
                        ByteArrayInputStream(ByteArray(0))
                    )
                }

            val rawStream = zip.getInputStream(entry)
            val closingStream: InputStream = object : FilterInputStream(rawStream) {
                override fun close() {
                    try {
                        super.close()
                    } finally {
                        runCatching { zip.close() }
                    }
                }
            }
            val mime = MimeFixingAssetsPathHandler.guessAssetMimeType(entry.name)
                ?: "application/octet-stream"
            val headers = buildMap {
                put("Access-Control-Allow-Origin", "*")
                if (entry.size >= 0L) put("Content-Length", entry.size.toString())
            }
            WebResourceResponse(
                mime,
                if (mime.startsWith("text/") || mime.contains("xml") || mime.contains("json")) "UTF-8" else null,
                200,
                "OK",
                headers,
                closingStream
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to serve EPUB entry '$decodedPath'", e)
            null
        }
    }

    private fun serveWholeFile(file: File): WebResourceResponse? {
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
        const val BOOK_MANIFEST_URL = "https://appassets.androidplatform.net/book/manifest.json"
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

    fun openBook(bookUrl: String = BookFilePathHandler.BOOK_MANIFEST_URL, initialTarget: String? = null) {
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
 * Embedded `foliate-js` WebView composable backed by [WebViewAssetLoader] with on-demand ZIP entry
 * streaming (preventing OOM white screens on huge ReadAlouds) and live foldable hinge-aware layout.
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

    LaunchedEffect(styleConfig) {
        controller.applyStyle(styleConfig)
    }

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
                        bookUrl = BookFilePathHandler.BOOK_MANIFEST_URL,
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
                .addPathHandler(
                    "/assets/",
                    MimeFixingAssetsPathHandler(WebViewAssetLoader.AssetsPathHandler(context))
                )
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

                    override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        error: WebResourceError?
                    ) {
                        if (request?.isForMainFrame == true) {
                            val desc = error?.description?.toString() ?: "Failed to load reader engine"
                            mainHandler.post { onErrorRef.value(desc) }
                        }
                    }
                }

                controller.attach(this)
                loadUrl(BookFilePathHandler.READER_INDEX_URL)
            }
        }
    )
}
