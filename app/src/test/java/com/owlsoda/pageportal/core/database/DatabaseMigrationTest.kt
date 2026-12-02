package com.owlsoda.pageportal.core.database

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.owlsoda.pageportal.core.database.entity.ShelfEntity
import com.owlsoda.pageportal.core.database.entity.StatusEntity
import com.owlsoda.pageportal.di.DatabaseModule
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DatabaseMigrationTest {

    @Test
    fun `MIGRATION_10_11 preserves existing servers and enables shelves and statuses tables`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_10_11_test.db"
        context.deleteDatabase(dbName)

        // 1. Create a v10 schema database with a pre-existing Storyteller server row
        val openHelper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(10) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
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
                                `lastSyncAt` INTEGER
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            INSERT INTO `servers` (`id`, `serviceType`, `serverUrl`, `username`, `authToken`, `userId`, `displayName`, `isActive`, `createdAt`, `lastSyncAt`)
                            VALUES (1, 'STORYTELLER', 'https://books.example.com', 'owl', '__ENCRYPTED__', 'u1', 'Storyteller - owl', 1, 1700000000, NULL)
                            """.trimIndent()
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )

        // Run the migration SQL directly and validate the upgraded schema + data
        val sqliteDb = openHelper.writableDatabase
        DatabaseModule.MIGRATION_10_11.migrate(sqliteDb)

        sqliteDb.query("SELECT serverUrl, username, localServerUrl, supportsV3Progress, supportsShelves, supportsSse FROM servers WHERE id = 1")
            .use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("https://books.example.com", cursor.getString(0))
                assertEquals("owl", cursor.getString(1))
                assertNull(cursor.getString(2))
                assertEquals(0, cursor.getInt(3))
                assertEquals(0, cursor.getInt(4))
                assertEquals(0, cursor.getInt(5))
            }
        openHelper.close()
        context.deleteDatabase(dbName)

        // 2. Also verify a fresh v11 Room database exercises ShelfDao & StatusDao cleanly
        val roomDb = Room.inMemoryDatabaseBuilder(context, PagePortalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val serverId = roomDb.serverDao().insertServer(
                com.owlsoda.pageportal.core.database.entity.ServerEntity(
                    serviceType = "STORYTELLER",
                    serverUrl = "https://books.example.com",
                    username = "owl",
                    authToken = "__ENCRYPTED__",
                    userId = "u1",
                    displayName = "Storyteller",
                    serverVersion = "3.0.0-beta.62",
                    supportsV3Progress = true,
                    supportsShelves = true,
                    supportsSse = true
                )
            )
            roomDb.shelfDao().upsertAll(
                listOf(
                    ShelfEntity(serverId = serverId, remoteUuid = "sh-1", name = "Sci-Fi", isDynamic = true, bookCount = 8)
                )
            )
            roomDb.statusDao().upsertAll(
                listOf(
                    StatusEntity(serverId = serverId, remoteUuid = "st-1", name = "Reading", isDefault = true)
                )
            )

            val shelves = roomDb.shelfDao().observeAllShelves().first()
            val statuses = roomDb.statusDao().observeAllStatuses().first()

            assertEquals(1, shelves.size)
            assertEquals("Sci-Fi", shelves.first().name)
            assertTrue(shelves.first().isDynamic)
            assertEquals(1, statuses.size)
            assertEquals("Reading", statuses.first().name)
            assertFalse(statuses.first().remoteUuid.isBlank())
        } finally {
            roomDb.close()
        }
    }
}
