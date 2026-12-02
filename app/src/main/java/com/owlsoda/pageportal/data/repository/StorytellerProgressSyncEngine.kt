package com.owlsoda.pageportal.data.repository

import android.os.Build
import com.owlsoda.pageportal.core.database.dao.BookDao
import com.owlsoda.pageportal.core.database.dao.ProgressDao
import com.owlsoda.pageportal.core.database.dao.ReadingVisitDao
import com.owlsoda.pageportal.core.database.dao.ServerDao
import com.owlsoda.pageportal.core.database.entity.ProgressEntity
import com.owlsoda.pageportal.core.database.entity.ReadingVisitEntity
import com.owlsoda.pageportal.services.storyteller.v3.ProgressionDevice
import com.owlsoda.pageportal.services.storyteller.v3.ProgressionDocument
import com.owlsoda.pageportal.services.storyteller.v3.StorytellerV3ClientFactory
import com.owlsoda.pageportal.services.storyteller.v3.V2Locations
import com.owlsoda.pageportal.services.storyteller.v3.V2Locator
import com.owlsoda.pageportal.services.storyteller.v3.V2PositionPayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Dual-stack Storyteller progress sync engine supporting:
 * 1. **Storyteller v3 Progression API** (`GET/POST /api/v3/books/{id}/progress?format=...`)
 * 2. **Storyteller v2 Positions API fallback** (`GET/POST /api/v2/books/{id}/positions`)
 *    with valid non-empty EPUB/audio `href` locators
 * 3. **Non-destructive HTTP 409 Conflict resolution** that snapshots the user's pre-jump
 *    local position into [ReadingVisitDao] so the reader always has 1-tap "Undo Jump" safety.
 */
