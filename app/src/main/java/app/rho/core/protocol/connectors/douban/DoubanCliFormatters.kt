package app.rho.core.protocol.connectors.douban

import java.util.Locale

internal object DoubanCliFormatters {

    fun formatSearchOutput(res: DoubanSearchResult): String {
        if (res.items.isEmpty()) return "未找到与「${res.query}」相关的${categoryLabel(res.category)}。"
        return buildString {
            appendLine("豆瓣搜索「${res.query}」（${categoryLabel(res.category)} · 起始 ${res.start}，共约 ${res.total} 条，显示 ${res.items.size} 条）：")
            res.items.forEachIndexed { idx, item ->
                val ratingStr = formatRatingShort(item.rating)
                val sub = item.subtitle.takeIf { it.isNotBlank() }?.let { " | $it" }.orEmpty()
                appendLine("${idx + 1}. [${item.type}:${item.id}] ${item.title} ($ratingStr)$sub")
            }
            append("提示：详情 -> douban info <type> <id>；短评 -> douban comments <type> <id>；翻页 -> --start ${res.start + res.items.size}")
        }
    }

    fun formatSuggestionsOutput(query: String, items: List<DoubanSuggestion>): String {
        if (items.isEmpty()) return "未找到「$query」的搜索建议。"
        return buildString {
            appendLine("「$query」搜索建议（${items.size} 条）：")
            items.forEachIndexed { idx, it ->
                val extra = listOf(it.year, it.subtitle).filter { s -> s.isNotBlank() }.joinToString(" · ")
                appendLine("${idx + 1}. [${it.type}:${it.id}] ${it.title}${if (extra.isNotBlank()) " | $extra" else ""}")
            }
        }
    }

    fun formatCollectionOutput(res: DoubanCollectionResult): String {
        if (res.items.isEmpty()) return "榜单「${res.collectionId}」暂无条目。"
        val headerTitle = res.title.ifBlank { res.collectionId }
        return buildString {
            appendLine("豆瓣榜单「$headerTitle」（${res.collectionId} · 起始 ${res.start}，共 ${res.total} 条）：")
            res.items.forEachIndexed { idx, item ->
                val ratingStr = formatRatingShort(item.rating)
                val sub = item.subtitle.takeIf { it.isNotBlank() }?.let { " | $it" }.orEmpty()
                appendLine("${res.start + idx + 1}. [${item.type}:${item.id}] ${item.title} ($ratingStr)$sub")
            }
            append("提示：详情 -> douban info <type> <id>；翻页 -> douban chart ${res.collectionId} --start ${res.start + res.items.size}")
        }
    }

    fun formatSubjectDetail(d: DoubanSubjectDetail): String = buildString {
        appendLine("标题：${d.title}${if (d.originalTitle.isNotBlank() && d.originalTitle != d.title) " (${d.originalTitle})" else ""}")
        appendLine("标识：${d.type}:${d.id}")
        appendLine("评分：${formatRatingShort(d.rating)}")
        if (d.year.isNotBlank()) appendLine("年份：${d.year}")
        if (d.genres.isNotEmpty()) appendLine("类型：${d.genres.joinToString(" / ")}")
        if (d.countries.isNotEmpty()) appendLine("地区：${d.countries.joinToString(" / ")}")
        if (d.directors.isNotEmpty()) appendLine("导演：${d.directors.joinToString(" / ")}")
        if (d.actors.isNotEmpty()) appendLine("主演：${d.actors.joinToString(" / ")}")
        if (d.authors.isNotEmpty()) appendLine("作者：${d.authors.joinToString(" / ")}")
        if (d.publishers.isNotEmpty()) appendLine("出版：${d.publishers.joinToString(" / ")}")
        if (d.durations.isNotEmpty()) appendLine("片长：${d.durations.joinToString(" / ")}")
        if (d.episodesCount.isNotBlank()) appendLine("集数：${d.episodesCount}")
        if (d.myStatus.isNotBlank()) {
            val myScore = if (d.myRating > 0) " · ${d.myRating}星" else ""
            appendLine("我的标记：${statusLabel(d.myStatus)}$myScore${if (d.myComment.isNotBlank()) " · ${d.myComment}" else ""}")
        }
        appendLine("互动：${d.commentCount} 短评 · ${d.reviewCount} 长评")
        if (d.intro.isNotBlank()) {
            val preview = if (d.intro.length > 800) d.intro.take(800) + "…" else d.intro
            appendLine("简介：$preview")
        }
        append("提示：短评 -> douban comments ${d.type} ${d.id}；长评 -> douban reviews ${d.type} ${d.id}；评分分布 -> douban rating ${d.type} ${d.id}")
    }

