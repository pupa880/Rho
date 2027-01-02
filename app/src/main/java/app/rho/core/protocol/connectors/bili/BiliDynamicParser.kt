package app.rho.core.protocol.connectors.bili

import app.rho.core.model.CoreJson
import app.rho.core.model.asArrayOrNull
import app.rho.core.model.asObjectOrNull
import app.rho.core.model.int
import app.rho.core.model.long
import app.rho.core.model.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import app.rho.core.protocol.cli.ConnectorTimeFormat

internal object BiliDynamicParser {

    const val DYNAMIC_FEATURES = "itemOpusStyle,listOnlyfans,opusBigCard,onlyfansVote"

    fun parseItem(obj: JsonObject, includeOrigin: Boolean = true): BiliDynamicItem? {
        val id = obj.str("id_str")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val type = obj.str("type").orEmpty()
        val modules = obj.asObjectOrNull("modules")
        val author = modules?.asObjectOrNull("module_author")
        val dynamic = modules?.asObjectOrNull("module_dynamic")
        val stat = modules?.asObjectOrNull("module_stat")
        val major = dynamic?.asObjectOrNull("major")
        val majorType = major?.str("type").orEmpty()

        var title = ""
        var text = dynamic?.asObjectOrNull("desc")?.str("text")?.trim().orEmpty()
        val images = ArrayList<BiliDynamicImage>()
        var videoBvid = ""
        var videoTitle = ""
        var articleTitle = ""
        var articleUrl = ""

        when (majorType) {
            "MAJOR_TYPE_OPUS" -> {
                val opus = major?.asObjectOrNull("opus")
                title = opus?.str("title")?.trim().orEmpty()
                if (text.isEmpty()) {
                    text = opus?.asObjectOrNull("summary")?.str("text")?.trim().orEmpty()
                }
                parseImageArray(opus?.asArrayOrNull("pics"), urlKey = "url", target = images)
            }

            "MAJOR_TYPE_DRAW" -> {
                val draw = major?.asObjectOrNull("draw")
                parseImageArray(draw?.asArrayOrNull("items"), urlKey = "src", target = images)
            }

            "MAJOR_TYPE_ARCHIVE" -> {
                val archive = major?.asObjectOrNull("archive")
                videoBvid = archive?.str("bvid")?.trim().orEmpty()
                videoTitle = archive?.str("title")?.trim().orEmpty()
                if (text.isEmpty()) {
                    text = archive?.str("desc")?.trim().orEmpty()
                }
                normalizeHttpsUrl(archive?.str("cover"))?.let { coverUrl ->
                    images.add(BiliDynamicImage(url = coverUrl))
                }
            }

            "MAJOR_TYPE_ARTICLE" -> {
                val article = major?.asObjectOrNull("article")
                articleTitle = article?.str("title")?.trim().orEmpty()
                articleUrl = normalizeHttpsUrl(article?.str("jump_url")).orEmpty()
                if (text.isEmpty()) {
                    text = article?.str("desc")?.trim().orEmpty()
                }
                article?.asArrayOrNull("covers").orEmpty().forEach { elem ->
                    val raw = elem.toString().trim().trim('"')
                    normalizeHttpsUrl(raw)?.let { coverUrl ->
                        images.add(BiliDynamicImage(url = coverUrl))
                    }
                }
            }

            "MAJOR_TYPE_COMMON" -> {
                val common = major?.asObjectOrNull("common")
                title = common?.str("title")?.trim().orEmpty()
                articleUrl = normalizeHttpsUrl(common?.str("jump_url")).orEmpty()
                if (text.isEmpty()) {
                    text = common?.str("desc")?.trim().orEmpty()
                }
                normalizeHttpsUrl(common?.str("cover"))?.let { coverUrl ->
                    images.add(BiliDynamicImage(url = coverUrl))
                }
            }

            "MAJOR_TYPE_PGC" -> {
                val pgc = major?.asObjectOrNull("pgc")
                title = pgc?.str("title")?.trim().orEmpty()
                articleUrl = normalizeHttpsUrl(pgc?.str("jump_url")).orEmpty()
                normalizeHttpsUrl(pgc?.str("cover"))?.let { coverUrl ->
                    images.add(BiliDynamicImage(url = coverUrl))
                }
            }

            "MAJOR_TYPE_LIVE_RCMD" -> {
                val rawContent = major?.asObjectOrNull("live_rcmd")?.str("content")
                val liveInfo = rawContent?.let { CoreJson.parseObjectOrNull(it) }?.asObjectOrNull("live_play_info")
                title = liveInfo?.str("title")?.trim().orEmpty()
                articleUrl = normalizeHttpsUrl(liveInfo?.str("link")).orEmpty()
                normalizeHttpsUrl(liveInfo?.str("cover"))?.let { coverUrl ->
                    images.add(BiliDynamicImage(url = coverUrl))
                }
            }

            "MAJOR_TYPE_LIVE" -> {
                val live = major?.asObjectOrNull("live")
                title = live?.str("title")?.trim().orEmpty()
                articleUrl = normalizeHttpsUrl(live?.str("jump_url")).orEmpty()
                if (text.isEmpty()) {
                    text = listOfNotNull(
                        live?.str("desc_first")?.trim()?.takeIf { it.isNotEmpty() },
                        live?.str("desc_second")?.trim()?.takeIf { it.isNotEmpty() },
                    ).joinToString(" · ")
                }
                normalizeHttpsUrl(live?.str("cover"))?.let { coverUrl ->
                    images.add(BiliDynamicImage(url = coverUrl))
                }
            }
        }

        val origin = if (includeOrigin) {
            obj.asObjectOrNull("orig")?.let { origObj ->
                parseItem(origObj, includeOrigin = false)
            }
        } else {
            null
        }

        val isTop = modules?.asObjectOrNull("module_tag")?.str("text")?.contains("置顶") == true

        val pubTs = author?.long("pub_ts") ?: 0L
        val pubTime = ConnectorTimeFormat.formatUnixSec(pubTs).ifBlank {
            author?.str("pub_time").orEmpty()
        }

        return BiliDynamicItem(
            id = id,
            type = type,
            typeLabel = dynamicTypeLabel(type),
            authorName = author?.str("name").orEmpty(),
            authorMid = author?.long("mid") ?: 0L,
            pubTs = pubTs,
            pubTime = pubTime,
            title = title,
            text = text,
            images = images,
            videoBvid = videoBvid,
            videoTitle = videoTitle,
            articleTitle = articleTitle,
            articleUrl = articleUrl,
            forwardCount = stat?.asObjectOrNull("forward")?.long("count") ?: 0L,
            commentCount = stat?.asObjectOrNull("comment")?.long("count") ?: 0L,
            likeCount = stat?.asObjectOrNull("like")?.long("count") ?: 0L,
            isTop = isTop,
            origin = origin,
        )
    }

