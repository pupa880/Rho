package app.rho.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class ToolCategory(
    val label: String,
    val description: String,
) {
    WORKSPACE(
        label = "会话工作区",
        description = "每个会话独立的本地沙箱目录，支持文件读写、管道处理与附件按需读取",
    ),
    INTERNET(
        label = "联网搜索与网页抓取",
        description = "网络搜索、网页抓取与服务提供商",
    ),
    NETWORK(
        label = "网络请求",
        description = "通过虚拟 curl 直连 HTTP/HTTPS（支持 llms.txt、Markdown 与 JSON API）",
    ),
    CONNECTORS(
        label = "连接器",
        description = "通过统一虚拟 CLI 按需访问外部服务（如 B 站、豆瓣、虎扑、MCP）",
    ),
    VISION(
        label = "读取图片",
        description = "下载并压缩网络或 Base64 图片交给视觉模型查看（仅支持视觉的模型生效）",
    ),
    SCRIPTING(
        label = "脚本执行",
        description = "在 QuickJS 沙箱中运行脚本，批量编排连接器与联网工具",
    ),
}

@Serializable
enum class BuiltInToolId(
    val apiName: String,
    val label: String,
    val description: String,
    val category: ToolCategory,
) {
    WORKSPACE(
        apiName = "workspace",
        label = "会话工作区",
        description = "在当前会话沙箱目录中浏览、读写、检索与转换文件",
        category = ToolCategory.WORKSPACE,
    ),
    WEB_SEARCH(
        apiName = "web_search",
        label = "网络搜索",
        description = "搜索最新网页信息与来源摘要",
        category = ToolCategory.INTERNET,
    ),
    WEB_IMAGE_SEARCH(
        apiName = "web_image_search",
        label = "图片搜索",
        description = "以文搜图或以图搜图，返回匹配图片链接与来源摘要",
        category = ToolCategory.INTERNET,
    ),
    WEB_FETCH(
        apiName = "web_fetch",
        label = "网页抓取",
        description = "读取指定 URL 的网页正文内容",
        category = ToolCategory.INTERNET,
    ),
    CURL(
        apiName = "curl",
        label = "网络请求 (curl)",
        description = "以受限 curl 语法直连 HTTP/HTTPS，免费获取 llms.txt、Markdown 或 API",
        category = ToolCategory.NETWORK,
    ),
    READ_IMAGE(
        apiName = "read_image",
        label = "读取图片",
        description = "通过 URL 或 data URL 读取图片并交给视觉模型查看",
        category = ToolCategory.VISION,
    ),
    RUN_JS(
        apiName = "run_js",
        label = "脚本执行 (QuickJS)",
        description = "运行沙箱 JavaScript，批量调用连接器与联网工具并本地过滤",
        category = ToolCategory.SCRIPTING,
    );

    companion object {
        fun fromApiName(name: String?): BuiltInToolId? =
            entries.firstOrNull { it.apiName.equals(name?.trim(), ignoreCase = true) }

        fun byCategory(category: ToolCategory): List<BuiltInToolId> =
            entries.filter { it.category == category }
    }
}

/**
 * Computes which enabled tools in [category] are actually usable given [activeProvider].
 */
fun effectiveEnabledToolsInCategory(
    category: ToolCategory,
    enabledTools: Set<BuiltInToolId>,
    activeProvider: WebProviderConfig?,
): List<BuiltInToolId> {
    if (category == ToolCategory.WORKSPACE || category == ToolCategory.SCRIPTING || category == ToolCategory.NETWORK || category == ToolCategory.VISION) {
        return BuiltInToolId.byCategory(category).filter { it in enabledTools }
    }
    if (activeProvider == null || !activeProvider.isConfigured) return emptyList()
    return BuiltInToolId.byCategory(category).filter { tool ->
        if (tool !in enabledTools) return@filter false
        when (tool) {
            BuiltInToolId.WEB_SEARCH -> activeProvider.supportsSearch
            BuiltInToolId.WEB_IMAGE_SEARCH -> activeProvider.supportsImageSearch
            BuiltInToolId.WEB_FETCH -> activeProvider.supportsFetch
            BuiltInToolId.WORKSPACE, BuiltInToolId.CURL, BuiltInToolId.READ_IMAGE, BuiltInToolId.RUN_JS -> true
        }
    }
}

