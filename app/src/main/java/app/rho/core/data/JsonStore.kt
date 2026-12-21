package app.rho.core.data

import app.rho.core.model.AppSettings
import app.rho.core.model.Conversation
import app.rho.core.model.ProviderConfig
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Lightweight atomic JSON file store under a single base directory (e.g. `context.filesDir/rho`).
 */
class JsonStore(
    private val baseDir: File,
    private val json: Json = PrettyJson,
) {
    private val providersFile = File(baseDir, "providers.json")
    private val conversationsFile = File(baseDir, "conversations.json")
    private val settingsFile = File(baseDir, "settings.json")

    private val providersLock = Any()
    private val conversationsLock = Any()
    private val settingsLock = Any()

    fun loadProviders(): List<ProviderConfig> = synchronized(providersLock) {
        readJson(providersFile, ListSerializer(ProviderConfig.serializer()), emptyList())
    }

    fun saveProviders(providers: List<ProviderConfig>) = synchronized(providersLock) {
        writeAtomic(providersFile, ListSerializer(ProviderConfig.serializer()), providers)
    }

    fun loadConversations(): List<Conversation> = synchronized(conversationsLock) {
        readJson(conversationsFile, ListSerializer(Conversation.serializer()), emptyList())
    }

    fun saveConversations(conversations: List<Conversation>) = synchronized(conversationsLock) {
        writeAtomic(conversationsFile, ListSerializer(Conversation.serializer()), conversations)
    }

    fun loadSettings(): AppSettings = synchronized(settingsLock) {
        readJson(settingsFile, AppSettings.serializer(), AppSettings())
    }

    fun saveSettings(settings: AppSettings) = synchronized(settingsLock) {
        writeAtomic(settingsFile, AppSettings.serializer(), settings)
    }

    private fun <T> readJson(file: File, serializer: KSerializer<T>, default: T): T {
        if (!file.exists()) return default
        return runCatching {
            json.decodeFromString(serializer, file.readText())
        }.getOrDefault(default)
    }

    private fun <T> writeAtomic(file: File, serializer: KSerializer<T>, value: T) {
        baseDir.mkdirs()
        val tmp = File(baseDir, "${file.name}.tmp")
        val content = json.encodeToString(serializer, value)
        tmp.writeText(content)
        if (!tmp.renameTo(file)) {
            file.writeText(content)
            tmp.delete()
        }
    }

    companion object {
        val PrettyJson = Json {
            ignoreUnknownKeys = true
            isLenient = true
            encodeDefaults = true
            prettyPrint = true
        }
    }
}
