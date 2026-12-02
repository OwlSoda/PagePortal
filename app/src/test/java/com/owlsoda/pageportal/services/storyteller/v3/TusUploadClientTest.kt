package com.owlsoda.pageportal.services.storyteller.v3

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64

class TusUploadClientTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var client: TusUploadClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = TusUploadClient(OkHttpClient.Builder().build())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `creates Tus upload with base64 metadata and streams multiple PATCH chunks`() = runBlocking {
        // 40 KB payload with 16 KB chunks -> 3 PATCH calls (16KB, 16KB, 8KB)
        val payload = ByteArray(40 * 1024) { (it % 251).toByte() }
        val file: File = tempFolder.newFile("dune.epub").apply { writeBytes(payload) }

        server.enqueue(
            MockResponse()
                .setResponseCode(201)
                .addHeader("Tus-Resumable", "1.0.0")
                .addHeader("Location", "/api/v2/books/upload/up-123")
        )
        server.enqueue(MockResponse().setResponseCode(204).addHeader("Upload-Offset", (16 * 1024).toString()))
        server.enqueue(MockResponse().setResponseCode(204).addHeader("Upload-Offset", (32 * 1024).toString()))
        server.enqueue(MockResponse().setResponseCode(204).addHeader("Upload-Offset", (40 * 1024).toString()))

        val progressUpdates = mutableListOf<Long>()
        val result = client.uploadFile(
            baseServerUrl = server.url("/").toString(),
            file = file,
            bookUuid = "book-uuid-9",
            authToken = "secret-token",
            chunkSizeBytes = 16 * 1024,
            onProgress = { progressUpdates.add(it.bytesUploaded) }
        )

        assertEquals(40L * 1024L, result.bytesUploaded)
        assertTrue(result.uploadUrl.endsWith("/api/v2/books/upload/up-123"))
        assertEquals(listOf(0L, 16384L, 32768L, 40960L), progressUpdates)

        // Verify POST creation headers
        val createReq = server.takeRequest()
        assertEquals("POST", createReq.method)
        assertEquals("/api/v2/books/upload", createReq.path)
        assertEquals("1.0.0", createReq.getHeader("Tus-Resumable"))
        assertEquals("40960", createReq.getHeader("Upload-Length"))
        assertEquals("Bearer secret-token", createReq.getHeader("Authorization"))
        val meta = createReq.getHeader("Upload-Metadata")!!
        val encodedName = Base64.getEncoder().encodeToString("dune.epub".toByteArray())
        val encodedBook = Base64.getEncoder().encodeToString("book-uuid-9".toByteArray())
        assertTrue(meta.contains("filename $encodedName"))
        assertTrue(meta.contains("bookUuid $encodedBook"))

        // Verify PATCH chunk offsets and bytes
        val p1 = server.takeRequest()
        assertEquals("PATCH", p1.method)
        assertEquals("0", p1.getHeader("Upload-Offset"))
        assertEquals(16 * 1024, p1.body.size.toInt())

        val p2 = server.takeRequest()
        assertEquals("16384", p2.getHeader("Upload-Offset"))
        assertEquals(16 * 1024, p2.body.size.toInt())

        val p3 = server.takeRequest()
        assertEquals("32768", p3.getHeader("Upload-Offset"))
        assertEquals(8 * 1024, p3.body.size.toInt())
    }

    @Test
    fun `resumes interrupted Tus upload from server HEAD Upload-Offset`() = runBlocking {
        val payload = ByteArray(24 * 1024) { (it % 127).toByte() }
        val file = tempFolder.newFile("resume.m4b").apply { writeBytes(payload) }
        val resumeUrl = server.url("/api/v2/books/upload/existing-77").toString()

        // HEAD reports server already has 16KB
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Tus-Resumable", "1.0.0")
                .addHeader("Upload-Offset", (16 * 1024).toString())
        )
        // Single PATCH sends remaining 8KB
        server.enqueue(
            MockResponse()
                .setResponseCode(204)
                .addHeader("Upload-Offset", (24 * 1024).toString())
        )

        val result = client.uploadFile(
            baseServerUrl = server.url("/").toString(),
            file = file,
            resumeUploadUrl = resumeUrl,
            chunkSizeBytes = 16 * 1024
        )

        assertEquals(24L * 1024L, result.bytesUploaded)
        val headReq = server.takeRequest()
        assertEquals("HEAD", headReq.method)
        val patchReq = server.takeRequest()
        assertEquals("PATCH", patchReq.method)
        assertEquals("16384", patchReq.getHeader("Upload-Offset"))
        assertEquals(8 * 1024, patchReq.body.size.toInt())
    }
}
