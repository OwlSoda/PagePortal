package com.owlsoda.pageportal.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.owlsoda.pageportal.core.database.PagePortalDatabase
import com.owlsoda.pageportal.core.database.entity.BookEntity
import com.owlsoda.pageportal.core.database.entity.ProgressEntity
import com.owlsoda.pageportal.core.database.entity.ReadingVisitEntity
import com.owlsoda.pageportal.core.database.entity.ServerEntity
import com.owlsoda.pageportal.util.DownloadUtils
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SmartDownloadPolicyTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: PagePortalDatabase
    private lateinit var policyManager: SmartDownloadPolicyManager
    private var serverId: Long = 0L

    @Before
    fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, PagePortalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        policyManager = SmartDownloadPolicyManager(db.bookDao(), db.progressDao())
        serverId = db.serverDao().insertServer(
            ServerEntity(
                serviceType = "STORYTELLER",
                serverUrl = "https://books.example.com",
                username = "reader",
                authToken = "tok",
                userId = "u1",
                displayName = "Storyteller"
            )
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `findNextInSeries uses numeric ordering across integers and fractional novellas`() = runBlocking {
        val b1 = db.bookDao().insertBook(
            BookEntity(serverId = serverId, serviceBookId = "s1", title = "Book 1", authors = "[\"Author\"]", series = "Stormlight", seriesIndex = "1")
        )
        val b2 = db.bookDao().insertBook(
            BookEntity(serverId = serverId, serviceBookId = "s2", title = "Book 2", authors = "[\"Author\"]", series = "Stormlight", seriesIndex = "2")
        )
        val b25 = db.bookDao().insertBook(
            BookEntity(serverId = serverId, serviceBookId = "s25", title = "Edgedancer", authors = "[\"Author\"]", series = "Stormlight", seriesIndex = "2.5")
        )
        val b10 = db.bookDao().insertBook(
            BookEntity(serverId = serverId, serviceBookId = "s10", title = "Book 10", authors = "[\"Author\"]", series = "Stormlight", seriesIndex = "10")
        )

        assertEquals(b2, policyManager.findNextInSeries(b1)?.id)
        assertEquals(b25, policyManager.findNextInSeries(b2)?.id)
        assertEquals(b10, policyManager.findNextInSeries(b25)?.id)
        assertNull(policyManager.findNextInSeries(b10))
    }

    @Test
    fun `finalizeEbookToReadAloudUpgrade removes plain epub while preserving progress and visits`() = runBlocking {
        val filesDir = tempFolder.newFolder("files")
        val bookId = db.bookDao().insertBook(
            BookEntity(
                serverId = serverId,
                serviceBookId = "u-book-1",
                title = "Hyperion",
                authors = "[\"Dan Simmons\"]",
                hasEbook = true,
                hasReadAloud = true,
                isEbookDownloaded = true,
                isReadAloudDownloaded = true
            )
        )
        val book = db.bookDao().getBookById(bookId)!!
        val plainEpub = DownloadUtils.getFilePath(filesDir, book, DownloadUtils.DownloadFormat.EBOOK).apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(4096) { 0x50 })
        }
        val readAloudFile = DownloadUtils.getFilePath(filesDir, book, DownloadUtils.DownloadFormat.READALOUD).apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(8192) { 0x50 })
        }

        db.progressDao().insertProgress(
            ProgressEntity(
                bookId = bookId,
                currentPosition = 0L,
                currentChapter = 5,
                percentComplete = 44.0f,
                locatorHref = "Text/ch5.xhtml",
                locatorCfi = "epubcfi(/6/10!/4/2)",
                syncFormat = "ebook"
            )
        )
        db.readingVisitDao().insertVisit(
            ReadingVisitEntity(
                bookId = bookId,
                startedAt = 1000L,
                endedAt = 2000L,
                endHref = "Text/ch5.xhtml",
                endProgression = 0.44f
            )
        )

        val freed = policyManager.finalizeEbookToReadAloudUpgrade(bookId, filesDir, readAloudFile.absolutePath)

        assertEquals(4096L, freed)
        assertFalse("Superseded plain EPUB should be deleted", plainEpub.exists())
        assertTrue("ReadAloud archive must remain", readAloudFile.exists())

        val progress = db.progressDao().getProgressByBookId(bookId)
        assertNotNull(progress)
        assertEquals("readaloud", progress?.syncFormat)
        assertEquals("Text/ch5.xhtml", progress?.locatorHref)
        assertEquals(44.0f, progress!!.percentComplete, 0.01f)
        assertEquals(1, db.readingVisitDao().getVisitsForBook(bookId).size)
    }

    @Test
    fun `evictFinishedBooks removes oldest finished downloads beyond keepLatest and keeps in-progress books`() = runBlocking {
        val filesDir = tempFolder.newFolder("evict_files")

        suspend fun seedBook(idx: Int, finished: Boolean, updatedAt: Long): Long {
            val id = db.bookDao().insertBook(
                BookEntity(
                    serverId = serverId,
                    serviceBookId = "ev-$idx",
                    title = "Volume $idx",
                    authors = "[\"Writer\"]",
                    hasAudiobook = true,
                    isAudiobookDownloaded = true
                )
            )
            val entity = db.bookDao().getBookById(id)!!
            val audioFile = DownloadUtils.getFilePath(filesDir, entity, DownloadUtils.DownloadFormat.AUDIO).apply {
                parentFile?.mkdirs()
                writeBytes(ByteArray(2048) { 1 })
            }
            db.bookDao().updateAudiobookDownloaded(id, true, audioFile.absolutePath)
            db.progressDao().insertProgress(
                ProgressEntity(
                    bookId = id,
                    percentComplete = if (finished) 100f else 50f,
                    isFinished = finished,
                    lastUpdated = updatedAt
                )
            )
            return id
        }

        val oldestFinished = seedBook(1, finished = true, updatedAt = 1000L)
        val recentFinished = seedBook(2, finished = true, updatedAt = 5000L)
        val inProgress = seedBook(3, finished = false, updatedAt = 500L)

        val report = policyManager.evictFinishedBooks(filesDir, keepLatest = 1)

        assertEquals(listOf(oldestFinished), report.evictedBookIds)
        assertEquals(2048L, report.bytesFreed)
        assertFalse(db.bookDao().getBookById(oldestFinished)!!.isAudiobookDownloaded)
        assertTrue(db.bookDao().getBookById(recentFinished)!!.isAudiobookDownloaded)
        assertTrue(db.bookDao().getBookById(inProgress)!!.isAudiobookDownloaded)
    }
}
