package com.owlsoda.pageportal.widget

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.owlsoda.pageportal.core.database.PagePortalDatabase
import com.owlsoda.pageportal.core.database.entity.BookEntity
import com.owlsoda.pageportal.core.database.entity.ProgressEntity
import com.owlsoda.pageportal.core.database.entity.ServerEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ContinueReadingWidgetTest {

    private lateinit var context: Context
    private lateinit var db: PagePortalDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, PagePortalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `resolves most recent in-progress book and builds RemoteViews cleanly`() = runBlocking {
        val serverId = db.serverDao().insertServer(
            ServerEntity(
                serviceType = "STORYTELLER",
                serverUrl = "https://books.example.com",
                username = "u",
                authToken = "t",
                userId = "u1",
                displayName = "Storyteller"
            )
        )
        val finishedBook = db.bookDao().insertBook(
            BookEntity(serverId = serverId, serviceBookId = "b1", title = "Finished Book", authors = "[\"Author A\"]", hasAudiobook = true)
        )
        val activeBook = db.bookDao().insertBook(
            BookEntity(serverId = serverId, serviceBookId = "b2", title = "Project Hail Mary", authors = "[\"Andy Weir\"]", hasReadAloud = true)
        )

        db.progressDao().insertProgress(
            ProgressEntity(bookId = finishedBook, percentComplete = 100f, isFinished = true, lastUpdated = 9000L)
        )
        db.progressDao().insertProgress(
            ProgressEntity(bookId = activeBook, percentComplete = 63.4f, isFinished = false, lastUpdated = 5000L)
        )

        val snapshot = ContinueReadingWidgetProvider.resolveSnapshot(db.bookDao(), db.progressDao())
        assertNotNull(snapshot)
        assertEquals(activeBook, snapshot?.bookId)
        assertEquals("Project Hail Mary", snapshot?.title)
        assertEquals("Andy Weir", snapshot?.author)
        assertEquals(63, snapshot?.progressPercent)
        assertTrue(snapshot!!.hasAudio)

        val views = ContinueReadingWidgetProvider.buildRemoteViews(context, snapshot)
        assertNotNull(views)
    }

    @Test
    fun `handles empty library gracefully when building widget RemoteViews`() = runBlocking {
        val snapshot = ContinueReadingWidgetProvider.resolveSnapshot(db.bookDao(), db.progressDao())
        assertNull(snapshot)

        val views = ContinueReadingWidgetProvider.buildRemoteViews(context, null)
        assertNotNull(views)
    }
}
