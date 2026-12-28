package app.rho.core.data

import app.rho.core.model.ConnectorId

/**
 * Abstract secret storage for connector credentials (e.g. cookies).
 * Kept interface-only in `core/data` so Android Keystore remains decoupled from core logic and tests.
 */
interface ConnectorCredentialStore {
    fun getSecret(connectorId: ConnectorId): String?
    fun saveSecret(connectorId: ConnectorId, secret: String)
    fun clearSecret(connectorId: ConnectorId)

    fun getRawSecret(key: String): String? = null
    fun saveRawSecret(key: String, secret: String) {}
    fun clearRawSecret(key: String) {}
}

class InMemoryConnectorCredentialStore : ConnectorCredentialStore {
    private val map = LinkedHashMap<ConnectorId, String>()
    private val rawMap = LinkedHashMap<String, String>()

    override fun getSecret(connectorId: ConnectorId): String? = synchronized(map) {
        map[connectorId]
    }

    override fun saveSecret(connectorId: ConnectorId, secret: String) = synchronized(map) {
        map[connectorId] = secret
    }

    override fun clearSecret(connectorId: ConnectorId) {
        synchronized(map) {
            map.remove(connectorId)
        }
    }

    override fun getRawSecret(key: String): String? = synchronized(rawMap) { rawMap[key] }

    override fun saveRawSecret(key: String, secret: String) = synchronized(rawMap) {
        rawMap[key] = secret
    }

    override fun clearRawSecret(key: String) {
        synchronized(rawMap) { rawMap.remove(key) }
    }
}
