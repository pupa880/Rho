package app.rho.core.protocol.connectors.bili

import app.rho.core.model.asArrayOrNull
import app.rho.core.model.asObjectOrNull
import app.rho.core.model.bool
import app.rho.core.model.int
import app.rho.core.model.long
import app.rho.core.model.str
import app.rho.core.protocol.cli.ConnectorTimeFormat
import app.rho.core.protocol.llm.ProtocolJson.cancellableRunCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

internal suspend fun BiliApiClient.searchUsersImpl(
    query: String,
    page: Int,
    limit: Int,
    cookie: String?,
    userAgent: String,
): Result<BiliSearchUserResult> = withContext(Dispatchers.IO) {
    cancellableRunCatching {
        val effectiveCookie = ensureBuvidCookie(cookie, userAgent)
        val params = mapOf(
            "search_type" to "bili_user",
            "keyword" to query,
            "page" to page.coerceAtLeast(1).toString(),
            "page_size" to limit.coerceIn(1, 50).toString(),
            "platform" to "pc",
            "web_location" to "1430654",
        )
        val root = getWbiOrFallback(
            wbiPath = "/x/web-interface/wbi/search/type",
            fallbackPath = "/x/web-interface/search/type",
            params = params,
            cookie = effectiveCookie,
            userAgent = userAgent,
            referer = "https://search.bilibili.com/bili_user?keyword=${BiliWbiSigner.urlEncode(query)}",
            origin = "https://search.bilibili.com",
        )
        ensureOkCode(root, "Failed to search creators")
        val data = root.asObjectOrNull("data")
        ensureNoRiskVoucher(data)
        val total = data?.int("numResults") ?: 0
        val items = data?.asArrayOrNull("result").orEmpty().mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val mid = obj.long("mid") ?: return@mapNotNull null
            BiliSearchUserItem(
                mid = mid,
                uname = BiliApiClient.cleanHtmlText(obj.str("uname").orEmpty()),
                sign = obj.str("usign").orEmpty().trim(),
                fans = obj.long("fans") ?: 0L,
                videos = obj.int("videos") ?: 0,
                level = obj.int("level") ?: 0,
            )
        }.take(limit.coerceIn(1, 50))
        BiliSearchUserResult(query = query, page = page.coerceAtLeast(1), totalResults = total, items = items)
    }
}

internal suspend fun BiliApiClient.getUserInfoImpl(
    rawUser: String,
    cookie: String?,
    userAgent: String,
): Result<BiliUserInfo> = withContext(Dispatchers.IO) {
    cancellableRunCatching {
        val mid = BiliUserIdParser.parse(rawUser)
            ?: throw BiliApiException(null, message = "Unrecognized creator identifier \"$rawUser\". Expected a numeric UID or space.bilibili.com URL.")
        // Prefer public card endpoint (reliable even without login); fall back to WBI space info.
        val cardRoot = cancellableRunCatching {
            getJson(
                url = "https://api.bilibili.com/x/web-interface/card?mid=$mid",
                cookie = cookie,
                userAgent = userAgent,
                referer = "https://space.bilibili.com/$mid",
            )
        }.getOrNull()

        if (cardRoot != null && (cardRoot.int("code") ?: -1) == 0) {
            val data = cardRoot.asObjectOrNull("data")
            val card = data?.asObjectOrNull("card")
            if (card != null) {
                return@cancellableRunCatching BiliUserInfo(
                    mid = mid,
                    name = card.str("name").orEmpty(),
                    sign = card.str("sign").orEmpty().trim(),
                    level = card.asObjectOrNull("level_info")?.int("current_level") ?: 0,
                    follower = data.long("follower") ?: card.long("fans") ?: 0L,
                    following = card.long("attention") ?: 0L,
                    archiveCount = data.int("archive_count") ?: 0,
                    officialTitle = card.asObjectOrNull("Official")?.str("title").orEmpty(),
                )
            }
        }

        val keys = getWbiKeys(cookie, userAgent)
        val signed = BiliWbiSigner.sign(mapOf("mid" to mid.toString()), keys.imgKey, keys.subKey)
        val root = getJson(
            url = "https://api.bilibili.com/x/space/wbi/acc/info?$signed",
            cookie = cookie,
            userAgent = userAgent,
            referer = "https://space.bilibili.com/$mid",
        )
        ensureOkCode(root, "Failed to fetch creator info")
        val d = root.asObjectOrNull("data")
            ?: throw BiliApiException(null, message = "Creator info not found")
        val stat = cancellableRunCatching {
            getJson(
                url = "https://api.bilibili.com/x/relation/stat?vmid=$mid",
                cookie = cookie,
                userAgent = userAgent,
                referer = "https://space.bilibili.com/$mid",
            ).asObjectOrNull("data")
        }.getOrNull()
        BiliUserInfo(
            mid = mid,
            name = d.str("name").orEmpty(),
            sign = d.str("sign").orEmpty().trim(),
            level = d.int("level") ?: 0,
            follower = stat?.long("follower") ?: 0L,
            following = stat?.long("following") ?: 0L,
            officialTitle = d.asObjectOrNull("official")?.str("title").orEmpty(),
        )
    }
}

