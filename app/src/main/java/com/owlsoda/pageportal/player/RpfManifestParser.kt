package com.owlsoda.pageportal.player

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.zip.ZipFile

/**
 * Parsed Readium Audiobook Package Format (`audiobook-rpf`) manifest served by Storyteller v2/v3
 * when requesting `/api/v2/books/{uuid}/files?format=audiobook-rpf`.
 */
data class RpfAudiobookPackage(
    val title: String,
    val tracks: List<RpfAudioTrack>,
    val totalDurationMs: Long
)

data class RpfAudioTrack(
    val href: String,
    val title: String?,
    val mimeType: String?,
    val durationMs: Long,
    val startOffsetMs: Long
)

@Serializable
internal data class ReadiumWebPubManifestDto(
    val metadata: ReadiumManifestMetadataDto = ReadiumManifestMetadataDto(),
    val readingOrder: List<ReadiumLinkDto> = emptyList()
)

@Serializable
internal data class ReadiumManifestMetadataDto(
    val title: String? = null,
    val duration: Double? = null
)

@Serializable
internal data class ReadiumLinkDto(
    val href: String,
    val type: String? = null,
    val title: String? = null,
    val duration: Double? = null
)

object RpfManifestParser {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /**
     * Parses a Readium WebPub JSON manifest string into ordered audio tracks with cumulative offsets.
     */
    fun parseManifestJson(manifestJson: String): RpfAudiobookPackage {
        val dto = json.decodeFromString<ReadiumWebPubManifestDto>(manifestJson)
        var runningOffsetMs = 0L
        val tracks = dto.readingOrder.mapIndexed { idx, link ->
            val durationMs = ((link.duration ?: 0.0) * 1_000.0).toLong().coerceAtLeast(0L)
            val track = RpfAudioTrack(
                href = link.href.trimStart('/'),
                title = link.title?.takeIf { it.isNotBlank() } ?: "Track ${idx + 1}",
                mimeType = link.type,
                durationMs = durationMs,
                startOffsetMs = runningOffsetMs
            )
            runningOffsetMs += durationMs
            track
        }
        val metadataDurationMs = ((dto.metadata.duration ?: 0.0) * 1_000.0).toLong()
        val total = if (runningOffsetMs > 0L) runningOffsetMs else metadataDurationMs

        return RpfAudiobookPackage(
            title = dto.metadata.title ?: "Audiobook",
            tracks = tracks,
            totalDurationMs = total
        )
    }

    /**
     * Inspects a local `.zip` / `.audiobook` / `.rpf` archive and parses its `manifest.json` if present.
     */
    fun parseFromArchive(archiveFile: File): RpfAudiobookPackage? {
        if (!archiveFile.exists() || !archiveFile.isFile) return null
        return try {
            ZipFile(archiveFile).use { zip ->
                val manifestEntry = zip.getEntry("manifest.json") ?: return null
                val raw = zip.getInputStream(manifestEntry).bufferedReader().use { it.readText() }
                parseManifestJson(raw)
            }
        } catch (_: Exception) {
            null
        }
    }
}