/**
 * One-line summary displayed on Level-1 tool category rows in the quick sheet & settings.
 */
fun formatToolCategorySummary(
    category: ToolCategory,
    enabledTools: Set<BuiltInToolId>,
    activeProvider: WebProviderConfig?,
    hasAnyConfiguredProvider: Boolean,
): String = when (category) {
    ToolCategory.WORKSPACE -> if (BuiltInToolId.WORKSPACE in enabledTools) {
        "已启用 · 沙箱文件读写与附件按需读取"
    } else {
        "未启用 · 开启后支持本地沙箱文件与 PDF 解析"
    }
    ToolCategory.INTERNET -> when {
        !hasAnyConfiguredProvider -> "未配置提供商"
        activeProvider == null -> "未选择提供商"
        else -> {
            val activeTools = effectiveEnabledToolsInCategory(category, enabledTools, activeProvider)
            if (activeTools.isEmpty()) {
                "未启用（${activeProvider.name}）"
            } else {
                "已启用：${activeTools.joinToString(" · ") { it.label }}（${activeProvider.name}）"
            }
        }
    }
    ToolCategory.NETWORK -> if (BuiltInToolId.CURL in enabledTools) {
        "已启用 · 直连 llms.txt / Markdown / API"
    } else {
        "未启用 · 支持受限 curl 语法直连 HTTP"
    }
    ToolCategory.CONNECTORS -> "按会话显式启用"
    ToolCategory.VISION -> if (BuiltInToolId.READ_IMAGE in enabledTools) {
        "已启用 · 仅视觉模型生效"
    } else {
        "未启用 · 支持 URL 与 data URL"
    }
    ToolCategory.SCRIPTING -> if (BuiltInToolId.RUN_JS in enabledTools) {
        "已启用 · 可桥接 CLI 与联网工具"
    } else {
        "未启用 · 支持批量检索与本地过滤"
    }
}

/**
 * User-configurable resource and safety limits for the QuickJS scripting sandbox (`run_js`).
 */
@Serializable
data class QuickJsConfig(
    /** Default execution timeout in seconds when the LLM omits `timeout_seconds`. */
    val defaultTimeoutSeconds: Int = DEFAULT_TIMEOUT_SECONDS,
    /** Upper bound for per-call `timeout_seconds` passed by the LLM. */
    val maxTimeoutSeconds: Int = DEFAULT_MAX_TIMEOUT_SECONDS,
    /** Maximum number of bridged external calls (`cli` / `web_search` / `web_fetch`) per script run. */
    val maxExternalCalls: Int = DEFAULT_MAX_EXTERNAL_CALLS,
    /** Optional minimum interval in milliseconds between consecutive bridged external calls (0 = no throttle). */
    val callIntervalMs: Int = DEFAULT_CALL_INTERVAL_MS,
    /** QuickJS runtime memory limit in MB. */
    val memoryLimitMb: Int = DEFAULT_MEMORY_LIMIT_MB,
    /** Maximum combined output size (console logs + return value) in KB. */
    val maxOutputKb: Int = DEFAULT_MAX_OUTPUT_KB,
) {
    fun normalized(): QuickJsConfig {
        val safeMaxTimeout = maxTimeoutSeconds.coerceIn(MIN_TIMEOUT_SECONDS, HARD_MAX_TIMEOUT_SECONDS)
        val safeDefaultTimeout = defaultTimeoutSeconds.coerceIn(MIN_TIMEOUT_SECONDS, safeMaxTimeout)
        return copy(
            defaultTimeoutSeconds = safeDefaultTimeout,
            maxTimeoutSeconds = safeMaxTimeout,
            maxExternalCalls = maxExternalCalls.coerceIn(1, 1000),
            callIntervalMs = callIntervalMs.coerceIn(0, 10_000),
            memoryLimitMb = memoryLimitMb.coerceIn(16, 512),
            maxOutputKb = maxOutputKb.coerceIn(4, 256),
        )
    }

    companion object {
        const val MIN_TIMEOUT_SECONDS: Int = 5
        const val HARD_MAX_TIMEOUT_SECONDS: Int = 600
        const val DEFAULT_TIMEOUT_SECONDS: Int = 90
        const val DEFAULT_MAX_TIMEOUT_SECONDS: Int = 300
        const val DEFAULT_MAX_EXTERNAL_CALLS: Int = 150
        const val DEFAULT_CALL_INTERVAL_MS: Int = 0
        const val DEFAULT_MEMORY_LIMIT_MB: Int = 128
        const val DEFAULT_MAX_OUTPUT_KB: Int = 32
    }
}

