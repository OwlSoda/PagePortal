package com.owlsoda.pageportal.features.queue

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.owlsoda.pageportal.core.database.dao.BookDao
import com.owlsoda.pageportal.core.database.dao.ServerDao
import com.owlsoda.pageportal.core.database.entity.BookEntity
import com.owlsoda.pageportal.data.repository.LibraryRepository
import com.owlsoda.pageportal.data.repository.StorytellerUploadCoordinator
import com.owlsoda.pageportal.services.storyteller.v3.StorytellerLiveEvent
import com.owlsoda.pageportal.services.storyteller.v3.StorytellerSseClient
import com.owlsoda.pageportal.services.storyteller.v3.StorytellerV3ClientFactory
import com.owlsoda.pageportal.services.storyteller.v3.V3JobDto
import com.owlsoda.pageportal.services.storyteller.v3.V3JobEstimateDto
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class ServerQueueUiState(
    val isLoading: Boolean = false,
    val serverJobs: List<V3JobDto> = emptyList(),
    val estimate: V3JobEstimateDto? = null,
    val statusBanner: String? = null
)

@HiltViewModel
class QueueDashboardViewModel @Inject constructor(
    private val bookDao: BookDao,
    private val serverDao: ServerDao,
    private val libraryRepository: LibraryRepository,
    private val clientFactory: StorytellerV3ClientFactory,
    private val sseClient: StorytellerSseClient,
    private val uploadCoordinator: StorytellerUploadCoordinator,
    private val notificationHelper: AlignmentNotificationHelper
) : ViewModel() {

    val activeJobs: StateFlow<List<BookEntity>> = bookDao.getActiveProcessingBooks()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    private val _serverState = MutableStateFlow(ServerQueueUiState())
    val serverState: StateFlow<ServerQueueUiState> = _serverState.asStateFlow()

    private val previousActiveIds = mutableSetOf<Long>()

    init {
        refreshServerJobs()
        observeSseJobEvents()
    }

    private fun observeSseJobEvents() {
        viewModelScope.launch {
            sseClient.events.collect { event ->
                when (event) {
                    is StorytellerLiveEvent.JobCreated,
                    is StorytellerLiveEvent.JobUpdated,
                    is StorytellerLiveEvent.JobDeleted -> {
                        refreshServerJobs()
                    }
                    else -> Unit
                }
            }
        }

        // Notify user if an active book finishes alignment while observed
        viewModelScope.launch {
            activeJobs.collect { currentActive ->
                val currentIds = currentActive.map { it.id }.toSet()
                val finishedIds = previousActiveIds - currentIds
                for (bookId in finishedIds) {
                    val book = withContext(Dispatchers.IO) { bookDao.getBookById(bookId) } ?: continue
                    when (book.processingStatus?.lowercase()) {
                        "completed", "aligned", "done" ->
                            notificationHelper.notifyAlignmentCompleted(book.title, book.id)
                        "failed", "error" ->
                            notificationHelper.notifyAlignmentFailed(book.title, book.id, null)
                    }
                }
                previousActiveIds.clear()
                previousActiveIds.addAll(currentIds)
            }
        }
    }

    fun refreshServerJobs() {
        viewModelScope.launch {
            _serverState.update { it.copy(isLoading = true) }
            try {
                val server = withContext(Dispatchers.IO) {
                    serverDao.getActiveServers().first().firstOrNull {
                        it.serviceType.equals("STORYTELLER", ignoreCase = true)
                    }
                }
                if (server == null) {
                    _serverState.update { it.copy(isLoading = false) }
                    return@launch
                }
                val api = clientFactory.forBaseUrl(server.serverUrl)
                val jobs = withContext(Dispatchers.IO) { runCatching { api.listJobs() }.getOrDefault(emptyList()) }
                val estimate = withContext(Dispatchers.IO) {
                    runCatching { api.getJobEstimate().body() }.getOrNull()
                }
                _serverState.update {
                    it.copy(
                        isLoading = false,
                        serverJobs = jobs,
                        estimate = estimate
                    )
                }
            } catch (e: Exception) {
                _serverState.update { it.copy(isLoading = false) }
            }
        }
    }

    fun uploadPickedFile(uri: Uri) {
        viewModelScope.launch {
            val result = uploadCoordinator.enqueueUriUpload(uri)
            _serverState.update { state ->
                state.copy(
                    statusBanner = result.fold(
                        onSuccess = { name -> "Uploading '$name' to Storyteller in background..." },
                        onFailure = { err -> "Upload failed: ${err.message}" }
                    )
                )
            }
        }
    }

    fun cancelJob(bookId: Long) {
        viewModelScope.launch {
            libraryRepository.cancelReadAloud(bookId)
            libraryRepository.refreshBookMetadata(bookId)
            refreshServerJobs()
        }
    }
}
