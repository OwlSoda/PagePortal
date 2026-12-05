package com.owlsoda.pageportal.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.zip.ZipFile

/**
 * Media3 [DataSource] that streams audio entries directly out of a local Storyteller ReadAloud
 * `.epub` or Readium Audiobook Package (`.zip` / `.rpf`) without unpacking the whole archive to disk.
 *
 * URI format: `epubzip://<url-encoded-archive-path>!<url-encoded-entry-path>`
 */
@UnstableApi
class EpubZipDataSource : BaseDataSource(/* isNetwork = */ false) {

    private var currentUri: Uri? = null
    private var zipFile: ZipFile? = null
    private var inputStream: InputStream? = null
    private var bytesRemaining: Long = 0L
    private var opened: Boolean = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val uri = dataSpec.uri
        currentUri = uri

        val (archivePath, entryPath) = parseUri(uri)
            ?: throw IOException("Invalid epubzip URI: $uri")

        val file = File(archivePath)
        if (!file.exists()) {
            throw IOException("Archive not found: $archivePath")
        }

        val zip = ZipFile(file)
        val entry = zip.getEntry(entryPath)
            ?: zip.getEntry(entryPath.trimStart('/'))
            ?: run {
                zip.close()
                throw IOException("Entry '$entryPath' not found in $archivePath")
            }

        val stream = zip.getInputStream(entry)
        val position = dataSpec.position
        if (position > 0L) {
            skipFully(stream, position)
        }

        val entrySize = entry.size
        bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            dataSpec.length
        } else if (entrySize >= 0L) {
            (entrySize - position).coerceAtLeast(0L)
        } else {
            C.LENGTH_UNSET.toLong()
        }

        zipFile = zip
        inputStream = stream
        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

        val stream = inputStream ?: return C.RESULT_END_OF_INPUT
        val maxToRead = if (bytesRemaining == C.LENGTH_UNSET.toLong()) {
            length
        } else {
            minOf(bytesRemaining, length.toLong()).toInt()
        }

        val bytesRead = stream.read(buffer, offset, maxToRead)
        if (bytesRead == -1) {
            if (bytesRemaining != C.LENGTH_UNSET.toLong() && bytesRemaining > 0L) {
                throw EOFException("Unexpected end of ZIP entry stream")
            }
            return C.RESULT_END_OF_INPUT
        }

        if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
            bytesRemaining -= bytesRead
        }
        bytesTransferred(bytesRead)
        return bytesRead
    }

    override fun getUri(): Uri? = currentUri

    override fun close() {
        currentUri = null
        try {
            inputStream?.close()
        } finally {
            inputStream = null
            try {
                zipFile?.close()
            } finally {
                zipFile = null
                if (opened) {
                    opened = false
                    transferEnded()
                }
            }
        }
    }

    private fun skipFully(stream: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        val scratch = ByteArray(8192)
        while (remaining > 0L) {
            val skipped = stream.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val read = stream.read(scratch, 0, minOf(remaining, scratch.size.toLong()).toInt())
                if (read == -1) throw EOFException("Cannot seek past end of ZIP entry")
                remaining -= read
            }
        }
    }

    class Factory : DataSource.Factory {
        override fun createDataSource(): DataSource = EpubZipDataSource()
    }

    companion object {
        const val SCHEME = "epubzip"

        fun buildUri(archivePath: String, entryPath: String): Uri {
            val encodedArchive = URLEncoder.encode(archivePath, "UTF-8")
            val encodedEntry = URLEncoder.encode(entryPath.trimStart('/'), "UTF-8")
            return Uri.parse("$SCHEME://$encodedArchive!$encodedEntry")
        }

        fun parseUri(uri: Uri): Pair<String, String>? {
            if (uri.scheme != SCHEME) return null
            // Use encodedSchemeSpecificPart so android.net.Uri does NOT pre-decode %2B to '+'
            // before URLDecoder.decode runs (which would otherwise corrupt literal '+' into spaces).
            val raw = uri.encodedSchemeSpecificPart?.removePrefix("//") ?: return null
            val separatorIdx = raw.indexOf('!')
            if (separatorIdx <= 0 || separatorIdx >= raw.lastIndex) return null
            val archive = URLDecoder.decode(raw.substring(0, separatorIdx), "UTF-8")
            val entry = URLDecoder.decode(raw.substring(separatorIdx + 1), "UTF-8")
            return archive to entry
        }
    }
}
