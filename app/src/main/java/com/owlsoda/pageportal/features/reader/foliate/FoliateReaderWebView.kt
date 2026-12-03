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
import com.owlsoda.pageportal.util.LogManager
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipFile

@Serializable
data class EpubManifestResponse(
    val entries: Map<String, Long>
)

/**
 * Wraps [WebViewAssetLoader.AssetsPathHandler] to guarantee strict MIME types for ES Modules
 * (`application/javascript` for `.js`/`.mjs`), proper 404 responses for missing assets, and CORS headers.
 */
internal class MimeFixingAssetsPathHandler(
    private val delegate: WebViewAssetLoader.PathHandler
) : WebViewAssetLoader.PathHandler {

    override fun handle(path: String): WebResourceResponse? {
        val original = delegate.handle(path) ?: return null
        val headers = LinkedHashMap<String, String>().apply {
            original.responseHeaders?.let { putAll(it) }
            put("Access-Control-Allow-Origin", "*")
        }
        // AssetsPathHandler returns WebResourceResponse(null, null, null) for missing files
        if (original.data == null) {
            return WebResourceResponse(
                "text/plain",
                "UTF-8",
                404,
                "Not Found",
                headers,
                ByteArrayInputStream(ByteArray(0))
            )
        }
        val fixedMime = guessAssetMimeType(path) ?: original.mimeType ?: "application/octet-stream"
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
 * - `entry/<path>` -> serves ONLY the requested entry directly out of the `.epub` ZIP
 * - `book.epub` -> streams the full archive (legacy fallback)
 */
class BookFilePathHandler(
    private val bookFileProvider: () -> File?
) : WebViewAssetLoader.PathHandler {

    private val json = Json { encodeDefaults = true }

    override fun handle(path: String): WebResourceResponse? {
        val file = bookFileProvider() ?: return null
        if (!file.exists() || !file.canRead()) {
            LogManager.log("FoliateReader", "BookFilePathHandler: file unreadable (${file.absolutePath})")
            return null
        }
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
            LogManager.log("FoliateReader", "Serving EPUB manifest: ${file.name} (${entries.size} entries, ${file.length()} bytes)")
            val payload = json.encodeToString(EpubManifestResponse(entries))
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
            LogManager.log("FoliateReader", "ERROR reading EPUB manifest (${file.name}): ${e.message}")
            null
        }
    }

    private fun serveZipEntry(file: File, encodedEntryPath: String): WebResourceResponse? {
        val rawCandidate = encodedEntryPath.trimStart('/')
        val decodedPath = runCatching {
            URLDecoder.decode(rawCandidate, "UTF-8")
        }.getOrDefault(rawCandidate).trimStart('/')

        return try {
            val zip = ZipFile(file)
            val entry = findZipEntry(zip, decodedPath, rawCandidate)
            if (entry == null) {
                zip.close()
                LogManager.log("FoliateReader", "ZIP entry 404: '$decodedPath' in ${file.name}")
                return WebResourceResponse(
                    "text/plain",
                    "UTF-8",
                    404,
                    "Not Found",
                    mapOf("Access-Control-Allow-Origin" to "*"),
                    ByteArrayInputStream(ByteArray(0))
                )
            }

            val mime = MimeFixingAssetsPathHandler.guessAssetMimeType(entry.name)
                ?: "application/octet-stream"
            val encoding = if (mime.startsWith("text/") || mime.contains("xml") || mime.contains("json")) {
                "UTF-8"
            } else {
                null
            }

            // For normal chapter/CSS/image/font entries (<= 8MB), buffer into memory and close ZipFile
            // immediately so cancelled WebView requests never leak FDs or hit closed-stream races.
            if (entry.size in 0L..MAX_IN_MEMORY_ENTRY_BYTES) {
                val bytes = zip.use { z -> z.getInputStream(entry).use { it.readBytes() } }
                val headers = mapOf(
                    "Access-Control-Allow-Origin" to "*",
                    "Content-Length" to bytes.size.toString()
                )
                return WebResourceResponse(
                    mime,
                    encoding,
                    200,
                    "OK",
                    headers,
                    ByteArrayInputStream(bytes)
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
            val headers = buildMap {
                put("Access-Control-Allow-Origin", "*")
                if (entry.size >= 0L) put("Content-Length", entry.size.toString())
            }
            WebResourceResponse(
                mime,
                encoding,
                200,
                "OK",
                headers,
                closingStream
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to serve EPUB entry '$decodedPath'", e)
            LogManager.log("FoliateReader", "ERROR serving ZIP entry '$decodedPath': ${e.message}")
            null
        }
    }

    private fun findZipEntry(zip: ZipFile, decodedPath: String, rawCandidate: String): java.util.zip.ZipEntry? {
        zip.getEntry(decodedPath)?.let { return it }
        zip.getEntry(rawCandidate)?.let { return it }
        val normalized = decodedPath.replace('\\', '/').removePrefix("./").trimStart('/')
        zip.getEntry(normalized)?.let { return it }
        // Case-insensitive fallback for malformed EPUBs
        val enum = zip.entries()
        while (enum.hasMoreElements()) {
            val e = enum.nextElement()
            val candidate = e.name.replace('\\', '/').removePrefix("./").trimStart('/')
            if (candidate.equals(normalized, ignoreCase = true)) {
                return e
            }
        }
        return null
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
        private const val MAX_IN_MEMORY_ENTRY_BYTES = 8L * 1024L * 1024L
        const val BOOK_MANIFEST_URL = "https://appassets.androidplatform.net/book/manifest.json"
        const val BOOK_ASSET_URL = "https://appassets.androidplatform.net/book/book.epub"
        const val READER_INDEX_URL = "https://appassets.androidplatform.net/assets/reader/index.html"
    }
}

/**
 * Named public `@JavascriptInterface` bridge exposed to `window.PagePortalNative`.
 * Must remain a top-level public class (explicitly kept in `proguard-rules.pro`) so Chromium's
 * JNI reflection always discovers every `@JavascriptInterface` method cleanly in R8 release builds.
 */
class FoliateJsBridge(
    private val mainHandler: Handler,
    private val json: Json,
    private val onEngineReadyCallback: () -> Unit,
    private val onBookReadyCallback: (FoliateBookReadyEvent) -> Unit,
    private val onRelocateCallback: (FoliateRelocationEvent) -> Unit,
    private val onTapZoneCallback: (String) -> Unit,
    private val onSpanTappedCallback: (FoliateSpanTapEvent) -> Unit,
    private val onSearchResultsCallback: (List<FoliateSearchMatch>) -> Unit,
    private val onTextSelectedCallback: (FoliateSelectionEvent) -> Unit,
    private val onErrorCallback: (String) -> Unit
) {
    @JavascriptInterface
    fun onEngineReady() {
        LogManager.log("FoliateReader", "JS bridge: onEngineReady()")
        mainHandler.post { onEngineReadyCallback() }
    }

    @JavascriptInterface
    fun onBookReady(payloadJson: String) {
        val parsed = runCatching {
            json.decodeFromString<FoliateBookReadyEvent>(payloadJson)
        }.onFailure { err ->
            LogManager.log("FoliateReader", "ERROR decoding onBookReady: ${err.message}")
        }.getOrNull() ?: return
        LogManager.log("FoliateReader", "JS bridge: onBookReady(title=${parsed.title}, sections=${parsed.sectionCount})")
        mainHandler.post { onBookReadyCallback(parsed) }
    }

    @JavascriptInterface
    fun onRelocate(payloadJson: String) {
        val parsed = runCatching {
            json.decodeFromString<FoliateRelocationEvent>(payloadJson)
        }.getOrNull() ?: return
        mainHandler.post { onRelocateCallback(parsed) }
    }

    @JavascriptInterface
    fun onTapZone(zone: String) {
        mainHandler.post { onTapZoneCallback(zone) }
    }

    @JavascriptInterface
    fun onSpanTapped(payloadJson: String) {
        val parsed = runCatching {
            json.decodeFromString<FoliateSpanTapEvent>(payloadJson)
        }.getOrNull() ?: return
        mainHandler.post { onSpanTappedCallback(parsed) }
    }

    @JavascriptInterface
    fun onSearchResults(payloadJson: String) {
        val parsed = runCatching {
            json.decodeFromString<List<FoliateSearchMatch>>(payloadJson)
        }.getOrDefault(emptyList())
        mainHandler.post { onSearchResultsCallback(parsed) }
    }

    @JavascriptInterface
    fun onTextSelected(payloadJson: String) {
        val parsed = runCatching {
            json.decodeFromString<FoliateSelectionEvent>(payloadJson)
        }.getOrNull() ?: return
        mainHandler.post { onTextSelectedCallback(parsed) }
    }

    @JavascriptInterface
    fun onError(message: String) {
        LogManager.log("FoliateReader", "JS bridge: onError($message)")
        mainHandler.post { onErrorCallback(message) }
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

    val isEngineReady: Boolean
        get() = engineReady

    internal fun attach(view: WebView) {
        webView = view
    }

    internal fun detach() {
        engineReady = false
        webView = null
        pendingScripts.clear()
    }

    internal fun markEngineReady() {
        if (engineReady) return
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

    val bookOpenedFlag = remember(bookFile) { AtomicBoolean(false) }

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

    val triggerOpenBook = remember(controller, bookOpenedFlag) {
        {
            if (bookOpenedFlag.compareAndSet(false, true)) {
                controller.markEngineReady()
                controller.applyStyle(styleConfigRef.value)
                controller.openBook(
                    bookUrl = BookFilePathHandler.BOOK_MANIFEST_URL,
                    initialTarget = initialTargetRef.value
                )
            }
        }
    }

    val bridge = remember(controller, triggerOpenBook) {
        FoliateJsBridge(
            mainHandler = mainHandler,
            json = json,
            onEngineReadyCallback = triggerOpenBook,
            onBookReadyCallback = { onBookReadyRef.value(it) },
            onRelocateCallback = { onRelocateRef.value(it) },
            onTapZoneCallback = { onTapZoneRef.value(it) },
            onSpanTappedCallback = { onSpanTappedRef.value(it) },
            onSearchResultsCallback = { onSearchResultsRef.value(it) },
            onTextSelectedCallback = { onTextSelectedRef.value(it) },
            onErrorCallback = { onErrorRef.value(it) }
        )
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

            LogManager.log("FoliateReader", "Creating WebView for ${bookFileRef.value.name}")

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
                        if (consoleMessage != null) {
                            val level = consoleMessage.messageLevel()
                            val text = "${consoleMessage.message()} (${consoleMessage.sourceId()}:${consoleMessage.lineNumber()})"
                            when (level) {
                                ConsoleMessage.MessageLevel.ERROR -> {
                                    Log.e("FoliateWebView", text)
                                    LogManager.log("FoliateReader", "JS ERROR: $text")
                                }
                                ConsoleMessage.MessageLevel.WARNING -> {
                                    Log.w("FoliateWebView", text)
                                }
                                else -> {
                                    if (consoleMessage.message().contains("[PagePortalReader]")) {
                                        LogManager.log("FoliateReader", consoleMessage.message())
                                    }
                                }
                            }
                        }
                        return true
                    }
                }

                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView,
                        request: WebResourceRequest
                    ): WebResourceResponse? = assetLoader.shouldInterceptRequest(request.url)

                    override fun onPageFinished(view: WebView?, url: String?) {
                        LogManager.log("FoliateReader", "WebView onPageFinished: $url")
                        // Fallback handshake: if ES module loaded before or without firing PagePortalNative.onEngineReady,
                        // inspect window.__ppEngineReady / window.__ppBootErrors after 1.5s so we never hang silently.
                        mainHandler.postDelayed({
                            if (bookOpenedFlag.get()) return@postDelayed
                            view?.evaluateJavascript(
                                "(function(){ return JSON.stringify({ready: !!window.__ppEngineReady, hasReader: !!window.PagePortalReader, errors: window.__ppBootErrors || []}); })()"
                            ) { raw ->
                                LogManager.log("FoliateReader", "Boot probe: $raw")
                                if (raw != null && raw.contains("\\\"hasReader\\\":true")) {
                                    triggerOpenBook()
                                } else if (raw != null && raw.contains("\\\"errors\\\":[\\\"")) {
                                    onErrorRef.value("Reader module failed to start: $raw")
                                }
                            }
                        }, 1500L)
                    }

                    override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        error: WebResourceError?
                    ) {
                        val desc = error?.description?.toString() ?: "Failed to load reader engine"
                        LogManager.log("FoliateReader", "WebView error (main=${request?.isForMainFrame}): $desc url=${request?.url}")
                        if (request?.isForMainFrame == true) {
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