    fun formatRatingDistribution(r: DoubanRatingDistribution): String = buildString {
        appendLine("评分分布 [${r.type}:${r.id}]：${String.format(Locale.US, "%.1f", r.value)} / 10（${r.count} 人评价）")
        if (r.stats.size == 5) {
            appendLine("星级占比：")
            r.stats.forEachIndexed { idx, ratio ->
                val stars = 5 - idx
                appendLine("  ${stars}星：${String.format(Locale.US, "%.1f%%", ratio * 100.0)}")
            }
        }
        if (r.wishCount > 0 || r.doingCount > 0 || r.doneCount > 0) {
            append("标记统计：想看/读 ${r.wishCount} · 在看/读 ${r.doingCount} · 看/读过 ${r.doneCount}")
        }
    }

    fun formatComments(res: DoubanCommentList): String {
        if (res.items.isEmpty()) return "条目 [${res.subjectType}:${res.subjectId}] 暂无短评。"
        return buildString {
            val sortName = if (res.orderBy == "latest") "最新" else "热门"
            appendLine("短评 [${res.subjectType}:${res.subjectId}]（$sortName · 起始 ${res.start}，共 ${res.total} 条）：")
            res.items.forEachIndexed { idx, c ->
                val stars = if (c.rating > 0) "${c.rating}★ " else ""
                val loc = if (c.ipLocation.isNotBlank()) " [${c.ipLocation}]" else ""
                val text = c.comment.replace('\n', ' ').take(240)
                appendLine("${idx + 1}. ${c.author}$loc (${stars}有用${c.voteCount})：$text")
            }
            append("提示：翻页 -> douban comments ${res.subjectType} ${res.subjectId} --sort ${res.orderBy} --start ${res.start + res.items.size}")
        }
    }

    fun formatReviews(res: DoubanReviewList): String {
        if (res.items.isEmpty()) return "暂无长评（${res.scope}）。"
        return buildString {
            appendLine("长评（${res.scope} · 起始 ${res.start}，共 ${res.total} 篇）：")
            res.items.forEachIndexed { idx, r ->
                val stars = if (r.rating > 0) "${r.rating}★ " else ""
                val subject = if (r.subjectTitle.isNotBlank()) "《${r.subjectTitle}》 " else ""
                appendLine("${idx + 1}. $subject${r.title} | ${r.author} (${stars}有用${r.usefulCount} · ${r.commentsCount}回复)")
                if (r.abstractText.isNotBlank()) {
                    appendLine("   ${r.abstractText.replace('\n', ' ').take(180)}")
                }
            }
        }
    }

    fun formatUser(u: DoubanUser): String = buildString {
        appendLine("用户：${u.name}${if (u.uid.isNotBlank()) " (@${u.uid})" else ""} [id:${u.id}]")
        if (u.locName.isNotBlank()) appendLine("常居：${u.locName}")
        if (u.regTime.isNotBlank()) appendLine("加入：${u.regTime}")
        appendLine("社交：${u.followersCount} 关注者 · 正在关注 ${u.followingCount}")
        if (u.intro.isNotBlank()) appendLine("简介：${u.intro.take(300)}")
        if (u.id.isNotBlank()) {
            append("提示：标记 -> douban user interests ${u.id} --type movie；长评 -> douban user reviews ${u.id}")
        }
    }

    fun formatUserInterests(res: DoubanUserInterestList): String {
        if (res.items.isEmpty()) return "用户 ${res.userId} 暂无公开${res.subjectType}标记。"
        return buildString {
            val statusTxt = if (res.status.isNotBlank()) " · ${statusLabel(res.status)}" else ""
            appendLine("用户 ${res.userId} 的标记（${res.subjectType}$statusTxt · 共 ${res.total} 条）：")
            res.items.forEachIndexed { idx, it ->
                val stars = if (it.rating > 0) "${it.rating}★ " else ""
                val st = if (it.status.isNotBlank()) "[${statusLabel(it.status)}] " else ""
                val cmt = if (it.comment.isNotBlank()) " — ${it.comment.replace('\n', ' ').take(120)}" else ""
                appendLine("${idx + 1}. $st[${it.subject.type}:${it.subject.id}] ${it.subject.title} (${stars}${it.createTime.take(10)})$cmt")
            }
        }
    }

    private fun formatRatingShort(r: DoubanRating): String =
        if (r.value > 0.0) {
            "${String.format(Locale.US, "%.1f", r.value)}分/${r.count}人"
        } else {
            r.nullReason.ifBlank { "暂无评分" }
        }

    private fun categoryLabel(category: String): String = when (category) {
        "book" -> "图书"
        "all" -> "综合"
        else -> "影视"
    }

    private fun statusLabel(status: String): String = when (status) {
        "mark" -> "想看/读/听"
        "doing" -> "在看/读/听"
        "done" -> "看/读/听过"
        else -> status
    }
}
