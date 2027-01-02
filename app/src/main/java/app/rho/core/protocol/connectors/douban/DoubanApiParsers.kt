package app.rho.core.protocol.connectors.douban

import app.rho.core.model.asArrayOrNull
import app.rho.core.model.asObjectOrNull
import app.rho.core.model.int
import app.rho.core.model.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

internal object DoubanApiParsers {

    fun parseSearchResult(
        root: JsonObject,
        query: String,
        normalizedCat: String,
        start: Int,
        count: Int,
    ): DoubanSearchResult {
        val subjectsObj = root.asObjectOrNull("subjects")
        val rawItems = subjectsObj?.asArrayOrNull("items")
            ?: root.asArrayOrNull("items").orEmpty()
        val items = rawItems.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val target = obj.asObjectOrNull("target") ?: obj
            val fallback = obj.str("target_type")?.takeIf { it.isNotBlank() }
                ?: if (normalizedCat == "book") "book" else "movie"
            parseSubjectSummary(target, fallbackType = fallback)
        }.take(count.coerceIn(1, 50))
        val total = root.int("total") ?: subjectsObj?.int("total") ?: items.size
        return DoubanSearchResult(
            query = query,
            category = normalizedCat,
            start = start.coerceAtLeast(0),
            total = total,
            items = items,
        )
    }

    fun parseSuggestions(root: JsonElement): List<DoubanSuggestion> {
        val arr = when (root) {
            is JsonArray -> root
            is JsonObject -> root.asArrayOrNull("cards")
                ?: root.asArrayOrNull("items")
                ?: root.asArrayOrNull("words")
                ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
        return arr.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val target = obj.asObjectOrNull("target") ?: obj
            val id = target.str("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val title = target.str("title")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            DoubanSuggestion(
                id = id,
                type = target.str("type").orEmpty().ifBlank { "movie" },
                title = title,
                year = target.str("year").orEmpty(),
                subtitle = target.str("card_subtitle").orEmpty().ifBlank { target.str("abstract").orEmpty() },
            )
        }
    }

    fun parseCollectionResult(
        root: JsonObject,
        safeId: String,
        start: Int,
    ): DoubanCollectionResult {
        val colTitle = root.asObjectOrNull("subject_collection")?.str("title").orEmpty()
        val total = root.int("total") ?: 0
        val arr = root.asArrayOrNull("subject_collection_items")
            ?: root.asArrayOrNull("items")
            ?: JsonArray(emptyList())
        val items = arr.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            parseSubjectSummary(obj, fallbackType = if (safeId.startsWith("book")) "book" else "movie")
        }
        return DoubanCollectionResult(
            collectionId = safeId,
            title = colTitle,
            start = start.coerceAtLeast(0),
            total = total,
            items = items,
        )
    }

    fun parseSubjectDetail(
        root: JsonObject,
        safeType: String,
        subjectId: String,
    ): DoubanSubjectDetail {
        val interest = root.asObjectOrNull("interest")
        val myRatingObj = interest?.asObjectOrNull("rating")
        return DoubanSubjectDetail(
            id = root.str("id").orEmpty().ifBlank { subjectId },
            type = root.str("type").orEmpty().ifBlank { safeType },
            title = root.str("title").orEmpty(),
            originalTitle = root.str("original_title").orEmpty(),
            year = root.str("year").orEmpty(),
            pubdate = root.stringList("pubdate"),
            genres = root.stringList("genres"),
            countries = root.stringList("countries"),
            languages = root.stringList("languages"),
            durations = root.stringList("durations"),
            episodesCount = root.str("episodes_count").orEmpty(),
            directors = root.nameList("directors"),
            actors = root.nameList("actors").take(12),
            authors = root.stringList("author").ifEmpty { root.nameList("authors") },
            publishers = root.stringList("press").ifEmpty { root.stringList("publishers") },
            subtitle = root.str("card_subtitle").orEmpty(),
            intro = root.str("intro").orEmpty(),
            rating = parseRating(root.asObjectOrNull("rating"), root.str("null_rating_reason").orEmpty()),
            commentCount = root.int("comment_count") ?: 0,
            reviewCount = root.int("review_count") ?: 0,
            myStatus = interest?.str("status").orEmpty(),
            myRating = myRatingObj?.int("value") ?: interest?.int("rating") ?: 0,
            myComment = interest?.str("comment").orEmpty(),
            url = root.str("url").orEmpty(),
        )
    }

    fun parseRatingDistribution(
        root: JsonObject,
        safeType: String,
        subjectId: String,
    ): DoubanRatingDistribution {
        val stats = root.asArrayOrNull("stats").orEmpty().mapNotNull {
            (it as? JsonPrimitive)?.doubleOrNull
        }
        val ratingObj = root.asObjectOrNull("rating")
        return DoubanRatingDistribution(
            id = subjectId,
            type = safeType,
            value = ratingObj?.doubleValue("value") ?: root.doubleValue("value") ?: 0.0,
            count = ratingObj?.int("count") ?: root.int("count") ?: 0,
            stats = stats,
            wishCount = root.int("wish_count") ?: 0,
            doingCount = root.int("doing_count") ?: 0,
            doneCount = root.int("done_count") ?: 0,
        )
    }

    fun parseCommentList(
        root: JsonObject,
        safeType: String,
        subjectId: String,
        order: String,
        start: Int,
    ): DoubanCommentList {
        val items = root.asArrayOrNull("interests").orEmpty().mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val user = obj.asObjectOrNull("user")
            val commentText = obj.str("comment").orEmpty()
            if (commentText.isBlank()) return@mapNotNull null
            DoubanComment(
                id = obj.str("id").orEmpty(),
                author = user?.str("name").orEmpty().ifBlank { "匿名用户" },
                authorId = user?.str("id").orEmpty(),
                rating = obj.asObjectOrNull("rating")?.int("value") ?: 0,
                voteCount = obj.int("vote_count") ?: 0,
                createTime = obj.str("create_time").orEmpty(),
                ipLocation = obj.str("ip_location").orEmpty(),
                comment = commentText,
            )
        }
        return DoubanCommentList(
            subjectId = subjectId,
            subjectType = safeType,
            orderBy = order,
            start = start.coerceAtLeast(0),
            total = root.int("total") ?: items.size,
            items = items,
        )
    }

    fun parseUserInterestList(
        root: JsonObject,
        userId: String,
        safeType: String,
        normalizedStatus: String?,
        start: Int,
    ): DoubanUserInterestList {
        val items = root.asArrayOrNull("interests").orEmpty().mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val subjectObj = obj.asObjectOrNull("subject") ?: return@mapNotNull null
            val summary = parseSubjectSummary(subjectObj, fallbackType = safeType) ?: return@mapNotNull null
            DoubanUserInterest(
                subject = summary,
                status = obj.str("status").orEmpty(),
                rating = obj.asObjectOrNull("rating")?.int("value") ?: 0,
                createTime = obj.str("create_time").orEmpty(),
                comment = obj.str("comment").orEmpty(),
                tags = obj.stringList("tags"),
            )
        }
        return DoubanUserInterestList(
            userId = userId,
            subjectType = safeType,
            status = normalizedStatus.orEmpty(),
            start = start.coerceAtLeast(0),
            total = root.int("total") ?: items.size,
            items = items,
        )
    }

    fun parseUser(root: JsonObject): DoubanUser = DoubanUser(
        id = root.str("id").orEmpty(),
        uid = root.str("uid").orEmpty(),
        name = root.str("name").orEmpty(),
        locName = root.asObjectOrNull("loc")?.str("name").orEmpty(),
        intro = root.str("intro").orEmpty(),
        regTime = root.str("reg_time").orEmpty(),
        followersCount = root.int("followers_count") ?: 0,
        followingCount = root.int("following_count") ?: 0,
        url = root.str("url").orEmpty(),
    )

    fun parseReviewList(root: JsonObject, scope: String, start: Int): DoubanReviewList {
        val items = root.asArrayOrNull("reviews").orEmpty().mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val title = obj.str("title").orEmpty().trim()
            if (title.isBlank()) return@mapNotNull null
            DoubanReview(
                id = obj.str("id").orEmpty(),
                title = title,
                author = obj.asObjectOrNull("user")?.str("name").orEmpty().ifBlank { "匿名用户" },
                rating = obj.asObjectOrNull("rating")?.int("value") ?: 0,
                usefulCount = obj.int("useful_count") ?: 0,
                commentsCount = obj.int("comments_count") ?: 0,
                createTime = obj.str("create_time").orEmpty(),
                abstractText = obj.str("abstract").orEmpty().trim(),
                subjectTitle = obj.asObjectOrNull("subject")?.str("title").orEmpty(),
                url = obj.str("url").orEmpty(),
            )
        }
        return DoubanReviewList(
            scope = scope,
            start = start.coerceAtLeast(0),
            total = root.int("total") ?: items.size,
            items = items,
        )
    }

    fun parseSubjectSummary(obj: JsonObject, fallbackType: String): DoubanSubjectSummary? {
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val title = obj.str("title")?.takeIf { it.isNotBlank() } ?: return null
        return DoubanSubjectSummary(
            id = id,
            type = obj.str("type").orEmpty().ifBlank { fallbackType },
            title = title,
            year = obj.str("year").orEmpty(),
            subtitle = obj.str("card_subtitle").orEmpty().ifBlank { obj.str("info").orEmpty() },
            rating = parseRating(obj.asObjectOrNull("rating"), obj.str("null_rating_reason").orEmpty()),
            url = obj.str("url").orEmpty(),
        )
    }

    fun parseRating(obj: JsonObject?, nullReason: String): DoubanRating =
        if (obj == null) {
            DoubanRating(nullReason = nullReason)
        } else {
            DoubanRating(
                value = obj.doubleValue("value") ?: 0.0,
                max = obj.doubleValue("max") ?: 10.0,
                count = obj.int("count") ?: 0,
                starCount = obj.doubleValue("star_count") ?: 0.0,
                nullReason = nullReason,
            )
        }

    private fun JsonObject.doubleValue(key: String): Double? =
        (this[key] as? JsonPrimitive)?.doubleOrNull

    private fun JsonObject.stringList(key: String): List<String> =
        asArrayOrNull(key).orEmpty().mapNotNull { elem ->
            (elem as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        }

    private fun JsonObject.nameList(key: String): List<String> =
        asArrayOrNull(key).orEmpty().mapNotNull { elem ->
            when (elem) {
                is JsonObject -> elem.str("name")?.trim()?.takeIf { it.isNotEmpty() }
                is JsonPrimitive -> elem.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                else -> null
            }
        }
}