internal suspend fun BiliApiClient.getUserVideosImpl(
    rawUser: String,
    page: Int,
    limit: Int,
    sort: String,
    cookie: String?,
    userAgent: String,
    keyword: String? = null,
): Result<BiliUserVideosResult> = withContext(Dispatchers.IO) {
    cancellableRunCatching {
        val mid = BiliUserIdParser.parse(rawUser)
            ?: throw BiliApiException(null, message = "Unrecognized creator identifier \"$rawUser\". Expected a numeric UID or space.bilibili.com URL.")
        val effectiveCookie = ensureBuvidCookie(cookie, userAgent)
        val order = when (sort.lowercase()) {
            "click", "play", "views" -> "click"
            "stow", "fav", "favorite" -> "stow"
            else -> "pubdate"
        }
        val cleanedKeyword = keyword?.trim().orEmpty()
        val params = LinkedHashMap<String, String>().apply {
            put("mid", mid.toString())
            put("pn", page.coerceAtLeast(1).toString())
            put("ps", limit.coerceIn(1, 30).toString())
            put("tid", "0")
            if (cleanedKeyword.isNotEmpty()) put("keyword", cleanedKeyword)
            put("order", order)
            put("platform", "web")
            put("web_location", "333.1387")
            put("order_avoided", "true")
            // Anti-risk-control params aligned with PiliPlus's MemberHttp.searchArchive.
            put("dm_img_list", "[]")
            put("dm_img_str", BiliCookieUtils.randomBase64Param(16, 64))
            put("dm_cover_img_str", BiliCookieUtils.randomBase64Param(32, 128))
            put("dm_img_inter", """{"ds":[],"wh":[0,0,0],"of":[0,0,0]}""")
        }
        val keys = getWbiKeys(effectiveCookie, userAgent)
        val signed = BiliWbiSigner.sign(params, keys.imgKey, keys.subKey)
        val root = getJson(
            url = "$apiBaseUrl/x/space/wbi/arc/search?$signed",
            cookie = effectiveCookie,
            userAgent = userAgent,
            referer = "https://space.bilibili.com/$mid",
            origin = "https://space.bilibili.com",
        )
        ensureOkCode(root, if (cleanedKeyword.isNotEmpty()) "Failed to search creator videos" else "Failed to fetch creator videos")
        val data = root.asObjectOrNull("data")
        val total = data?.asObjectOrNull("page")?.int("count") ?: 0
        val vlist = data?.asObjectOrNull("list")?.asArrayOrNull("vlist").orEmpty()
        val items = vlist.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val bvid = obj.str("bvid")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            BiliUserVideoItem(
                bvid = bvid,
                title = obj.str("title").orEmpty(),
                length = obj.str("length").orEmpty(),
                play = obj.long("play") ?: 0L,
                comment = obj.long("comment") ?: 0L,
                created = ConnectorTimeFormat.formatUnixSec(obj.long("created") ?: 0L),
            )
        }
        BiliUserVideosResult(
            mid = mid,
            page = page.coerceAtLeast(1),
            totalCount = total,
            items = items,
            keyword = cleanedKeyword,
        )
    }
}