/**
 * User-configurable permission and safety limits for the virtual `curl` network request tool.
 */
@Serializable
data class CurlConfig(
    /** When false, only read-only methods (GET, HEAD) are allowed. */
    val allowWriteMethods: Boolean = false,
    /** When false, blocks loopback, private LAN, link-local, and multicast destinations. */
    val allowPrivateNetwork: Boolean = false,
    /** Default request timeout in seconds when `-m` / `--max-time` is omitted. */
    val defaultTimeoutSeconds: Int = DEFAULT_TIMEOUT_SECONDS,
    /** Upper bound for per-call `-m` / `--max-time`. */
    val maxTimeoutSeconds: Int = DEFAULT_MAX_TIMEOUT_SECONDS,
    /** Maximum response body size read and returned in KB. */
    val maxResponseKb: Int = DEFAULT_MAX_RESPONSE_KB,
    /** Maximum number of redirect hops allowed when `-L` / `--location` is passed. */
    val maxRedirects: Int = DEFAULT_MAX_REDIRECTS,
    /** Injects the app's default Firefox User-Agent unless overridden by `-A` or `-H User-Agent`. */
    val useDefaultUserAgent: Boolean = true,
) {
    fun normalized(): CurlConfig {
        val safeMaxTimeout = maxTimeoutSeconds.coerceIn(MIN_TIMEOUT_SECONDS, HARD_MAX_TIMEOUT_SECONDS)
        val safeDefaultTimeout = defaultTimeoutSeconds.coerceIn(MIN_TIMEOUT_SECONDS, safeMaxTimeout)
        return copy(
            defaultTimeoutSeconds = safeDefaultTimeout,
            maxTimeoutSeconds = safeMaxTimeout,
            maxResponseKb = maxResponseKb.coerceIn(4, 256),
            maxRedirects = maxRedirects.coerceIn(0, 20),
        )
    }

    companion object {
        const val MIN_TIMEOUT_SECONDS: Int = 3
        const val HARD_MAX_TIMEOUT_SECONDS: Int = 120
        const val DEFAULT_TIMEOUT_SECONDS: Int = 20
        const val DEFAULT_MAX_TIMEOUT_SECONDS: Int = 60
        const val DEFAULT_MAX_RESPONSE_KB: Int = 32
        const val DEFAULT_MAX_REDIRECTS: Int = 10
    }
}

/**
 * User-configurable storage quotas for each conversation's sandboxed workspace.
 */
@Serializable
data class WorkspaceConfig(
    /** Maximum size of a single file written into a workspace (in MB). */
    val maxSingleFileMb: Int = DEFAULT_MAX_SINGLE_FILE_MB,
    /** Maximum aggregate size of all files in a single conversation workspace (in MB). */
    val maxTotalMb: Int = DEFAULT_MAX_TOTAL_MB,
    /** Maximum number of files allowed in a single conversation workspace. */
    val maxFileCount: Int = DEFAULT_MAX_FILE_COUNT,
) {
    val maxSingleWriteBytes: Long
        get() = normalized().maxSingleFileMb.toLong() * BYTES_PER_MB

    val maxTotalBytes: Long
        get() = normalized().maxTotalMb.toLong() * BYTES_PER_MB

    fun normalized(): WorkspaceConfig {
        val safeSingle = maxSingleFileMb.coerceIn(MIN_SINGLE_FILE_MB, MAX_SINGLE_FILE_MB)
        val safeTotal = maxTotalMb.coerceIn(maxOf(MIN_TOTAL_MB, safeSingle), MAX_TOTAL_MB)
        val safeCount = maxFileCount.coerceIn(MIN_FILE_COUNT, MAX_FILE_COUNT)
        return copy(
            maxSingleFileMb = safeSingle,
            maxTotalMb = safeTotal,
            maxFileCount = safeCount,
        )
    }

    companion object {
        const val BYTES_PER_MB: Long = 1024L * 1024L
        const val MIN_SINGLE_FILE_MB: Int = 1
        const val MAX_SINGLE_FILE_MB: Int = 512
        const val DEFAULT_MAX_SINGLE_FILE_MB: Int = 50
        const val MIN_TOTAL_MB: Int = 10
        const val MAX_TOTAL_MB: Int = 2048
        const val DEFAULT_MAX_TOTAL_MB: Int = 200
        const val MIN_FILE_COUNT: Int = 10
        const val MAX_FILE_COUNT: Int = 5000
        const val DEFAULT_MAX_FILE_COUNT: Int = 500
    }
}

