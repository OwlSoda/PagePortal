package com.owlsoda.pageportal.services.storyteller.v3

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

// ─── Authentication (Device Code RFC 8628 + User Profile) ────────────────────

@Serializable
data class DeviceAuthStartResponse(
    @SerialName("device_code") val deviceCode: String,
    @SerialName("user_code") val userCode: String,
    @SerialName("verification_uri") val verificationUri: String,
    @SerialName("verification_uri_complete") val verificationUriComplete: String? = null,
    @SerialName("expires_in") val expiresIn: Int = 600,
    val interval: Int = 5,
    @SerialName("qr_svg_url") val qrSvgUrl: String? = null
)

@Serializable
data class DeviceAuthTokenRequest(
    @SerialName("device_code") val deviceCode: String
)

@Serializable
data class DeviceAuthTokenResponse(
    @SerialName("access_token") val accessToken: String,
    @SerialName("token_type") val tokenType: String = "bearer"
)

@Serializable
data class DeviceAuthErrorResponse(
    val error: String,
    @SerialName("error_description") val errorDescription: String? = null
)

@Serializable
data class V3UserProfile(
    val id: String,
    val username: String? = null,
    val name: String? = null,
    val email: String? = null,
    val permissions: com.owlsoda.pageportal.services.storyteller.StorytellerPermissions? = null
) {
    val displayUsername: String
        get() = username?.takeIf { it.isNotBlank() }
            ?: name?.takeIf { it.isNotBlank() }
            ?: email?.takeIf { it.isNotBlank() }
            ?: "reader"
}

// ─── V3 Progression Sync (/api/v3/books/{bookId}/progress) ───────────────────

@Serializable
data class ProgressionDevice(
    val id: String,
    val name: String
)

/**
 * Storyteller v3 ProgressionDocument matching `applications/web/src/schemas/v3/progress.ts`.
 *
 * `references` contains URI references relative to the publication root, e.g.:
 * - XHTML character position: `OEBPS/Text/chapter1.xhtml#char=420`
 * - Audio temporal fragment: `audio/chapter1.m4b#t=125.4`
 * - ReadAloud media overlay: both text and audio references may be included.
 */
@Serializable
data class ProgressionDocument(
    val title: String? = null,
    val modified: String,
    val device: ProgressionDevice,
    val progression: Double,
    val references: List<String>
)

// ─── V2 Position Sync (/api/v2/books/{bookId}/positions) ─────────────────────

@Serializable
data class V2PositionPayload(
    val locator: V2Locator,
    val timestamp: Double
)

@Serializable
data class V2Locator(
    val href: String,
    val type: String,
    val title: String? = null,
    val locations: V2Locations = V2Locations()
)

@Serializable
data class V2Locations(
    val progression: Double? = null,
    val position: Double? = null,
    val totalProgression: Double? = null,
    val cssSelector: String? = null,
    val fragments: List<String>? = null
)

// ─── Library & Books (Storyteller v2/v3) ─────────────────────────────────────

@Serializable
data class V3BookDto(
    val uuid: String? = null,
    val id: JsonElement? = null,
    val title: String = "Untitled",
    val subtitle: String? = null,
    val description: String? = null,
    val language: String? = null,
    val rating: Float? = null,
    val pageCount: Int? = null,
    val duration: Double? = null,
    val publicationDate: String? = null,
    val releaseDate: String? = null,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    val authors: List<V3CreatorDto> = emptyList(),
    val narrators: List<V3CreatorDto> = emptyList(),
    val creators: List<V3CreatorDto> = emptyList(),
    val series: List<V3SeriesRefDto> = emptyList(),
    val collections: List<V3CollectionDto> = emptyList(),
    val tags: List<V3TagDto> = emptyList(),
    val status: V3StatusDto? = null,
    val ebook: V3AssetDto? = null,
    val audiobook: V3AudiobookDto? = null,
    val readaloud: V3ReadaloudDto? = null
) {
    val resolvedUuid: String
        get() = uuid ?: id?.toString()?.trim('"') ?: ""
}

@Serializable
data class V3CreatorDto(
    val uuid: String? = null,
    val name: String,
    val fileAs: String? = null,
    val role: String? = null
)

@Serializable
data class V3SeriesRefDto(
    val uuid: String? = null,
    val name: String,
    val featured: JsonElement? = null,
    val position: JsonElement? = null,
    val index: JsonElement? = null
) {
    val resolvedPosition: String?
        get() {
            val raw = (position ?: index)?.toString()?.trim('"') ?: return null
            if (raw.isBlank() || raw.equals("null", ignoreCase = true)) return null
            return if (raw.endsWith(".0")) raw.removeSuffix(".0") else raw
        }
}

@Serializable
data class V3CollectionDto(
    val uuid: String,
    val name: String,
    val description: String? = null,
    val public: Boolean? = null
)

@Serializable
data class V3TagDto(
    val uuid: String? = null,
    val name: String
)

@Serializable
data class V3StatusDto(
    val uuid: String,
    val name: String,
    val label: String? = null,
    val isDefault: Boolean = false
)

@Serializable
data class V3AssetDto(
    val uuid: String? = null,
    val filepath: String? = null,
    val missing: Boolean = false
)

@Serializable
data class V3AudiobookDto(
    val uuid: String? = null,
    val filepath: String? = null,
    val duration: Double? = null,
    val missing: Boolean = false
)

