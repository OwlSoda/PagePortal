package com.owlsoda.pageportal.services.storyteller.v3

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class StorytellerDeviceAuthManagerTest {

    private lateinit var server: MockWebServer
    private lateinit var manager: StorytellerDeviceAuthManager

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
        val client = OkHttpClient()
        manager = StorytellerDeviceAuthManager(StorytellerV3ClientFactory(client), client)
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    @Test
    fun `handles pending then slow_down then approval and fetches user profile`() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"authorization_pending"}"""))
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"slow_down"}"""))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"access_token":"session-jwt-xyz","token_type":"bearer"}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":"user-42","username":"owl","email":"owl@example.com"}"""
            )
        )

        val delays = mutableListOf<Long>()
        val outcome = manager.pollUntilComplete(
            serverUrl = baseUrl,
            deviceCode = "dev-code-1",
            initialIntervalSeconds = 2,
            expiresInSeconds = 120,
            delayFn = { delays.add(it) }
        )

        assertTrue(outcome is StorytellerDeviceAuthManager.PollOutcome.Approved)
        val approved = outcome as StorytellerDeviceAuthManager.PollOutcome.Approved
        assertEquals("session-jwt-xyz", approved.accessToken)
        assertEquals("owl", approved.user.displayUsername)
        // Interval should bump from 2s to 7s after slow_down
        assertEquals(listOf(2_000L, 2_000L, 7_000L), delays)
    }

    @Test
    fun `returns Denied on access_denied`() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"access_denied"}"""))

        val outcome = manager.pollUntilComplete(
            serverUrl = baseUrl,
            deviceCode = "dev-code-2",
            delayFn = {}
        )

        assertEquals(StorytellerDeviceAuthManager.PollOutcome.Denied, outcome)
    }

    @Test
    fun `returns Expired on expired_token`() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"expired_token"}"""))

        val outcome = manager.pollUntilComplete(
            serverUrl = baseUrl,
            deviceCode = "dev-code-3",
            delayFn = {}
        )

        assertEquals(StorytellerDeviceAuthManager.PollOutcome.Expired, outcome)
    }

    @Test
    fun `validateApiToken attaches Bearer token and returns profile`() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":"u-9","username":"api-reader"}"""
            )
        )

        val result = manager.validateApiToken(baseUrl, "st_live_abc123")
        val req = server.takeRequest()

        assertTrue(result.isSuccess)
        assertEquals("api-reader", result.getOrThrow().displayUsername)
        assertEquals("Bearer st_live_abc123", req.getHeader("Authorization"))
    }
}