@Serializable
enum class WebProviderKind {
    DEEPSEEK,
    BOCHA,
    ZHIPU,
    TAVILY,
    EXA,
    FIRECRAWL,
}

data class WebProviderPreset(
    val kind: WebProviderKind,
    val name: String,
    val baseUrl: String,
    val supportsSearch: Boolean = true,
    val supportsImageSearch: Boolean = false,
    val supportsFetch: Boolean = true,
    val hint: String = "",
    val brandHint: String = "",
    val llmMatchKeywords: List<String> = emptyList(),
) {
    val defaultId: String
        get() = kind.name.lowercase()

    fun toDefaultConfig(): WebProviderConfig = WebProviderConfig(
        id = defaultId,
        kind = kind,
        name = name,
        baseUrl = baseUrl,
    )
}

object BuiltInWebProviderPresets {
    val ALL: List<WebProviderPreset> = listOf(
        WebProviderPreset(
            kind = WebProviderKind.DEEPSEEK,
            name = "DeepSeek",
            baseUrl = "https://api.deepseek.com",
            supportsSearch = true,
            supportsImageSearch = true,
            supportsFetch = true,
            hint = "支持搜索、搜图与抓取，5 元/千次成功请求，可复用 DeepSeek Key",
            brandHint = "deepseek",
            llmMatchKeywords = listOf("deepseek", "api.deepseek.com"),
        ),
        WebProviderPreset(
            kind = WebProviderKind.BOCHA,
            name = "博查 (Bocha)",
            baseUrl = "https://api.bochaai.com/v1",
            supportsSearch = true,
            supportsFetch = false,
            hint = "国内中文搜索优化，仅支持网页搜索（无独立抓取接口）",
            brandHint = "bocha",
            llmMatchKeywords = listOf("bocha", "博查"),
        ),
        WebProviderPreset(
            kind = WebProviderKind.ZHIPU,
            name = "智谱 Web Search",
            baseUrl = "https://open.bigmodel.cn/api/paas/v4",
            supportsSearch = true,
            supportsFetch = true,
            hint = "支持搜索与网页阅读，国内直连，可复用智谱 Key",
            brandHint = "zhipu",
            llmMatchKeywords = listOf("zhipu", "bigmodel", "智谱", "glm"),
        ),
        WebProviderPreset(
            kind = WebProviderKind.TAVILY,
            name = "Tavily",
            baseUrl = "https://api.tavily.com",
            supportsSearch = true,
            supportsFetch = true,
            hint = "AI Agent 常用，支持搜索与提取，每月 1,000 次免费（免绑卡）",
            brandHint = "tavily",
            llmMatchKeywords = listOf("tavily"),
        ),
        WebProviderPreset(
            kind = WebProviderKind.EXA,
            name = "Exa",
            baseUrl = "https://api.exa.ai",
            supportsSearch = true,
            supportsFetch = true,
            hint = "语义/神经搜索 + 正文读取，每月 $10 免费额度（免绑卡）",
            brandHint = "exa",
            llmMatchKeywords = listOf("exa"),
        ),
        WebProviderPreset(
            kind = WebProviderKind.FIRECRAWL,
            name = "Firecrawl",
            baseUrl = "https://api.firecrawl.dev/v2",
            supportsSearch = true,
            supportsFetch = true,
            hint = "搜索 + Markdown 网页抓取（v2 API）",
            brandHint = "firecrawl",
            llmMatchKeywords = listOf("firecrawl"),
        ),
    )

