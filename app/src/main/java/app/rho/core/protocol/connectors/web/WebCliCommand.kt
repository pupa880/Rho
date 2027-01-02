package app.rho.core.protocol.connectors.web

import app.rho.core.model.CoreJson
import app.rho.core.model.UsageEvent
import app.rho.core.model.UsageEventKind
import app.rho.core.model.WebImageSearchRegion
import app.rho.core.model.WebProviderConfig
import app.rho.shell.core.CliErrorCode as ShellErrorCode
import app.rho.shell.core.CommandCategory
import app.rho.shell.core.CommandResult
import app.rho.shell.core.CommandSpec
import app.rho.shell.core.commandSpec
import kotlinx.serialization.encodeToString
import java.util.Base64
import app.rho.core.protocol.cli.ParsedCliArgs
import app.rho.core.protocol.cli.isCliHelpInvocation
import app.rho.core.protocol.tools.ImageReader
import app.rho.core.protocol.workspace.WorkspaceFs
import app.rho.core.protocol.tools.ImageCompressor

/**
 * Runtime dependencies and capability flags for the unified `web` CLI command group.
 */
class WebCliRuntime(
    val webToolClient: WebToolClient,
    val activeProvider: WebProviderConfig?,
    val defaultUserAgent: String,
    val searchEnabled: Boolean,
    val fetchEnabled: Boolean,
    val imageSearchEnabled: Boolean,
    val workspaceFs: WorkspaceFs? = null,
    val imageCompressor: ImageCompressor? = null,
    val usageSource: String = UsageEvent.SOURCE_CHAT,
    val onWebUsageRecorded: ((UsageEventKind, WebProviderConfig, String) -> Unit)? = null,
) {
    val effectiveSearch: Boolean
        get() = searchEnabled && activeProvider != null && activeProvider.isConfigured && activeProvider.supportsSearch

    val effectiveFetch: Boolean
        get() = fetchEnabled && activeProvider != null && activeProvider.isConfigured && activeProvider.supportsFetch

    val effectiveImageSearch: Boolean
        get() = imageSearchEnabled && activeProvider != null && activeProvider.isConfigured && activeProvider.supportsImageSearch

    val hasAnyEnabled: Boolean
        get() = effectiveSearch || effectiveFetch || effectiveImageSearch

    fun enabledSubcommands(): List<String> = buildList {
        if (effectiveSearch) add("search")
        if (effectiveFetch) add("fetch")
        if (effectiveImageSearch) add("image")
    }
}

/**
 * Unified `web` CLI command group (`web search`, `web fetch`, `web image`).
 */
internal fun webCliCommand(runtime: WebCliRuntime): CommandSpec = commandSpec(
    name = "web",
    category = CommandCategory.WEB,
    summary = "Web search, webpage text fetch, and image search",
    usage = buildWebTopHelp(runtime),
    handlesOwnHelp = true,
) { ctx ->
    val args = ctx.args
    if (args.isEmpty() || args[0] == "-h" || args[0] == "--help" || args[0].equals("help", ignoreCase = true)) {
        return@commandSpec CommandResult.ok(buildWebTopHelp(runtime) + "\n")
    }
    val sub = args[0].lowercase()
    val subArgs = args.drop(1)
    when (sub) {
        "search" -> execWebSearch(subArgs, runtime)
        "fetch" -> execWebFetch(subArgs, runtime)
        "image" -> execWebImageSearch(subArgs, runtime)
        else -> CommandResult.err(
            "ERR [UNKNOWN_COMMAND]: web: unknown subcommand '$sub'.\n${buildWebTopHelp(runtime)}",
            code = ShellErrorCode.UNKNOWN_COMMAND,
            exitCode = 2,
        )
    }
}

private fun buildWebTopHelp(runtime: WebCliRuntime): String = buildString {
    val providerLabel = runtime.activeProvider?.name ?: "unconfigured"
    appendLine("web — Web search & webpage extraction ($providerLabel)")
    appendLine("Subcommands:")
    if (runtime.effectiveSearch) {
        appendLine("  web search <query> [-n N] [--json]                     Search the web (1-20 results)")
    }
    if (runtime.effectiveFetch) {
        appendLine("  web fetch <url> [--json]                               Fetch readable text of an HTTP(S) URL")
    }
    if (runtime.effectiveImageSearch) {
        val src = if (runtime.workspaceFs != null) "URL, data:image URI, or workspace path" else "URL or data:image URI"
        appendLine("  web image [query] [--image <src>] [--region x1,y1,x2,y2] [-n N] [--json]")
        appendLine("                                                         Search images by text or image ($src)")
    }
    append("Run `web <subcommand> -h` for flags.")
}

