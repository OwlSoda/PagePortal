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
    fun `BookFilePathHandler streams local EPUB with proper MIME type and CORS header`() {
        val sampleEpub = tempFolder.newFile("sample.epub")
        val bytes = "PK\u0003\u0004MOCK_EPUB_PAYLOAD".toByteArray()
        sampleEpub.writeBytes(bytes)

        val handler = BookFilePathHandler { sampleEpub }
        val response = handler.handle("book.epub")
        assertNotNull(response)
        assertEquals("application/epub+zip", response?.mimeType)
        assertEquals(200, response?.statusCode)
        assertEquals("*", response?.responseHeaders?.get("Access-Control-Allow-Origin"))
        assertEquals(bytes.size.toString(), response?.responseHeaders?.get("Content-Length"))
        assertEquals(bytes.decodeToString(), response?.data?.readBytes()?.decodeToString())

        val missingHandler = BookFilePathHandler { null }
        assertNull(missingHandler.handle("book.epub"))
    }
}