    fun byKind(kind: WebProviderKind): WebProviderPreset =
        ALL.first { it.kind == kind }

    val ZHIPU_ENGINES: List<Pair<String, String>> = listOf(
        "search_std" to "基础版 (search_std)",
        "search_pro" to "高阶版 (search_pro)",
        "search_pro_sogou" to "搜狗 (search_pro_sogou)",
        "search_pro_quark" to "夸克 (search_pro_quark)",
    )
}

@Serializable
data class WebProviderConfig(
    val id: String,
    val kind: WebProviderKind,
    val name: String,
    val baseUrl: String,
    val apiKey: String = "",
    val customHeaders: Map<String, String> = emptyMap(),
    val useDefaultUserAgent: Boolean = true,
    val searchCount: Int = 5,
    /** When true, requests full/extended page content during search where supported. */
    val includeContent: Boolean = false,
    /** Only used by Zhipu web_search. */
    val zhipuSearchEngine: String = "search_std",
    /** Optional user-configured or preset pricing override (per 1k requests). */
    val pricing: WebProviderPricing? = null,
) {
    val preset: WebProviderPreset
        get() = BuiltInWebProviderPresets.byKind(kind)

    val supportsSearch: Boolean
        get() = preset.supportsSearch

    val supportsImageSearch: Boolean
        get() = preset.supportsImageSearch

    val supportsFetch: Boolean
        get() = preset.supportsFetch

    val isConfigured: Boolean
        get() = apiKey.isNotBlank() && baseUrl.isNotBlank()
}

/**
 * Finds an LLM provider whose API key can be reused for the given web provider preset.
 */
fun findMatchingLlmProviderForWebPreset(
    preset: WebProviderPreset,
    llmProviders: List<ProviderConfig>,
): ProviderConfig? {
    if (preset.llmMatchKeywords.isEmpty()) return null
    return llmProviders.firstOrNull { p ->
        if (p.apiKey.isBlank()) return@firstOrNull false
        val haystack = "${p.name} ${p.baseUrl}".lowercase()
        preset.llmMatchKeywords.any { kw -> haystack.contains(kw.lowercase()) }
    }
}

@Serializable
data class WebSearchResultItem(
    val title: String,
    val url: String,
    val snippet: String = "",
    val content: String = "",
    val publishedAt: String? = null,
    val siteName: String? = null,
)

@Serializable
data class WebSearchResponse(
    val query: String,
    val results: List<WebSearchResultItem>,
    val providerName: String,
)

@Serializable
data class WebImageSearchRegion(
    val xMin: Double = 0.0,
    val yMin: Double = 0.0,
    val xMax: Double = 1.0,
    val yMax: Double = 1.0,
)

@Serializable
data class WebImageSearchResultItem(
    val title: String,
    val pageUrl: String,
    val imageUrl: String = "",
    val thumbnailUrl: String = "",
    val originUrl: String = "",
    val imageAlt: String = "",
    val snippet: String = "",
    val publishedAt: String? = null,
    val siteName: String? = null,
)

@Serializable
data class WebImageSearchResponse(
    val mode: String,
    val query: String = "",
    val results: List<WebImageSearchResultItem>,
    val providerName: String,
)

@Serializable
data class WebFetchResponse(
    val url: String,
    val title: String = "",
    val content: String,
    val providerName: String,
)

data class ToolDefinition(
    val name: String,
    val description: String,
    val parametersJson: String,
)

object BuiltInToolDefinitions {
    val WEB_SEARCH = ToolDefinition(
        name = BuiltInToolId.WEB_SEARCH.apiName,
        description = "Search the web; returns titles, URLs, snippets.",
        parametersJson = """{"type":"object","properties":{"query":{"type":"string"},"count":{"type":"integer","description":"1-20"}},"required":["query"]}""",
    )

    val WEB_IMAGE_SEARCH = webImageSearch(workspaceEnabled = false)

