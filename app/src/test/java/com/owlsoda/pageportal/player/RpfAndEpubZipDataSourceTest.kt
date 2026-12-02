package com.owlsoda.pageportal.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class RpfAndEpubZipDataSourceTest {

    @Test
    fun `parses Readium audiobook-rpf manifest and streams tracks via EpubZipDataSource with seeking`() {
        val archive = File.createTempFile("storyteller_rpf_test", ".zip")
        try {
            val track1Bytes = ByteArray(1024) { (it % 251).toByte() }
            val track2Bytes = "OPUS_CHAPTER_TWO_PAYLOAD".toByteArray()
            val manifestJson = """
                {
                  "metadata": { "title": "Project Hail Mary", "duration": 180.5 },
                  "readingOrder": [
                    { "href": "audio/part1.opus", "type": "audio/ogg", "title": "Chapter 1", "duration": 60.0 },
                    { "href": "audio/part2.opus", "type": "audio/ogg", "title": "Chapter 2", "duration": 120.5 }
                  ]
                }
            """.trimIndent()

            ZipOutputStream(FileOutputStream(archive)).use { zos ->
                zos.putNextEntry(ZipEntry("manifest.json"))
                zos.write(manifestJson.toByteArray())
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("audio/part1.opus"))
                zos.write(track1Bytes)
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("audio/part2.opus"))
                zos.write(track2Bytes)
                zos.closeEntry()
            }

            // 1. Verify RPF manifest parsing & cumulative offsets
            val parsed = RpfManifestParser.parseFromArchive(archive)
            assertNotNull(parsed)
            assertEquals("Project Hail Mary", parsed!!.title)
            assertEquals(2, parsed.tracks.size)
            assertEquals(0L, parsed.tracks[0].startOffsetMs)
            assertEquals(60_000L, parsed.tracks[1].startOffsetMs)
            assertEquals(180_500L, parsed.totalDurationMs)

            // 2. Verify full read of entry 2 via EpubZipDataSource
            val uri2 = EpubZipDataSource.buildUri(archive.absolutePath, "audio/part2.opus")
            val ds2 = EpubZipDataSource()
            val len2 = ds2.open(DataSpec(uri2))
            assertEquals(track2Bytes.size.toLong(), len2)
            val out2 = ByteArray(track2Bytes.size)
            val read2 = ds2.read(out2, 0, out2.size)
            ds2.close()
            assertEquals(track2Bytes.size, read2)
            assertArrayEquals(track2Bytes, out2)

            // 3. Verify mid-stream seeking (offset = 512, length = 256) on entry 1
            val uri1 = EpubZipDataSource.buildUri(archive.absolutePath, "audio/part1.opus")
            val ds1 = EpubZipDataSource()
            val len1 = ds1.open(DataSpec.Builder().setUri(uri1).setPosition(512).setLength(256).build())
            assertEquals(256L, len1)
            val slice = ByteArray(256)
            var totalRead = 0
            while (totalRead < 256) {
                val n = ds1.read(slice, totalRead, 256 - totalRead)
                if (n <= 0) break
                totalRead += n
            }
            ds1.close()
            assertEquals(256, totalRead)
            assertArrayEquals(track1Bytes.copyOfRange(512, 768), slice)
        } finally {
            archive.delete()
        }
    }
}
