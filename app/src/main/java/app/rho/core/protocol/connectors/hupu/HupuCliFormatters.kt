package app.rho.core.protocol.connectors.hupu

import java.util.Locale

internal object HupuCliFormatters {

    fun formatHot(items: List<HupuHotItem>): String {
        if (items.isEmpty()) return "暂无虎扑热榜数据。"
        return buildString {
            appendLine("虎扑热榜（共 ${items.size} 条）：")
            items.forEach { item ->
                val cat = if (item.competitionType.isNotBlank()) " [${item.competitionType}]" else ""
                appendLine("${item.rank}. [tag:${item.tagId}] ${item.tagName}$cat | 热度 ${formatHeat(item.heat)}")
            }
            append("提示：查看话题下帖子 -> hupu topic <tagId>")
        }
    }

    fun formatHome(items: List<HupuPostSummary>): String {
        if (items.isEmpty()) return "暂无虎扑首页推荐。"
        return buildString {
            appendLine("虎扑首页推荐（${items.size} 条）：")
            items.forEachIndexed { idx, p ->
                val label = if (p.label.isNotBlank()) "[${p.label}] " else ""
                appendLine("${idx + 1}. [${p.tid}] $label${p.title} | ${p.lights}亮 · ${p.replies}回复")
            }
            append("提示：查看帖子详情 -> hupu post <tid>")
        }
    }

    fun formatZones(zones: List<HupuZone>): String {
        if (zones.isEmpty()) return "暂无专区数据。"
        return buildString {
            appendLine("虎扑专区列表（共 ${zones.size} 个）：")
            val grouped = zones.groupBy { it.categoryName.ifBlank { "其他" } }
            grouped.forEach { (cat, list) ->
                val summary = list.joinToString("、") { "${it.name}(${it.topicId})" }
                appendLine("• $cat：$summary")
            }
            append("提示：浏览专区帖子 -> hupu zone <topicId> [--sort reply|post|hot]")
        }
    }

    fun formatZonePage(page: HupuZonePage): String {
        val name = page.zoneName.ifBlank { "专区 ${page.topicId}" }
        val sortLabel = when (page.sort) {
            "post" -> "最新发布"
            "hot" -> "24小时榜"
            else -> "最新回复"
        }
        if (page.posts.isEmpty()) return "$name（$sortLabel）暂无帖子。"
        return buildString {
            appendLine("虎扑 $name（topicId:${page.topicId} · $sortLabel · 第 ${page.page} 页）：")
            if (page.desc.isNotBlank()) appendLine("简介：${page.desc.take(120)}")
            page.posts.forEachIndexed { idx, p ->
                val stat = if (p.lights > 0) "${p.lights}亮" else "${p.recommendNum}推荐"
                val author = if (p.author.isNotBlank()) " · ${p.author}" else ""
                val time = if (p.time.isNotBlank()) " · ${p.time}" else ""
                appendLine("${idx + 1}. [${p.tid}] ${p.title} | $stat · ${p.replies}回复$author$time")
            }
            val next = page.nextCursor
            if (!next.isNullOrBlank()) {
                val hint = if (page.sort == "reply") {
                    "hupu zone ${page.topicId} --cursor \"$next\""
                } else {
                    "hupu zone ${page.topicId} --sort ${page.sort} --page $next"
                }
                append("提示：详情 -> hupu post <tid>；翻页 -> $hint")
            } else {
                append("提示：详情 -> hupu post <tid>")
            }
        }
    }

    fun formatTopicPage(page: HupuTopicPage): String {
        val title = page.name.ifBlank { "话题 ${page.tagId}" }
        if (page.posts.isEmpty()) return "$title 暂无帖子。"
        return buildString {
            appendLine("虎扑话题「$title」（tag:${page.tagId} · 第 ${page.page} 页）：")
            page.posts.forEachIndexed { idx, p ->
                val author = if (p.author.isNotBlank()) " · ${p.author}" else ""
                val time = if (p.time.isNotBlank()) " · ${p.time}" else ""
                appendLine("${idx + 1}. [${p.tid}] ${p.title} | ${p.recommendNum}推荐 · ${p.replies}回复$author$time")
            }
            if (page.hasNext) {
                append("提示：详情 -> hupu post <tid>；翻页 -> hupu topic ${page.tagId} --page ${page.page + 1}")
            } else {
                append("提示：详情 -> hupu post <tid>")
            }
        }
    }

