package com.owlsoda.pageportal.features.alignment

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.owlsoda.pageportal.core.database.dao.BookDao
import com.owlsoda.pageportal.core.database.dao.ServerDao
import com.owlsoda.pageportal.services.storyteller.v3.StorytellerV3ClientFactory
import com.owlsoda.pageportal.services.storyteller.v3.UpdateAlignmentDecisionRequest
import com.owlsoda.pageportal.services.storyteller.v3.V3AlignmentDecisionDto
import com.owlsoda.pageportal.services.storyteller.v3.V3AlignmentReportDto
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class AlignmentReportUiState(
    val isLoading: Boolean = true,
    val bookTitle: String = "",
    val report: V3AlignmentReportDto? = null,
    val decisionsByHref: Map<String, V3AlignmentDecisionDto> = emptyMap(),
    val error: String? = null,
    val statusMessage: String? = null,
    val isSubmitting: Boolean = false
)

@HiltViewModel
class AlignmentReportViewModel @Inject constructor(
    private val bookDao: BookDao,
    private val serverDao: ServerDao,
    private val clientFactory: StorytellerV3ClientFactory
) : ViewModel() {

    private val _state = MutableStateFlow(AlignmentReportUiState())
    val state: StateFlow<AlignmentReportUiState> = _state.asStateFlow()

    private var activeBookId: Long? = null
    private var activeServiceBookId: String? = null
    private var activeServerUrl: String? = null

    fun loadReport(bookId: Long) {
        activeBookId = bookId
        viewModelScope.launch {
            _state.update { it.copy(isLoading = true, error = null, statusMessage = null) }
            try {
                val book = withContext(Dispatchers.IO) { bookDao.getBookById(bookId) }
                if (book == null) {
                    _state.update { it.copy(isLoading = false, error = "Book not found.") }
                    return@launch
                }
                val server = withContext(Dispatchers.IO) { serverDao.getServerById(book.serverId) }
                if (server == null) {
                    _state.update { it.copy(isLoading = false, error = "No Storyteller server linked to this book.") }
                    return@launch
                }

                activeServiceBookId = book.serviceBookId
                activeServerUrl = server.serverUrl

                val api = clientFactory.forBaseUrl(server.serverUrl)
                val reportResp = withContext(Dispatchers.IO) { api.getAlignmentReport(book.serviceBookId) }
                val decisionsResp = withContext(Dispatchers.IO) {
                    runCatching { api.getAlignmentDecisions(book.serviceBookId) }.getOrNull()
                }

                if (!reportResp.isSuccessful || reportResp.body() == null) {
                    val msg = if (reportResp.code() == 404) {
                        "No CTC alignment report is available for this book yet. Run ReadAloud alignment on Storyteller v3 first."
                    } else {
                        "Failed to load alignment report (HTTP ${reportResp.code()})."
                    }
                    _state.update { it.copy(isLoading = false, bookTitle = book.title, error = msg) }
                    return@launch
                }

                val decisionsMap = decisionsResp?.body().orEmpty().associateBy { it.chapterHref }
                _state.update {
                    it.copy(
                        isLoading = false,
                        bookTitle = book.title,
                        report = reportResp.body(),
                        decisionsByHref = decisionsMap
                    )
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(isLoading = false, error = e.message ?: "Unable to fetch alignment report.")
                }
            }
        }
    }

    fun submitDecision(chapterHref: String, decision: String, offsetMs: Long? = null, note: String? = null) {
        val serverUrl = activeServerUrl ?: return
        val serviceBookId = activeServiceBookId ?: return

        viewModelScope.launch {
            _state.update { it.copy(isSubmitting = true, statusMessage = null) }
            try {
                val api = clientFactory.forBaseUrl(serverUrl)
                val resp = withContext(Dispatchers.IO) {
                    api.putAlignmentDecision(
                        bookId = serviceBookId,
                        request = UpdateAlignmentDecisionRequest(
                            chapterHref = chapterHref,
                            decision = decision,
                            offsetMs = offsetMs,
                            note = note
                        )
                    )
                }
                if (resp.isSuccessful) {
                    val saved = resp.body() ?: V3AlignmentDecisionDto(
                        chapterHref = chapterHref,
                        decision = decision,
                        offsetMs = offsetMs,
                        note = note
                    )
                    _state.update {
                        it.copy(
                            isSubmitting = false,
                            decisionsByHref = it.decisionsByHref + (chapterHref to saved),
                            statusMessage = "Saved '$decision' for ${chapterHref.substringAfterLast('/')}"
                        )
                    }
                } else {
                    _state.update {
                        it.copy(isSubmitting = false, statusMessage = "Override rejected (HTTP ${resp.code()})")
                    }
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(isSubmitting = false, statusMessage = "Error saving override: ${e.message}")
                }
            }
        }
    }

    fun restartAlignment() {
        val serverUrl = activeServerUrl ?: return
        val serviceBookId = activeServiceBookId ?: return
        viewModelScope.launch {
            _state.update { it.copy(isSubmitting = true, statusMessage = null) }
            try {
                val api = clientFactory.forBaseUrl(serverUrl)
                val resp = withContext(Dispatchers.IO) {
                    api.startAlignment(bookId = serviceBookId, restart = true)
                }
                _state.update {
                    it.copy(
                        isSubmitting = false,
                        statusMessage = if (resp.isSuccessful) {
                            "Re-alignment job queued on Storyteller."
                        } else {
                            "Could not start re-alignment (HTTP ${resp.code()})."
                        }
                    )
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(isSubmitting = false, statusMessage = "Error queueing re-alignment: ${e.message}")
                }
            }
        }
    }
}
