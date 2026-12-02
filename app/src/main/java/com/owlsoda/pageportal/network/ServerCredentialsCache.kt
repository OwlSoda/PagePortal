package com.owlsoda.pageportal.network

import com.owlsoda.pageportal.core.database.dao.ServerDao
import com.owlsoda.pageportal.core.database.entity.ServerEntity
import com.owlsoda.pageportal.core.util.SecureTokenStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Lock-free in-memory snapshot of active server URLs and their resolved auth tokens.
 *
 * Eliminates blocking Room queries inside OkHttp's [AuthInterceptor], preventing
 * thread-pool stalls during concurrent image/API/download requests.
 */
@Singleton
class ServerCredentialsCache @Inject constructor(
    private val serverDao: ServerDao,
    private val secureTokenStore: SecureTokenStore
) {
    data class CachedServerAuth(
        val serverId: Long,
        val serverUrl: String,
        val parsedUrl: HttpUrl,
        val token: String
    )

    private sealed interface OverrideEntry {
        data class Upsert(val auth: CachedServerAuth) : OverrideEntry
        data object Removed : OverrideEntry
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private var dbEntries: Map<Long, CachedServerAuth> = emptyMap()
    private val overrides = mutableMapOf<Long, OverrideEntry>()

    // Hot-path lock-free read snapshot for OkHttp threads
    private val snapshot = AtomicReference<List<CachedServerAuth>>(emptyList())

    init {
        scope.launch {
            serverDao.getActiveServers()
                .catch { /* keep last known snapshot on transient DB error */ }
                .collect { servers ->
                    applyDbUpdate(servers)
                }
        }
    }

    /**
     * Immediately updates or inserts credentials for a server so subsequent
     * requests see the new token without waiting for Room Flow emission.
     */
    fun upsert(serverId: Long, serverUrl: String, token: String) {
        val parsed = serverUrl.toHttpUrlOrNull() ?: return
        val entry = CachedServerAuth(
            serverId = serverId,
            serverUrl = serverUrl,
            parsedUrl = parsed,
            token = token
        )
        synchronized(lock) {
            overrides[serverId] = OverrideEntry.Upsert(entry)
            publishLocked()
        }
    }

    /**
     * Immediately removes cached credentials for a logged-out/deleted server.
     */
    fun remove(serverId: Long) {
        synchronized(lock) {
            overrides[serverId] = OverrideEntry.Removed
            publishLocked()
        }
    }

    /**
     * Forces a synchronous-from-coroutine refresh from Room + SecureTokenStore.
     */
    suspend fun refresh() {
        val servers = serverDao.getActiveServers().first()
        synchronized(lock) {
            overrides.clear()
            dbEntries = buildMapFromServers(servers)
            publishLocked()
        }
    }

    /**
     * Resolves the Bearer token matching [requestUrl] using exact host + port + path prefix
     * first, falling back to host-only matching when servers sit behind port remapping.
     */
    fun resolveTokenFor(requestUrl: HttpUrl): String? {
        val entries = snapshot.get()
        if (entries.isEmpty()) return null

        val requestPath = requestUrl.encodedPath.trimEnd('/')

        val exactMatch = entries.firstOrNull { entry ->
            val serverPath = entry.parsedUrl.encodedPath.trimEnd('/')
            entry.parsedUrl.host.equals(requestUrl.host, ignoreCase = true) &&
                entry.parsedUrl.port == requestUrl.port &&
                (serverPath.isEmpty() || requestPath == serverPath || requestPath.startsWith("$serverPath/"))
        }
        if (exactMatch != null) return exactMatch.token

        return entries.firstOrNull { entry ->
            entry.parsedUrl.host.equals(requestUrl.host, ignoreCase = true)
        }?.token
    }

    private fun applyDbUpdate(servers: List<ServerEntity>) {
        val freshDb = buildMapFromServers(servers)
        synchronized(lock) {
            dbEntries = freshDb
            // Prune overrides that have now been reflected in Room
            val iterator = overrides.entries.iterator()
            while (iterator.hasNext()) {
                val (serverId, override) = iterator.next()
                val dbEntry = freshDb[serverId]
                when (override) {
                    is OverrideEntry.Upsert -> if (dbEntry == override.auth) iterator.remove()
                    OverrideEntry.Removed -> if (dbEntry == null) iterator.remove()
                }
            }
            publishLocked()
        }
    }

    private fun publishLocked() {
        val merged = dbEntries.toMutableMap()
        overrides.forEach { (serverId, override) ->
            when (override) {
                is OverrideEntry.Upsert -> merged[serverId] = override.auth
                OverrideEntry.Removed -> merged.remove(serverId)
            }
        }
        snapshot.set(merged.values.toList())
    }

    private fun buildMapFromServers(servers: List<ServerEntity>): Map<Long, CachedServerAuth> {
        val result = LinkedHashMap<Long, CachedServerAuth>(servers.size)
        for (server in servers) {
            val parsed = server.serverUrl.toHttpUrlOrNull() ?: continue
            val token = secureTokenStore.getToken(server.id)
                ?: server.authToken?.takeIf { it != SecureTokenStore.ENCRYPTED_PLACEHOLDER }
                ?: continue
            result[server.id] = CachedServerAuth(
                serverId = server.id,
                serverUrl = server.serverUrl,
                parsedUrl = parsed,
                token = token
            )
        }
        return result
    }
}
