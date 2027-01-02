package app.rho.core.protocol.connectors.weibo

import java.util.Locale
import app.rho.core.protocol.cli.formatScanSummaryLine

internal object WeiboCliFormatters {

    fun formatHot(items: List<WeiboHotItem>): String {
        if (items.isEmpty()) return "暂无微博热搜数据。"
        return buildString {
            appendLine("微博热搜榜（共 ${items.size} 条）：")
            items.forEach { item ->
                val badge = if (item.label.isNotBlank()) " [${item.label}]" else ""
                val cat = if (item.category.isNotBlank()) " (${item.category})" else ""
                val heat = if (item.heat > 0L) " | 热度 ${formatCount(item.heat)}" else ""
                appendLine("${item.rank}. ${item.word}$badge$cat$heat")
            }
            append("提示：搜索相关微博 -> weibo search \"<关键词>\"")
        }
    }

    fun formatStatusPage(page: WeiboStatusPage, nextCommandHint: String? = null): String {
        val scanLine = formatScanSummaryLine(page.pagesScanned, page.scannedCount, page.statuses.size, page.hitScanLimit)
        if (page.statuses.isEmpty()) {
            val prefix = if (page.title.isNotBlank()) "${page.title}：" else ""
            return buildString {
                if (scanLine != null) appendLine(scanLine)
                append("${prefix}暂无匹配微博内容。")
                if (!nextCommandHint.isNullOrBlank()) append("\n提示：继续扫描 -> $nextCommandHint")
            }
        }
        return buildString {
            if (page.title.isNotBlank()) {
                appendLine("${page.title}（${page.statuses.size} 条）：")
            }
            if (scanLine != null) appendLine(scanLine)
            page.statuses.forEachIndexed { idx, s ->
                val ref = s.bid.ifBlank { s.id }
                val meta = buildMetaLine(s)
                appendLine("${idx + 1}. [$ref] ${s.authorName.ifBlank { "未知用户" }}$meta")
                appendLine("   ${compactSnippet(s.text, 180)}")
                s.retweeted?.let { rt ->
                    appendLine("   ↳ 转发 @${rt.authorName.ifBlank { "原博" }}：${compactSnippet(rt.text, 100)}")
                }
                val stats = buildStatsLine(s)
                if (stats.isNotBlank()) appendLine("   $stats")
            }
            val hints = buildList {
                add("详情 -> weibo post <id|bid>")
                add("评论 -> weibo comments <id|bid>")
                if (!nextCommandHint.isNullOrBlank()) add("翻页 -> $nextCommandHint")
            }
            append("提示：${hints.joinToString("；")}")
        }
    }

    fun formatUserSearch(page: WeiboUserSearchPage): String {
        if (page.users.isEmpty()) return "未找到与「${page.query}」相关的微博用户（第 ${page.page} 页）。"
        return buildString {
            appendLine("微博用户搜索「${page.query}」（第 ${page.page} 页，${page.users.size} 位）：")
            page.users.forEachIndexed { idx, u ->
                val v = if (u.verifiedReason.isNotBlank()) " · 认证：${u.verifiedReason}" else ""
                val stats = listOfNotNull(
                    u.followersCount.takeIf { it.isNotBlank() }?.let { "粉丝 $it" },
                    u.followCount.takeIf { it.isNotBlank() }?.let { "关注 $it" },
                ).joinToString(" / ")
                val statsStr = if (stats.isNotBlank()) " | $stats" else ""
                appendLine("${idx + 1}. [uid:${u.id}] ${u.screenName}$v$statsStr")
                if (u.description.isNotBlank()) {
                    appendLine("   简介：${compactSnippet(u.description, 100)}")
                }
            }
            val nextHint = if (page.hasMore) {
                "；翻页 -> weibo search \"${page.query}\" --type user --page ${page.page + 1}"
            } else {
                ""
            }
            append("提示：资料 -> weibo user info <uid>；微博 -> weibo user posts <uid>$nextHint")
        }
    }

    fun formatStatusDetail(s: WeiboStatus): String = buildString {
        appendLine("作者：${s.authorName.ifBlank { "未知用户" }}${if (s.authorId.isNotBlank()) " (uid:${s.authorId})" else ""}")
        if (s.verifiedReason.isNotBlank()) appendLine("认证：${s.verifiedReason}")
        val idLine = buildList {
            add("id:${s.id}")
            if (s.bid.isNotBlank()) add("bid:${s.bid}")
            if (s.createdAt.isNotBlank()) add(s.createdAt)
            if (s.regionName.isNotBlank()) add(s.regionName)
            if (s.source.isNotBlank()) add("来自 ${s.source}")
        }.joinToString(" · ")
        appendLine(idLine)
        appendLine()
        appendLine(s.text.ifBlank { "（无正文内容）" })
        if (s.picCount > 0) {
            appendLine()
            appendLine("配图：共 ${s.picCount} 张")
            s.picUrls.take(9).forEachIndexed { i, url ->
                appendLine("  [${i + 1}] $url (referer: https://weibo.com/)")
            }
        }
        if (s.pageTitle.isNotBlank() || s.pageUrl.isNotBlank()) {
            appendLine()
            append("附带卡片：${s.pageTitle.ifBlank { "链接" }}")
            if (s.pageUrl.isNotBlank()) append(" (${s.pageUrl})")
            appendLine()
        }
        s.retweeted?.let { rt ->
            appendLine()
            appendLine("--- 转发原博 ---")
            val rtRef = rt.bid.ifBlank { rt.id }
            appendLine("@${rt.authorName.ifBlank { "原博" }} [$rtRef]${if (rt.createdAt.isNotBlank()) " · ${rt.createdAt}" else ""}")
            appendLine(rt.text.ifBlank { "（原博无正文或不可见）" })
            val rtStats = buildStatsLine(rt)
            if (rtStats.isNotBlank()) appendLine(rtStats)
        }
        appendLine()
        appendLine("互动：${buildStatsLine(s)}")
        append("提示：查看评论 -> weibo comments ${s.id}")
    }

