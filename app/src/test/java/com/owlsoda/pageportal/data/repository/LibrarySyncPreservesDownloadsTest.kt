package com.owlsoda.pageportal.data.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.owlsoda.pageportal.core.database.PagePortalDatabase
import com.owlsoda.pageportal.core.database.entity.BookEntity
import com.owlsoda.pageportal.core.database.entity.ProgressEntity
import com.owlsoda.pageportal.core.database.entity.ReadingVisitEntity
import com.owlsoda.pageportal.core.database.entity.ServerEntity
import com.owlsoda.pageportal.services.ServiceBook
import com.owlsoda.pageportal.services.ServiceType
import com.owlsoda.pageportal.util.DownloadUtils
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LibrarySyncPreservesDownloadsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: PagePortalDatabase

    @Before
    fun setup() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            PagePortalDatabase::class.java
        ).allowMainThreadQueries().build()
    }

    @After
    fun teardown() {
        db.close()
    }

    @Test
    fun `mergeRemoteBookWithLocal preserves all download flags, URLs, processing fields, and addedAt`() {
        val existing = BookEntity(
            id = 42L,
            serverId = 1L,
            unifiedBookId = 99L,
            isManuallyLinked = true,
            serviceBookId = "uuid-fires",
            title = "The Fires of December",
            authors = """["Brandon Sanderson"]""",
            hasEbook = true,
            hasAudiobook = true,
            hasReadAloud = true,
            addedAt = 1_700_000_000_000L,
            isAudiobookDownloaded = false,
            isEbookDownloaded = true,
            isReadAloudDownloaded = true,
            audiobookUrl = "https://example.com/audio",
            ebookUrl = "https://example.com/ebook",
            syncedUrl = "https://example.com/readaloud",
            processingStatus = "ALIGNED",
            processingStage = "SPLIT_TRACKS",
            processingProgress = 1.0f,
            downloadStatus = "COMPLETED",
            localFilePath = "/data/files/Brandon Sanderson/The Fires of December (readaloud).epub",
            downloadProgress = 1.0f
        )

        val remote = ServiceBook(
            serviceId = "uuid-fires",
            serviceType = ServiceType.STORYTELLER,
            title = "The Fires of December",
            authors = listOf("Brandon Sanderson"),
            hasEbook = true,
            hasAudiobook = true,
            hasReadAloud = true
        )

        val merged = LibraryRepository.mergeRemoteBookWithLocal(
            serverId = 1L,
            searchBook = remote,
            existing = existing
        )

        assertEquals(42L, merged.id)
        assertEquals(99L, merged.unifiedBookId)
        assertTrue(merged.isManuallyLinked)
        assertEquals(1_700_000_000_000L, merged.addedAt)
        assertTrue(merged.isReadAloudDownloaded)
        assertTrue(merged.isEbookDownloaded)
        assertEquals("COMPLETED", merged.downloadStatus)
        assertEquals(existing.localFilePath, merged.localFilePath)
        assertEquals(1.0f, merged.downloadProgress)
        assertEquals("ALIGNED", merged.processingStatus)
        assertEquals("https://example.com/readaloud", merged.syncedUrl)
    }

    @Test
    fun `reconcileEntityWithDisk restores ReadAloud downloaded flag from file already on disk`() {
        val filesDir = tempFolder.newFolder("files")
        val book = BookEntity(
            id = 7L,
            serverId = 1L,
            serviceBookId = "uuid-martian",
            title = "The Martian",
            authors = """["Andy Weir"]""",
            hasReadAloud = true,
            isReadAloudDownloaded = false,
            downloadStatus = "NONE",
            localFilePath = null
        )

        val expectedFile = DownloadUtils.getFilePath(filesDir, book, DownloadUtils.DownloadFormat.READALOUD)
        expectedFile.parentFile?.mkdirs()
        expectedFile.writeText("mock-epub-zip-bytes")

        val reconciled = LibraryRepository.reconcileEntityWithDisk(book, filesDir)

        assertTrue(reconciled.isReadAloudDownloaded)
        assertEquals("COMPLETED", reconciled.downloadStatus)
        assertEquals(expectedFile.absolutePath, reconciled.localFilePath)
        assertEquals(1.0f, reconciled.downloadProgress)
    }

    @Test
    fun `BookDao upsertBooks updates existing book without triggering ON DELETE CASCADE on progress or visits`() = runTest {
        val serverId = db.serverDao().insertServer(
            ServerEntity(
                serviceType = "STORYTELLER",
                serverUrl = "https://storyteller.example.com",
                username = "tester",
                displayName = "Storyteller",
                authToken = "test-token",
                userId = "user-1"
            )
        )
        val bookId = db.bookDao().insertBook(
            BookEntity(
                serverId = serverId,
                serviceBookId = "uuid-recursion",
                title = "Recursion",
                authors = """["Blake Crouch"]""",
                hasReadAloud = true,
                isReadAloudDownloaded = true,
                downloadStatus = "COMPLETED",
                localFilePath = "/files/Recursion (readaloud).epub",
                downloadProgress = 1.0f
            )
        )
        db.progressDao().insertProgress(
            ProgressEntity(
                bookId = bookId,
                percentComplete = 42.5f,
                locatorHref = "OEBPS/ch5.xhtml"
            )
        )
        db.readingVisitDao().insertVisit(
            ReadingVisitEntity(
                bookId = bookId,
                startedAt = 1000L,
                endedAt = 2000L,
                endHref = "OEBPS/ch5.xhtml",
                endProgression = 0.425f,
                source = ReadingVisitEntity.SOURCE_READALOUD
            )
        )

        // Simulate a library sync upserting updated description while preserving download fields
        val existing = db.bookDao().getBookByServiceId(serverId, "uuid-recursion")!!
        val updated = LibraryRepository.mergeRemoteBookWithLocal(
            serverId = serverId,
            searchBook = ServiceBook(
                serviceId = "uuid-recursion",
                serviceType = ServiceType.STORYTELLER,
                title = "Recursion",
                authors = listOf("Blake Crouch"),
                description = "Updated description from server",
                hasReadAloud = true
            ),
            existing = existing
        )
        db.bookDao().upsertBooks(listOf(updated))

        val afterBook = db.bookDao().getBookById(bookId)
        assertNotNull(afterBook)
        assertTrue("isReadAloudDownloaded must survive syncLibrary upsert", afterBook!!.isReadAloudDownloaded)
        assertEquals("Updated description from server", afterBook.description)

        val afterProgress = db.progressDao().getProgressByBookId(bookId)
        assertNotNull("Progress row must NOT be cascade-deleted by syncLibrary upsert", afterProgress)
        assertEquals(42.5f, afterProgress!!.percentComplete)

        val afterVisits = db.readingVisitDao().observeVisitsForBook(bookId).first()
        assertEquals("ReadingVisit rows must NOT be cascade-deleted", 1, afterVisits.size)
    }
}
