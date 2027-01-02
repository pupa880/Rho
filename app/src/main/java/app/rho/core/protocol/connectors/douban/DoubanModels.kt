package app.rho.core.protocol.connectors.douban

import app.rho.core.model.CoreJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

/**
 * Typed error raised by [DoubanApiClient].
 */
class DoubanApiException(
    val code: String,
    val httpStatus: Int? = null,
    override val message: String,
) : RuntimeException(message)

/**
 * Persisted Douban session bundle stored encrypted via `ConnectorCredentialStore`.
 * Supports WebView Cookie (`dbcl2`/`ck`) and remains backward-compatible with legacy Frodo tokens.
 * Never logged or exposed to the LLM.
 */
@Serializable
data class DoubanCredential(
    val cookie: String = "",
    val accessToken: String = "",
    val refreshToken: String? = null,
    val userId: String? = null,
    val userName: String? = null,
) {
    val effectiveCookie: String?
        get() = cookie.trim().takeIf { it.isNotEmpty() }

    val effectiveAccessToken: String?
        get() = accessToken.trim().takeIf { it.isNotEmpty() }

    val hasAuth: Boolean
        get() = effectiveCookie != null || effectiveAccessToken != null

    fun encode(): String = CoreJson.Default.encodeToString(this)

    companion object {
        fun looksLikeWebCookie(raw: String): Boolean {
            val t = raw.trim()
            return t.contains("dbcl2=") || t.contains("ck=") || (t.contains('=') && t.contains(';'))
        }

        fun decode(raw: String?): DoubanCredential? {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return null
            if (trimmed.startsWith("{")) {
                val parsed = runCatching {
                    CoreJson.Default.decodeFromString<DoubanCredential>(trimmed)
                }.getOrNull()
                if (parsed != null && parsed.hasAuth) {
                    return parsed.copy(
                        cookie = parsed.cookie.trim(),
                        accessToken = parsed.accessToken.trim(),
                        refreshToken = parsed.refreshToken?.trim()?.takeIf { it.isNotEmpty() },
                    )
                }
            }
            if (looksLikeWebCookie(trimmed)) {
                return DoubanCredential(cookie = trimmed)
            }
            val cleaned = trimmed.removePrefix("Bearer ").removePrefix("bearer ").trim()
            if (cleaned.isEmpty() || cleaned.any { it.isWhitespace() }) return null
            return DoubanCredential(accessToken = cleaned)
        }
    }
}

@Serializable
data class DoubanRating(
    val value: Double = 0.0,
    val max: Double = 10.0,
    val count: Int = 0,
    val starCount: Double = 0.0,
    val nullReason: String = "",
)

@Serializable
data class DoubanSubjectSummary(
    val id: String,
    val type: String,
    val title: String,
    val year: String = "",
    val subtitle: String = "",
    val rating: DoubanRating = DoubanRating(),
    val url: String = "",
)

@Serializable
data class DoubanSearchResult(
    val query: String,
    val category: String,
    val start: Int,
    val total: Int,
    val items: List<DoubanSubjectSummary>,
)

@Serializable
data class DoubanSuggestion(
    val id: String,
    val type: String,
    val title: String,
    val year: String = "",
    val subtitle: String = "",
)

@Serializable
data class DoubanSubjectDetail(
    val id: String,
    val type: String,
    val title: String,
    val originalTitle: String = "",
    val year: String = "",
    val pubdate: List<String> = emptyList(),
    val genres: List<String> = emptyList(),
    val countries: List<String> = emptyList(),
    val languages: List<String> = emptyList(),
    val durations: List<String> = emptyList(),
    val episodesCount: String = "",
    val directors: List<String> = emptyList(),
    val actors: List<String> = emptyList(),
    val authors: List<String> = emptyList(),
    val publishers: List<String> = emptyList(),
    val subtitle: String = "",
    val intro: String = "",
    val rating: DoubanRating = DoubanRating(),
    val commentCount: Int = 0,
    val reviewCount: Int = 0,
    val myStatus: String = "",
    val myRating: Int = 0,
    val myComment: String = "",
    val url: String = "",
)

@Serializable
data class DoubanRatingDistribution(
    val id: String,
    val type: String,
    val value: Double = 0.0,
    val count: Int = 0,
    val stats: List<Double> = emptyList(),
    val wishCount: Int = 0,
    val doingCount: Int = 0,
    val doneCount: Int = 0,
)

@Serializable
data class DoubanComment(
    val id: String,
    val author: String,
    val authorId: String = "",
    val rating: Int = 0,
    val voteCount: Int = 0,
    val createTime: String = "",
    val ipLocation: String = "",
    val comment: String,
)

@Serializable
data class DoubanCommentList(
    val subjectId: String,
    val subjectType: String,
    val orderBy: String,
    val start: Int,
    val total: Int,
    val items: List<DoubanComment>,
)

@Serializable
data class DoubanReview(
    val id: String,
    val title: String,
    val author: String,
    val rating: Int = 0,
    val usefulCount: Int = 0,
    val commentsCount: Int = 0,
    val createTime: String = "",
    val abstractText: String = "",
    val subjectTitle: String = "",
    val url: String = "",
)

@Serializable
data class DoubanReviewList(
    val scope: String,
    val start: Int,
    val total: Int,
    val items: List<DoubanReview>,
)

@Serializable
data class DoubanCollectionResult(
    val collectionId: String,
    val title: String = "",
    val start: Int,
    val total: Int,
    val items: List<DoubanSubjectSummary>,
)

@Serializable
data class DoubanUser(
    val id: String,
    val uid: String = "",
    val name: String,
    val locName: String = "",
    val intro: String = "",
    val regTime: String = "",
    val followersCount: Int = 0,
    val followingCount: Int = 0,
    val url: String = "",
)

@Serializable
data class DoubanUserInterest(
    val subject: DoubanSubjectSummary,
    val status: String = "",
    val rating: Int = 0,
    val createTime: String = "",
    val comment: String = "",
    val tags: List<String> = emptyList(),
)

@Serializable
data class DoubanUserInterestList(
    val userId: String,
    val subjectType: String,
    val status: String = "",
    val start: Int,
    val total: Int,
    val items: List<DoubanUserInterest>,
)