    fun formatComments(page: WeiboCommentPage, isChild: Boolean = false): String {
        val label = if (isChild) "楼中楼回复" else "微博评论"
        if (page.comments.isEmpty()) return "该${label}暂无内容。"
        return buildString {
            val total = if (page.totalNumber > 0) "（共约 ${page.totalNumber} 条，本页 ${page.comments.size} 条）" else "（本页 ${page.comments.size} 条）"
            appendLine("${label}$total：")
            page.comments.forEachIndexed { idx, c ->
                val meta = listOfNotNull(
                    c.createdAt.takeIf { it.isNotBlank() },
                    c.source.takeIf { it.isNotBlank() },
                    if (c.likeCount > 0) "${c.likeCount}赞" else null,
                    if (!isChild && c.totalReplyCount > 0) "${c.totalReplyCount}回复" else null,
                ).joinToString(" · ")
                val metaStr = if (meta.isNotBlank()) " ($meta)" else ""
                val replyPrefix = if (c.replyToAuthor.isNotBlank()) "回复 @${c.replyToAuthor}：" else ""
                appendLine("${idx + 1}. [cid:${c.id}] ${c.authorName.ifBlank { "用户" }}$metaStr")
                appendLine("   $replyPrefix${c.text}")
            }
            val hints = buildList {
                if (!isChild) add("楼中楼 -> weibo replies <cid>")
                if (page.comments.any { it.isTruncated }) {
                    val cmd = if (isChild) "weibo replies ${page.targetId} --full" else "weibo comments ${page.targetId} --full"
                    add("完整评论 -> $cmd")
                }
                if (page.maxId > 0L) {
                    val cmd = if (isChild) {
                        "weibo replies ${page.targetId} --cursor ${page.maxId} --max-id-type ${page.maxIdType}"
                    } else {
                        "weibo comments ${page.targetId} --cursor ${page.maxId} --max-id-type ${page.maxIdType}"
                    }
                    add("下一页 -> $cmd")
                }
            }
            if (hints.isNotEmpty()) append("提示：${hints.joinToString("；")}")
        }
    }

    fun formatUser(u: WeiboUser, isMe: Boolean = false): String = buildString {
        appendLine("${if (isMe) "当前登录微博账号" else "微博用户"}：${u.screenName} (uid:${u.id})")
        if (u.verifiedReason.isNotBlank()) appendLine("认证：${u.verifiedReason}")
        if (u.description.isNotBlank()) appendLine("简介：${u.description}")
        val stats = listOfNotNull(
            u.followersCount.takeIf { it.isNotBlank() }?.let { "粉丝：$it" },
            u.followCount.takeIf { it.isNotBlank() }?.let { "关注：$it" },
            if (u.statusesCount > 0) "微博：${u.statusesCount}" else null,
        ).joinToString(" · ")
        if (stats.isNotBlank()) appendLine(stats)
        append("提示：查看该用户微博 -> weibo user posts ${u.id}")
    }

    private fun buildMetaLine(s: WeiboStatus): String {
        val parts = listOfNotNull(
            s.createdAt.takeIf { it.isNotBlank() },
            s.regionName.takeIf { it.isNotBlank() },
        )
        return if (parts.isEmpty()) "" else " · ${parts.joinToString(" · ")}"
    }

    private fun buildStatsLine(s: WeiboStatus): String {
        val parts = buildList {
            add("${s.repostsCount}转发")
            add("${s.commentsCount}评论")
            add("${s.attitudesCount}赞")
            if (s.picCount > 0) add("${s.picCount}图")
            if (s.isLongText) add("长文")
        }
        return parts.joinToString(" · ")
    }

    private fun compactSnippet(text: String, maxLen: Int): String {
        val flat = text.replace(Regex("""\s+"""), " ").trim()
        return if (flat.length <= maxLen) flat else flat.take(maxLen).trimEnd() + "…"
    }

    private fun formatCount(v: Long): String = when {
        v >= 100_000_000L -> String.format(Locale.US, "%.1f亿", v / 100_000_000.0)
        v >= 10_000L -> String.format(Locale.US, "%.1f万", v / 10_000.0)
        else -> v.toString()
    }
}
