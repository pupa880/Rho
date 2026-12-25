package app.rho.core.protocol

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.TreeMap

sealed interface BiliVideoRef {
    data class Bvid(val bvid: String) : BiliVideoRef
    data class Aid(val aid: Long) : BiliVideoRef
    data class ShortUrl(val url: String) : BiliVideoRef
}

object BiliVideoIdParser {
    private val BVID_RE = Regex("""\b(BV[0-9A-Za-z]{10})\b""", RegexOption.IGNORE_CASE)
    private val AID_RE = Regex("""\bav(\d+)\b""", RegexOption.IGNORE_CASE)
    private val SHORT_URL_RE = Regex("""https?://b23\.tv/[0-9A-Za-z]+""", RegexOption.IGNORE_CASE)
    private val PURE_DIGITS_RE = Regex("""^\d{3,15}$""")

    fun parse(raw: String): BiliVideoRef? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        BVID_RE.find(trimmed)?.groupValues?.get(1)?.let { match ->
            return BiliVideoRef.Bvid("BV" + match.substring(2))
        }
        AID_RE.find(trimmed)?.groupValues?.get(1)?.toLongOrNull()?.let { aid ->
            return BiliVideoRef.Aid(aid)
        }
        SHORT_URL_RE.find(trimmed)?.value?.let { shortUrl ->
            return BiliVideoRef.ShortUrl(shortUrl)
        }
        if (PURE_DIGITS_RE.matches(trimmed)) {
            trimmed.toLongOrNull()?.let { return BiliVideoRef.Aid(it) }
        }
        return null
    }
}

object BiliUserIdParser {
    private val SPACE_URL_RE = Regex("""space\.bilibili\.com/(\d+)""", RegexOption.IGNORE_CASE)
    private val MID_PREFIX_RE = Regex("""^(?:mid|uid)[:=]?(\d+)$""", RegexOption.IGNORE_CASE)
    private val PURE_DIGITS_RE = Regex("""^\d+$""")

    fun parse(raw: String): Long? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        SPACE_URL_RE.find(trimmed)?.groupValues?.get(1)?.toLongOrNull()?.let { return it }
        MID_PREFIX_RE.find(trimmed)?.groupValues?.get(1)?.toLongOrNull()?.let { return it }
        if (PURE_DIGITS_RE.matches(trimmed)) {
            return trimmed.toLongOrNull()
        }
        return null
    }
}

object BiliDynamicIdParser {
    private val DYNAMIC_URL_RE = Regex("""(?:t\.bilibili\.com|bilibili\.com/opus)/(\d+)""", RegexOption.IGNORE_CASE)
    private val ID_PREFIX_RE = Regex("""^(?:dyn|dynamic|id)[:=]?(\d+)$""", RegexOption.IGNORE_CASE)
    private val PURE_DIGITS_RE = Regex("""^\d{5,25}$""")

    fun parse(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        DYNAMIC_URL_RE.find(trimmed)?.groupValues?.get(1)?.let { return it }
        ID_PREFIX_RE.find(trimmed)?.groupValues?.get(1)?.let { return it }
        if (PURE_DIGITS_RE.matches(trimmed)) return trimmed
        return null
    }
}

@Serializable
data class BiliNavInfo(
    val isLogin: Boolean,
    val mid: Long? = null,
    val uname: String? = null,
    val level: Int? = null,
    val money: String? = null,
    val vipLabel: String? = null,
    val imgKey: String? = null,
    val subKey: String? = null,
)

@Serializable
data class BiliSearchVideoItem(
    val bvid: String,
    val aid: Long,
    val title: String,
    val author: String,
    val mid: Long,
    val duration: String,
    val play: Long,
    val danmaku: Long,
    val pubdate: String = "",
    val cover: String = "",
    val description: String = "",
)

@Serializable
data class BiliSearchResult(
    val query: String,
    val page: Int,
    val totalResults: Int,
    val items: List<BiliSearchVideoItem>,
)

