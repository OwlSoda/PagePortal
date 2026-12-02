package com.owlsoda.pageportal.services.storyteller

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class StorytellerCapabilityProberTest {

    private lateinit var mockWebServer: MockWebServer
    private lateinit var prober: StorytellerCapabilityProber

    @Before
    fun setup() {
        mockWebServer = MockWebServer()
        mockWebServer.start()
        prober = StorytellerCapabilityProber(OkHttpClient())
    }

    @After
    fun teardown() {
        mockWebServer.shutdown()
    }

    @Test
    fun `detects Storyteller v3 capabilities and user permissions`() = runTest {
        mockWebServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/api/v2/server" -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"version":"3.0.0-beta.62"}""")
                    "/api/v2/user" -> MockResponse()
                        .setResponseCode(200)
                        .setBody(
                            """
                            {
                              "id": "u-1",
                              "username": "alice",
                              "permissions": {
                                "bookCreate": true,
                                "bookRead": true,
                                "bookProcess": true,
                                "bookDownload": true,
                                "bookList": true,
                                "bookDelete": false,
                                "bookUpdate": true,
                                "collectionCreate": true,
                                "settingsUpdate": false
                              }
                            }
                            """.trimIndent()
                        )
                    "/api/v3/books/probe/progress?format=ebook" -> MockResponse()
                        .setResponseCode(400) // Route exists, UUID invalid
                    "/api/v2/shelves" -> MockResponse()
                        .setResponseCode(200)
                        .setBody("[]")
                    "/api/v2/device/start" -> MockResponse()
                        .setResponseCode(405) // POST-only route exists
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val baseUrl = mockWebServer.url("/").toString().trimEnd('/')
        val caps = prober.probe(baseUrl, bearerToken = "test-jwt")

        assertEquals("3.0.0-beta.62", caps.serverVersion)
        assertTrue(caps.isV3OrNewer)
        assertTrue(caps.supportsV3Progress)
        assertTrue(caps.supportsShelves)
        assertTrue(caps.supportsDeviceAuth)
        assertTrue(caps.supportsSseEvents)
        assertTrue(caps.supportsAlignmentReports)
        assertTrue(caps.permissions.bookProcess)
        assertTrue(caps.permissions.bookUpdate)
        assertFalse(caps.permissions.bookDelete)
    }

    @Test
    fun `gracefully falls back when connected to Storyteller v2 server`() = runTest {
        mockWebServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/api/v2/server" -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"version":"2.14.0"}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val baseUrl = mockWebServer.url("/").toString().trimEnd('/')
        val caps = prober.probe(baseUrl, bearerToken = "test-jwt")

        assertEquals("2.14.0", caps.serverVersion)
        assertFalse(caps.isV3OrNewer)
        assertFalse(caps.supportsV3Progress)
        assertFalse(caps.supportsShelves)
        assertFalse(caps.supportsDeviceAuth)
        assertFalse(caps.supportsSseEvents)
        assertFalse(caps.supportsAlignmentReports)
    }
}