    private fun parseImageArray(
        array: JsonArray?,
        urlKey: String,
        target: MutableList<BiliDynamicImage>,
    ) {
        array.orEmpty().forEach { elem ->
            val obj = elem as? JsonObject ?: return@forEach
            val url = normalizeHttpsUrl(obj.str(urlKey)) ?: return@forEach
            target.add(
                BiliDynamicImage(
                    url = url,
                    width = obj.int("width") ?: 0,
                    height = obj.int("height") ?: 0,
                )
            )
        }
    }

    internal fun normalizeHttpsUrl(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return when {
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.startsWith("http://", ignoreCase = true) -> "https://" + trimmed.substring(7)
            trimmed.startsWith("//") -> "https:$trimmed"
            else -> null
        }
    }

    private fun dynamicTypeLabel(type: String): String = when (type) {
        "DYNAMIC_TYPE_WORD" -> "文字"
        "DYNAMIC_TYPE_DRAW" -> "图文"
        "DYNAMIC_TYPE_AV" -> "视频"
        "DYNAMIC_TYPE_FORWARD" -> "转发"
        "DYNAMIC_TYPE_ARTICLE" -> "专栏"
        "DYNAMIC_TYPE_PGC", "DYNAMIC_TYPE_PGC_UNION" -> "番剧"
        "DYNAMIC_TYPE_LIVE_RCMD", "DYNAMIC_TYPE_LIVE" -> "直播"
        "DYNAMIC_TYPE_COMMON_SQUARE" -> "卡片"
        "DYNAMIC_TYPE_MUSIC" -> "音频"
        else -> "动态"
    }
}