    fun webImageSearch(workspaceEnabled: Boolean = false): ToolDefinition {
        val sourceHint = if (workspaceEnabled) {
            "HTTP(S) URL, data:image URI, or workspace relative path"
        } else {
            "HTTP(S) URL or data:image base64 URI"
        }
        return ToolDefinition(
            name = BuiltInToolId.WEB_IMAGE_SEARCH.apiName,
            description = "Search images by text or by an input image ($sourceHint). Omit image_url for text-to-image; pass image_url for image-to-image (with optional [0,1] region crop).",
            parametersJson = """{"type":"object","properties":{"query":{"type":"string","description":"Search query (required without image_url; optional helper text for image-to-image)"},"image_url":{"type":"string","description":"Optional $sourceHint for image-to-image"},"region":{"type":"object","description":"Optional [0,1] crop region for image-to-image","properties":{"x_min":{"type":"number"},"y_min":{"type":"number"},"x_max":{"type":"number"},"y_max":{"type":"number"}}},"count":{"type":"integer","description":"1-20"}}}""",
        )
    }

    val WEB_FETCH = ToolDefinition(
        name = BuiltInToolId.WEB_FETCH.apiName,
        description = "Fetch readable text of an HTTP(S) URL.",
        parametersJson = """{"type":"object","properties":{"url":{"type":"string"}},"required":["url"]}""",
    )

    val READ_IMAGE = readImage(workspaceEnabled = false)

    fun readImage(workspaceEnabled: Boolean = false): ToolDefinition {
        val desc = if (workspaceEnabled) {
            "Inspect an image from an HTTP(S) URL, small data:image URI, or workspace file path."
        } else {
            "Fetch and inspect an image via HTTP(S) URL or small data:image URI."
        }
        return ToolDefinition(
            name = BuiltInToolId.READ_IMAGE.apiName,
            description = desc,
            parametersJson = """{"type":"object","properties":{"url":{"type":"string"},"referer":{"type":"string","description":"Optional Referer"},"detail":{"type":"string","enum":["auto","low","high"]}},"required":["url"]}""",
        )
    }

    fun curl(config: CurlConfig = CurlConfig(), workspaceEnabled: Boolean = false): ToolDefinition {
        val norm = config.normalized()
        val methods = if (norm.allowWriteMethods) "GET/HEAD/POST/PUT/PATCH/DELETE/OPTIONS" else "GET/HEAD only"
        val net = if (norm.allowPrivateNetwork) "private/local allowed" else "private/local blocked"
        val ioNote = if (workspaceEnabled) {
            "no shell/pipes; supports workspace -o <path>, -d/--data-binary @<path>, -F key=@<path>"
        } else {
            "no shell/file I/O/pipes"
        }
        return ToolDefinition(
            name = BuiltInToolId.CURL.apiName,
            description = "Virtual curl HTTP/HTTPS request ($ioNote). Pass -L for redirects (max ${norm.maxRedirects}). Methods: $methods; $net; timeout ${norm.defaultTimeoutSeconds}s (max ${norm.maxTimeoutSeconds}s); cap ${norm.maxResponseKb} KB.",
            parametersJson = """{"type":"object","properties":{"command":{"type":"string","description":"curl args (leading `curl` optional), e.g. `-sL https://example.com/llms.txt`."}},"required":["command"]}""",
        )
    }

