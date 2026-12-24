package app.rho.core.protocol

import kotlinx.serialization.Serializable

class WeiboApiException(
    val code: String,
    val httpStatus: Int? = null,
    override val message: String,
) : RuntimeException(message)

@Serializable
data class WeiboHotItem(
    val rank: Int,
    val word: String,
    val note: String = "",
    val topic: String = "",
    val heat: Long = 0L,
    val category: String = "",
    val label: String = "",
)

@Serializable
data class WeiboUser(
    val id: String,
    val screenName: String,
    val description: String = "",
    val followersCount: String = "",
    val followCount: String = "",
    val statusesCount: Int = 0,
    val verified: Boolean = false,
    val verifiedReason: String = "",
    val gender: String = "",
    val profileUrl: String = "",
    val weiboContainerId: String = "",
)

@Serializable
data class WeiboStatus(
    val id: String,
    val bid: String = "",
    val authorId: String = "",
    val authorName: String = "",
    val verifiedReason: String = "",
    val text: String,
    val createdAt: String = "",
    val source: String = "",
    val regionName: String = "",
    val repostsCount: Int = 0,
    val commentsCount: Int = 0,
    val attitudesCount: Int = 0,
    val isLongText: Boolean = false,
    val picCount: Int = 0,
    val picUrls: List<String> = emptyList(),
    val pageTitle: String = "",
    val pageUrl: String = "",
    val retweeted: WeiboStatus? = null,
)

@Serializable
data class WeiboStatusPage(
    val title: String = "",
    val page: Int = 1,
    val nextCursor: String? = null,
    val hasMore: Boolean = false,
    val statuses: List<WeiboStatus>,
    val pagesScanned: Int = 1,
    val scannedCount: Int = statuses.size,
    val hitScanLimit: Boolean = false,
)

@Serializable
data class WeiboUserSearchPage(
    val query: String,
    val page: Int = 1,
    val hasMore: Boolean = false,
    val users: List<WeiboUser>,
)

@Serializable
data class WeiboComment(
    val id: String,
    val authorId: String = "",
    val authorName: String = "",
    val text: String,
    val createdAt: String = "",
    val source: String = "",
    val likeCount: Int = 0,
    val totalReplyCount: Int = 0,
    val replyToAuthor: String = "",
)

@Serializable
data class WeiboCommentPage(
    val targetId: String,
    val totalNumber: Int = 0,
    val maxId: Long = 0L,
    val maxIdType: Int = 0,
    val comments: List<WeiboComment>,
)

internal object WeiboIdParser {
    private val URL_UID_REGEX = Regex("""(?:weibo\.com|m\.weibo\.cn)/(?:u|profile)/(\d+)""", RegexOption.IGNORE_CASE)
    private val URL_DETAIL_REGEX = Regex("""m\.weibo\.cn/(?:detail|status)/([A-Za-z0-9]+)""", RegexOption.IGNORE_CASE)
    private val URL_PC_POST_REGEX = Regex("""weibo\.com/\d+/([A-Za-z0-9]+)""", RegexOption.IGNORE_CASE)
    private val PURE_DIGITS_REGEX = Regex("""^\d{5,20}$""")
    private val PURE_BID_REGEX = Regex("""^[A-Za-z0-9]{6,16}$""")

    /** Extracts a numeric id or alphanumeric bid from a raw id, bid, or Weibo post URL. */
    fun parseStatusRef(raw: String): String? {
        val trimmed = raw.trim().substringBefore('?').substringBefore('#').trimEnd('/')
        if (trimmed.isEmpty()) return null
        URL_DETAIL_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.let { return it }
        URL_PC_POST_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.let { return it }
        if (PURE_DIGITS_REGEX.matches(trimmed) || PURE_BID_REGEX.matches(trimmed)) {
            return trimmed
        }
        return null
    }

    /** Extracts a numeric UID from a raw UID or Weibo profile URL. */
    fun parseUid(raw: String): String? {
        val trimmed = raw.trim().substringBefore('?').substringBefore('#').trimEnd('/')
        if (trimmed.isEmpty()) return null
        URL_UID_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.let { return it }
        if (PURE_DIGITS_REGEX.matches(trimmed)) return trimmed
        return null
    }

    fun isNumericId(ref: String): Boolean = PURE_DIGITS_REGEX.matches(ref)
}
