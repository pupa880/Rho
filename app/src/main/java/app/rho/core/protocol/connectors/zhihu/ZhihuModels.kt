package app.rho.core.protocol.connectors.zhihu

import java.net.URI
import kotlinx.serialization.Serializable

@Serializable
internal data class ZhihuItem(
    val id: String,
    val type: String,
    val title: String = "",
    val url: String = "",
    val author: String = "",
    val text: String = "",
    val images: List<String> = emptyList(),
    val imageCount: Int = images.size,
    val voteCount: Long = 0,
    val commentCount: Long = 0,
    val answerCount: Long = 0,
    val followerCount: Long = 0,
    val questionId: String = "",
    val createdAt: String = "",
    val updatedAt: String = "",
    val isTruncated: Boolean = false,
    val offset: Int = 0,
    val nextOffset: Int? = null,
    val totalChars: Int = 0,
    val hasMore: Boolean = false,
)

@Serializable
internal data class ZhihuPage(
    val items: List<ZhihuItem>,
    val offset: Int,
    val nextOffset: Int,
    val hasMore: Boolean,
)

internal object ZhihuIdParser {
    private val numeric = Regex("[1-9][0-9]{0,24}")
    private val question = Regex("/(?:question|questions)/(\\d+)(?:/.*)?")
    private val answer = Regex("/(?:question/\\d+/)?answers?/(\\d+)(?:/.*)?")
    private val article = Regex("/(?:p|articles)/(\\d+)(?:/.*)?")
    fun question(raw: String): String? = parse(raw, question)
    fun answer(raw: String): String? = parse(raw, answer)
    fun article(raw: String): String? = parse(raw, article)
    private fun parse(raw: String, pattern: Regex): String? {
        val value = raw.trim()
        if (numeric.matches(value)) return value
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        if (uri.scheme !in setOf("http", "https") || uri.host !in setOf("www.zhihu.com", "zhihu.com", "zhuanlan.zhihu.com")) return null
        return pattern.matchEntire(uri.path)?.groupValues?.get(1)?.takeIf(numeric::matches)
    }
}