internal suspend fun BiliApiClient.getHistoryImpl(
    limit: Int,
    cookie: String?,
    userAgent: String,
): Result<List<BiliHistoryItem>> = withContext(Dispatchers.IO) {
    cancellableRunCatching {
        if (cookie.isNullOrBlank()) {
            throw BiliApiException(-101, requiresLoginHint = true, message = "Signing in to Bilibili is required to view watch history.")
        }
        val root = getJson(
            url = "https://api.bilibili.com/x/web-interface/history/cursor?ps=${limit.coerceIn(1, 30)}&type=archive",
            cookie = cookie,
            userAgent = userAgent,
            referer = "https://www.bilibili.com/account/history",
        )
        ensureOkCode(root, "Failed to fetch watch history")
        root.asObjectOrNull("data")?.asArrayOrNull("list").orEmpty().mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val hist = obj.asObjectOrNull("history")
            val bvid = hist?.str("bvid")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            BiliHistoryItem(
                bvid = bvid,
                title = obj.str("title").orEmpty(),
                author = obj.str("author_name").orEmpty(),
                progressSec = obj.int("progress") ?: 0,
                durationSec = obj.int("duration") ?: 0,
                viewAt = ConnectorTimeFormat.formatUnixSec(obj.long("view_at") ?: 0L),
            )
        }
    }
}

internal suspend fun BiliApiClient.getFavoriteFoldersImpl(
    cookie: String?,
    userAgent: String,
): Result<List<BiliFavoriteFolder>> = withContext(Dispatchers.IO) {
    cancellableRunCatching {
        if (cookie.isNullOrBlank()) {
            throw BiliApiException(-101, requiresLoginHint = true, message = "Signing in to Bilibili is required to view favorites.")
        }
        val nav = fetchNavInfo(cookie, userAgent).getOrThrow()
        val mid = nav.mid
            ?: throw BiliApiException(-101, requiresLoginHint = true, message = "Signed-in account not detected; ask the user to sign in again.")
        val root = getJson(
            url = "https://api.bilibili.com/x/v3/fav/folder/created/list-all?up_mid=$mid",
            cookie = cookie,
            userAgent = userAgent,
            referer = "https://space.bilibili.com/$mid/favlist",
        )
        ensureOkCode(root, "Failed to fetch favorite folders")
        root.asObjectOrNull("data")?.asArrayOrNull("list").orEmpty().mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val id = obj.long("id") ?: return@mapNotNull null
            BiliFavoriteFolder(
                id = id,
                title = obj.str("title").orEmpty(),
                mediaCount = obj.int("media_count") ?: 0,
            )
        }
    }
}

internal suspend fun BiliApiClient.getFavoriteItemsImpl(
    folderId: Long,
    page: Int,
    limit: Int,
    cookie: String?,
    userAgent: String,
): Result<BiliFavoriteItemsResult> = withContext(Dispatchers.IO) {
    cancellableRunCatching {
        if (cookie.isNullOrBlank()) {
            throw BiliApiException(-101, requiresLoginHint = true, message = "Signing in to Bilibili is required to view favorite folder items.")
        }
        val root = getJson(
            url = "https://api.bilibili.com/x/v3/fav/resource/list?media_id=$folderId&pn=${page.coerceAtLeast(1)}&ps=${limit.coerceIn(1, 20)}",
            cookie = cookie,
            userAgent = userAgent,
            referer = "https://www.bilibili.com/medialist/detail/ml$folderId",
        )
        ensureOkCode(root, "Failed to fetch favorite folder items")
        val data = root.asObjectOrNull("data")
        val info = data?.asObjectOrNull("info")
        val items = data?.asArrayOrNull("medias").orEmpty().mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val bvid = obj.str("bvid")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            BiliFavoriteVideoItem(
                bvid = bvid,
                title = obj.str("title").orEmpty(),
                upperName = obj.asObjectOrNull("upper")?.str("name").orEmpty(),
                durationSec = obj.int("duration") ?: 0,
                play = obj.asObjectOrNull("cnt_info")?.long("play") ?: 0L,
                favTime = ConnectorTimeFormat.formatUnixSec(obj.long("fav_time") ?: 0L),
            )
        }
        BiliFavoriteItemsResult(
            folderTitle = info?.str("title").orEmpty(),
            folderId = folderId,
            page = page.coerceAtLeast(1),
            totalCount = info?.int("media_count") ?: items.size,
            items = items,
        )
    }
}

