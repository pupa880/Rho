package app.rho.core.protocol.connectors.tieba

import java.net.URI
import java.net.URLDecoder
import kotlinx.serialization.Serializable

@Serializable
internal data class TiebaItem(
    val id: String,
    val type: String,
    val title: String = "",
    val url: String = "",
    val forum: String = "",
    val author: String = "",
    val authorId: String = "",
    val text: String = "",
    val images: List<String> = emptyList(),
    val imageCount: Int = images.size,
    val replyCount: Long = 0,
    val likeCount: Long = 0,
    val floor: Long = 0,
    val createdAt: String = "",
    val isPinned: Boolean = false,
    val isTruncated: Boolean = false,
)

@Serializable
internal data class TiebaPage(
    val title: String,
    val targetId: String = "",
    val items: List<TiebaItem>,
    val page: Int,
    val nextPage: Int,
    val hasMore: Boolean,
    val total: Long = 0,
)

internal object TiebaIdParser {
    val numeric = Regex("[1-9][0-9]{0,24}")
    private val thread = Regex("/p/(\\d+)/?")
    fun thread(raw: String): String? {
        if (numeric.matches(raw.trim())) return raw.trim()
        val uri = siteUri(raw) ?: return null
        return thread.matchEntire(uri.path)?.groupValues?.get(1)?.takeIf(numeric::matches)
            ?: query(uri, "kz")?.takeIf(numeric::matches)
    }
    fun forum(raw: String): String? {
        val value = raw.trim()
        if (value.isBlank() || value.length > 100) return null
        if (!value.contains("://")) return value.takeIf { !it.contains('/') && !it.contains('\n') }
        return siteUri(value)?.let { query(it, "kw") }?.takeIf { it.isNotBlank() && it.length <= 100 }
    }
    private fun siteUri(raw: String): URI? = runCatching { URI(raw.trim()) }.getOrNull()?.takeIf {
        it.scheme in setOf("http", "https") && it.host in setOf("tieba.baidu.com", "www.tieba.com", "tieba.com")
    }
    private fun query(uri: URI, name: String): String? = uri.rawQuery?.split('&')?.firstOrNull { it.substringBefore('=') == name }
        ?.substringAfter('=', "")?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
}
