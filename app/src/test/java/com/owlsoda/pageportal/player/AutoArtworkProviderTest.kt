package com.owlsoda.pageportal.player

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AutoArtworkProviderTest {

    private lateinit var server: MockWebServer
    private lateinit var context: Context

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
        context = ApplicationProvider.getApplicationContext()
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    @Test
    fun `parses valid artwork URIs and rejects malformed paths or foreign authorities`() {
        val valid = AutoArtworkProvider.uriForBook(42L)
        assertEquals("content://com.owlsoda.pageportal.artwork/book/42", valid.toString())
        assertEquals(42L, AutoArtworkProvider.parseBookId(valid))

        assertNull(AutoArtworkProvider.parseBookId(Uri.parse("content://other.app/book/42")))
        assertNull(AutoArtworkProvider.parseBookId(Uri.parse("content://com.owlsoda.pageportal.artwork/other/42")))
        assertNull(AutoArtworkProvider.parseBookId(Uri.parse("content://com.owlsoda.pageportal.artwork/book/notanumber")))
    }

    @Test
    fun `fetches authenticated cover artwork via OkHttp and caches atomically on disk`() {
        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)
        server.enqueue(MockResponse().setResponseCode(200).setBody(okio.Buffer().write(fakeJpeg)))

        val authedClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                chain.proceed(
                    chain.request().newBuilder().header("Authorization", "Bearer auto-jwt").build()
                )
            }
            .build()

        val target = AutoArtworkProvider.getCacheFile(context, 99L)
        if (target.exists()) target.delete()

        val ok = AutoArtworkProvider.fetchUrlToFile(
            client = authedClient,
            url = server.url("/api/v2/books/b99/cover").toString(),
            targetFile = target
        )

        assertTrue(ok)
        assertTrue(target.exists())
        assertArrayEquals(fakeJpeg, target.readBytes())
        assertEquals("Bearer auto-jwt", server.takeRequest().getHeader("Authorization"))

        // 404 returns false gracefully
        server.enqueue(MockResponse().setResponseCode(404))
        val targetMissing = AutoArtworkProvider.getCacheFile(context, 100L)
        if (targetMissing.exists()) targetMissing.delete()
        assertFalse(
            AutoArtworkProvider.fetchUrlToFile(
                client = authedClient,
                url = server.url("/api/v2/books/missing/cover").toString(),
                targetFile = targetMissing
            )
        )
    }

    @Test(expected = SecurityException::class)
    fun `rejects write mode on read-only AutoArtworkProvider`() {
        val provider = AutoArtworkProvider()
        provider.openFile(AutoArtworkProvider.uriForBook(1L), "w")
    }
}