    fun runJs(
        config: QuickJsConfig = QuickJsConfig(),
        enabledConnectors: Set<ConnectorId> = emptySet(),
        webSearchEnabled: Boolean = false,
        webImageSearchEnabled: Boolean = false,
        webFetchEnabled: Boolean = false,
        curlEnabled: Boolean = false,
        workspaceEnabled: Boolean = false,
    ): ToolDefinition {
        val norm = config.normalized()
        val bridgedApiLines = buildList {
            if (workspaceEnabled) {
                add("- `await fs_read(path, {offset?,limit?,encoding?})` / `await fs_write(path, content, {append?,encoding?})` / `await fs_list(dir?)` / `await fs_stat(path)` / `await fs_mkdir(path)` / `await fs_rm(path, {recursive?,force?})`")
            }
            if (workspaceEnabled || enabledConnectors.isNotEmpty()) {
                val cliTargets = buildList {
                    if (workspaceEnabled) add("workspace")
                    enabledConnectors.sortedBy { it.ordinal }.forEach { add("`${it.commandName}`") }
                }.joinToString(", ")
                add("- `await cli(command)` -> `{ok,output,errorCode}` ($cliTargets)")
            }
            if (curlEnabled) {
                add("- `await curl(command)` -> `{ok,output,statusCode,finalUrl,contentType,truncated,errorCode}`")
            }
            if (webSearchEnabled) {
                add("- `await web_search(query, count?)` -> `{ok,data:{query,results:[{title,url,snippet,content,publishedAt,siteName}]},error}`")
            }
            if (webImageSearchEnabled) {
                add("- `await web_image_search(query, options?)` -> `{ok,data:{mode,query,results:[{title,pageUrl,imageUrl,thumbnailUrl,originUrl,imageAlt,snippet,publishedAt,siteName}]},error}`")
            }
            if (webFetchEnabled) {
                add("- `await web_fetch(url)` -> `{ok,data:{url,title,content},error}`")
            }
        }
        val hasBridgedApis = bridgedApiLines.isNotEmpty()
        val intervalNote = if (norm.callIntervalMs > 0) ", >=${norm.callIntervalMs}ms" else ""
        val externalLimitNote = if (hasBridgedApis) "max ${norm.maxExternalCalls} external calls$intervalNote; " else ""
        val description = buildString {
            append("Run ES2020+ JS in QuickJS sandbox (top-level await). Output via console.log() or return.")
            if (hasBridgedApis) {
                appendLine()
                appendLine("Bridged APIs (concurrent via Promise.all; errors -> `{ok:false,...}`):")
                bridgedApiLines.forEach { appendLine(it) }
            } else {
                append(' ')
            }
            append("Limits: ${externalLimitNote}mem ${norm.memoryLimitMb} MB; out ${norm.maxOutputKb} KB.")
        }
        return ToolDefinition(
            name = BuiltInToolId.RUN_JS.apiName,
            description = description,
            parametersJson = """{"type":"object","properties":{"code":{"type":"string"},"timeout_seconds":{"type":"integer","description":"${QuickJsConfig.MIN_TIMEOUT_SECONDS}-${norm.maxTimeoutSeconds}s, default ${norm.defaultTimeoutSeconds}s"}},"required":["code"]}""",
        )
    }

    fun forEnabledTools(
        enabledTools: Set<BuiltInToolId>,
        activeProvider: WebProviderConfig?,
        quickJsConfig: QuickJsConfig = QuickJsConfig(),
        curlConfig: CurlConfig = CurlConfig(),
        enabledConnectors: Set<ConnectorId> = emptySet(),
        supportsVision: Boolean = false,
    ): List<ToolDefinition> = buildList {
        val workspaceEnabled = BuiltInToolId.WORKSPACE in enabledTools
        val searchEnabled = activeProvider != null && activeProvider.isConfigured &&
            BuiltInToolId.WEB_SEARCH in enabledTools && activeProvider.supportsSearch
        val imageSearchEnabled = activeProvider != null && activeProvider.isConfigured &&
            BuiltInToolId.WEB_IMAGE_SEARCH in enabledTools && activeProvider.supportsImageSearch
        val fetchEnabled = activeProvider != null && activeProvider.isConfigured &&
            BuiltInToolId.WEB_FETCH in enabledTools && activeProvider.supportsFetch
        val curlEnabled = BuiltInToolId.CURL in enabledTools
        if (searchEnabled) {
            add(WEB_SEARCH)
        }
        if (imageSearchEnabled) {
            add(webImageSearch(workspaceEnabled))
        }
        if (fetchEnabled) {
            add(WEB_FETCH)
        }
        if (curlEnabled) {
            add(curl(curlConfig, workspaceEnabled))
        }
        if (supportsVision && BuiltInToolId.READ_IMAGE in enabledTools) {
            add(readImage(workspaceEnabled))
        }
        if (BuiltInToolId.RUN_JS in enabledTools) {
            add(
                runJs(
                    config = quickJsConfig,
                    enabledConnectors = enabledConnectors,
                    webSearchEnabled = searchEnabled,
                    webImageSearchEnabled = imageSearchEnabled,
                    webFetchEnabled = fetchEnabled,
                    curlEnabled = curlEnabled,
                    workspaceEnabled = workspaceEnabled,
                )
            )
        }
    }
}
