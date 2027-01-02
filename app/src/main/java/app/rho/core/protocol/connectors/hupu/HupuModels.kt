package app.rho.core.protocol.connectors.hupu

import kotlinx.serialization.Serializable

class HupuApiException(
    val code: String,
    val httpStatus: Int? = null,
    override val message: String,
) : RuntimeException(message)

@Serializable
data class HupuHotItem(
    val rank: Int,
    val tagId: Long,
    val tagName: String,
    val heat: Long = 0L,
    val competitionType: String = "",
)

@Serializable
data class HupuPostSummary(
    val tid: String,
    val title: String,
    val url: String = "",
    val label: String = "",
    val author: String = "",
    val lights: Int = 0,
    val recommendNum: Int = 0,
    val replies: Int = 0,
    val time: String = "",
    val snippet: String = "",
)

@Serializable
data class HupuZone(
    val topicId: Int,
    val name: String,
    val count: String = "",
    val categoryName: String = "",
)

@Serializable
data class HupuZonePage(
    val topicId: Int,
    val zoneName: String = "",
    val desc: String = "",
    val followedNum: String = "",
    val threadNum: String = "",
    val sort: String = "reply",
    val page: Int = 1,
    val nextCursor: String? = null,
    val posts: List<HupuPostSummary>,
)

@Serializable
data class HupuTopicPage(
    val tagId: Long,
    val name: String = "",
    val threadNum: Int = 0,
    val followNum: Int = 0,
    val page: Int = 1,
    val hasNext: Boolean = false,
    val posts: List<HupuPostSummary>,
)

@Serializable
data class HupuSearchResult(
    val query: String,
    val page: Int,
    val totalCount: Int = 0,
    val totalPage: Int = 0,
    val hasNext: Boolean = false,
    val posts: List<HupuPostSummary>,
)

@Serializable
data class HupuComment(
    val pid: String,
    val author: String,
    val content: String,
    val lights: Int = 0,
    val replyCount: Int = 0,
    val time: String = "",
    val location: String = "",
    val isLz: Boolean = false,
    val quoteAuthor: String = "",
    val quoteContent: String = "",
)

@Serializable
data class HupuPostDetail(
    val tid: String,
    val title: String,
    val content: String,
    val author: String = "",
    val time: String = "",
    val views: Int = 0,
    val replies: Int = 0,
    val topicName: String = "",
    val location: String = "",
    val lightReplies: List<HupuComment> = emptyList(),
    val initialReplies: List<HupuComment> = emptyList(),
    val hasMoreReplies: Boolean = false,
)

@Serializable
data class HupuReplyPage(
    val tid: String,
    val page: Int,
    val totalPages: Int = 1,
    val totalCount: Int = 0,
    val comments: List<HupuComment>,
)

@Serializable
data class HupuUserInfo(
    val puid: Long = 0L,
    val euid: String = "",
    val nickname: String = "",
    val levelDesc: String = "",
    val followCount: Int = 0,
    val fanCount: Int = 0,
    val threadCount: Int = 0,
    val lightCount: Int = 0,
    val recommendCount: Int = 0,
    val location: String = "",
    val regTime: String = "",
)
