package app.rho.core.protocol.cli

import app.rho.core.model.ConnectorCacheStats
import app.rho.core.model.ConnectorId
/**
 * Cache directive returned by a [VirtualCliConnector] for a specific command invocation.
 * Returning `null` from [VirtualCliConnector.resolveCachePolicy] disables caching for that call.
 */
data class ConnectorCachePolicy(
    /** Canonical, normalized command key (excluding connector prefix and auth scope). */
    val canonicalKey: String,
    /** Time-to-live in milliseconds; entries older than this are evicted on read/write. */
    val ttlMs: Long,
    /** Whether the cache entry depends on the signed-in account / anonymous state. */
    val scopeByAuth: Boolean = true,
)

/**
 * Cached result payload stored for a successful virtual CLI command execution.
 */
data class CachedCliEntry(
    val output: String,
    val displaySummary: String? = null,
    val cachedAtMs: Long,
    val expiresAtMs: Long,
)

/**
 * Storage contract for caching virtual CLI connector command results.
 * Implementations are responsible for TTL enforcement, capacity eviction (oldest/LRU first),
 * and safe concurrent access.
 */
interface ConnectorCommandCache {
    suspend fun get(key: String, nowMs: Long = System.currentTimeMillis()): CachedCliEntry?

    suspend fun put(
        key: String,
        connectorId: ConnectorId,
        entry: CachedCliEntry,
        nowMs: Long = System.currentTimeMillis(),
    )

    suspend fun invalidateConnector(connectorId: ConnectorId)

    suspend fun clear()

    fun statsSnapshot(): ConnectorCacheStats
}

internal object ConnectorCacheKeyBuilder {
    fun buildStorageKey(
        connectorId: ConnectorId,
        policy: ConnectorCachePolicy,
        accountScope: String,
    ): String {
        val scopePart = if (policy.scopeByAuth) accountScope.ifBlank { "anon" } else "public"
        return "${connectorId.commandName}|$scopePart|${policy.canonicalKey}"
    }
}
