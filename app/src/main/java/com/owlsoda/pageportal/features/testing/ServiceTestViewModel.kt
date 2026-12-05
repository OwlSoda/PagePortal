package com.owlsoda.pageportal.features.testing

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import com.owlsoda.pageportal.core.database.dao.BookDao
import com.owlsoda.pageportal.core.database.dao.ServerDao
import com.owlsoda.pageportal.player.EpubZipDataSource
import com.owlsoda.pageportal.reader.epub.SmilTimelineIndex
import com.owlsoda.pageportal.services.ServiceManager
import com.owlsoda.pageportal.util.DownloadUtils
import com.owlsoda.pageportal.util.LogManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

data class ServiceTestState(
    val results: Map<String, ValidationResult> = emptyMap(),
    val isRunning: Boolean = false,
    val serverName: String? = null
)

@HiltViewModel
class ServiceTestViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val serviceManager: ServiceManager,
    private val serverDao: ServerDao,
    private val bookDao: BookDao,
    private val serviceValidator: ServiceValidator
) : ViewModel() {

    private val _uiState = MutableStateFlow(ServiceTestState())
    val uiState: StateFlow<ServiceTestState> = _uiState.asStateFlow()

    fun runTests(serverId: Long) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isRunning = true, results = emptyMap())

            val server = serverDao.getServerById(serverId)
            if (server == null) {
                _uiState.value = _uiState.value.copy(
                    isRunning = false,
                    serverName = "Unknown Server"
                )
                return@launch
            }

            _uiState.value = _uiState.value.copy(serverName = server.displayName ?: server.serviceType)
            LogManager.log("ClientSelfTest", "Starting automated client diagnostics for ${server.displayName ?: server.serverUrl}")

            val service = serviceManager.getService(serverId)
            if (service == null) {
                addResult("Initialization", ValidationResult.Failure("Could not load service"))
                _uiState.value = _uiState.value.copy(isRunning = false)
                return@launch
            }

            // 1. Server API & Sync checks
            addResult("Connection", serviceValidator.validateConnection(service))
            addResult("Library Listing", serviceValidator.validateListing(service))
            addResult("Book Details", serviceValidator.validateDetails(service))
            addResult("Progress Sync", serviceValidator.validateSyncCapabilities(service))

            // 2. Client Reader & ReadAloud Self-Tests
            addResult("Reader Engine Assets", validateReaderAssets())
            addResult("ReadAloud SMIL & Audio", validateDownloadedReadAlouds(serverId))

            LogManager.log("ClientSelfTest", "Automated client diagnostics complete (${_uiState.value.results.size} checks)")
            _uiState.value = _uiState.value.copy(isRunning = false)
        }
    }

    private suspend fun validateReaderAssets(): ValidationResult = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        try {
            val required = listOf(
                "reader/index.html",
                "reader/pageportal-bridge.js",
                "reader/foliate-js/view.js",
                "reader/foliate-js/epub.js",
                "reader/foliate-js/paginator.js"
            )
            val missing = required.filter { path ->
                runCatching { appContext.assets.open(path).use { it.read() } }.isFailure
            }
            val elapsed = System.currentTimeMillis() - startMs
            if (missing.isEmpty()) {
                ValidationResult.Success("All ${required.size} embedded Foliate reader assets verified", elapsed)
            } else {
                ValidationResult.Failure("Missing assets: ${missing.joinToString()}")
            }
        } catch (e: Exception) {
            ValidationResult.Failure("Asset check failed: ${e.message}", e)
        }
    }

    @OptIn(UnstableApi::class)
    private suspend fun validateDownloadedReadAlouds(serverId: Long): ValidationResult = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        try {
            val books = bookDao.getBooksByServer(serverId).first()
            val filesDir = appContext.filesDir
            val readAloudFiles = books.mapNotNull { book ->
                val f = DownloadUtils.getFilePath(filesDir, book, DownloadUtils.DownloadFormat.READALOUD)
                if (f.exists()) book to f else null
            }

            if (readAloudFiles.isEmpty()) {
                return@withContext ValidationResult.Skipped
            }

            val (sampleBook, sampleFile) = readAloudFiles.first()
            val smil = SmilTimelineIndex.parseFromEpub(sampleFile)
            if (smil.isEmpty) {
                return@withContext ValidationResult.Failure(
                    "\"${sampleBook.title}\" (${sampleFile.name}, ${sampleFile.length() / 1024} KB) parsed 0 SMIL spans — check App Logs [SmilIndex]."
                )
            }

            // Probe actual byte streaming through EpubZipDataSource on the first audio track
            val firstTrack = smil.tracks.first()
            val uri = Uri.parse(firstTrack.buildEpubZipUri(sampleFile.absolutePath))
            val ds = EpubZipDataSource()
            val bytesRead = try {
                ds.open(DataSpec(uri))
                val buf = ByteArray(4096)
                ds.read(buf, 0, buf.size)
            } finally {
                ds.close()
            }

            val elapsed = System.currentTimeMillis() - startMs
            if (bytesRead <= 0) {
                ValidationResult.Failure("EpubZipDataSource read 0 bytes from ${firstTrack.audioEntryPath}")
            } else {
                ValidationResult.Success(
                    "\"${sampleBook.title}\": ${smil.tracks.size} audio tracks, ${smil.allSpans.size} synced spans, streamed $bytesRead bytes OK",
                    elapsed
                )
            }
        } catch (e: Exception) {
            ValidationResult.Failure("ReadAloud self-test error: ${e.message}", e)
        }
    }

    fun formatShareableReport(): String {
        val state = _uiState.value
        return buildString {
            appendLine("PagePortal Client Diagnostics (${state.serverName ?: "Server"})")
            state.results.forEach { (name, res) ->
                val badge = when (res) {
                    is ValidationResult.Success -> "PASS"
                    is ValidationResult.Failure -> "FAIL"
                    ValidationResult.Skipped -> "SKIP"
                }
                val detail = when (res) {
                    is ValidationResult.Success -> "${res.message} (${res.latencyMs}ms)"
                    is ValidationResult.Failure -> res.message
                    ValidationResult.Skipped -> "Skipped (no local ReadAloud downloaded yet)"
                }
                appendLine("[$badge] $name: $detail")
            }
        }
    }

    private fun addResult(testName: String, result: ValidationResult) {
        val current = _uiState.value.results.toMutableMap()
        current[testName] = result
        _uiState.value = _uiState.value.copy(results = current)
    }
}
