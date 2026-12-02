package com.owlsoda.pageportal.services.storyteller.v3

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class StorytellerV3ApiTest {

    private lateinit var server: MockWebServer
    private lateinit var api: StorytellerV3Api

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
        val factory = StorytellerV3ClientFactory(OkHttpClient())
        api = factory.forBaseUrl(server.url("/").toString())
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    @Test
    fun `parses Storyteller v3 books with series, status, readaloud, and unknown fields`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    [
                      {
                        "uuid": "book-1",
                        "title": "Dune",
                        "subtitle": "Book One",
                        "language": "en",
                        "duration": 75600.5,
                        "unknownFutureField": { "nested": true },
                        "authors": [{"uuid": "a1", "name": "Frank Herbert"}],
                        "narrators": [{"uuid": "n1", "name": "Scott Brick"}],
                        "series": [{"uuid": "s1", "name": "Dune Chronicles", "position": 1.0}],
                        "status": {"uuid": "st1", "name": "Reading", "isDefault": true},
                        "readaloud": {"uuid": "r1", "status": "ALIGNED", "filepath": "/books/dune.epub"}
                      }
                    ]
                    """.trimIndent()
                )
        )

        val books = api.listBooks(search = "Dune", orderBy = "title", orderDirection = "asc", limit = 25, offset = 0)
        val req = server.takeRequest()

        assertTrue(req.path!!.contains("search=Dune"))
        assertTrue(req.path!!.contains("orderBy=title"))
        assertEquals(1, books.size)
        val book = books.first()
        assertEquals("book-1", book.resolvedUuid)
        assertEquals("Frank Herbert", book.authors.first().name)
        assertEquals("1", book.series.first().resolvedPosition)
        assertEquals("Reading", book.status?.name)
        assertTrue(book.readaloud!!.isReady)
    }

    @Test
    fun `parses v3 static and dynamic shelves and home stats`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                [
                  {"uuid": "sh-1", "name": "Favorites", "filter": null, "bookCount": 12},
                  {"uuid": "sh-2", "name": "Short Sci-Fi", "filter": {"type": "and", "children": []}, "bookCount": 4}
                ]
                """.trimIndent()
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"inProgress":3,"finishedThisYear":19,"inLibrary":240,"tags":42,"authors":85}"""
            )
        )

        val shelves = api.listShelves()
        val stats = api.getHomeStats()

        assertEquals(2, shelves.size)
        assertFalse(shelves[0].isDynamic)
        assertTrue(shelves[1].isDynamic)
        assertEquals(3, stats.inProgress)
        assertEquals(19, stats.finishedThisYear)
        assertEquals(240, stats.inLibrary)
    }

    @Test
    fun `handles Storyteller v3 ProgressionDocument POST 201 and 409 Conflict`() = runTest {
        val doc = ProgressionDocument(
            title = "Chapter 3",
            modified = "2026-12-02T18:30:00Z",
            device = ProgressionDevice(id = "https://pageportal.app/android", name = "Pixel Fold"),
            progression = 0.42,
            references = listOf("OEBPS/Text/ch3.xhtml#char=1200", "audio/ch3.opus#t=42.5")
        )

        server.enqueue(
            MockResponse().setResponseCode(201).setBody(
                """
                {
                  "title": "Chapter 3",
                  "modified": "2026-12-02T18:30:00Z",
                  "device": {"id": "https://pageportal.app/android", "name": "Pixel Fold"},
                  "progression": 0.42,
                  "references": ["OEBPS/Text/ch3.xhtml#char=1200", "audio/ch3.opus#t=42.5"]
                }
                """.trimIndent()
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(409).setBody("""{"message":"Newer progression exists"}""")
        )

        val okResp = api.postV3Progress("uuid-1", "readaloud", doc)
        val conflictResp = api.postV3Progress("uuid-1", "readaloud", doc)

        assertEquals(201, okResp.code())
        assertTrue(okResp.body()!!.string().contains("\"progression\": 0.42"))
        assertEquals(409, conflictResp.code())
    }
}
