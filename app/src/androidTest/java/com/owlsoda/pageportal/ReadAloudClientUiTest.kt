package com.owlsoda.pageportal

import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.owlsoda.pageportal.features.reader.foliate.BookFilePathHandler
import com.owlsoda.pageportal.player.EpubZipDataSource
import com.owlsoda.pageportal.reader.epub.SmilTimelineIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Instrumented Android client tests verifying ReadAloud SMIL parsing, zero-extraction `epubzip://`
 * audio streaming, `BookFilePathHandler` serving, and embedded Foliate assets on a real Android runtime.
 */
@RunWith(AndroidJUnit4::class)
class ReadAloudClientUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @OptIn(UnstableApi::class)
    @Test
    fun readAloudEpubParsesSmilAndStreamsAudioViaEpubZipDataSource() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sampleEpub = File(context.cacheDir, "instrumented_test_readaloud.epub")
        val audioPayload = ByteArray(1024) { (it % 251).toByte() }

        ZipOutputStream(FileOutputStream(sampleEpub)).use { zip ->
            zip.putNextEntry(ZipEntry("META-INF/container.xml"))
            zip.write(
                """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>""".toByteArray()
            )
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("OEBPS/content.opf"))
            zip.write(
                """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0">
  <manifest>
    <item id="ch1" href="Text/Chapter%201+Part.xhtml" media-type="application/xhtml+xml" media-overlay="mo1"/>
    <item id="mo1" href="SMIL/ch1.smil" media-type="application/smil+xml"/>
  </manifest>
  <spine><itemref idref="ch1"/></spine>
</package>""".toByteArray()
            )
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("OEBPS/Text/Chapter 1+Part.xhtml"))
            zip.write("""<html><body><p><span id="s1">Hello ReadAloud</span></p></body></html>""".toByteArray())
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("OEBPS/SMIL/ch1.smil"))
            zip.write(
                """<?xml version="1.0" encoding="UTF-8"?>
<smil xmlns="http://www.w3.org/ns/SMIL" version="3.0">
  <body>
    <par id="p1">
      <text src="../Text/Chapter%201+Part.xhtml#s1"/>
      <audio src="../Audio/Track%201+Main.mp4" clipBegin="0s" clipEnd="6.5s"/>
    </par>
  </body>
</smil>""".toByteArray()
            )
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("OEBPS/Audio/Track 1+Main.mp4"))
            zip.write(audioPayload)
            zip.closeEntry()
        }

        try {
            // 1. SMIL parser handles %20 + literal '+' in paths
            val index = SmilTimelineIndex.parseFromEpub(sampleEpub)
            assertFalse("SMIL index should not be empty", index.isEmpty)
            assertEquals(1, index.tracks.size)
            assertEquals(1, index.allSpans.size)
            assertEquals(6500L, index.totalDurationMs)

            // 2. EpubZipDataSource streams exact bytes from the EPUB archive
            val trackUri = Uri.parse(index.tracks.first().buildEpubZipUri(sampleEpub.absolutePath))
            val ds = EpubZipDataSource()
            val readBuffer = ByteArray(1024)
            val totalRead = try {
                ds.open(DataSpec(trackUri))
                ds.read(readBuffer, 0, readBuffer.size)
            } finally {
                ds.close()
            }
            assertEquals(1024, totalRead)
            assertTrue(audioPayload.contentEquals(readBuffer))

            // 3. BookFilePathHandler serves manifest & chapter entry
            val handler = BookFilePathHandler { sampleEpub }
            val manifest = handler.handle("manifest.json")
            assertNotNull(manifest)
            assertTrue(manifest!!.data.readBytes().decodeToString().contains("Chapter 1+Part.xhtml"))

            // 4. Embedded Foliate JS assets are packaged in APK
            val requiredAssets = listOf(
                "reader/index.html",
                "reader/pageportal-bridge.js",
                "reader/foliate-js/view.js",
                "reader/foliate-js/epub.js",
                "reader/foliate-js/paginator.js"
            )
            requiredAssets.forEach { assetPath ->
                context.assets.open(assetPath).use { stream ->
                    assertTrue("Asset $assetPath must be non-empty", stream.read() != -1)
                }
            }
        } finally {
            sampleEpub.delete()
        }
    }

    @Test
    fun composeRuntimeRendersTestSurfaceCleanly() {
        composeTestRule.setContent {
            androidx.compose.material3.MaterialTheme {
                androidx.compose.material3.Text("PagePortal Instrumented Ready")
            }
        }
        composeTestRule.onNodeWithText("PagePortal Instrumented Ready").assertIsDisplayed()
    }
}
