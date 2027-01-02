package app.rho.core.protocol.connectors.bili

import kotlinx.serialization.Serializable

@Serializable
data class BiliFollowingUser(
    val mid: Long,
    val name: String,
    val url: String,
    val sign: String = "",
    val face: String = "",
    val followedAt: String = "",
    val officialTitle: String = "",
)

@Serializable
data class BiliUserFollowingsResult(
    val mid: Long,
    val page: Int,
    val totalCount: Long,
    val hasMore: Boolean,
    val nextPage: Int?,
    val items: List<BiliFollowingUser>,
)
