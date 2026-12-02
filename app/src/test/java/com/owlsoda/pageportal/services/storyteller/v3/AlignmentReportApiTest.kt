package com.owlsoda.pageportal.services.storyteller.v3

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AlignmentReportApiTest {

    private lateinit var server: MockWebServer
    private lateinit var api: StorytellerV3Api

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        api = StorytellerV3ClientFactory(OkHttpClient()).forBaseUrl(server.url("/").toString())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `parses CTC alignment report and submits chapter override decision`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "bookUuid": "book-77",
                  "engine": "ctc-mms-300m",
                  "grade": "A",
                  "overallScore": 0.96,
                  "coverage": 0.98,
                  "totalChapters": 12,
                  "alignedChapters": 12,
                  "warnings": ["Chapter 4 intro music trimmed"],
                  "chapters": [
                    {
                      "href": "OEBPS/ch1.xhtml",
                      "title": "Chapter 1",
                      "grade": "A",
                      "coverage": 0.99,
                      "alignedWords": 2410,
                      "totalWords": 2430,
                      "status": "ALIGNED"
                    }
                  ]
                }
                """.trimIndent()
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "id": "dec-1",
                  "chapterHref": "OEBPS/ch1.xhtml",
                  "decision": "ACCEPT",
                  "offsetMs": 0
                }
                """.trimIndent()
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"queueLength": 2, "estimatedWaitSeconds": 240.0, "activeJobs": 1}"""
            )
        )

        val reportResp = api.getAlignmentReport("book-77")
        assertTrue(reportResp.isSuccessful)
        val report = reportResp.body()!!
        assertEquals("A", report.grade)
        assertEquals("ctc-mms-300m", report.engine)
        assertEquals(1, report.chapters.size)
        assertEquals(2410, report.chapters.first().alignedWords)
        assertEquals("Chapter 4 intro music trimmed", report.warnings.first())

        val decisionResp = api.putAlignmentDecision(
            "book-77",
            UpdateAlignmentDecisionRequest(chapterHref = "OEBPS/ch1.xhtml", decision = "ACCEPT")
        )
        assertTrue(decisionResp.isSuccessful)
        assertEquals("ACCEPT", decisionResp.body()?.decision)

        val estimateResp = api.getJobEstimate()
        assertEquals(2, estimateResp.body()?.queueLength)
        assertEquals(1, estimateResp.body()?.activeJobs)
    }
}
