package com.owlsoda.pageportal.network

import com.owlsoda.pageportal.core.database.dao.ServerDao
import com.owlsoda.pageportal.core.database.entity.ServerEntity
import com.owlsoda.pageportal.core.util.SecureTokenStore
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class AuthInterceptorTest {

    private lateinit var mockWebServer: MockWebServer
    private lateinit var serverDao: ServerDao
    private lateinit var secureTokenStore: SecureTokenStore
    private lateinit var cache: ServerCredentialsCache
    private lateinit var client: OkHttpClient

    @Before
    fun setup() {
        mockWebServer = MockWebServer()
        mockWebServer.start()

        serverDao = mockk()
        secureTokenStore = mockk(relaxed = true)
        every { serverDao.getActiveServers() } returns MutableStateFlow(emptyList())

        cache = ServerCredentialsCache(serverDao, secureTokenStore)
        client = OkHttpClient.Builder()
            .addInterceptor(AuthInterceptor(cache))
            .build()
    }

    @After
    fun teardown() {
        mockWebServer.shutdown()
    }

    @Test
    fun `attaches Bearer token from lock-free cache for matching server`() {
        val baseUrl = mockWebServer.url("/").toString().trimEnd('/')
        cache.upsert(serverId = 1L, serverUrl = baseUrl, token = "st-token-123")

        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        client.newCall(Request.Builder().url("$baseUrl/api/v2/books").build()).execute().use {
            assertEquals(200, it.code)
        }

        val recorded = mockWebServer.takeRequest()
        assertEquals("Bearer st-token-123", recorded.getHeader("Authorization"))
    }

    @Test
    fun `respects path prefix when multiple servers share host and port`() {
        val baseA = mockWebServer.url("/st-a").toString()
        val baseB = mockWebServer.url("/st-b").toString()
        cache.upsert(serverId = 1L, serverUrl = baseA, token = "token-a")
        cache.upsert(serverId = 2L, serverUrl = baseB, token = "token-b")

        mockWebServer.enqueue(MockResponse().setResponseCode(200))
        client.newCall(Request.Builder().url("$baseB/api/v2/books").build()).execute().close()

        assertEquals("Bearer token-b", mockWebServer.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun `does not overwrite explicit Authorization header`() {
        val baseUrl = mockWebServer.url("/").toString().trimEnd('/')
        cache.upsert(serverId = 1L, serverUrl = baseUrl, token = "cached-token")

        mockWebServer.enqueue(MockResponse().setResponseCode(200))
        val request = Request.Builder()
            .url("$baseUrl/api/v2/books")
            .header("Authorization", "Bearer explicit-token")
            .build()
        client.newCall(request).execute().close()

        assertEquals("Bearer explicit-token", mockWebServer.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun `omits Authorization header after server is removed from cache`() {
        val baseUrl = mockWebServer.url("/").toString().trimEnd('/')
        cache.upsert(serverId = 1L, serverUrl = baseUrl, token = "st-token-123")
        cache.remove(serverId = 1L)

        mockWebServer.enqueue(MockResponse().setResponseCode(200))
        client.newCall(Request.Builder().url("$baseUrl/api/v2/books").build()).execute().close()

        assertNull(mockWebServer.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun `refresh loads tokens from Room and SecureTokenStore`() = runTest {
        val baseUrl = mockWebServer.url("/").toString().trimEnd('/')
        val entity = ServerEntity(
            id = 7L,
            serviceType = "STORYTELLER",
            serverUrl = baseUrl,
            username = "reader",
            authToken = SecureTokenStore.ENCRYPTED_PLACEHOLDER,
            userId = null,
            displayName = "Storyteller"
        )
        every { serverDao.getActiveServers() } returns MutableStateFlow(listOf(entity))
        every { secureTokenStore.getToken(7L) } returns "decrypted-token"

        cache.refresh()

        assertEquals("decrypted-token", cache.resolveTokenFor(mockWebServer.url("/api/v3/books")))
    }
}
