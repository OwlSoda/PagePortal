package com.owlsoda.pageportal.reader.epub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SmilTimelineIndexTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createReadAloudEpub(): File {
        val epub = tempFolder.newFile("readaloud_sample.epub")
        ZipOutputStream(FileOutputStream(epub)).use { zip ->
            fun add(path: String, content: String) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }

            add(
                "META-INF/container.xml",
                """
                <?xml version="1.0"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
                """.trimIndent()
            )
            add(
                "OEBPS/content.opf",
                """
                <?xml version="1.0" encoding="utf-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                  <manifest>
                    <item id="ch1" href="Text/chapter1.xhtml" media-type="application/xhtml+xml" media-overlay="smil1"/>
                    <item id="ch2" href="Text/chapter2.xhtml" media-type="application/xhtml+xml" media-overlay="smil2"/>
                    <item id="smil1" href="MediaOverlays/chapter1.smil" media-type="application/smil+xml"/>
                    <item id="smil2" href="MediaOverlays/chapter2.smil" media-type="application/smil+xml"/>
                    <item id="aud1" href="Audio/part1.mp3" media-type="audio/mpeg"/>
                    <item id="aud2" href="Audio/part2.mp3" media-type="audio/mpeg"/>
                  </manifest>
                  <spine>
                    <itemref idref="ch1"/>
                    <itemref idref="ch2"/>
                  </spine>
                </package>
                """.trimIndent()
            )
            add(
                "OEBPS/MediaOverlays/chapter1.smil",
                """
                <?xml version="1.0" encoding="utf-8"?>
                <smil xmlns="http://www.w3.org/ns/SMIL" version="3.0">
                  <body>
                    <seq>
                      <par id="p1">
                        <text src="../Text/chapter1.xhtml#s1"/>
                        <audio src="../Audio/part1.mp3" clipBegin="0.000s" clipEnd="4.500s"/>
                      </par>
                      <par id="p2">
                        <text src="../Text/chapter1.xhtml#s2"/>
                        <audio src="../Audio/part1.mp3" clipBegin="4.600s" clipEnd="10.000s"/>
                      </par>
                    </seq>
                  </body>
                </smil>
                """.trimIndent()
            )
            add(
                "OEBPS/MediaOverlays/chapter2.smil",
                """
                <?xml version="1.0" encoding="utf-8"?>
                <smil xmlns="http://www.w3.org/ns/SMIL" version="3.0">
                  <body>
                    <seq>
                      <par id="p3">
                        <text src="../Text/chapter2.xhtml#s3"/>
                        <audio src="../Audio/part2.mp3" clipBegin="00:00:00.000" clipEnd="00:00:08.000"/>
                      </par>
                      <par id="p4">
                        <text src="../Text/chapter2.xhtml#s4"/>
                        <audio src="../Audio/part2.mp3" clipBegin="00:00:08.000" clipEnd="00:00:15.500"/>
                      </par>
                    </seq>
                  </body>
                </smil>
                """.trimIndent()
            )
            add("OEBPS/Text/chapter1.xhtml", "<html><body><span id='s1'>Hello</span><span id='s2'>World</span></body></html>")
            add("OEBPS/Text/chapter2.xhtml", "<html><body><span id='s3'>Next</span><span id='s4'>End</span></body></html>")
            add("OEBPS/Audio/part1.mp3", "FAKE_MP3_TRACK_1")
            add("OEBPS/Audio/part2.mp3", "FAKE_MP3_TRACK_2")
        }
        return epub
    }

    @Test
    fun `parses multi-track readaloud epub and binary searches spans`() {
        val epub = createReadAloudEpub()
        val index = SmilTimelineIndex.parseFromEpub(epub)

        assertFalse(index.isEmpty)
        assertEquals(2, index.tracks.size)
        assertEquals(4, index.allSpans.size)
        assertEquals("OEBPS/Audio/part1.mp3", index.tracks[0].audioEntryPath)
        assertEquals("OEBPS/Audio/part2.mp3", index.tracks[1].audioEntryPath)
        assertEquals(0L, index.tracks[0].globalOffsetMs)
        assertEquals(10_000L, index.tracks[1].globalOffsetMs)
        assertEquals(25_500L, index.totalDurationMs)

        // Exact binary search on track 0
        val s1 = index.findSpanAt(0, 2_000L)
        assertNotNull(s1)
        assertEquals("s1", s1?.fragmentId)
        assertEquals("OEBPS/Text/chapter1.xhtml", s1?.textHref)

        // Inter-sentence 100ms gap snaps forward to s2
        val gap = index.findSpanAt(0, 4_550L)
        assertEquals("s2", gap?.fragmentId)

        // Binary search on track 1
        val s4 = index.findSpanAt(1, 12_000L)
        assertEquals("s4", s4?.fragmentId)
        assertEquals(18_000L, s4?.globalStartMs)
    }

    @Test
    fun `resolves tap-to-seek fragments and chapter start spans`() {
        val epub = createReadAloudEpub()
        val index = SmilTimelineIndex.parseFromEpub(epub)

        // Exact href + fragment
        val exact = index.findSpanByFragment("OEBPS/Text/chapter2.xhtml", "s4")
        assertNotNull(exact)
        assertEquals(1, exact?.trackIndex)
        assertEquals(8_000L, exact?.clipBeginMs)

        // Basename href + fragment (matching foliate-js short href)
        val basename = index.findSpanByFragment("chapter2.xhtml", "s3")
        assertEquals(1, basename?.trackIndex)
        assertEquals(0L, basename?.clipBeginMs)

        // Fragment-only fallback
        val fallback = index.findSpanByFragment(null, "s2")
        assertEquals(0, fallback?.trackIndex)
        assertEquals(4_600L, fallback?.clipBeginMs)

        // Chapter start lookup
        val chapter2Start = index.findFirstSpanForHref("chapter2.xhtml")
        assertEquals("s3", chapter2Start?.fragmentId)
    }

    @Test
    fun `converts between track positions and global timeline accurately`() {
        val epub = createReadAloudEpub()
        val index = SmilTimelineIndex.parseFromEpub(epub)

        assertEquals(18_000L, index.toGlobalPositionMs(1, 8_000L))
        assertEquals(1 to 8_000L, index.fromGlobalPositionMs(18_000L))
        assertEquals(0 to 3_200L, index.fromGlobalPositionMs(3_200L))
    }

    @Test
    fun `parses SMIL 3 clock values across all formats`() {
        assertEquals(12_345L, SmilTimelineIndex.parseSmilClockMs("12.345s"))
        assertEquals(450L, SmilTimelineIndex.parseSmilClockMs("450ms"))
        assertEquals(150_000L, SmilTimelineIndex.parseSmilClockMs("2.5min"))
        assertEquals(3_600_000L, SmilTimelineIndex.parseSmilClockMs("1h"))
        assertEquals(3_723_500L, SmilTimelineIndex.parseSmilClockMs("01:02:03.500"))
        assertEquals(270_250L, SmilTimelineIndex.parseSmilClockMs("04:30.25"))
    }

    @Test
    fun `plain ebook without media overlays returns empty index`() {
        val plain = tempFolder.newFile("plain.epub")
        ZipOutputStream(FileOutputStream(plain)).use { zip ->
            zip.putNextEntry(ZipEntry("META-INF/container.xml"))
            zip.write(
                "<container><rootfiles><rootfile full-path='content.opf'/></rootfiles></container>".toByteArray()
            )
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("content.opf"))
            zip.write(
                "<package><manifest><item id='c1' href='c1.xhtml' media-type='application/xhtml+xml'/></manifest><spine><itemref idref='c1'/></spine></package>".toByteArray()
            )
            zip.closeEntry()
        }
        val index = SmilTimelineIndex.parseFromEpub(plain)
        assertTrue(index.isEmpty)
    }

    @Test
    fun `parses SMIL overlays with percent-encoded spaces, literal plus signs, case mismatch, and hyphenated clip attributes`() {
        val tricky = tempFolder.newFile("tricky_readaloud.epub")
        ZipOutputStream(FileOutputStream(tricky)).use { zip ->
            zip.putNextEntry(ZipEntry("META-INF/container.xml"))
            zip.write(
                "<container><rootfiles><rootfile full-path='OEBPS/content.opf'/></rootfiles></container>".toByteArray()
            )
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("OEBPS/content.opf"))
            zip.write(
                """<package>
                    <manifest>
                        <item id='c1' href='Text/Part%201+Intro.xhtml' media-type='application/xhtml+xml' media-overlay='mo1'/>
                        <item id='mo1' href='MediaOverlays/part1.smil' media-type='application/smil+xml'/>
                    </manifest>
                    <spine><itemref idref='c1'/></spine>
                </package>""".toByteArray()
            )
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("OEBPS/MediaOverlays/part1.smil"))
            zip.write(
                """<smil><body>
                    <par id='p1'>
                        <text src='../Text/Part%201+Intro.xhtml#s1'/>
                        <audio src='../audio/Track%2001+Main.mp4' clip-begin='0s' clip-end='4.25s'/>
                    </par>
                </body></smil>""".toByteArray()
            )
            zip.closeEntry()
            // Stored with uppercase Audio/ folder and literal spaces + '+'
            zip.putNextEntry(ZipEntry("OEBPS/Audio/Track 01+Main.mp4"))
            zip.write(ByteArray(128))
            zip.closeEntry()
        }

        val index = SmilTimelineIndex.parseFromEpub(tricky)
        assertEquals(1, index.tracks.size)
        assertEquals("OEBPS/Audio/Track 01+Main.mp4", index.tracks.first().audioEntryPath)
        assertEquals(1, index.allSpans.size)
        assertEquals(4_250L, index.totalDurationMs)
        assertEquals("s1", index.findSpanAt(0, 1_000L)?.fragmentId)
    }
}
