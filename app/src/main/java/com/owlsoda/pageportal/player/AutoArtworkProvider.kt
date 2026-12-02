package com.owlsoda.pageportal.player

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.owlsoda.pageportal.core.database.dao.BookDao
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileNotFoundException

/**
 * Read-only [ContentProvider] serving authenticated Storyteller cover artwork to Android Auto,
 * Bluetooth head units, and system media notifications.
 *
 * Android Auto rejects raw `http(s)://` URLs requiring Bearer headers; serving covers via
 * `content://com.owlsoda.pageportal.artwork/book/<bookId>` guarantees reliable cover rendering
 * both online (fetched via authenticated OkHttp + cached) and offline (served from disk cache).
 */
class AutoArtworkProvider : ContentProvider() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface ArtworkEntryPoint {
        fun bookDao(): BookDao
        fun okHttpClient(): OkHttpClient
    }

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") {
            throw SecurityException("AutoArtworkProvider is read-only")
        }
        val ctx = context ?: throw FileNotFoundException("Context unavailable")
        val bookId = parseBookId(uri)
            ?: throw FileNotFoundException("Invalid artwork URI: $uri")

        val cacheFile = getCacheFile(ctx, bookId)
        if (!cacheFile.exists() || cacheFile.length() == 0L) {
            val fetched = fetchAndCacheCover(ctx, bookId, cacheFile)
            if (!fetched) {
                throw FileNotFoundException("Artwork unavailable for book $bookId")
            }
        }

        return ParcelFileDescriptor.open(cacheFile, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun fetchAndCacheCover(context: Context, bookId: Long, targetFile: File): Boolean {
        return try {
            val ep = EntryPointAccessors.fromApplication(
                context.applicationContext,
                ArtworkEntryPoint::class.java
            )
            val book = runBlocking { ep.bookDao().getBookById(bookId) } ?: return false
            val coverUrl = book.audiobookCoverUrl?.takeIf { it.isNotBlank() }
                ?: book.coverUrl?.takeIf { it.isNotBlank() }
                ?: return false

            fetchUrlToFile(ep.okHttpClient(), coverUrl, targetFile)
        } catch (_: Exception) {
            false
        }
    }

    override fun getType(uri: Uri): String = "image/jpeg"

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0

    companion object {
        const val AUTHORITY = "com.owlsoda.pageportal.artwork"

        fun uriForBook(bookId: Long): Uri =
            Uri.parse("content://$AUTHORITY/book/$bookId")

        fun parseBookId(uri: Uri): Long? {
            if (uri.authority != AUTHORITY) return null
            val segments = uri.pathSegments
            if (segments.size != 2 || segments[0] != "book") return null
            return segments[1].toLongOrNull()
        }

        fun getCacheFile(context: Context, bookId: Long): File {
            val dir = File(context.cacheDir, "auto_artwork")
            if (!dir.exists()) dir.mkdirs()
            return File(dir, "book_$bookId.img")
        }

        internal fun fetchUrlToFile(client: OkHttpClient, url: String, targetFile: File): Boolean {
            if (url.startsWith("file://")) {
                val src = File(Uri.parse(url).path ?: return false)
                if (!src.exists()) return false
                src.copyTo(targetFile, overwrite = true)
                return targetFile.length() > 0L
            }

            val request = Request.Builder().url(url).get().build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return false
                val bytes = response.body?.bytes() ?: return false
                if (bytes.isEmpty()) return false
                val tmp = File(targetFile.parentFile, "${targetFile.name}.tmp")
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(targetFile)) {
                    tmp.copyTo(targetFile, overwrite = true)
                    tmp.delete()
                }
                return targetFile.exists() && targetFile.length() > 0L
            }
        }
    }
}
