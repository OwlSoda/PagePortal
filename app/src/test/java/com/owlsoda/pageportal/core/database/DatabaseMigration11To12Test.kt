package com.owlsoda.pageportal.core.database

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.owlsoda.pageportal.core.database.entity.ReadingVisitEntity
import com.owlsoda.pageportal.di.DatabaseModule
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DatabaseMigration11To12Test {

    @Test
    fun `MIGRATION_11_12 preserves progress rows and creates reading_visits table`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_11_12_test.db"
        context.deleteDatabase(dbName)

        // Create a v11 database directly via SQLiteDatabase matching v11 progress schema
        val rawPath = context.getDatabasePath(dbName)
        rawPath.parentFile?.mkdirs()
        val sqlite = SQLiteDatabase.openOrCreateDatabase(rawPath, null)
        sqlite.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `servers` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `serviceType` TEXT NOT NULL,
                `serverUrl` TEXT NOT NULL,
                `username` TEXT NOT NULL,
                `authToken` TEXT,
                `userId` TEXT,
                `displayName` TEXT NOT NULL,
                `isActive` INTEGER NOT NULL,
                `createdAt` INTEGER NOT NULL,
                `lastSyncAt` INTEGER,
                `localServerUrl` TEXT DEFAULT NULL,
                `serverVersion` TEXT DEFAULT NULL,
                `supportsV3Progress` INTEGER NOT NULL DEFAULT 0,
                `supportsShelves` INTEGER NOT NULL DEFAULT 0,
                `supportsSse` INTEGER NOT NULL DEFAULT 0,
                `permissionsJson` TEXT DEFAULT NULL
            )
            """.trimIndent()
        )
        sqlite.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `unified_books` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `title` TEXT NOT NULL,
                `author` TEXT NOT NULL,
                `coverUrl` TEXT,
                `audiobookCoverUrl` TEXT,
                `description` TEXT,
                `series` TEXT,
                `seriesIndex` TEXT,
                `lastUpdated` INTEGER NOT NULL,
                `isFinished` INTEGER NOT NULL,
                `lastProgress` REAL NOT NULL,
                `lastSyncAt` INTEGER NOT NULL
            )
            """.trimIndent()
        )
        sqlite.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `books` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `serverId` INTEGER NOT NULL,
                `unifiedBookId` INTEGER,
                `isManuallyLinked` INTEGER NOT NULL,
                `serviceBookId` TEXT NOT NULL,
                `title` TEXT NOT NULL,
                `authors` TEXT NOT NULL,
                `narrators` TEXT NOT NULL,
                `description` TEXT,
                `coverUrl` TEXT,
                `audiobookCoverUrl` TEXT,
                `series` TEXT,
                `seriesIndex` TEXT,
                `hasEbook` INTEGER NOT NULL,
                `hasAudiobook` INTEGER NOT NULL,
                `hasReadAloud` INTEGER NOT NULL,
                `duration` INTEGER,
                `publishedYear` INTEGER,
                `tags` TEXT NOT NULL,
                `isbn` TEXT,
                `asin` TEXT,
                `addedAt` INTEGER NOT NULL,
                `updatedAt` INTEGER NOT NULL,
                `lastSyncAt` INTEGER NOT NULL,
                `isAudiobookDownloaded` INTEGER NOT NULL,
                `isEbookDownloaded` INTEGER NOT NULL,
                `isReadAloudDownloaded` INTEGER NOT NULL,
                `audiobookUrl` TEXT,
                `ebookUrl` TEXT,
                `syncedUrl` TEXT,
                `processingStatus` TEXT,
                `processingStage` TEXT,
                `processingProgress` REAL,
                `downloadStatus` TEXT NOT NULL,
                `downloadError` TEXT,
                `localFilePath` TEXT,
                `downloadProgress` REAL NOT NULL
            )
            """.trimIndent()
        )
        sqlite.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `progress` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `bookId` INTEGER NOT NULL,
                `currentPosition` INTEGER NOT NULL,
                `currentChapter` INTEGER NOT NULL,
                `percentComplete` REAL NOT NULL,
                `isFinished` INTEGER NOT NULL,
                `lastUpdated` INTEGER NOT NULL,
                `syncedAt` INTEGER
            )
            """.trimIndent()
        )
        sqlite.execSQL("INSERT INTO `servers` (`id`, `serviceType`, `serverUrl`, `username`, `displayName`, `isActive`, `createdAt`) VALUES (1, 'STORYTELLER', 'https://example.com', 'u', 'S', 1, 100)")
        sqlite.execSQL("INSERT INTO `books` (`id`, `serverId`, `isManuallyLinked`, `serviceBookId`, `title`, `authors`, `narrators`, `hasEbook`, `hasAudiobook`, `hasReadAloud`, `tags`, `addedAt`, `updatedAt`, `lastSyncAt`, `isAudiobookDownloaded`, `isEbookDownloaded`, `isReadAloudDownloaded`, `downloadStatus`, `downloadProgress`) VALUES (7, 1, 0, 'b7', 'Dune', '[]', '[]', 1, 0, 1, '[]', 1, 1, 1, 0, 1, 1, 'COMPLETED', 1.0)")
        sqlite.execSQL("INSERT INTO `progress` (`id`, `bookId`, `currentPosition`, `currentChapter`, `percentComplete`, `isFinished`, `lastUpdated`, `syncedAt`) VALUES (1, 7, 45000, 4, 33.5, 0, 9999, 8888)")
        sqlite.version = 11
        sqlite.close()

        // Run MIGRATION_11_12 directly via SupportSQLiteOpenHelper
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(12) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(
                        db: androidx.sqlite.db.SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int
                    ) {
                        DatabaseModule.MIGRATION_11_12.migrate(db)
                    }
                })
                .build()
        )
        val migratedDb = helper.writableDatabase

        // Verify progress row survived and has new nullable locator columns
        migratedDb.query("SELECT bookId, currentPosition, percentComplete, locatorHref, locatorCfi, fragmentId, syncFormat FROM progress WHERE bookId = 7").use { c ->
            assertEquals(1, c.count)
            c.moveToFirst()
            assertEquals(7L, c.getLong(0))
            assertEquals(45_000L, c.getLong(1))
            assertEquals(33.5f, c.getFloat(2), 0.01f)
            assertNull(c.getString(3))
            assertNull(c.getString(4))
            assertNull(c.getString(5))
            assertNull(c.getString(6))
        }

        // Verify reading_visits table works
        migratedDb.execSQL(
            """
            INSERT INTO reading_visits
                (bookId, startedAt, endedAt, endHref, endAudioMs, startProgression, endProgression, source, openedByJump)
            VALUES (7, 1000, 2000, 'chapter4.xhtml', 45000, 0.30, 0.335, '${ReadingVisitEntity.SOURCE_READALOUD}', 0)
            """.trimIndent()
        )
        migratedDb.query("SELECT endHref, source FROM reading_visits WHERE bookId = 7").use { c ->
            assertEquals(1, c.count)
            c.moveToFirst()
            assertEquals("chapter4.xhtml", c.getString(0))
            assertEquals(ReadingVisitEntity.SOURCE_READALOUD, c.getString(1))
        }

        helper.close()
        context.deleteDatabase(dbName)

        // Also confirm Room opens cleanly at version 12 in-memory
        val roomDb = Room.inMemoryDatabaseBuilder(context, PagePortalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        assertNotNull(roomDb.readingVisitDao())
        roomDb.close()
    }
}
