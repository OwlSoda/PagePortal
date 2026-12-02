package com.owlsoda.pageportal.core.database

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import com.owlsoda.pageportal.core.database.dao.BookDao
import com.owlsoda.pageportal.core.database.dao.BookmarkDao
import com.owlsoda.pageportal.core.database.dao.CollectionDao
import com.owlsoda.pageportal.core.database.dao.HighlightDao
import com.owlsoda.pageportal.core.database.dao.ProgressDao
import com.owlsoda.pageportal.core.database.dao.ReadingVisitDao
import com.owlsoda.pageportal.core.database.dao.ServerDao
import com.owlsoda.pageportal.core.database.dao.ShelfDao
import com.owlsoda.pageportal.core.database.dao.StatusDao
import com.owlsoda.pageportal.core.database.dao.UnifiedBookDao
import com.owlsoda.pageportal.core.database.entity.BookEntity
import com.owlsoda.pageportal.core.database.entity.BookmarkEntity
import com.owlsoda.pageportal.core.database.entity.CollectionEntity
import com.owlsoda.pageportal.core.database.entity.HighlightEntity
import com.owlsoda.pageportal.core.database.entity.ProgressEntity
import com.owlsoda.pageportal.core.database.entity.ReadingVisitEntity
import com.owlsoda.pageportal.core.database.entity.ServerEntity
import com.owlsoda.pageportal.core.database.entity.ShelfEntity
import com.owlsoda.pageportal.core.database.entity.StatusEntity
import com.owlsoda.pageportal.core.database.entity.UnifiedBookEntity

/**
 * Main Room database for PagePortal.
 */
@Database(
    entities = [
        ServerEntity::class,
        BookEntity::class,
        ProgressEntity::class,
        UnifiedBookEntity::class,
        HighlightEntity::class,
        CollectionEntity::class,
        BookmarkEntity::class,
        ShelfEntity::class,
        StatusEntity::class,
        ReadingVisitEntity::class
    ],
    version = 12,
    exportSchema = true
)
@TypeConverters(Converters::class)
abstract class PagePortalDatabase : RoomDatabase() {
    abstract fun serverDao(): ServerDao
    abstract fun bookDao(): BookDao
    abstract fun progressDao(): ProgressDao
    abstract fun unifiedBookDao(): UnifiedBookDao
    abstract fun highlightDao(): HighlightDao
    abstract fun collectionDao(): CollectionDao
    abstract fun bookmarkDao(): BookmarkDao
    abstract fun shelfDao(): ShelfDao
    abstract fun statusDao(): StatusDao
    abstract fun readingVisitDao(): ReadingVisitDao
}
