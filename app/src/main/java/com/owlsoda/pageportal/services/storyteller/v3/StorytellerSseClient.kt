package com.owlsoda.pageportal.services.storyteller.v3

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

enum class SseConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING
}

/**
 * Manages live Server-Sent Events streams against Storyteller v3's `GET /api/v2/events`.
 *
 * Emits real-time `book` and `job` mutations over [events] with automatic exponential
 * backoff reconnection, removing the need for aggressive polling.
 */
@Singleton
class StorytellerSseClient @Inject constructor(
    private val okHttpClient: OkHttpClient
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeStreams = ConcurrentHashMap<Long, StreamHandle>()

    private val _events = MutableSharedFlow<StorytellerLiveEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<StorytellerLiveEvent> = _events.asSharedFlow()

    private val _connectionStates = MutableStateFlow<Map<Long, SseConnectionState>>(emptyMap())
    val connectionStates: StateFlow<Map<Long, SseConnectionState>> = _connectionStates.asStateFlow()

    private class StreamHandle(
        var eventSource: EventSource? = null,
        var reconnectJob: Job? = null,
        @Volatile var cancelled: Boolean = false,
        var attempt: Int = 0
    )

    /**
     * Opens (or replaces) a live SSE stream for the given Storyteller server.
     */
    fun connect(serverId: Long, baseUrl: String, bearerToken: String? = null) {
        disconnect(serverId)
        val handle = StreamHandle()
        activeStreams[serverId] = handle
        openStream(serverId, baseUrl.trimEnd('/'), bearerToken, handle)
    }

    fun disconnect(serverId: Long) {
        activeStreams.remove(serverId)?.let { handle ->
            handle.cancelled = true
            handle.reconnectJob?.cancel()
            handle.eventSource?.cancel()
        }
        updateState(serverId, SseConnectionState.DISCONNECTED)
    }

    fun disconnectAll() {
        activeStreams.keys.toList().forEach { disconnect(it) }
    }

    private fun openStream(
        serverId: Long,
        cleanBaseUrl: String,
        bearerToken: String?,
        handle: StreamHandle
    ) {
        if (handle.cancelled) return
        updateState(
            serverId,
            if (handle.attempt == 0) SseConnectionState.CONNECTING else SseConnectionState.RECONNECTING
        )

        val sseClient = okHttpClient.newBuilder()
            .readTimeout(0, TimeUnit.MILLISECONDS) // SSE streams stay open indefinitely
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .build()

        val request = Request.Builder()
            .url("$cleanBaseUrl/api/v2/events")
            .header("Accept", "text/event-stream")
            .apply {
                if (!bearerToken.isNullOrBlank()) {
                    header("Authorization", "Bearer $bearerToken")
                }
            }
            .build()

        val factory = EventSources.createFactory(sseClient)
        handle.eventSource = factory.newEventSource(request, object : EventSourceListener() {
            override fun onOpen(eventSource: EventSource, response: Response) {
                handle.attempt = 0
                updateState(serverId, SseConnectionState.CONNECTED)
            }

            override fun onEvent(
                eventSource: EventSource,
                id: String?,
                type: String?,
                data: String
            ) {
                if (type == "ping" || data.isBlank()) return
                parseEvent(serverId, data)?.let { parsed ->
                    _events.tryEmit(parsed)
                }
            }

            override fun onClosed(eventSource: EventSource) {
                scheduleReconnect(serverId, cleanBaseUrl, bearerToken, handle)
            }

            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                // Stop retrying if server explicitly rejects SSE (404 on v2 server, 401/403/405)
                val code = response?.code
                if (code == 401 || code == 403 || code == 404 || code == 405) {
                    handle.cancelled = true
                    activeStreams.remove(serverId, handle)
                    updateState(serverId, SseConnectionState.DISCONNECTED)
                    return
                }
                scheduleReconnect(serverId, cleanBaseUrl, bearerToken, handle)
            }
        })
    }

    private fun scheduleReconnect(
        serverId: Long,
        cleanBaseUrl: String,
        bearerToken: String?,
        handle: StreamHandle
    ) {
        if (handle.cancelled) return
        handle.attempt++
        val backoffMs = (2_000L shl (handle.attempt - 1).coerceAtMost(5)).coerceAtMost(60_000L)
        updateState(serverId, SseConnectionState.RECONNECTING)
        handle.reconnectJob?.cancel()
        handle.reconnectJob = scope.launch {
            delay(backoffMs)
            if (!handle.cancelled) {
                openStream(serverId, cleanBaseUrl, bearerToken, handle)
            }
        }
    }

    internal fun parseEvent(serverId: Long, rawData: String): StorytellerLiveEvent? {
        return try {
            val envelope = json.decodeFromString<SseEnvelopeDto>(rawData)
            val body = envelope.event
            when (envelope.channel) {
                "book" -> {
                    val bookUuid = body.bookUuid ?: return null
                    when (body.type) {
                        "bookCreated" -> StorytellerLiveEvent.BookCreated(serverId, bookUuid, body.payload)
                        "bookUpdated" -> StorytellerLiveEvent.BookUpdated(serverId, bookUuid, body.payload)
                        "bookDeleted" -> StorytellerLiveEvent.BookDeleted(serverId, bookUuid)
                        "bookCacheDeleted" -> StorytellerLiveEvent.BookCacheDeleted(serverId, bookUuid)
                        else -> StorytellerLiveEvent.Unknown(serverId, envelope.channel, body.type)
                    }
                }
                "job" -> {
                    val jobUuid = body.jobUuid ?: return null
                    when (body.type) {
                        "jobCreated" -> StorytellerLiveEvent.JobCreated(serverId, jobUuid, body.payload)
                        "jobUpdated" -> StorytellerLiveEvent.JobUpdated(serverId, jobUuid, body.payload)
                        "jobDeleted" -> StorytellerLiveEvent.JobDeleted(serverId, jobUuid)
                        else -> StorytellerLiveEvent.Unknown(serverId, envelope.channel, body.type)
                    }
                }
                else -> StorytellerLiveEvent.Unknown(serverId, envelope.channel, body.type)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun updateState(serverId: Long, state: SseConnectionState) {
        _connectionStates.value = _connectionStates.value + (serverId to state)
    }
}
