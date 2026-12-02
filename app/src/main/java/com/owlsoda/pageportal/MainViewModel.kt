package com.owlsoda.pageportal

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.owlsoda.pageportal.core.database.dao.ServerDao
import com.owlsoda.pageportal.core.database.entity.ShelfEntity
import com.owlsoda.pageportal.core.database.entity.StatusEntity
import com.owlsoda.pageportal.data.repository.LibraryRepository
import com.owlsoda.pageportal.data.repository.StorytellerV3Repository
import com.owlsoda.pageportal.services.ServiceType
import com.owlsoda.pageportal.services.storyteller.v3.HomeStatsDto
import com.owlsoda.pageportal.services.storyteller.v3.SseConnectionState
import com.owlsoda.pageportal.services.storyteller.v3.StorytellerLiveEvent
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

data class MainUiState(
    val connectedServiceTypes: Set<ServiceType> = emptySet(),
    val shelves: List<ShelfEntity> = emptyList(),
    val statuses: List<StatusEntity> = emptyList(),
    val homeStats: HomeStatsDto? = null,
    val isLiveConnected: Boolean = false,
    val isLoading: Boolean = false
)

@OptIn(kotlinx.coroutines.FlowPreview::class)
@HiltViewModel
class MainViewModel @Inject constructor(
    private val serverDao: ServerDao,
    private val storytellerV3Repository: StorytellerV3Repository,
    private val libraryRepository: LibraryRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private var syncedServerIds: Set<Long> = emptySet()

    init {
        viewModelScope.launch {
            serverDao.getAllServers().collect { servers ->
                val types = servers.mapNotNull {
                    runCatching { ServiceType.valueOf(it.serviceType) }.getOrNull()
                }.toSet()
                _uiState.update { it.copy(connectedServiceTypes = types) }

                val activeStorytellerIds = servers
                    .filter { it.isActive && it.serviceType == ServiceType.STORYTELLER.name }
                    .map { it.id }
                    .toSet()

                if (activeStorytellerIds.isNotEmpty() && activeStorytellerIds != syncedServerIds) {
                    syncedServerIds = activeStorytellerIds
                    launch {
                        runCatching { storytellerV3Repository.syncAllV3Metadata() }
                    }
                } else if (activeStorytellerIds.isEmpty()) {
                    syncedServerIds = emptySet()
                    storytellerV3Repository.disconnectLiveStreams()
                }
            }
        }

        viewModelScope.launch {
            storytellerV3Repository.shelves.collect { shelves ->
                _uiState.update { it.copy(shelves = shelves) }
            }
        }

        viewModelScope.launch {
            storytellerV3Repository.statuses.collect { statuses ->
                _uiState.update { it.copy(statuses = statuses) }
            }
        }

        viewModelScope.launch {
            storytellerV3Repository.homeStats.collect { stats ->
                _uiState.update { it.copy(homeStats = stats) }
            }
        }

        viewModelScope.launch {
            storytellerV3Repository.sseStates.collect { states ->
                val connected = states.values.any { it == SseConnectionState.CONNECTED }
                _uiState.update { it.copy(isLiveConnected = connected) }
            }
        }

        // React to live Storyteller v3 SSE events for automatic library freshness
        viewModelScope.launch {
            storytellerV3Repository.liveEvents
                .debounce(1_500L)
                .collect { event ->
                    when (event) {
                        is StorytellerLiveEvent.BookCreated,
                        is StorytellerLiveEvent.BookUpdated,
                        is StorytellerLiveEvent.BookDeleted -> {
                            runCatching { libraryRepository.syncLibrary() }
                        }
                        else -> Unit
                    }
                }
        }
    }

    override fun onCleared() {
        storytellerV3Repository.disconnectLiveStreams()
        super.onCleared()
    }
}
