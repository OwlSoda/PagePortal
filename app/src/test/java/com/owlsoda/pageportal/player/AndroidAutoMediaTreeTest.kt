package com.owlsoda.pageportal.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaConstants
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.owlsoda.pageportal.core.database.PagePortalDatabase
import com.owlsoda.pageportal.core.database.entity.BookEntity
import com.owlsoda.pageportal.core.database.entity.CollectionEntity
import com.owlsoda.pageportal.core.database.entity.ProgressEntity
import com.owlsoda.pageportal.core.database.entity.ServerEntity
import com.owlsoda.pageportal.core.database.entity.ShelfEntity
import com.owlsoda.pageportal.services.ServiceManager
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * Exhaustive automated verification suite for Android Auto browsing, voice search,
 * offline prioritization, numeric series ordering, content-provider artwork URIs,
 * pagination bounds, and playback resumption.
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class AndroidAutoMediaTreeTest {

    private lateinit var db: PagePortalDatabase
    private lateinit var serviceManager: ServiceManager
    private lateinit var mediaTree: AndroidAutoMediaTree
    private var serverId: Long = 0L
    private var tempAudioFile: File? = null

    @Before
    fun setup() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, PagePortalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        serviceManager = mockk(relaxed = true)
        coEvery { serviceManager.getService(any()) } returns null

        mediaTree = AndroidAutoMediaTree(
            bookDao = db.bookDao(),
            progressDao = db.progressDao(),
            shelfDao = db.shelfDao(),
            collectionDao = db.collectionDao(),
            serviceManager = serviceManager
        )

        serverId = db.serverDao().insertServer(
            ServerEntity(
                serviceType = "STORYTELLER",
                serverUrl = "https://st.example.com",
                username = "driver",
                authToken = "__ENCRYPTED__",
                userId = "u1",
                displayName = "Storyteller"
            )
        )
        tempAudioFile = File.createTempFile("auto_downloaded_book", ".m4b").apply {
            writeBytes(ByteArray(32))
        }
    }

    @After
    fun teardown() {
        db.close()
        tempAudioFile?.delete()
    }

    @Test
    fun `root exposes 4 Android Auto top-level tabs and valid content style hints`() = runTest {
        val root = mediaTree.getRootItem()
        assertEquals(AndroidAutoMediaTree.ROOT_ID, root.mediaId)
        assertEquals(true, root.mediaMetadata.isBrowsable)
        assertEquals(false, root.mediaMetadata.isPlayable)
        assertEquals(
            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM,
            root.mediaMetadata.extras?.getInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE)
        )

        val tabs = mediaTree.getChildren(AndroidAutoMediaTree.ROOT_ID, page = 0, pageSize = 20)
        assertEquals(4, tabs.size)
        assertEquals(
            listOf(
                AndroidAutoMediaTree.TAB_CONTINUE,
                AndroidAutoMediaTree.TAB_DOWNLOADED,
                AndroidAutoMediaTree.TAB_SERIES,
                AndroidAutoMediaTree.TAB_LIBRARY
            ),
            tabs.map { it.mediaId }
        )
    }

    @Test
    fun `continue reading, downloaded, series numeric sort, shelves, collections, and artwork URIs all work`() = runTest {
        val b10 = db.bookDao().insertBook(
            BookEntity(
                serverId = serverId,
                serviceBookId = "svc-10",
                title = "Expanse Book 10",
                authors = """["James S. A. Corey"]""",
                series = "The Expanse",
                seriesIndex = "10",
                hasAudiobook = true,
                audiobookUrl = "https://st.example.com/api/v2/books/svc-10/files?format=audiobook"
            )
        )
        val b2 = db.bookDao().insertBook(
            BookEntity(
                serverId = serverId,
                serviceBookId = "svc-2",
                title = "Caliban's War",
                authors = """["James S. A. Corey"]""",
                series = "The Expanse",
                seriesIndex = "2",
                hasReadAloud = true,
                isAudiobookDownloaded = true,
                localFilePath = tempAudioFile!!.absolutePath
            )
        )
        val b1 = db.bookDao().insertBook(
            BookEntity(
                serverId = serverId,
                serviceBookId = "svc-1",
                title = "Leviathan Wakes",
                authors = """["James S. A. Corey"]""",
                series = "The Expanse",
                seriesIndex = "1",
                hasAudiobook = true,
                audiobookUrl = "https://st.example.com/api/v2/books/svc-1/files?format=audiobook"
            )
        )
        // Ebook-only book MUST NOT appear in Android Auto audio lists
        db.bookDao().insertBook(
            BookEntity(
                serverId = serverId,
                serviceBookId = "svc-ebook-only",
                title = "Text Only Novel",
                authors = """["Author X"]""",
                hasEbook = true,
                hasAudiobook = false,
                hasReadAloud = false
            )
        )

        db.progressDao().insertProgress(
            ProgressEntity(
                bookId = b2,
                currentPosition = 123_456L,
                currentChapter = 3,
                percentComplete = 45f,
                isFinished = false,
                lastUpdated = 2_000L
            )
        )
        db.progressDao().insertProgress(
            ProgressEntity(
                bookId = b1,
                currentPosition = 10_000L,
                currentChapter = 0,
                percentComplete = 5f,
                isFinished = false,
                lastUpdated = 1_000L
            )
        )
        db.shelfDao().upsertAll(
            listOf(ShelfEntity(serverId = serverId, remoteUuid = "sh-1", name = "Road Trip", bookCount = 3))
        )
        db.collectionDao().insertCollection(
            CollectionEntity(serverId = serverId, serviceId = "col-1", name = "Sci-Fi", bookIds = """["svc-1","svc-2"]""")
        )

        // 1. Continue Reading: ordered by most recent lastUpdated (b2 then b1), uses ContentProvider artwork URI
        val continueItems = mediaTree.getChildren(AndroidAutoMediaTree.TAB_CONTINUE, 0, 20)
        assertEquals(listOf("book:$b2", "book:$b1"), continueItems.map { it.mediaId })
        val firstContinue = continueItems.first()
        assertEquals("James S. A. Corey", firstContinue.mediaMetadata.artist)
        assertEquals(AutoArtworkProvider.uriForBook(b2), firstContinue.mediaMetadata.artworkUri)
        assertTrue(firstContinue.mediaMetadata.subtitle.toString().contains("45%"))
        assertEquals(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK, firstContinue.mediaMetadata.mediaType)
        assertEquals(true, firstContinue.mediaMetadata.isPlayable)

        // 2. Downloaded tab: ONLY locally downloaded audio/readaloud (b2)
        val downloaded = mediaTree.getChildren(AndroidAutoMediaTree.TAB_DOWNLOADED, 0, 20)
        assertEquals(listOf("book:$b2"), downloaded.map { it.mediaId })

        // 3. Series tab: numeric ordering (1, 2, 10 — NOT 1, 10, 2!)
        val seriesFolders = mediaTree.getChildren(AndroidAutoMediaTree.TAB_SERIES, 0, 20)
        assertEquals(1, seriesFolders.size)
        assertEquals("The Expanse", seriesFolders.first().mediaMetadata.title)
        val seriesBooks = mediaTree.getChildren(seriesFolders.first().mediaId, 0, 20)
        assertEquals(listOf("book:$b1", "book:$b2", "book:$b10"), seriesBooks.map { it.mediaId })

        // 4. Library tab exposes All Audiobooks, Shelves, and Collections (excluding ebook-only book!)
        val libFolders = mediaTree.getChildren(AndroidAutoMediaTree.TAB_LIBRARY, 0, 20)
        assertEquals(
            listOf(
                AndroidAutoMediaTree.FOLDER_ALL_BOOKS,
                AndroidAutoMediaTree.FOLDER_SHELVES,
                AndroidAutoMediaTree.FOLDER_COLLECTIONS
            ),
            libFolders.map { it.mediaId }
        )
        val allAudio = mediaTree.getChildren(AndroidAutoMediaTree.FOLDER_ALL_BOOKS, 0, 20)
        assertEquals(3, allAudio.size)
        assertFalse(allAudio.any { it.mediaMetadata.title == "Text Only Novel" })

        val shelves = mediaTree.getChildren(AndroidAutoMediaTree.FOLDER_SHELVES, 0, 20)
        assertEquals("Road Trip", shelves.first().mediaMetadata.title)

        val collections = mediaTree.getChildren(AndroidAutoMediaTree.FOLDER_COLLECTIONS, 0, 20)
        val sciFiBooks = mediaTree.getChildren(collections.first().mediaId, 0, 20)
        assertEquals(2, sciFiBooks.size)

        // 5. Pagination bounds
        val page0 = mediaTree.getChildren(AndroidAutoMediaTree.FOLDER_ALL_BOOKS, page = 0, pageSize = 2)
        val page1 = mediaTree.getChildren(AndroidAutoMediaTree.FOLDER_ALL_BOOKS, page = 1, pageSize = 2)
        val pageOob = mediaTree.getChildren(AndroidAutoMediaTree.FOLDER_ALL_BOOKS, page = 5, pageSize = 2)
        assertEquals(2, page0.size)
        assertEquals(1, page1.size)
        assertTrue(pageOob.isEmpty())

        // 6. Voice search matches title, author, series and prioritizes downloaded
        val voiceResults = mediaTree.search("Caliban")
        assertEquals(listOf("book:$b2"), voiceResults.map { it.mediaId })
        val authorResults = mediaTree.search("Corey")
        assertEquals(3, authorResults.size)
        assertEquals("book:$b2", authorResults.first().mediaId) // Downloaded prioritized first

        // 7. Playback resumption returns most recent unfinished book (b2) with saved position 123_456ms & local file URI
        val resumed = mediaTree.getMostRecentPlayableBook()
        assertNotNull(resumed)
        assertEquals(b2, resumed!!.bookId)
        assertEquals(123_456L, resumed.resumePositionMs)
        assertEquals("file", resumed.mediaItems.first().localConfiguration?.uri?.scheme)

        // 8. Remote streaming resolution for non-downloaded book (b1)
        val streamed = mediaTree.resolvePlayableBook(b1)
        assertNotNull(streamed)
        assertEquals(10_000L, streamed!!.resumePositionMs)
        assertEquals("https", streamed.mediaItems.first().localConfiguration?.uri?.scheme)
    }
}
