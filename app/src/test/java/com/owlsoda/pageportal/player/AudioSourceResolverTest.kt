package com.owlsoda.pageportal.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.test.core.app.ApplicationProvider
import io.mockk.mockk
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AudioSourceResolverTest {

    private lateinit var server: MockWebServer
    private lateinit var resolver: AudioSourceResolver

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        resolver = AudioSourceResolver(
            appContext = ctx,
            serverDao = mockk(relaxed = true),
            serviceManager = mockk(relaxed = true),
            okHttpClient = OkHttpClient.Builder().build()
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `resolves multi-track Storyteller listen manifest and computes track resume offset`() {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "metadata": { "title": "Dune", "duration": 300.0 },
                  "readingOrder": [
                    { "href": "Chapter 01.mp3", "type": "audio/mpeg", "title": "Chapter 1", "duration": 120.0 },
                    { "href": "Chapter 02.mp3", "type": "audio/mpeg", "title": "Chapter 2", "duration": 180.0 }
                  ]
                }
                """.trimIndent()
            )
        )

        val base = server.url("/").toString().trimEnd('/')
        val playlist = resolver.resolveRemoteListenManifest(
            baseUrl = base,
            serviceBookId = "uuid-42",
            resumeGlobalPositionMs = 150_000L, // 30s into track 2
            buildItem = { uri: Uri, title: String? ->
                MediaItem.Builder().setUri(uri).setMediaId(title ?: "").build()
            }
        )

        assertNotNull(playlist)
        assertEquals(2, playlist!!.mediaItems.size)
        assertEquals(300_000L, playlist.totalDurationMs)
        assertEquals(1, playlist.startTrackIndex)
        assertEquals(30_000L, playlist.startTrackPositionMs)

        val firstUri = playlist.mediaItems[0].localConfiguration?.uri.toString()
        assertTrue(firstUri.endsWith("/api/v2/books/uuid-42/listen/Chapter%2001.mp3"))
        val secondUri = playlist.mediaItems[1].localConfiguration?.uri.toString()
        assertTrue(secondUri.endsWith("/api/v2/books/uuid-42/listen/Chapter%2002.mp3"))
    }

    @Test
    fun `resolveListenTrackUrl handles relative, api-rooted, and absolute URLs`() {
        assertEquals(
            "https://books.example.com/api/v2/books/b1/listen/Part%201/01.m4b",
            AudioSourceResolver.resolveListenTrackUrl("https://books.example.com/", "b1", "Part 1/01.m4b")
        )
        assertEquals(
            "https://books.example.com/api/v2/books/b1/listen/01.mp3",
            AudioSourceResolver.resolveListenTrackUrl("https://books.example.com", "b1", "/api/v2/books/b1/listen/01.mp3")
        )
        assertEquals(
            "https://cdn.example.com/01.mp3",
            AudioSourceResolver.resolveListenTrackUrl("https://books.example.com", "b1", "https://cdn.example.com/01.mp3")
        )
    }
}
