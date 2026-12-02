package com.owlsoda.pageportal.services.storyteller.v3

import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class StorytellerSseClientTest {

    private lateinit var server: MockWebServer
    private lateinit var sseClient: StorytellerSseClient

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
        sseClient = StorytellerSseClient(OkHttpClient())
    }

    @After
    fun teardown() {
        sseClient.disconnectAll()
        server.shutdown()
    }

    @Test
    fun `parses book and job SSE envelopes into typed StorytellerLiveEvent`() {
        val bookEvt = sseClient.parseEvent(
            serverId = 1L,
            rawData = """{"channel":"book","event":{"type":"bookUpdated","bookUuid":"b-123","payload":{"title":"Neuromancer"}}}"""
        )
        val jobEvt = sseClient.parseEvent(
            serverId = 1L,
            rawData = """{"channel":"job","event":{"type":"jobUpdated","jobUuid":"j-9","payload":{"status":"processing"}}}"""
        )
        val delEvt = sseClient.parseEvent(
            serverId = 1L,
            rawData = """{"channel":"book","event":{"type":"bookDeleted","bookUuid":"b-123"}}"""
        )

        assertTrue(bookEvt is StorytellerLiveEvent.BookUpdated)
        assertEquals("b-123", (bookEvt as StorytellerLiveEvent.BookUpdated).bookUuid)
        assertTrue(jobEvt is StorytellerLiveEvent.JobUpdated)
        assertEquals("j-9", (jobEvt as StorytellerLiveEvent.JobUpdated).jobUuid)
        assertTrue(delEvt is StorytellerLiveEvent.BookDeleted)
    }

    @Test
    fun `streams live SSE events from MockWebServer and ignores ping heartbeats`() = kotlinx.coroutines.runBlocking {
        val sseBody = buildString {
            append(": connected\n\n")
            append("event: ping\ndata: {}\n\n")
            append("data: {\"channel\":\"book\",\"event\":{\"type\":\"bookCreated\",\"bookUuid\":\"uuid-777\"}}\n\n")
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream; charset=utf-8")
                .setBody(sseBody)
        )

        val deferred = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            withTimeout(5_000L) { sseClient.events.first() }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        sseClient.connect(serverId = 5L, baseUrl = baseUrl, bearerToken = "jwt-sse")

        val received = deferred.await()
        assertTrue(received is StorytellerLiveEvent.BookCreated)
        assertEquals("uuid-777", (received as StorytellerLiveEvent.BookCreated).bookUuid)
        assertEquals(5L, received.serverId)

        val request = server.takeRequest()
        assertEquals("/api/v2/events", request.path)
        assertEquals("text/event-stream", request.getHeader("Accept"))
        assertEquals("Bearer jwt-sse", request.getHeader("Authorization"))
    }
}