internal suspend fun BiliApiClient.getUserDynamicsImpl(
    rawUser: String,
    offset: String,
    limit: Int,
    cookie: String?,
    userAgent: String,
): Result<BiliDynamicFeedResult> = withContext(Dispatchers.IO) {
    cancellableRunCatching {
        val mid = BiliUserIdParser.parse(rawUser)
            ?: throw BiliApiException(null, message = "Unrecognized creator identifier \"$rawUser\". Expected a numeric UID or space.bilibili.com URL.")
        val effectiveCookie = ensureBuvidCookie(cookie, userAgent)
        val params = LinkedHashMap<String, String>().apply {
            put("host_mid", mid.toString())
            put("offset", offset.trim())
            put("timezone_offset", "-480")
            put("features", BiliDynamicParser.DYNAMIC_FEATURES)
        }
        val root = getWbiOrFallback(
            wbiPath = "/x/polymer/web-dynamic/v1/feed/space",
            fallbackPath = "/x/polymer/web-dynamic/v1/feed/space",
            params = params,
            cookie = effectiveCookie,
            userAgent = userAgent,
            referer = "https://space.bilibili.com/$mid/dynamic",
            origin = "https://space.bilibili.com",
        )
        ensureOkCode(root, "Failed to fetch creator dynamics")
        val data = root.asObjectOrNull("data")
        ensureNoRiskVoucher(data)
        val items = data?.asArrayOrNull("items").orEmpty()
            .mapNotNull { elem -> (elem as? JsonObject)?.let(BiliDynamicParser::parseItem) }
            .take(limit.coerceIn(1, 20))
        BiliDynamicFeedResult(
            mid = mid,
            offset = data?.str("offset").orEmpty(),
            hasMore = data?.bool("has_more") == true,
            items = items,
        )
    }
}

internal suspend fun BiliApiClient.getFollowingTimelineImpl(
    type: String,
    offset: String,
    limit: Int,
    cookie: String?,
    userAgent: String,
): Result<BiliFollowingTimelineResult> = withContext(Dispatchers.IO) {
    cancellableRunCatching {
        if (cookie.isNullOrBlank()) {
            throw BiliApiException(-101, requiresLoginHint = true, message = "Signing in to Bilibili is required to view the following timeline.")
        }
        val safeType = when (type.lowercase()) {
            "video", "av" -> "video"
            "pgc", "bangumi" -> "pgc"
            "article" -> "article"
            else -> "all"
        }
        val effectiveCookie = ensureBuvidCookie(cookie, userAgent)
        val params = LinkedHashMap<String, String>().apply {
            put("type", safeType)
            put("offset", offset.trim())
            put("timezone_offset", "-480")
            put("platform", "web")
            put("features", BiliDynamicParser.DYNAMIC_FEATURES)
        }
        val root = getJson(
            url = "$apiBaseUrl/x/polymer/web-dynamic/v1/feed/all?${BiliWbiSigner.buildQueryString(params)}",
            cookie = effectiveCookie,
            userAgent = userAgent,
            referer = "https://t.bilibili.com/",
            origin = "https://t.bilibili.com",
        )
        ensureOkCode(root, "Failed to fetch following timeline")
        val data = root.asObjectOrNull("data")
        ensureNoRiskVoucher(data)
        val items = data?.asArrayOrNull("items").orEmpty()
            .mapNotNull { elem -> (elem as? JsonObject)?.let(BiliDynamicParser::parseItem) }
            .take(limit.coerceIn(1, 20))
        BiliFollowingTimelineResult(
            type = safeType,
            offset = data?.str("offset").orEmpty(),
            hasMore = data?.bool("has_more") == true,
            items = items,
        )
    }
}

