package com.owlsoda.pageportal.features.reader.foliate

import android.graphics.Rect
import androidx.compose.ui.unit.dp
import com.owlsoda.pageportal.features.reader.ReaderTheme
import com.owlsoda.pageportal.ui.adaptive.FoldPosture
import com.owlsoda.pageportal.ui.adaptive.FoldableLayoutState
import com.owlsoda.pageportal.ui.components.WindowSizeClass
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FoliateBridgeTest {

    private val json = Json { encodeDefaults = true }

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `deriveFoliateLayout adapts column count and hinge gutter to every foldable posture`() {
        val compact = FoldableLayoutState(
            widthSizeClass = WindowSizeClass.COMPACT,
            posture = FoldPosture.Normal,
            screenWidthDp = 390
        )
        assertEquals(FoliateLayoutMetrics(1, 0), deriveFoliateLayout(compact, density = 3f))

        val bookPosture = FoldableLayoutState(
            widthSizeClass = WindowSizeClass.MEDIUM,
            posture = FoldPosture.BookPosture(Rect(1080, 0, 1110, 2200), 10.dp),
            screenWidthDp = 730
        )
        val bookMetrics = deriveFoliateLayout(bookPosture, density = 3f)
        assertEquals(2, bookMetrics.maxColumnCount)
        assertTrue("BookPosture must reserve at least 24dp gutter across the crease", bookMetrics.hingeGapPx >= 72)

        val flatUnfolded = FoldableLayoutState(
            widthSizeClass = WindowSizeClass.EXPANDED,
            posture = FoldPosture.FlatUnfolded(Rect(1080, 0, 1104, 2200), 8.dp),
            screenWidthDp = 860
        )
        assertEquals(FoliateLayoutMetrics(2, 24), deriveFoliateLayout(flatUnfolded, density = 3f))

        val tabletop = FoldableLayoutState(
            widthSizeClass = WindowSizeClass.MEDIUM,
            posture = FoldPosture.TabletopPosture(Rect(0, 1000, 2200, 1020), 8.dp),
            screenWidthDp = 730
        )
        assertEquals(FoliateLayoutMetrics(1, 0), deriveFoliateLayout(tabletop, density = 3f))

        // Vertical scroll mode always stays 1 column even on unfolded screens
        assertEquals(
            FoliateLayoutMetrics(1, 0),
            deriveFoliateLayout(flatUnfolded, density = 3f, forceSingleColumn = true)
        )
    }

    @Test
    fun `FoliateStyleConfig serializes exact fields expected by pageportal-bridge js`() {
        val cfg = FoliateStyleConfig.fromPreferences(
            theme = ReaderTheme.DARK,
            fontFamily = "Georgia",
            fontSizeScale = 1.25f,
            lineHeight = 1.6f,
            marginLevel = 2,
            textAlign = "JUSTIFY",
            isVerticalScroll = false,
            highlightStyle = ReadAloudHighlightStyle.PILL,
            highlightColor = "#FFF176",
            underlineColor = "#FF6D00",
            layoutMetrics = FoliateLayoutMetrics(maxColumnCount = 2, hingeGapPx = 48)
        )

        val encoded = json.encodeToString(cfg)
        assertTrue(encoded.contains("\"backgroundColor\":\"#121212\""))
        assertTrue(encoded.contains("\"fontFamily\":\"Georgia, serif\""))
        assertTrue(encoded.contains("\"fontSizePercent\":125"))
        assertTrue(encoded.contains("\"flow\":\"paginated\""))
        assertTrue(encoded.contains("\"maxColumnCount\":2"))
        assertTrue(encoded.contains("\"hingeGapPx\":48"))
        assertTrue(encoded.contains("\"highlightStyle\":\"PILL\""))
    }

    @Test
    fun `BookFilePathHandler streams local EPUB manifest and individual entries on demand`() {
        val sampleEpub = tempFolder.newFile("sample.epub")
        java.util.zip.ZipOutputStream(java.io.FileOutputStream(sampleEpub)).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("META-INF/container.xml"))
            zip.write("<container/>".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(java.util.zip.ZipEntry("OEBPS/ch1.xhtml"))
            zip.write("<html><body>Hello</body></html>".toByteArray())
            zip.closeEntry()
        }

        val handler = BookFilePathHandler { sampleEpub }

        // 1. On-demand manifest.json
        val manifestResp = handler.handle("manifest.json")
        assertNotNull(manifestResp)
        assertEquals("application/json", manifestResp?.mimeType)
        val manifestBody = manifestResp!!.data.readBytes().decodeToString()
        assertTrue(manifestBody.contains("META-INF/container.xml"))
        assertTrue(manifestBody.contains("OEBPS/ch1.xhtml"))

        // 2. On-demand single ZIP entry
        val entryResp = handler.handle("entry/OEBPS/ch1.xhtml")
        assertNotNull(entryResp)
        assertEquals("application/xhtml+xml", entryResp?.mimeType)
        assertEquals("<html><body>Hello</body></html>", entryResp!!.data.readBytes().decodeToString())

        // 3. Whole-file fallback still works
        val wholeResp = handler.handle("book.epub")
        assertNotNull(wholeResp)
        assertEquals("application/epub+zip", wholeResp?.mimeType)

        // 4. ES Module MIME-type fixer guarantees application/javascript for .js/.mjs
        assertEquals("application/javascript", MimeFixingAssetsPathHandler.guessAssetMimeType("reader/foliate-js/view.js"))
        assertEquals("text/css", MimeFixingAssetsPathHandler.guessAssetMimeType("reader/style.css"))

        // 5. Missing asset stream from AssetsPathHandler converts cleanly to HTTP 404 (never 200 with null data)
        val mimeFixer = MimeFixingAssetsPathHandler(
            object : androidx.webkit.WebViewAssetLoader.PathHandler {
                override fun handle(path: String): android.webkit.WebResourceResponse {
                    return android.webkit.WebResourceResponse(null, null, null)
                }
            }
        )
        val missingAssetResp = mimeFixer.handle("reader/nonexistent.js")
        assertNotNull(missingAssetResp)
        assertEquals(404, missingAssetResp!!.statusCode)

        // 6. FoliateJsBridge must remain a top-level public class with @JavascriptInterface callbacks
        assertTrue(java.lang.reflect.Modifier.isPublic(FoliateJsBridge::class.java.modifiers))
        val jsMethods = FoliateJsBridge::class.java.declaredMethods
            .filter { it.isAnnotationPresent(android.webkit.JavascriptInterface::class.java) }
            .map { it.name }
            .toSet()
        assertTrue(jsMethods.contains("onEngineReady"))
        assertTrue(jsMethods.contains("onBookReady"))
        assertTrue(jsMethods.contains("onRelocate"))
        assertTrue(jsMethods.contains("onError"))

        val missingHandler = BookFilePathHandler { null }
        assertNull(missingHandler.handle("manifest.json"))
    }
}
