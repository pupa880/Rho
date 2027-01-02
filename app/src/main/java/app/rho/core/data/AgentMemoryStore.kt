package app.rho.core.data

import app.rho.core.model.AgentMemoryLimits
import app.rho.core.model.Conversation
import app.rho.core.protocol.workspace.WorkspaceFs
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class DailyMemoryLogEntry(
    val fileName: String,
    val relativePath: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
)

data class AgentMemorySnapshot(
    val userProfile: String,
    val longTermMemory: String,
    val dailyLogs: List<DailyMemoryLogEntry>,
    val fingerprint: String,
) {
    val hasCoreMemory: Boolean
        get() = userProfile.isNotBlank() || longTermMemory.isNotBlank()
}

/**
 * Manages rho agent's exclusive tiered Markdown memory inside its dedicated sandboxed workspace:
 * - `memory/USER.md`: user profile and enduring preferences (hot-injected, capped at [MAX_USER_PROFILE_CHARS]).
 * - `memory/MEMORY.md`: curated long-term facts, active projects, open loops (hot-injected, capped at [MAX_LONG_TERM_MEMORY_CHARS]).
 * - `memory/daily/YYYY-MM-DD.md`: episodic notes and compaction archives (retrieved on demand).
 */
class AgentMemoryStore(
    private val workspaceFsProvider: () -> WorkspaceFs,
    private val zoneId: () -> ZoneId = { ZoneId.systemDefault() },
) {
    constructor(
        workspaceStorage: SessionWorkspaceStorage,
        zoneId: () -> ZoneId = { ZoneId.systemDefault() },
    ) : this(
        workspaceFsProvider = { workspaceStorage.workspaceFsFor(Conversation.RHO_AGENT_ID) },
        zoneId = zoneId,
    )

    fun readUserProfile(): String = readOptionalText(USER_PROFILE_PATH)

    fun writeUserProfile(content: String) {
        writeNormalizedText(USER_PROFILE_PATH, content, MAX_USER_PROFILE_CHARS)
    }

    fun readLongTermMemory(): String = readOptionalText(LONG_TERM_MEMORY_PATH)

    fun writeLongTermMemory(content: String) {
        writeNormalizedText(LONG_TERM_MEMORY_PATH, content, MAX_LONG_TERM_MEMORY_CHARS)
    }

    fun listDailyLogs(): List<DailyMemoryLogEntry> {
        val fs = workspaceFsProvider()
        val dailyDir = runCatching { fs.resolve(DAILY_DIR_PATH) }.getOrNull() ?: return emptyList()
        if (!dailyDir.isDirectory) return emptyList()
        return dailyDir.listFiles()
            .orEmpty()
            .filter { it.isFile && it.name.endsWith(".md", ignoreCase = true) }
            .sortedByDescending { it.name }
            .map { file ->
                DailyMemoryLogEntry(
                    fileName = file.name,
                    relativePath = "$DAILY_DIR_PATH/${file.name}",
                    sizeBytes = file.length(),
                    lastModifiedMs = file.lastModified(),
                )
            }
    }

    fun readDailyLog(fileName: String): String {
        val safeName = sanitizeDailyFileName(fileName) ?: return ""
        return readOptionalText("$DAILY_DIR_PATH/$safeName")
    }

    fun deleteDailyLog(fileName: String): Boolean {
        val safeName = sanitizeDailyFileName(fileName) ?: return false
        return runCatching {
            workspaceFsProvider().delete("$DAILY_DIR_PATH/$safeName", recursive = false, force = true)
        }.getOrDefault(false)
    }

    /** Appends a timestamped Markdown entry to `memory/daily/YYYY-MM-DD.md` and returns its workspace path. */
    fun appendDailyLog(
        entryText: String,
        timestampMs: Long = System.currentTimeMillis(),
    ): String? {
        val cleaned = entryText.trim()
        if (cleaned.isEmpty()) return null
        val zoned = Instant.ofEpochMilli(timestampMs).atZone(zoneId())
        val dateStr = DATE_FMT.format(zoned)
        val timeStr = TIME_FMT.format(zoned)
        val relPath = "$DAILY_DIR_PATH/$dateStr.md"
        val fs = workspaceFsProvider()
        val existing = readOptionalText(relPath).trimEnd()
        val nextContent = if (existing.isEmpty()) {
            "# $dateStr\n\n## $timeStr\n$cleaned\n"
        } else {
            "$existing\n\n## $timeStr\n$cleaned\n"
        }
        fs.mkdir(DAILY_DIR_PATH, parents = true)
        fs.writeText(relPath, nextContent)
        return relPath
    }

    fun readSnapshot(): AgentMemorySnapshot {
        val user = readUserProfile()
        val memory = readLongTermMemory()
        val logs = listDailyLogs()
        return AgentMemorySnapshot(
            userProfile = user,
            longTermMemory = memory,
            dailyLogs = logs,
            fingerprint = computeFingerprint(user, memory),
        )
    }

    fun coreMemoryFingerprint(): String =
        computeFingerprint(readUserProfile(), readLongTermMemory())

    fun hasAnyMemoryFiles(): Boolean =
        readUserProfile().isNotBlank() || readLongTermMemory().isNotBlank() || listDailyLogs().isNotEmpty()

    private fun readOptionalText(relativePath: String): String {
        val fs = workspaceFsProvider()
        val file = runCatching { fs.resolve(relativePath) }.getOrNull() ?: return ""
        if (!file.isFile) return ""
        return runCatching { fs.readText(relativePath) }.getOrDefault("")
    }

    private fun writeNormalizedText(relativePath: String, content: String, maxChars: Int) {
        val fs = workspaceFsProvider()
        val normalized = content.replace("\r\n", "\n").trim()
        if (normalized.isEmpty()) {
            runCatching { fs.delete(relativePath, recursive = false, force = true) }.getOrNull()
            return
        }
        val capped = if (normalized.length > maxChars) normalized.take(maxChars) else normalized
        fs.mkdir(MEMORY_DIR_PATH, parents = true)
        fs.writeText(relativePath, "$capped\n")
    }

    private fun sanitizeDailyFileName(raw: String): String? {
        val leaf = raw.trim().substringAfterLast('/').substringAfterLast('\\')
        if (leaf.isEmpty() || leaf == "." || leaf == ".." || !leaf.endsWith(".md", ignoreCase = true)) return null
        if (!SAFE_DAILY_NAME_RE.matches(leaf)) return null
        return leaf
    }

    companion object {
        const val MEMORY_DIR_PATH: String = AgentMemoryLimits.MEMORY_DIR_PATH
        const val USER_PROFILE_PATH: String = AgentMemoryLimits.USER_PROFILE_PATH
        const val LONG_TERM_MEMORY_PATH: String = AgentMemoryLimits.LONG_TERM_MEMORY_PATH
        const val DAILY_DIR_PATH: String = AgentMemoryLimits.DAILY_DIR_PATH

        const val MAX_USER_PROFILE_CHARS: Int = AgentMemoryLimits.MAX_USER_PROFILE_CHARS
        const val MAX_LONG_TERM_MEMORY_CHARS: Int = AgentMemoryLimits.MAX_LONG_TERM_MEMORY_CHARS

        private val SAFE_DAILY_NAME_RE = Regex("""^[a-zA-Z0-9._-]+$""")
        private val DATE_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
        private val TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

        fun computeFingerprint(userProfile: String, longTermMemory: String): String {
            val payload = "${userProfile.trim()}\u0000${longTermMemory.trim()}"
            val digest = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray(Charsets.UTF_8))
            val sb = StringBuilder(16)
            for (i in 0 until minOf(8, digest.size)) {
                val b = digest[i].toInt() and 0xFF
                sb.append("0123456789abcdef"[b ushr 4])
                sb.append("0123456789abcdef"[b and 0xF])
            }
            return sb.toString()
        }
    }
}