internal suspend fun BiliApiClient.getDynamicDetailImpl(
    rawDynamicId: String,
    cookie: String?,
    userAgent: String,
): Result<BiliDynamicItem> = withContext(Dispatchers.IO) {
    cancellableRunCatching {
        val dynId = BiliDynamicIdParser.parse(rawDynamicId)
            ?: throw BiliApiException(null, message = "Unrecognized dynamic identifier \"$rawDynamicId\". Expected a numeric dynamic ID, t.bilibili.com/<id>, or bilibili.com/opus/<id>.")
        val effectiveCookie = ensureBuvidCookie(cookie, userAgent)
        val params = LinkedHashMap<String, String>().apply {
            put("id", dynId)
            put("timezone_offset", "-480")
            put("features", BiliDynamicParser.DYNAMIC_FEATURES)
        }
        val root = getJson(
            url = "$apiBaseUrl/x/polymer/web-dynamic/v1/detail?${BiliWbiSigner.buildQueryString(params)}",
            cookie = effectiveCookie,
            userAgent = userAgent,
            referer = "https://t.bilibili.com/$dynId",
            origin = "https://t.bilibili.com",
        )
        ensureOkCode(root, "Failed to fetch dynamic detail")
        val data = root.asObjectOrNull("data")
        ensureNoRiskVoucher(data)
        val itemObj = data?.asObjectOrNull("item")
            ?: throw BiliApiException(null, message = "Dynamic item not found")
        BiliDynamicParser.parseItem(itemObj)
            ?: throw BiliApiException(null, message = "Failed to parse dynamic detail")
    }
}

internal suspend fun BiliApiClient.getDynamicCommentsImpl(
    rawDynamicId: String,
    sort: String,
    page: Int,
    limit: Int,
    cookie: String?,
    userAgent: String,
    full: Boolean = false,
): Result<BiliDynamicCommentResult> = withContext(Dispatchers.IO) {
    cancellableRunCatching {
        val dynId = BiliDynamicIdParser.parse(rawDynamicId)
            ?: throw BiliApiException(null, message = "Unrecognized dynamic identifier \"$rawDynamicId\". Expected a numeric dynamic ID, t.bilibili.com/<id>, or bilibili.com/opus/<id>.")
        val effectiveCookie = ensureBuvidCookie(cookie, userAgent)
        val detailParams = LinkedHashMap<String, String>().apply {
            put("id", dynId)
            put("timezone_offset", "-480")
            put("features", BiliDynamicParser.DYNAMIC_FEATURES)
        }
        val detailRoot = getJson(
            url = "$apiBaseUrl/x/polymer/web-dynamic/v1/detail?${BiliWbiSigner.buildQueryString(detailParams)}",
            cookie = effectiveCookie,
            userAgent = userAgent,
            referer = "https://t.bilibili.com/$dynId",
            origin = "https://t.bilibili.com",
        )
        ensureOkCode(detailRoot, "Failed to fetch dynamic detail")
        val detailData = detailRoot.asObjectOrNull("data")
        ensureNoRiskVoucher(detailData)
        val basic = detailData?.asObjectOrNull("item")?.asObjectOrNull("basic")
        val commentType = basic?.int("comment_type")?.takeIf { it > 0 } ?: 17
        val commentOid = basic?.str("comment_id_str")?.trim()?.takeIf { it.isNotEmpty() } ?: dynId
        val sortCode = when (sort.lowercase()) {
            "new", "time", "latest" -> 0
            else -> 2
        }
        val root = getJson(
            url = "$apiBaseUrl/x/v2/reply?type=$commentType&oid=$commentOid&sort=$sortCode&pn=${page.coerceAtLeast(1)}&ps=${limit.coerceIn(1, 20)}",
            cookie = effectiveCookie,
            userAgent = userAgent,
            referer = "https://t.bilibili.com/$dynId",
        )
        ensureOkCode(root, "Failed to fetch dynamic comments")
        val data = root.asObjectOrNull("data")
        val totalCount = data?.asObjectOrNull("page")?.int("count") ?: 0
        BiliDynamicCommentResult(
            dynamicId = dynId,
            page = page.coerceAtLeast(1),
            totalCount = totalCount,
            sort = if (sortCode == 0) "new" else "hot",
            items = parseCommentItems(data?.asArrayOrNull("replies"), full = full),
        )
    }
}