@Singleton
class StorytellerProgressSyncEngine @Inject constructor(
    private val bookDao: BookDao,
    private val serverDao: ServerDao,
    private val progressDao: ProgressDao,
    private val readingVisitDao: ReadingVisitDao,
    private val clientFactory: StorytellerV3ClientFactory
) {
    sealed interface SyncOutcome {
        data object Pushed : SyncOutcome
        data object NoOp : SyncOutcome
        data class PulledRemoteWithUndo(
            val remoteProgress: ProgressEntity,
            val undoVisitId: Long,
            val remoteDeviceName: String?
        ) : SyncOutcome
        data class OfflineQueued(val reason: String) : SyncOutcome
    }

    /**
     * Pushes [localProgress] to Storyteller using V3 Progression (when supported) or V2 Positions.
     * On HTTP 409 Conflict, pulls the server's newer position while recording a non-destructive
     * Reading Timeline snapshot so the user can undo the jump in one tap.
     */
    suspend fun pushOrResolveConflict(
        bookId: Long,
        localProgress: ProgressEntity,
        audioHref: String? = null,
        chapterTitle: String? = null
    ): SyncOutcome = withContext(Dispatchers.IO) {
        val book = bookDao.getBookById(bookId)
            ?: return@withContext SyncOutcome.OfflineQueued("Book not found")
        val server = serverDao.getServerById(book.serverId)
            ?: return@withContext SyncOutcome.OfflineQueued("Local-only book")

        val api = clientFactory.forBaseUrl(server.serverUrl)
        val format = localProgress.syncFormat
            ?: when {
                book.hasReadAloud -> "readaloud"
                book.hasAudiobook -> "audiobook"
                else -> "ebook"
            }

        if (server.supportsV3Progress) {
            val doc = buildV3Document(
                local = localProgress,
                audioHref = audioHref,
                chapterTitle = chapterTitle
            )
            if (doc != null) {
                return@withContext try {
                    val response = api.postV3Progress(book.serviceBookId, format, doc)
                    when {
                        response.isSuccessful -> {
                            progressDao.markSynced(bookId, System.currentTimeMillis())
                            SyncOutcome.Pushed
                        }
                        response.code() == 409 -> {
                            handleV3Conflict(bookId, book.serviceBookId, format, localProgress, api)
                        }
                        else -> SyncOutcome.OfflineQueued("HTTP ${response.code()}")
                    }
                } catch (e: Exception) {
                    SyncOutcome.OfflineQueued(e.message ?: "Network error")
                }
            }
        }

        // V2 Positions fallback (with valid href!)
        val v2Payload = buildV2Payload(localProgress, chapterTitle)
        return@withContext try {
            val response = api.postV2Position(book.serviceBookId, v2Payload)
            when {
                response.isSuccessful -> {
                    progressDao.markSynced(bookId, System.currentTimeMillis())
                    SyncOutcome.Pushed
                }
                response.code() == 409 -> {
                    handleV2Conflict(bookId, book.serviceBookId, localProgress, api)
                }
                else -> SyncOutcome.OfflineQueued("HTTP ${response.code()}")
            }
        } catch (e: Exception) {
            SyncOutcome.OfflineQueued(e.message ?: "Network error")
        }
    }

    /**
     * Restores a previous position saved in [ReadingVisitDao] (e.g. from "Undo Jump" or Timeline)
     * and pushes it forward with a fresh timestamp.
     */
    suspend fun restoreFromVisit(bookId: Long, visitId: Long): ProgressEntity? =
        withContext(Dispatchers.IO) {
            val visit = readingVisitDao.getVisitById(visitId) ?: return@withContext null
            val existing = progressDao.getProgressByBookId(bookId)
            val now = System.currentTimeMillis()
            val restored = ProgressEntity(
                id = existing?.id ?: 0L,
                bookId = bookId,
                currentPosition = visit.endAudioMs,
                currentChapter = existing?.currentChapter ?: 0,
                percentComplete = visit.endProgression * 100f,
                isFinished = visit.endProgression >= 0.995f,
                lastUpdated = now,
                syncedAt = null,
                locatorHref = visit.endHref,
                locatorCfi = visit.endCfi,
                fragmentId = visit.endFragmentId,
                syncFormat = existing?.syncFormat
            )
            progressDao.insertProgress(restored)
            restored
        }

    private suspend fun handleV3Conflict(
        bookId: Long,
        serviceBookId: String,
        format: String,
        previousLocal: ProgressEntity,
        api: com.owlsoda.pageportal.services.storyteller.v3.StorytellerV3Api
    ): SyncOutcome {
        val remoteResp = api.getV3Progress(serviceBookId, format)
        val remoteDoc = remoteResp.body()
            ?: return SyncOutcome.OfflineQueued("Conflict pull returned HTTP ${remoteResp.code()}")

        val undoVisitId = snapshotPreJumpLocal(bookId, previousLocal)
        val parsed = parseV3References(remoteDoc.references)
        val remoteTimestamp = runCatching { Instant.parse(remoteDoc.modified).toEpochMilli() }
            .getOrDefault(System.currentTimeMillis())

        val merged = ProgressEntity(
            id = previousLocal.id,
            bookId = bookId,
            currentPosition = parsed.audioMs ?: previousLocal.currentPosition,
            currentChapter = previousLocal.currentChapter,
            percentComplete = (remoteDoc.progression * 100.0).toFloat().coerceIn(0f, 100f),
            isFinished = remoteDoc.progression >= 0.995,
            lastUpdated = remoteTimestamp,
            syncedAt = System.currentTimeMillis(),
            locatorHref = parsed.textHref ?: previousLocal.locatorHref,
            locatorCfi = previousLocal.locatorCfi,
            fragmentId = parsed.fragmentId,
            syncFormat = format
        )
        progressDao.insertProgress(merged)

        readingVisitDao.insertVisit(
            ReadingVisitEntity(
                bookId = bookId,
                startedAt = remoteTimestamp,
                endedAt = remoteTimestamp,
                startHref = previousLocal.locatorHref,
                endHref = merged.locatorHref,
                endFragmentId = merged.fragmentId,
                endAudioMs = merged.currentPosition,
                startProgression = previousLocal.percentComplete / 100f,
                endProgression = remoteDoc.progression.toFloat(),
                chapterTitle = remoteDoc.title,
                source = ReadingVisitEntity.SOURCE_REMOTE_SYNC,
                openedByJump = true
            )
        )

        return SyncOutcome.PulledRemoteWithUndo(
            remoteProgress = merged,
            undoVisitId = undoVisitId,
            remoteDeviceName = remoteDoc.device.name
        )
    }

    private suspend fun handleV2Conflict(
        bookId: Long,
        serviceBookId: String,
        previousLocal: ProgressEntity,
        api: com.owlsoda.pageportal.services.storyteller.v3.StorytellerV3Api
    ): SyncOutcome {
        val remoteResp = api.getV2Position(serviceBookId)
        val remotePos = remoteResp.body()
            ?: return SyncOutcome.OfflineQueued("Conflict pull returned HTTP ${remoteResp.code()}")

        val undoVisitId = snapshotPreJumpLocal(bookId, previousLocal)
        val remotePercent = ((remotePos.locator.locations.totalProgression
            ?: remotePos.locator.locations.progression
            ?: 0.0) * 100.0).toFloat().coerceIn(0f, 100f)

        val merged = ProgressEntity(
            id = previousLocal.id,
            bookId = bookId,
            currentPosition = previousLocal.currentPosition,
            currentChapter = remotePos.locator.locations.position?.toInt() ?: previousLocal.currentChapter,
            percentComplete = remotePercent,
            isFinished = remotePercent >= 99.5f,
            lastUpdated = remotePos.timestamp.toLong(),
            syncedAt = System.currentTimeMillis(),
            locatorHref = remotePos.locator.href.ifBlank { previousLocal.locatorHref },
            locatorCfi = previousLocal.locatorCfi,
            fragmentId = remotePos.locator.locations.fragments?.firstOrNull(),
            syncFormat = previousLocal.syncFormat
        )
        progressDao.insertProgress(merged)
        return SyncOutcome.PulledRemoteWithUndo(
            remoteProgress = merged,
            undoVisitId = undoVisitId,
            remoteDeviceName = null
        )
    }

    private suspend fun snapshotPreJumpLocal(bookId: Long, local: ProgressEntity): Long {
        val now = System.currentTimeMillis()
        return readingVisitDao.insertVisit(
            ReadingVisitEntity(
                bookId = bookId,
                startedAt = local.lastUpdated.coerceAtMost(now),
                endedAt = now,
                startHref = local.locatorHref,
                endHref = local.locatorHref,
                endCfi = local.locatorCfi,
                endFragmentId = local.fragmentId,
                endAudioMs = local.currentPosition,
                startProgression = local.percentComplete / 100f,
                endProgression = local.percentComplete / 100f,
                source = when (local.syncFormat) {
                    "readaloud" -> ReadingVisitEntity.SOURCE_READALOUD
                    "audiobook" -> ReadingVisitEntity.SOURCE_AUDIOBOOK
                    else -> ReadingVisitEntity.SOURCE_EBOOK
                },
                openedByJump = false
            )
        )
    }

    internal fun buildV3Document(
        local: ProgressEntity,
        audioHref: String?,
        chapterTitle: String?
    ): ProgressionDocument? {
        val refs = buildList {
            val href = local.locatorHref?.trim()?.takeIf { it.isNotEmpty() }
            if (href != null) {
                val frag = local.fragmentId?.takeIf { it.isNotBlank() }
                if (frag != null) {
                    add("$href#$frag")
                } else {
                    add("$href#char=0")
                }
            }
            val audio = audioHref?.trim()?.takeIf { it.isNotEmpty() }
            if (audio != null && local.currentPosition >= 0L) {
                val sec = local.currentPosition / 1_000.0
                add("$audio#t=$sec")
            }
        }
        if (refs.isEmpty()) return null

        val isoTime = DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(local.lastUpdated))
        val deviceModel = listOfNotNull(Build.MANUFACTURER, Build.MODEL)
            .joinToString(" ")
            .ifBlank { "Android" }

        return ProgressionDocument(
            title = chapterTitle,
            modified = isoTime,
            device = ProgressionDevice(
                id = "https://pageportal.app/android",
                name = "PagePortal ($deviceModel)"
            ),
            progression = (local.percentComplete.toDouble() / 100.0).coerceIn(0.0, 1.0),
            references = refs
        )
    }

    internal fun buildV2Payload(local: ProgressEntity, chapterTitle: String?): V2PositionPayload {
        val progression = (local.percentComplete.toDouble() / 100.0).coerceIn(0.0, 1.0)
        return V2PositionPayload(
            locator = V2Locator(
                href = local.locatorHref?.takeIf { it.isNotBlank() } ?: "chapter_${local.currentChapter}.xhtml",
                type = "application/xhtml+xml",
                title = chapterTitle,
                locations = V2Locations(
                    progression = progression,
                    position = local.currentChapter.toDouble(),
                    totalProgression = progression,
                    fragments = local.fragmentId?.let { listOf(it) }
                )
            ),
            timestamp = local.lastUpdated.toDouble()
        )
    }

    internal data class ParsedV3Refs(
        val textHref: String? = null,
        val fragmentId: String? = null,
        val audioMs: Long? = null
    )

    internal fun parseV3References(references: List<String>): ParsedV3Refs {
        var textHref: String? = null
        var fragmentId: String? = null
        var audioMs: Long? = null

        for (ref in references) {
            val base = ref.substringBefore('#')
            val hash = ref.substringAfter('#', "")
            if (hash.startsWith("t=")) {
                val sec = hash.removePrefix("t=").substringBefore(',').toDoubleOrNull()
                if (sec != null) audioMs = (sec * 1_000.0).toLong()
            } else {
                textHref = base
                if (hash.isNotBlank() && !hash.startsWith("char=")) {
                    fragmentId = hash
                }
            }
        }
        return ParsedV3Refs(textHref = textHref, fragmentId = fragmentId, audioMs = audioMs)
    }
}
