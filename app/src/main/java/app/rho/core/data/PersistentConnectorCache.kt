package app.rho.core.data

import app.rho.core.model.ConnectorCacheStats
import app.rho.core.model.ConnectorId
import app.rho.core.model.CoreJson
import app.rho.core.model.DEFAULT_CONNECTOR_CACHE_MAX_BYTES
import app.rho.core.model.writeTextAtomically
import app.rho.core.protocol.cli.CachedCliEntry
import app.rho.core.protocol.cli.ConnectorCommandCache
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

@Serializable
private data class CacheIndexFile(
    val version: Int = INDEX_VERSION,
    val entries: List<CacheIndexEntry> = emptyList(),
)

@Serializable
private data class CacheIndexEntry(
    val key: String,
    val fileName: String,
    val connectorId: ConnectorId,
    val sizeBytes: Long,
    val createdAtMs: Long,
    val lastAccessedAtMs: Long,
    val expiresAtMs: Long,
)

@Serializable
private data class CachedEntryPayload(
    val output: String,
    val displaySummary: String? = null,
)

private const val INDEX_VERSION = 1
private const val HOT_MEMORY_MAX_ENTRIES = 32
private const val HOT_MEMORY_MAX_BYTES = 2L * 1024L * 1024L

/**
 * Cross-restart persistent disk + hot-memory LRU cache for virtual CLI connector responses.
 *
 * Layout under [cacheDir]:
 * - `index.json`: lightweight metadata index (keys, timestamps, expiry, sizes).
 * - `entries/<sha256>.json`: one payload file per cached command result.
 *
 * All disk I/O runs on a serialized background [ioDispatcher]; constructors do zero disk I/O.
 * When total stored size would exceed [maxBytes] (default 30 MB), expired entries are purged
 * first and then the oldest / least-recently-accessed entries are evicted until within budget.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PersistentConnectorCache(
    private val cacheDir: File,
    private val maxBytes: Long = DEFAULT_CONNECTOR_CACHE_MAX_BYTES,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val json: Json = CoreJson.Default,
) : ConnectorCommandCache {

    private val serializedIo: CoroutineDispatcher = ioDispatcher.limitedParallelism(1)
    private val mutex = Mutex()
    private val indexFile = File(cacheDir, "index.json")
    private val entriesDir = File(cacheDir, "entries")

    private var loaded = false
    private val indexByKey = LinkedHashMap<String, CacheIndexEntry>()
    private var totalBytes: Long = 0L

    // Small hot-memory LRU so repeated hits in the same session avoid even single-file reads.
    private val hotPayloads = LinkedHashMap<String, Pair<CachedEntryPayload, Long>>(32, 0.75f, true)
    private var hotBytes: Long = 0L

    private val _stats = MutableStateFlow(ConnectorCacheStats(maxBytes = maxBytes))
    val stats: StateFlow<ConnectorCacheStats> = _stats.asStateFlow()

    override fun statsSnapshot(): ConnectorCacheStats = _stats.value

    /**
     * Loads the index from disk (if not yet loaded), prunes expired entries, and updates [stats].
     */
    suspend fun refreshStats(nowMs: Long = System.currentTimeMillis()): ConnectorCacheStats =
        withContext(serializedIo) {
            mutex.withLock {
                check(ensureLoadedLocked(nowMs)) { "Cannot read connector cache index" }
                if (purgeExpiredLocked(nowMs)) {
                    persistIndexLocked()
                }
                publishStatsLocked()
                _stats.value
            }
        }

    override suspend fun get(key: String, nowMs: Long): CachedCliEntry? =
        withContext(serializedIo) {
            mutex.withLock {
                if (!ensureLoadedLocked(nowMs)) return@withLock null
                val meta = indexByKey[key] ?: return@withLock null
                if (meta.expiresAtMs <= nowMs) {
                    removeEntryLocked(key)
                    persistIndexLocked()
                    publishStatsLocked()
                    return@withLock null
                }

                val payload = hotPayloads[key]?.first ?: readPayloadFileLocked(meta.fileName)?.also { loadedPayload ->
                    putHotMemoryLocked(key, loadedPayload, meta.sizeBytes)
                }
                if (payload == null) {
                    // Self-heal missing or corrupted payload file.
                    removeEntryLocked(key)
                    persistIndexLocked()
                    publishStatsLocked()
                    return@withLock null
                }

                if (nowMs > meta.lastAccessedAtMs) {
                    indexByKey[key] = meta.copy(lastAccessedAtMs = nowMs)
                    persistIndexLocked()
                }

                CachedCliEntry(
                    output = payload.output,
                    displaySummary = payload.displaySummary,
                    cachedAtMs = meta.createdAtMs,
                    expiresAtMs = meta.expiresAtMs,
                )
            }
        }

    override suspend fun put(
        key: String,
        connectorId: ConnectorId,
        entry: CachedCliEntry,
        nowMs: Long,
    ) {
        if (entry.expiresAtMs <= nowMs || maxBytes <= 0L) return
        withContext(serializedIo) {
            mutex.withLock {
                if (!ensureLoadedLocked(nowMs)) return@withLock

                val payload = CachedEntryPayload(
                    output = entry.output,
                    displaySummary = entry.displaySummary,
                )
                val serialized = json.encodeToString(CachedEntryPayload.serializer(), payload)
                val estimatedBytes = serialized.toByteArray(Charsets.UTF_8).size.toLong()
                if (estimatedBytes > maxBytes) {
                    // Single entry exceeds the whole cache cap; skip without disturbing existing cache.
                    return@withLock
                }

                purgeExpiredLocked(nowMs)

                // Remove any previous entry with the same key before computing remaining headroom.
                val previous = indexByKey.remove(key)
                if (previous != null) {
                    totalBytes = (totalBytes - previous.sizeBytes).coerceAtLeast(0L)
                    removeHotMemoryLocked(key)
                }

                evictOldestUntilFitLocked(requiredBytes = estimatedBytes)

                val fileName = "${sha256Hex(key)}.json"
                val entryFile = File(entriesDir, fileName)
                val writeOk = runCatching {
                    writeTextAtomically(entryFile, serialized)
                }.isSuccess
                if (!writeOk) {
                    // Restore stats cleanly if disk write failed (e.g. device full).
                    if (previous != null && previous.fileName != fileName) {
                        deleteQuietly(File(entriesDir, previous.fileName))
                    }
                    persistIndexLocked()
                    publishStatsLocked()
                    return@withLock
                }

                val actualBytes = entryFile.length().takeIf { it > 0L } ?: estimatedBytes
                val nextMeta = CacheIndexEntry(
                    key = key,
                    fileName = fileName,
                    connectorId = connectorId,
                    sizeBytes = actualBytes,
                    createdAtMs = entry.cachedAtMs,
                    lastAccessedAtMs = nowMs,
                    expiresAtMs = entry.expiresAtMs,
                )
                indexByKey[key] = nextMeta
                totalBytes += actualBytes
                putHotMemoryLocked(key, payload, actualBytes)

                // Re-check in case filesystem size slightly exceeded UTF-8 estimate.
                if (totalBytes > maxBytes) {
                    evictOldestUntilFitLocked(requiredBytes = 0L, protectedKey = key)
                }

                persistIndexLocked()
                publishStatsLocked()
            }
        }
    }

    override suspend fun invalidateConnector(connectorId: ConnectorId) {
        withContext(serializedIo) {
            mutex.withLock {
                if (!ensureLoadedLocked(System.currentTimeMillis())) return@withLock
                val targets = indexByKey.values
                    .filter { it.connectorId == connectorId }
                    .map { it.key }
                if (targets.isEmpty()) return@withLock
                for (key in targets) {
                    removeEntryLocked(key)
                }
                persistIndexLocked()
                publishStatsLocked()
            }
        }
    }

    override suspend fun clear() {
        withContext(serializedIo) {
            mutex.withLock {
                loaded = true
                indexByKey.clear()
                totalBytes = 0L
                hotPayloads.clear()
                hotBytes = 0L
                deleteAllEntriesQuietly()
                deleteQuietly(indexFile)
                publishStatsLocked()
            }
        }
    }

    private fun ensureLoadedLocked(nowMs: Long): Boolean {
        if (loaded) return true
        // A temporary read failure must not erase the index or be mistaken for an empty cache.
        val raw = try {
            if (indexFile.exists()) indexFile.readText() else null
        } catch (_: java.io.IOException) {
            return false
        }
        loaded = true
        indexByKey.clear()
        totalBytes = 0L
        hotPayloads.clear()
        hotBytes = 0L

        if (raw == null) {
            // Clean up any stale files if the index was deleted externally.
            deleteAllEntriesQuietly()
            publishStatsLocked()
            return true
        }

        val parsed = runCatching {
            json.decodeFromString(CacheIndexFile.serializer(), raw)
        }.getOrNull()

        if (parsed == null || parsed.version != INDEX_VERSION) {
            deleteAllEntriesQuietly()
            deleteQuietly(indexFile)
            publishStatsLocked()
            return true
        }

        var dirty = false
        val referencedFiles = HashSet<String>()
        for (entry in parsed.entries) {
            val file = File(entriesDir, entry.fileName)
            if (entry.expiresAtMs <= nowMs || !file.isFile) {
                deleteQuietly(file)
                dirty = true
                continue
            }
            val diskSize = file.length().takeIf { it > 0L } ?: entry.sizeBytes.coerceAtLeast(0L)
            val normalized = if (diskSize != entry.sizeBytes) {
                dirty = true
                entry.copy(sizeBytes = diskSize)
            } else {
                entry
            }
            indexByKey[normalized.key] = normalized
            totalBytes += normalized.sizeBytes
            referencedFiles.add(normalized.fileName)
        }

        // Remove orphan files in entriesDir not tracked by index.json.
        try {
            entriesDir.listFiles()?.forEach { file ->
                if (file.name !in referencedFiles) {
                    file.delete()
                }
            }
        } catch (_: Throwable) {
            // Best-effort cleanup.
        }

        if (totalBytes > maxBytes) {
            evictOldestUntilFitLocked(requiredBytes = 0L)
            dirty = true
        }

        if (dirty) {
            persistIndexLocked()
        }
        publishStatsLocked()
        return true
    }

    private fun purgeExpiredLocked(nowMs: Long): Boolean {
        val expiredKeys = indexByKey.values
            .filter { it.expiresAtMs <= nowMs }
            .map { it.key }
        if (expiredKeys.isEmpty()) return false
        for (key in expiredKeys) {
            removeEntryLocked(key)
        }
        return true
    }

    private fun evictOldestUntilFitLocked(
        requiredBytes: Long,
        protectedKey: String? = null,
    ) {
        if (totalBytes + requiredBytes <= maxBytes) return
        val candidates = indexByKey.values
            .asSequence()
            .filter { it.key != protectedKey }
            .sortedWith(compareBy<CacheIndexEntry>({ it.lastAccessedAtMs }, { it.createdAtMs }))
            .toList()

        for (candidate in candidates) {
            if (totalBytes + requiredBytes <= maxBytes) break
            removeEntryLocked(candidate.key)
        }
    }

    private fun removeEntryLocked(key: String) {
        val removed = indexByKey.remove(key) ?: return
        totalBytes = (totalBytes - removed.sizeBytes).coerceAtLeast(0L)
        removeHotMemoryLocked(key)
        deleteQuietly(File(entriesDir, removed.fileName))
    }

    private fun readPayloadFileLocked(fileName: String): CachedEntryPayload? {
        val file = File(entriesDir, fileName)
        if (!file.isFile) return null
        return runCatching {
            json.decodeFromString(CachedEntryPayload.serializer(), file.readText())
        }.getOrNull()
    }

    private fun putHotMemoryLocked(key: String, payload: CachedEntryPayload, sizeBytes: Long) {
        if (sizeBytes > HOT_MEMORY_MAX_BYTES) return
        removeHotMemoryLocked(key)
        hotPayloads[key] = payload to sizeBytes
        hotBytes += sizeBytes
        val iter = hotPayloads.entries.iterator()
        while (iter.hasNext() && (hotPayloads.size > HOT_MEMORY_MAX_ENTRIES || hotBytes > HOT_MEMORY_MAX_BYTES)) {
            val eldest = iter.next()
            hotBytes = (hotBytes - eldest.value.second).coerceAtLeast(0L)
            iter.remove()
        }
    }

    private fun removeHotMemoryLocked(key: String) {
        val removed = hotPayloads.remove(key) ?: return
        hotBytes = (hotBytes - removed.second).coerceAtLeast(0L)
    }

    private fun persistIndexLocked() {
        try {
            if (indexByKey.isEmpty()) {
                deleteQuietly(indexFile)
                return
            }
            val payload = CacheIndexFile(
                version = INDEX_VERSION,
                entries = indexByKey.values.toList(),
            )
            writeTextAtomically(
                indexFile,
                json.encodeToString(CacheIndexFile.serializer(), payload),
            )
        } catch (_: Throwable) {
            // Best-effort index persistence.
        }
    }

    private fun deleteQuietly(file: File) {
        try {
            if (file.exists()) file.delete()
        } catch (_: Throwable) {
            // Ignore cleanup failure.
        }
    }

    private fun deleteAllEntriesQuietly() {
        try {
            entriesDir.listFiles()?.forEach { it.delete() }
        } catch (_: Throwable) {
            // Ignore cleanup failure.
        }
    }

    private fun publishStatsLocked() {
        _stats.value = ConnectorCacheStats(
            entryCount = indexByKey.size,
            totalBytes = totalBytes.coerceAtLeast(0L),
            maxBytes = maxBytes,
        )
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            val hi = (b.toInt() ushr 4) and 0xF
            val lo = b.toInt() and 0xF
            sb.append(HEX_CHARS[hi])
            sb.append(HEX_CHARS[lo])
        }
        return sb.toString()
    }

    companion object {
        private val HEX_CHARS = "0123456789abcdef".toCharArray()
    }
}
