package app.rho.core.protocol.cli

/**
 * Centralized cache policy and canonical-key resolvers for read-only built-in connectors.
 *
 * Every resolver MUST:
 * 1. Return `null` for help invocations, invalid arguments, denied permissions, or missing auth
 *    so the connector's normal `execute()` path produces standard help/error responses.
 * 2. Return `null` for dynamic/random feeds or fast-changing personal state (`bili recommend`,
 *    `bili me history`, `hupu home`).
 * 3. Normalize equivalent arguments (short/long flags, defaults, video/user URLs) into a stable key.
 */
internal object ConnectorCachePolicies {

    internal const val MIN_MS: Long = 60_000L

    fun resolveReadOnly(args: List<String>, context: ConnectorExecutionContext, connector: ReadOnlyConnector): ConnectorCachePolicy? =
        connector.cachePolicy(args, context)

    fun resolveBili(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? =
        BiliCachePolicies.resolve(args, context)

    fun resolveDouban(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? =
        CommunityCachePolicies.resolveDouban(args, context)

    fun resolveHupu(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? =
        CommunityCachePolicies.resolveHupu(args, context)

    fun resolveWeibo(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? =
        CommunityCachePolicies.resolveWeibo(args, context)

    internal fun isHelpToken(token: String): Boolean =
        token == "-h" || token == "--help" || token.equals("help", ignoreCase = true)
}
