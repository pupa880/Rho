package app.rho.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class ToolCategory(
    val label: String,
    val description: String,
) {
    INTERNET(
        label = "联网搜索与网页抓取",
        description = "网络搜索、网页抓取与服务提供商",
    ),
    CONNECTORS(
        label = "连接器",
        description = "通过统一虚拟 CLI 按需访问外部服务（如 B 站）",
    ),
}

@Serializable
enum class BuiltInToolId(
    val apiName: String,
    val label: String,
    val description: String,
    val category: ToolCategory,
) {
    WEB_SEARCH(
        apiName = "web_search",
        label = "网络搜索",
        description = "搜索最新网页信息与来源摘要",
        category = ToolCategory.INTERNET,
    ),
    WEB_FETCH(
        apiName = "web_fetch",
        label = "网页抓取",
        description = "读取指定 URL 的网页正文内容",
        category = ToolCategory.INTERNET,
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
    if (activeProvider == null || !activeProvider.isConfigured) return emptyList()
    return BuiltInToolId.byCategory(category).filter { tool ->
        if (tool !in enabledTools) return@filter false
        when (tool) {
            BuiltInToolId.WEB_SEARCH -> activeProvider.supportsSearch
            BuiltInToolId.WEB_FETCH -> activeProvider.supportsFetch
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
    ToolCategory.CONNECTORS -> "按会话显式启用"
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
            supportsFetch = true,
            hint = "支持搜索与抓取，5 元/千次成功请求，可复用 DeepSeek Key",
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
) {
    val preset: WebProviderPreset
        get() = BuiltInWebProviderPresets.byKind(kind)

    val supportsSearch: Boolean
        get() = preset.supportsSearch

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
        description = "Search the web for up-to-date information, news, documentation, or facts. Returns a list of relevant web pages with titles, URLs, and snippets.",
        parametersJson = """{"type":"object","properties":{"query":{"type":"string","description":"The search query string."},"count":{"type":"integer","description":"Optional number of results to return (1-20)."}},"required":["query"]}""",
    )

    val WEB_FETCH = ToolDefinition(
        name = BuiltInToolId.WEB_FETCH.apiName,
        description = "Fetch and extract the main readable text content (Markdown/plain text) of a specific HTTP/HTTPS web page URL.",
        parametersJson = """{"type":"object","properties":{"url":{"type":"string","description":"The HTTP or HTTPS URL of the page to read."}},"required":["url"]}""",
    )

    fun forEnabledTools(
        enabledTools: Set<BuiltInToolId>,
        activeProvider: WebProviderConfig?,
    ): List<ToolDefinition> {
        if (activeProvider == null || !activeProvider.isConfigured) return emptyList()
        return buildList {
            if (BuiltInToolId.WEB_SEARCH in enabledTools && activeProvider.supportsSearch) {
                add(WEB_SEARCH)
            }
            if (BuiltInToolId.WEB_FETCH in enabledTools && activeProvider.supportsFetch) {
                add(WEB_FETCH)
            }
        }
    }
}
