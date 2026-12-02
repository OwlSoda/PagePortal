package com.owlsoda.pageportal.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.owlsoda.pageportal.core.database.PagePortalDatabase
import com.owlsoda.pageportal.core.database.entity.BookEntity
import com.owlsoda.pageportal.core.database.entity.ProgressEntity
import com.owlsoda.pageportal.core.database.entity.ServerEntity
import com.owlsoda.pageportal.services.storyteller.v3.StorytellerV3ClientFactory
import kotlinx.coroutines.runBlocking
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
class StorytellerProgressSyncEngineTest {

    private lateinit var db: PagePortalDatabase
    private lateinit var mockServer: MockWebServer
    private lateinit var engine: StorytellerProgressSyncEngine

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, PagePortalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        mockServer = MockWebServer()
        mockServer.start()

        val factory = StorytellerV3ClientFactory(OkHttpClient.Builder().build())
        engine = StorytellerProgressSyncEngine(
            bookDao = db.bookDao(),
            serverDao = db.serverDao(),
            progressDao = db.progressDao(),
            readingVisitDao = db.readingVisitDao(),
            clientFactory = factory
        )
    }

    @After
    fun tearDown() {
        db.close()
        mockServer.shutdown()
    }

    private suspend fun seedBook(supportsV3: Boolean): Long {
        val serverId = db.serverDao().insertServer(
            ServerEntity(
                serviceType = "STORYTELLER",
                serverUrl = mockServer.url("/").toString().trimEnd('/'),
                username = "reader",
                authToken = "token",
                userId = "u1",
                displayName = "Test Storyteller",
                supportsV3Progress = supportsV3
            )
        )
        return db.bookDao().insertBook(
            BookEntity(
                serverId = serverId,
                serviceBookId = "uuid-book-42",
                title = "The Left Hand of Darkness",
                authors = "[\"Ursula K. Le Guin\"]",
                hasReadAloud = true
            )
        )
    }

    @Test
    fun `pushes V3 ProgressionDocument and marks progress synced on HTTP 201`() = runBlocking {
        val bookId = seedBook(supportsV3 = true)
        val local = ProgressEntity(
            bookId = bookId,
            currentPosition = 125_000L,
            currentChapter = 3,
            percentComplete = 42.5f,
            lastUpdated = 1_760_000_000_000L,
            locatorHref = "Text/chapter3.xhtml",
            fragmentId = "s42",
            syncFormat = "readaloud"
        )
        db.progressDao().insertProgress(local)

        mockServer.enqueue(MockResponse().setResponseCode(201))

        val outcome = engine.pushOrResolveConflict(
            bookId = bookId,
            localProgress = local,
            audioHref = "Audio/chapter3.mp3",
            chapterTitle = "Chapter 3"
        )

        assertEquals(StorytellerProgressSyncEngine.SyncOutcome.Pushed, outcome)
        val req = mockServer.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/api/v3/books/uuid-book-42/progress?format=readaloud", req.path)
        val body = req.body.readUtf8()
        assertTrue(body.contains("\"Text/chapter3.xhtml#s42\""))
        assertTrue(body.contains("\"Audio/chapter3.mp3#t=125.0\""))

        val stored = db.progressDao().getProgressByBookId(bookId)
        assertNotNull(stored?.syncedAt)
    }

    @Test
    fun `handles V3 HTTP 409 conflict with non-destructive snapshot and 1-tap undo restore`() = runBlocking {
        val bookId = seedBook(supportsV3 = true)
        val local = ProgressEntity(
            bookId = bookId,
            currentPosition = 60_000L,
            currentChapter = 2,
            percentComplete = 20.0f,
            lastUpdated = 1_760_000_000_000L,
            locatorHref = "Text/chapter2.xhtml",
            locatorCfi = "epubcfi(/6/4!/4/2)",
            fragmentId = "s10",
            syncFormat = "readaloud"
        )
        db.progressDao().insertProgress(local)

        // 1. POST returns 409 Conflict
        mockServer.enqueue(MockResponse().setResponseCode(409))
        // 2. GET returns newer position from iPad
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """
                    {
                      "title": "Chapter 7",
                      "modified": "2026-12-01T20:00:00Z",
                      "device": { "id": "https://storyteller.app/web", "name": "Storyteller Web" },
                      "progression": 0.68,
                      "references": ["Text/chapter7.xhtml#s99", "Audio/chapter7.mp3#t=420.5"]
                    }
                    """.trimIndent()
                )
        )

        val outcome = engine.pushOrResolveConflict(bookId = bookId, localProgress = local)
        assertTrue(outcome is StorytellerProgressSyncEngine.SyncOutcome.PulledRemoteWithUndo)
        val pulled = outcome as StorytellerProgressSyncEngine.SyncOutcome.PulledRemoteWithUndo
        assertEquals("Storyteller Web", pulled.remoteDeviceName)
        assertEquals("Text/chapter7.xhtml", pulled.remoteProgress.locatorHref)
        assertEquals("s99", pulled.remoteProgress.fragmentId)
        assertEquals(420_500L, pulled.remoteProgress.currentPosition)
        assertEquals(68.0f, pulled.remoteProgress.percentComplete, 0.1f)

        // Verify Reading Timeline recorded both the pre-jump snapshot and the remote sync jump
        val visits = db.readingVisitDao().getVisitsForBook(bookId)
        assertEquals(2, visits.size)

        // Perform 1-tap Undo Jump!
        val restored = engine.restoreFromVisit(bookId, pulled.undoVisitId)
        assertNotNull(restored)
        assertEquals("Text/chapter2.xhtml", restored?.locatorHref)
        assertEquals("epubcfi(/6/4!/4/2)", restored?.locatorCfi)
        assertEquals("s10", restored?.fragmentId)
        assertEquals(60_000L, restored?.currentPosition)
        assertEquals(20.0f, restored!!.percentComplete, 0.1f)
    }

    @Test
    fun `falls back to V2 positions endpoint with valid non-empty href when V3 unsupported`() = runBlocking {
        val bookId = seedBook(supportsV3 = false)
        val local = ProgressEntity(
            bookId = bookId,
            currentPosition = 30_000L,
            currentChapter = 1,
            percentComplete = 12.0f,
            lastUpdated = 1_760_000_000_000L,
            locatorHref = null, // Ensure fallback synthesizes non-empty href
            syncFormat = "ebook"
        )
        db.progressDao().insertProgress(local)
        mockServer.enqueue(MockResponse().setResponseCode(204))

        val outcome = engine.pushOrResolveConflict(bookId = bookId, localProgress = local)
        assertEquals(StorytellerProgressSyncEngine.SyncOutcome.Pushed, outcome)

        val req = mockServer.takeRequest()
        assertEquals("/api/v2/books/uuid-book-42/positions", req.path)
        val body = req.body.readUtf8()
        assertTrue(body.contains("\"href\":\"chapter_1.xhtml\""))
    }
}