private suspend fun execWebSearch(args: List<String>, runtime: WebCliRuntime): CommandResult {
    if (!runtime.effectiveSearch) {
        return CommandResult.err(
            "ERR [PERMISSION_DENIED]: web search is not enabled or no search provider is configured.",
            code = ShellErrorCode.PERMISSION_DENIED,
            exitCode = 1,
        )
    }
    if (isCliHelpInvocation(args)) {
        return CommandResult.ok(
            "Usage: web search <query> [-n|--count N] [--json]\n" +
                "Search the web; returns titles, URLs, and snippets (count: 1-20).\n",
        )
    }
    val parsed = ParsedCliArgs.parse(
        args = args,
        valueFlags = setOf("count"),
        shortAliases = mapOf("n" to "count"),
        booleanFlags = setOf("h", "help", "json"),
    ).getOrElse { return CommandResult.err("ERR [INVALID_ARGS]: web search: ${it.message}") }
    if (parsed.wantsHelp) return execWebSearch(listOf("-h"), runtime)

    val query = parsed.positionals.joinToString(" ").trim()
    if (query.isEmpty()) {
        return CommandResult.err("ERR [INVALID_ARGS]: web search: query cannot be empty.")
    }
    val count = parsed.stringFlag("count")?.let { raw ->
        raw.toIntOrNull()?.coerceIn(1, 20)
            ?: return CommandResult.err("ERR [INVALID_ARGS]: web search: --count expects an integer, got '$raw'")
    }
    val provider = runtime.activeProvider
        ?: return CommandResult.err("ERR [PERMISSION_DENIED]: No web provider is configured.", ShellErrorCode.PERMISSION_DENIED, 1)

    return runtime.webToolClient.search(
        config = provider,
        query = query,
        count = count,
        defaultUserAgent = runtime.defaultUserAgent,
    ).fold(
        onSuccess = { resp ->
            runtime.onWebUsageRecorded?.invoke(UsageEventKind.WEB_SEARCH, provider, runtime.usageSource)
            val body = if (parsed.wantsJson) {
                CoreJson.Default.encodeToString(resp)
            } else {
                WebSearchParsers.formatSearchForModel(resp)
            }
            CommandResult.ok(if (body.endsWith('\n')) body else "$body\n")
        },
        onFailure = { err ->
            CommandResult.err(
                "ERR [SEARCH_FAILED]: ${err.message ?: "Web search failed"}",
                code = ShellErrorCode.NETWORK_ERROR,
                exitCode = 1,
            )
        },
    )
}

private suspend fun execWebFetch(args: List<String>, runtime: WebCliRuntime): CommandResult {
    if (!runtime.effectiveFetch) {
        return CommandResult.err(
            "ERR [PERMISSION_DENIED]: web fetch is not enabled or not supported by the active provider.",
            code = ShellErrorCode.PERMISSION_DENIED,
            exitCode = 1,
        )
    }
    if (isCliHelpInvocation(args)) {
        return CommandResult.ok(
            "Usage: web fetch <url> [--json]\n" +
                "Fetch readable text of an HTTP(S) URL.\n",
        )
    }
    val parsed = ParsedCliArgs.parse(
        args = args,
        valueFlags = emptySet(),
        booleanFlags = setOf("h", "help", "json"),
    ).getOrElse { return CommandResult.err("ERR [INVALID_ARGS]: web fetch: ${it.message}") }
    if (parsed.wantsHelp) return execWebFetch(listOf("-h"), runtime)

    val url = parsed.positionals.firstOrNull()?.trim().orEmpty()
    if (url.isEmpty()) {
        return CommandResult.err("ERR [INVALID_ARGS]: web fetch: URL cannot be empty.")
    }
    val provider = runtime.activeProvider
        ?: return CommandResult.err("ERR [PERMISSION_DENIED]: No web provider is configured.", ShellErrorCode.PERMISSION_DENIED, 1)

    return runtime.webToolClient.fetch(
        config = provider,
        targetUrl = url,
        defaultUserAgent = runtime.defaultUserAgent,
    ).fold(
        onSuccess = { resp ->
            runtime.onWebUsageRecorded?.invoke(UsageEventKind.WEB_FETCH, provider, runtime.usageSource)
            val body = if (parsed.wantsJson) {
                CoreJson.Default.encodeToString(resp)
            } else {
                WebSearchParsers.formatFetchForModel(resp)
            }
            CommandResult.ok(if (body.endsWith('\n')) body else "$body\n")
        },
        onFailure = { err ->
            CommandResult.err(
                "ERR [FETCH_FAILED]: ${err.message ?: "Web fetch failed"}",
                code = ShellErrorCode.NETWORK_ERROR,
                exitCode = 1,
            )
        },
    )
}