    fun formatSearch(res: HupuSearchResult): String {
        if (res.posts.isEmpty()) return "未找到与「${res.query}」相关的虎扑帖子（第 ${res.page} 页）。"
        return buildString {
            appendLine("虎扑搜索「${res.query}」（第 ${res.page}/${res.totalPage} 页，共约 ${res.totalCount} 条）：")
            res.posts.forEachIndexed { idx, p ->
                val label = if (p.label.isNotBlank()) "[${p.label}] " else ""
                appendLine("${idx + 1}. [${p.tid}] $label${p.title} | ${p.recommendNum}推荐 · ${p.replies}回复")
                if (p.snippet.isNotBlank()) appendLine("   ${p.snippet.replace('\n', ' ')}")
            }
            if (res.hasNext) {
                append("提示：详情 -> hupu post <tid>；翻页 -> hupu search \"${res.query}\" --page ${res.page + 1}")
            } else {
                append("提示：详情 -> hupu post <tid>")
            }
        }
    }

    fun formatPostDetail(d: HupuPostDetail): String = buildString {
        appendLine("标题：${d.title}")
        appendLine("标识：tid:${d.tid}${if (d.topicName.isNotBlank()) " | 专区：${d.topicName}" else ""}")
        val meta = listOfNotNull(
            d.author.takeIf { it.isNotBlank() }?.let { "作者：$it" },
            d.time.takeIf { it.isNotBlank() },
            d.location.takeIf { it.isNotBlank() },
            if (d.views > 0) "${d.views}浏览" else null,
            "${d.replies}回复",
        ).joinToString(" · ")
        if (meta.isNotBlank()) appendLine(meta)
        appendLine()
        val body = if (d.content.length > 2000) d.content.take(2000) + "\n…（正文已截断）" else d.content
        appendLine(body.ifBlank { "（无文字正文）" })
        if (d.lightReplies.isNotEmpty()) {
            appendLine()
            appendLine("亮了回复（前 ${minOf(10, d.lightReplies.size)} 条）：")
            d.lightReplies.take(10).forEachIndexed { idx, c -> appendLine(formatCommentLine(idx + 1, c)) }
        }
        append("提示：全部评论 -> hupu comments ${d.tid}；楼中楼 -> hupu replies ${d.tid} <pid>")
    }

    fun formatReplyPage(page: HupuReplyPage): String {
        if (page.comments.isEmpty()) return "帖子 ${page.tid} 第 ${page.page} 页暂无评论。"
        return buildString {
            appendLine("帖子 ${page.tid} 评论（第 ${page.page}/${page.totalPages} 页，共 ${page.totalCount} 条）：")
            page.comments.forEachIndexed { idx, c -> appendLine(formatCommentLine(idx + 1, c)) }
            if (page.page < page.totalPages) {
                append("提示：翻页 -> hupu comments ${page.tid} --page ${page.page + 1}")
            }
        }
    }

    fun formatSubReplies(tid: String, pid: String, comments: List<HupuComment>): String {
        if (comments.isEmpty()) return "回复 $pid（帖子 $tid）暂无子回复。"
        return buildString {
            appendLine("帖子 $tid 回复 $pid 的楼中楼（${comments.size} 条）：")
            comments.forEachIndexed { idx, c -> appendLine(formatCommentLine(idx + 1, c)) }
        }
    }

    fun formatUserInfo(u: HupuUserInfo): String = buildString {
        appendLine("虎扑用户：${u.nickname} (puid:${u.puid})")
        if (u.levelDesc.isNotBlank()) appendLine("等级：${u.levelDesc}")
        if (u.location.isNotBlank()) appendLine("属地：${u.location}")
        if (u.regTime.isNotBlank()) appendLine("注册：${u.regTime}")
        appendLine("社交：${u.fanCount} 粉丝 · ${u.followCount} 关注")
        append("成就：${u.threadCount} 发帖 · ${u.lightCount} 被亮 · ${u.recommendCount} 推荐")
    }

    private fun formatCommentLine(index: Int, c: HupuComment): String {
        val lz = if (c.isLz) "[楼主]" else ""
        val loc = if (c.location.isNotBlank()) " [${c.location}]" else ""
        val sub = if (c.replyCount > 0) ", ${c.replyCount}回复" else ""
        val quote = if (c.quoteContent.isNotBlank()) "（引用 ${c.quoteAuthor}：${c.quoteContent.take(60)}）" else ""
        val pidTag = if (c.pid.isNotBlank()) "[pid:${c.pid}] " else ""
        return "$index. $pidTag${c.author}$lz$loc (${c.lights}亮$sub · ${c.time})：$quote${c.content.replace('\n', ' ').take(220)}"
    }

    private fun formatHeat(value: Long): String = when {
        value >= 100_000_000L -> String.format(Locale.US, "%.1f亿", value / 100_000_000.0)
        value >= 10_000L -> String.format(Locale.US, "%.1f万", value / 10_000.0)
        else -> value.toString()
    }
}