@Serializable
data class V3ReadaloudDto(
    val uuid: String? = null,
    val filepath: String? = null,
    val status: String? = null,
    val currentStage: String? = null,
    val stageProgress: Double? = null,
    val queuePosition: Int? = null,
    val missing: Boolean = false
) {
    val isReady: Boolean
        get() = status?.uppercase() in setOf("ALIGNED", "COMPLETED", "READY", "DONE") ||
            (!filepath.isNullOrBlank() && !missing && status == null)
}

// ─── Shelves, Home Sections, Stats, Ratings & Bulk Operations ────────────────

@Serializable
data class V3ShelfDto(
    val uuid: String,
    val name: String,
    val description: String? = null,
    val filter: JsonElement? = null,
    val orderBy: String? = null,
    val orderDirection: String? = null,
    val limitCount: Int? = null,
    val icon: String? = null,
    val color: String? = null,
    val bookCount: Int? = null,
    val createdAt: String? = null,
    val updatedAt: String? = null
) {
    val isDynamic: Boolean
        get() = filter != null && filter.toString() != "null"
}

@Serializable
data class CreateShelfRequest(
    val name: String,
    val description: String? = null,
    val filter: JsonElement? = null,
    val orderBy: String? = "createdAt",
    val orderDirection: String? = "desc",
    val limitCount: Int? = null,
    val books: List<String>? = null,
    val icon: String? = null,
    val color: String? = null
)

@Serializable
data class ShelfBooksMutationRequest(
    val books: List<String>
)

@Serializable
data class HomeSectionDto(
    val id: String? = null,
    val type: String? = null,
    val title: String? = null,
    val shelfUuid: String? = null,
    val collectionUuid: String? = null,
    val visible: Boolean = true,
    val position: Int = 0
)

@Serializable
data class HomeStatsDto(
    val inProgress: Int = 0,
    val finishedThisYear: Int = 0,
    val inLibrary: Int = 0,
    val tags: Int = 0,
    val authors: Int = 0
)

@Serializable
data class V3RatingDto(
    val rating: Float? = null,
    val review: String? = null,
    val updatedAt: String? = null
)

@Serializable
data class BulkStatusRequest(
    val books: List<String>,
    val status: String
)

@Serializable
data class BulkTagsRequest(
    val books: List<String>,
    val tags: List<String>
)

// ─── Jobs & Alignment ────────────────────────────────────────────────────────

@Serializable
data class V3JobDto(
    val uuid: String,
    val bookUuid: String? = null,
    val status: String,
    val type: String? = null,
    val currentStage: String? = null,
    val stageProgress: Double? = null,
    val queuePosition: Int? = null,
    val startedAt: String? = null,
    val finishedAt: String? = null,
    val error: String? = null
)

@Serializable
data class V3JobEstimateDto(
    val queueLength: Int = 0,
    val estimatedWaitSeconds: Double? = null,
    val activeJobs: Int = 0
)

@Serializable
data class V3AlignmentChapterDto(
    val href: String = "",
    val title: String? = null,
    val grade: String? = null,
    val coverage: Double? = null,
    val confidence: Double? = null,
    val alignedWords: Int? = null,
    val totalWords: Int? = null,
    val status: String? = null,
    val warnings: List<String> = emptyList()
)

@Serializable
data class V3AlignmentReportDto(
    val bookUuid: String? = null,
    val engine: String? = null,
    val grade: String? = null,
    val overallScore: Double? = null,
    val coverage: Double? = null,
    val totalChapters: Int = 0,
    val alignedChapters: Int = 0,
    val warnings: List<String> = emptyList(),
    val chapters: List<V3AlignmentChapterDto> = emptyList(),
    val generatedAt: String? = null
)

@Serializable
data class V3AlignmentDecisionDto(
    val id: String? = null,
    val chapterHref: String,
    val decision: String, // "ACCEPT", "SKIP", "REALIGN", "OVERRIDE"
    val offsetMs: Long? = null,
    val note: String? = null,
    val updatedAt: String? = null
)

@Serializable
data class UpdateAlignmentDecisionRequest(
    val chapterHref: String,
    val decision: String,
    val offsetMs: Long? = null,
    val note: String? = null
)

// ─── Real-Time Server-Sent Events (/api/v2/events) ───────────────────────────

@Serializable
data class SseEnvelopeDto(
    val channel: String,
    val event: SseEventBodyDto
)

@Serializable
data class SseEventBodyDto(
    val type: String,
    val bookUuid: String? = null,
    val jobUuid: String? = null,
    val payload: JsonObject? = null
)

sealed interface StorytellerLiveEvent {
    val serverId: Long

    data class BookCreated(override val serverId: Long, val bookUuid: String, val payload: JsonObject?) : StorytellerLiveEvent
    data class BookUpdated(override val serverId: Long, val bookUuid: String, val payload: JsonObject?) : StorytellerLiveEvent
    data class BookDeleted(override val serverId: Long, val bookUuid: String) : StorytellerLiveEvent
    data class BookCacheDeleted(override val serverId: Long, val bookUuid: String) : StorytellerLiveEvent
    data class JobCreated(override val serverId: Long, val jobUuid: String, val payload: JsonObject?) : StorytellerLiveEvent
    data class JobUpdated(override val serverId: Long, val jobUuid: String, val payload: JsonObject?) : StorytellerLiveEvent
    data class JobDeleted(override val serverId: Long, val jobUuid: String) : StorytellerLiveEvent
    data class Unknown(override val serverId: Long, val channel: String, val type: String) : StorytellerLiveEvent
}
