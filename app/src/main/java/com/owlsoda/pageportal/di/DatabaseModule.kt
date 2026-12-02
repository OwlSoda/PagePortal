package com.owlsoda.pageportal.di

import android.content.Context
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.owlsoda.pageportal.core.database.PagePortalDatabase
import com.owlsoda.pageportal.core.database.dao.BookDao
import com.owlsoda.pageportal.core.database.dao.BookmarkDao
import com.owlsoda.pageportal.core.database.dao.CollectionDao
import com.owlsoda.pageportal.core.database.dao.HighlightDao
import com.owlsoda.pageportal.core.database.dao.ProgressDao
import com.owlsoda.pageportal.core.database.dao.ServerDao
import com.owlsoda.pageportal.core.database.dao.ShelfDao
import com.owlsoda.pageportal.core.database.dao.StatusDao
import com.owlsoda.pageportal.core.database.dao.UnifiedBookDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    val MIGRATION_4_5 = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE TABLE IF NOT EXISTS `highlights` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `bookId` INTEGER NOT NULL, `chapterIndex` INTEGER NOT NULL, `cfi` TEXT NOT NULL, `selectedText` TEXT NOT NULL, `color` TEXT NOT NULL, `note` TEXT, `createdAt` INTEGER NOT NULL, FOREIGN KEY(`bookId`) REFERENCES `books`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_highlights_bookId` ON `highlights` (`bookId`)")
        }
    }

    val MIGRATION_5_6 = object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE TABLE IF NOT EXISTS `bookmarks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `bookId` INTEGER NOT NULL, `chapterId` TEXT NOT NULL, `fragmentId` TEXT NOT NULL, `audioPosition` INTEGER NOT NULL, `note` TEXT, `createdAt` INTEGER NOT NULL, FOREIGN KEY(`bookId`) REFERENCES `books`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_bookmarks_bookId` ON `bookmarks` (`bookId`)")
        }
    }

    /**
     * Non-destructive upgrade from v10 to v11:
     * - Adds Storyteller v3 capability & dual-URL columns to `servers`.
     * - Creates `shelves` and `statuses` tables for offline v3 organization.
     */
    val MIGRATION_10_11 = object : Migration(10, 11) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `servers` ADD COLUMN `localServerUrl` TEXT DEFAULT NULL")
            db.execSQL("ALTER TABLE `servers` ADD COLUMN `serverVersion` TEXT DEFAULT NULL")
            db.execSQL("ALTER TABLE `servers` ADD COLUMN `supportsV3Progress` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `servers` ADD COLUMN `supportsShelves` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `servers` ADD COLUMN `supportsSse` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `servers` ADD COLUMN `permissionsJson` TEXT DEFAULT NULL")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `shelves` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `serverId` INTEGER NOT NULL,
                    `remoteUuid` TEXT NOT NULL,
                    `name` TEXT NOT NULL,
                    `description` TEXT,
                    `isDynamic` INTEGER NOT NULL,
                    `filterJson` TEXT,
                    `icon` TEXT,
                    `color` TEXT,
                    `bookCount` INTEGER NOT NULL,
                    `updatedAt` INTEGER NOT NULL,
                    FOREIGN KEY(`serverId`) REFERENCES `servers`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_shelves_serverId` ON `shelves` (`serverId`)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_shelves_serverId_remoteUuid` ON `shelves` (`serverId`, `remoteUuid`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `statuses` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `serverId` INTEGER NOT NULL,
                    `remoteUuid` TEXT NOT NULL,
                    `name` TEXT NOT NULL,
                    `label` TEXT,
                    `isDefault` INTEGER NOT NULL,
                    FOREIGN KEY(`serverId`) REFERENCES `servers`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_statuses_serverId` ON `statuses` (`serverId`)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_statuses_serverId_remoteUuid` ON `statuses` (`serverId`, `remoteUuid`)")
        }
    }

    /**
     * Non-destructive upgrade from v11 to v12:
     * - Adds precise v3 locator columns (`locatorHref`, `locatorCfi`, `fragmentId`, `syncFormat`) to `progress`.
     * - Creates `reading_visits` table for Reading Timeline history and 1-tap Undo Jump recovery.
     */
    val MIGRATION_11_12 = object : Migration(11, 12) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `progress` ADD COLUMN `locatorHref` TEXT DEFAULT NULL")
            db.execSQL("ALTER TABLE `progress` ADD COLUMN `locatorCfi` TEXT DEFAULT NULL")
            db.execSQL("ALTER TABLE `progress` ADD COLUMN `fragmentId` TEXT DEFAULT NULL")
            db.execSQL("ALTER TABLE `progress` ADD COLUMN `syncFormat` TEXT DEFAULT NULL")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `reading_visits` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `bookId` INTEGER NOT NULL,
                    `startedAt` INTEGER NOT NULL,
                    `endedAt` INTEGER NOT NULL,
                    `startHref` TEXT,
                    `endHref` TEXT,
                    `endCfi` TEXT,
                    `endFragmentId` TEXT,
                    `endAudioMs` INTEGER NOT NULL,
                    `startProgression` REAL NOT NULL,
                    `endProgression` REAL NOT NULL,
                    `chapterTitle` TEXT,
                    `source` TEXT NOT NULL,
                    `openedByJump` INTEGER NOT NULL,
                    FOREIGN KEY(`bookId`) REFERENCES `books`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_reading_visits_bookId` ON `reading_visits` (`bookId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_reading_visits_bookId_endedAt` ON `reading_visits` (`bookId`, `endedAt`)")
        }
    }

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): PagePortalDatabase {
        return Room.databaseBuilder(
            context,
            PagePortalDatabase::class.java,
            "pageportal_db"
        )
            .addMigrations(MIGRATION_4_5, MIGRATION_5_6, MIGRATION_10_11, MIGRATION_11_12)
            .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
            .build()
    }

    @Provides
    fun provideServerDao(database: PagePortalDatabase): ServerDao = database.serverDao()

    @Provides
    fun provideBookDao(database: PagePortalDatabase): BookDao = database.bookDao()

    @Provides
    fun provideProgressDao(database: PagePortalDatabase): ProgressDao = database.progressDao()

    @Provides
    fun provideUnifiedBookDao(database: PagePortalDatabase): UnifiedBookDao = database.unifiedBookDao()

    @Provides
    fun provideHighlightDao(database: PagePortalDatabase): HighlightDao = database.highlightDao()

    @Provides
    fun provideCollectionDao(database: PagePortalDatabase): CollectionDao = database.collectionDao()

    @Provides
    fun provideBookmarkDao(database: PagePortalDatabase): BookmarkDao = database.bookmarkDao()

    @Provides
    fun provideShelfDao(database: PagePortalDatabase): ShelfDao = database.shelfDao()

    @Provides
    fun provideStatusDao(database: PagePortalDatabase): StatusDao = database.statusDao()

    @Provides
    fun provideReadingVisitDao(database: PagePortalDatabase): com.owlsoda.pageportal.core.database.dao.ReadingVisitDao =
        database.readingVisitDao()
}