private suspend fun execWebImageSearch(args: List<String>, runtime: WebCliRuntime): CommandResult {
    if (!runtime.effectiveImageSearch) {
        return CommandResult.err(
            "ERR [PERMISSION_DENIED]: web image is not enabled or not supported by the active provider.",
            code = ShellErrorCode.PERMISSION_DENIED,
            exitCode = 1,
        )
    }
    if (isCliHelpInvocation(args)) {
        val src = if (runtime.workspaceFs != null) "HTTP(S) URL, data:image URI, or workspace path" else "HTTP(S) URL or data:image URI"
        return CommandResult.ok(
            "Usage: web image [query] [--image <src>] [--region xMin,yMin,xMax,yMax] [-n|--count N] [--json]\n" +
                "Search images by text or by an input image ($src). Region uses [0,1] normalized coordinates.\n",
        )
    }
    val parsed = ParsedCliArgs.parse(
        args = args,
        valueFlags = setOf("image", "image-url", "region", "count"),
        shortAliases = mapOf("i" to "image", "n" to "count", "r" to "region"),
        booleanFlags = setOf("h", "help", "json"),
    ).getOrElse { return CommandResult.err("ERR [INVALID_ARGS]: web image: ${it.message}") }
    if (parsed.wantsHelp) return execWebImageSearch(listOf("-h"), runtime)

    val query = parsed.positionals.joinToString(" ").trim().takeIf { it.isNotEmpty() }
    val rawImage = parsed.stringFlag("image", "image-url")?.trim()?.takeIf { it.isNotEmpty() }
    if (query == null && rawImage == null) {
        return CommandResult.err("ERR [INVALID_ARGS]: web image: provide a query or --image <src>.")
    }
    val count = parsed.stringFlag("count")?.let { raw ->
        raw.toIntOrNull()?.coerceIn(1, 20)
            ?: return CommandResult.err("ERR [INVALID_ARGS]: web image: --count expects an integer, got '$raw'")
    }
    val region = parsed.stringFlag("region")?.let { raw ->
        parseImageRegion(raw).getOrElse {
            return CommandResult.err("ERR [INVALID_ARGS]: web image: ${it.message}")
        }
    }
    val resolvedImage = resolveWebImageSource(rawImage, runtime.workspaceFs, runtime.imageCompressor).getOrElse { err ->
        return CommandResult.err(
            "ERR [IMAGE_SEARCH_FAILED]: ${err.message ?: "Cannot read image source"}",
            code = ShellErrorCode.INVALID_ARGS,
            exitCode = 1,
        )
    }
    val provider = runtime.activeProvider
        ?: return CommandResult.err("ERR [PERMISSION_DENIED]: No web provider is configured.", ShellErrorCode.PERMISSION_DENIED, 1)

    return runtime.webToolClient.imageSearch(
        config = provider,
        query = query,
        imageUrl = resolvedImage,
        region = region,
        count = count,
        defaultUserAgent = runtime.defaultUserAgent,
    ).fold(
        onSuccess = { resp ->
            if (resp.results.isNotEmpty()) {
                runtime.onWebUsageRecorded?.invoke(UsageEventKind.WEB_IMAGE_SEARCH, provider, runtime.usageSource)
            }
            val body = if (parsed.wantsJson) {
                CoreJson.Default.encodeToString(resp)
            } else {
                WebSearchParsers.formatImageSearchForModel(resp)
            }
            CommandResult.ok(if (body.endsWith('\n')) body else "$body\n")
        },
        onFailure = { err ->
            CommandResult.err(
                "ERR [IMAGE_SEARCH_FAILED]: ${err.message ?: "Image search failed"}",
                code = ShellErrorCode.NETWORK_ERROR,
                exitCode = 1,
            )
        },
    )
}

private fun parseImageRegion(raw: String): Result<WebImageSearchRegion> = runCatching {
    val parts = raw.split(',').map { it.trim().toDoubleOrNull() }
    require(parts.size == 4 && parts.all { it != null }) {
        "--region expects 4 comma-separated numbers in [0,1]: xMin,yMin,xMax,yMax"
    }
    WebImageSearchRegion(
        xMin = parts[0]!!,
        yMin = parts[1]!!,
        xMax = parts[2]!!,
        yMax = parts[3]!!,
    )
}

private fun resolveWebImageSource(
    rawSource: String?,
    workspaceFs: WorkspaceFs?,
    imageCompressor: ImageCompressor?,
): Result<String?> = runCatching {
    val trimmed = rawSource?.trim().orEmpty()
    if (trimmed.isEmpty()) return@runCatching null
    if (trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true) ||
        trimmed.startsWith("data:", ignoreCase = true)
    ) {
        return@runCatching trimmed
    }
    val ws = workspaceFs
        ?: throw IllegalArgumentException("Local image path `$trimmed` requires session workspace.")
    val file = ws.resolve(trimmed)
    require(file.isFile) { "Workspace image file not found: $trimmed" }
    val rawBytes = ws.readBytes(trimmed, maxBytes = ImageReader.MAX_RAW_IMAGE_BYTES.toLong())
    val mime = WorkspaceFs.sniffMimeFromBytes(rawBytes, file.name)
    require(mime.startsWith("image/", ignoreCase = true)) { "File `$trimmed` is not a recognized image ($mime)." }
    val compressed = imageCompressor?.compress(
        bytes = rawBytes,
        sourceMimeType = mime,
        maxLongEdgePx = ImageReader.DEFAULT_MAX_LONG_EDGE_PX,
        jpegQuality = ImageReader.DEFAULT_JPEG_QUALITY,
    )
    compressed?.dataUrl ?: "data:$mime;base64,${Base64.getEncoder().encodeToString(rawBytes)}"
}