@Serializable
data class BiliSearchUserItem(
    val mid: Long,
    val uname: String,
    val sign: String = "",
    val fans: Long = 0L,
    val videos: Int = 0,
    val level: Int = 0,
)

@Serializable
data class BiliSearchUserResult(
    val query: String,
    val page: Int,
    val totalResults: Int,
    val items: List<BiliSearchUserItem>,
)

@Serializable
data class BiliVideoPage(
    val page: Int,
    val cid: Long,
    val partTitle: String,
    val durationSec: Int,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class BiliVideoInfo(
    val bvid: String,
    val aid: Long,
    val title: String,
    val ownerName: String,
    val ownerMid: Long,
    val tname: String = "",
    val pubdate: String = "",
    val durationSec: Int = 0,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val cover: String = "",
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val desc: String = "",
    val view: Long = 0L,
    val like: Long = 0L,
    val coin: Long = 0L,
    val favorite: Long = 0L,
    val danmaku: Long = 0L,
    val reply: Long = 0L,
    val share: Long = 0L,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val isUpowerExclusive: Boolean = false,
    val pages: List<BiliVideoPage> = emptyList(),
)

@Serializable
data class BiliSubtitleLine(
    val sec: Int,
    val text: String,
)

@Serializable
data class BiliSubtitleResult(
    val bvid: String,
    val title: String,
    val part: Int,
    val partTitle: String,
    val lang: String,
    val langDoc: String,
    val availableLangs: List<String>,
    val lines: List<BiliSubtitleLine>,
)

@Serializable
data class BiliSubtitleJsonPage(
    val bvid: String,
    val title: String,
    val part: Int,
    val partTitle: String,
    val lang: String,
    val langDoc: String,
    val availableLangs: List<String>,
    val offset: Int,
    val nextOffset: Int? = null,
    val totalChars: Int,
    val hasMore: Boolean,
    val lines: List<BiliSubtitleLine>,
)

@Serializable
data class BiliCommentItem(
    val rpid: Long,
    val author: String,
    val mid: Long,
    val message: String,
    val like: Long,
    val replyCount: Int,
    val ctime: String = "",
    val topReplies: List<String> = emptyList(),
)

@Serializable
data class BiliCommentResult(
    val bvid: String,
    val title: String,
    val page: Int,
    val totalCount: Int,
    val sort: String,
    val items: List<BiliCommentItem>,
)

@Serializable
data class BiliDynamicCommentResult(
    val dynamicId: String,
    val page: Int,
    val totalCount: Int,
    val sort: String,
    val items: List<BiliCommentItem>,
)

@Serializable
data class BiliDanmakuItem(
    val sec: Int,
    val text: String,
)

@Serializable
data class BiliDanmakuResult(
    val bvid: String,
    val title: String,
    val part: Int,
    val totalCount: Int,
    val items: List<BiliDanmakuItem>,
)

@Serializable
data class BiliUserInfo(
    val mid: Long,
    val name: String,
    val sign: String = "",
    val level: Int = 0,
    val follower: Long = 0L,
    val following: Long = 0L,
    val archiveCount: Int = 0,
    val officialTitle: String = "",
)

@Serializable
data class BiliUserVideoItem(
    val bvid: String,
    val title: String,
    val length: String,
    val play: Long,
    val comment: Long,
    val created: String = "",
    val cover: String = "",
)

@Serializable
data class BiliUserVideosResult(
    val mid: Long,
    val page: Int,
    val totalCount: Int,
    val items: List<BiliUserVideoItem>,
    val keyword: String = "",
)

@Serializable
data class BiliHistoryItem(
    val bvid: String,
    val title: String,
    val author: String,
    val progressSec: Int,
    val durationSec: Int,
    val viewAt: String = "",
)

@Serializable
data class BiliFavoriteFolder(
    val id: Long,
    val title: String,
    val mediaCount: Int,
)

@Serializable
data class BiliFavoriteVideoItem(
    val bvid: String,
    val title: String,
    val upperName: String,
    val durationSec: Int,
    val play: Long,
    val favTime: String = "",
)

@Serializable
data class BiliFavoriteItemsResult(
    val folderTitle: String,
    val folderId: Long,
    val page: Int,
    val totalCount: Int,
    val items: List<BiliFavoriteVideoItem>,
)

@Serializable
data class BiliDynamicImage(
    val url: String,
    val width: Int = 0,
    val height: Int = 0,
)

@Serializable
data class BiliDynamicItem(
    val id: String,
    val type: String,
    val typeLabel: String,
    val authorName: String = "",
    val authorMid: Long = 0L,
    @Transient
    val pubTs: Long = 0L,
    val pubTime: String = "",
    val title: String = "",
    val text: String = "",
    val images: List<BiliDynamicImage> = emptyList(),
    val videoBvid: String = "",
    val videoTitle: String = "",
    val articleTitle: String = "",
    val articleUrl: String = "",
    val forwardCount: Long = 0L,
    val commentCount: Long = 0L,
    val likeCount: Long = 0L,
    val isTop: Boolean = false,
    val origin: BiliDynamicItem? = null,
)

@Serializable
data class BiliDynamicFeedResult(
    val mid: Long,
    val offset: String = "",
    val hasMore: Boolean = false,
    val items: List<BiliDynamicItem> = emptyList(),
    val pagesScanned: Int = 1,
    val scannedCount: Int = items.size,
    val hitScanLimit: Boolean = false,
)

@Serializable
data class BiliFollowingTimelineResult(
    val type: String = "all",
    val offset: String = "",
    val hasMore: Boolean = false,
    val items: List<BiliDynamicItem> = emptyList(),
    val pagesScanned: Int = 1,
    val scannedCount: Int = items.size,
    val hitScanLimit: Boolean = false,
)

class BiliApiException(
    val apiCode: Int?,
    val requiresLoginHint: Boolean = false,
    message: String,
) : Exception(message)

internal object BiliWbiSigner {
    private val WBI_FILTER_CHARS = setOf('!', '\'', '(', ')', '*')
    private val HEX_CHARS = "0123456789abcdef".toCharArray()
    private val MIXIN_KEY_ENC_TAB = intArrayOf(
        46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35,
        27, 43, 5, 49, 33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13,
        37, 48, 7, 16, 24, 55, 40, 61, 26, 17, 0, 1, 60, 51, 30, 4,
        22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11, 36, 20, 34, 44, 52,
    )

    fun extractKey(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return url.substringAfterLast('/').substringBefore('.').takeIf { it.isNotBlank() }
    }

    fun sign(params: Map<String, String>, imgKey: String, subKey: String): String {
        val mixinKey = getMixinKey(imgKey + subKey)
        val wts = (System.currentTimeMillis() / 1000L).toString()
        val sorted = TreeMap<String, String>()
        for ((k, v) in params) {
            sorted[k] = v.filterNot { it in WBI_FILTER_CHARS }
        }
        sorted["wts"] = wts
        val query = buildQueryString(sorted)
        val wRid = md5Hex(query + mixinKey)
        return "$query&w_rid=$wRid"
    }

    fun buildQueryString(params: Map<String, String>): String =
        params.entries.joinToString("&") { (k, v) -> "${urlEncode(k)}=${urlEncode(v)}" }

    private fun getMixinKey(orig: String): String {
        val sb = StringBuilder(32)
        for (idx in MIXIN_KEY_ENC_TAB) {
            if (idx < orig.length) sb.append(orig[idx])
            if (sb.length == 32) break
        }
        return sb.toString()
    }

    fun urlEncode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())
            .replace("+", "%20")
            .replace("%7E", "~")

    private fun md5Hex(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(StandardCharsets.UTF_8))
        return buildString(digest.size * 2) {
            for (b in digest) {
                append(HEX_CHARS[(b.toInt() shr 4) and 0xF])
                append(HEX_CHARS[b.toInt() and 0xF])
            }
        }
    }
}
