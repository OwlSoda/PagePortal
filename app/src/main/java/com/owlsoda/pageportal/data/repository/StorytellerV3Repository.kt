package com.owlsoda.pageportal.data.repository

import com.owlsoda.pageportal.core.database.dao.ServerDao
import com.owlsoda.pageportal.core.database.dao.ShelfDao
import com.owlsoda.pageportal.core.database.dao.StatusDao
import com.owlsoda.pageportal.core.database.entity.ServerEntity
import com.owlsoda.pageportal.core.database.entity.ShelfEntity
import com.owlsoda.pageportal.core.database.entity.StatusEntity
import com.owlsoda.pageportal.services.ServiceManager
import com.owlsoda.pageportal.services.ServiceType
import com.owlsoda.pageportal.services.storyteller.StorytellerCapabilities
import com.owlsoda.pageportal.services.storyteller.StorytellerCapabilityProber
import com.owlsoda.pageportal.services.storyteller.v3.HomeStatsDto
import com.owlsoda.pageportal.services.storyteller.v3.SseConnectionState
import com.owlsoda.pageportal.services.storyteller.v3.StorytellerLiveEvent
import com.owlsoda.pageportal.services.storyteller.v3.StorytellerSseClient
import com.owlsoda.pageportal.services.storyteller.v3.StorytellerV3ClientFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coordinates Storyteller v3-native capabilities:
 * - Server capability probing & persistence
 * - Personal Shelves (static & dynamic) and Reading Statuses offline caching
 * - Server Home Stats aggregation
 * - Real-time Server-Sent Events (SSE) stream lifecycle
 */
@Singleton
class StorytellerV3Repository @Inject constructor(
    private val serverDao: ServerDao,
    private val shelfDao: ShelfDao,
    private val statusDao: StatusDao,
    private val serviceManager: ServiceManager,
    private val clientFactory: StorytellerV3ClientFactory,
    private val capabilityProber: StorytellerCapabilityProber,
    private val sseClient: StorytellerSseClient
) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    val shelves: Flow<List<ShelfEntity>> = shelfDao.observeAllShelves()
    val statuses: Flow<List<StatusEntity>> = statusDao.observeAllStatuses()
    val liveEvents: SharedFlow<StorytellerLiveEvent> = sseClient.events
    val sseStates: StateFlow<Map<Long, SseConnectionState>> = sseClient.connectionStates

    private val _homeStats = MutableStateFlow<HomeStatsDto?>(null)
    val homeStats: StateFlow<HomeStatsDto?> = _homeStats.asStateFlow()

    /**
     * Probes a server's Storyteller v2/v3 capabilities and saves them into [ServerEntity].
     */
    suspend fun refreshCapabilities(server: ServerEntity): StorytellerCapabilities =
        withContext(Dispatchers.IO) {
            val token = serviceManager.getAuthToken(server.id)
            val caps = capabilityProber.probe(server.serverUrl, token)
            serverDao.updateServer(
                server.copy(
                    serverVersion = caps.serverVersion,
                    supportsV3Progress = caps.supportsV3Progress,
                    supportsShelves = caps.supportsShelves,
                    supportsSse = caps.supportsSseEvents,
                    permissionsJson = json.encodeToString(caps.permissions)
                )
            )
            caps
        }

    /**
     * Syncs shelves, statuses, and home stats for all active Storyteller servers,
     * and opens live SSE event streams where supported.
     */
    suspend fun syncAllV3Metadata() = withContext(Dispatchers.IO) {
        val servers = serverDao.getActiveServers().first()
            .filter { it.serviceType == ServiceType.STORYTELLER.name }

        var aggregatedStats = HomeStatsDto()
        var hasAnyStats = false

        for (server in servers) {
            val caps = try {
                refreshCapabilities(server)
            } catch (_: Exception) {
                null
            }
            val api = clientFactory.forBaseUrl(server.serverUrl)

            // Sync Statuses
            try {
                val remoteStatuses = api.listStatuses()
                statusDao.deleteForServer(server.id)
                statusDao.upsertAll(
                    remoteStatuses.map { dto ->
                        StatusEntity(
                            serverId = server.id,
                            remoteUuid = dto.uuid,
                            name = dto.name,
                            label = dto.label,
                            isDefault = dto.isDefault
                        )
                    }
                )
            } catch (_: Exception) {
                // Server may be older v2 without /statuses
            }

            // Sync Personal Shelves (v3)
            if (caps?.supportsShelves == true || server.supportsShelves) {
                try {
                    val remoteShelves = api.listShelves()
                    shelfDao.deleteForServer(server.id)
                    shelfDao.upsertAll(
                        remoteShelves.map { dto ->
                            ShelfEntity(
                                serverId = server.id,
                                remoteUuid = dto.uuid,
                                name = dto.name,
                                description = dto.description,
                                isDynamic = dto.isDynamic,
                                filterJson = dto.filter?.toString(),
                                icon = dto.icon,
                                color = dto.color,
                                bookCount = dto.bookCount ?: 0,
                                updatedAt = System.currentTimeMillis()
                            )
                        }
                    )
                } catch (_: Exception) {
                    // Preserve cached shelves when offline or unsupported
                }
            }

            // Fetch Home Stats (v3)
            try {
                val stats = api.getHomeStats()
                aggregatedStats = HomeStatsDto(
                    inProgress = aggregatedStats.inProgress + stats.inProgress,
                    finishedThisYear = aggregatedStats.finishedThisYear + stats.finishedThisYear,
                    inLibrary = aggregatedStats.inLibrary + stats.inLibrary,
                    tags = aggregatedStats.tags + stats.tags,
                    authors = aggregatedStats.authors + stats.authors
                )
                hasAnyStats = true
            } catch (_: Exception) {
                // Optional v3 endpoint
            }

            // Connect real-time SSE stream when supported
            if (caps?.supportsSseEvents == true || server.supportsSse) {
                val token = serviceManager.getAuthToken(server.id)
                sseClient.connect(server.id, server.serverUrl, token)
            }
        }

        if (hasAnyStats) {
            _homeStats.value = aggregatedStats
        }
    }

    fun disconnectLiveStreams() {
        sseClient.disconnectAll()
    }
}
