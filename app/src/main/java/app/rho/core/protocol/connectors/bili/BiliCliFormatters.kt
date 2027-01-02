package app.rho.core.protocol.connectors.bili

import java.util.Locale
import app.rho.core.protocol.cli.ConnectorTimeFormat
import app.rho.core.protocol.cli.formatScanSummaryLine

internal object BiliCliFormatters {

    fun formatSearchOutput(res: BiliSearchResult): String {
        if (res.items.isEmpty()) return "未找到与「${res.query}」相关的视频（第 ${res.page} 页）。"
        return formatVideoListOutput(
            header = "搜索「${res.query}」（第 ${res.page} 页，共约 ${res.totalResults} 条，显示 ${res.items.size} 条）",
            items = res.items,
            nextHint = "--page ${res.page + 1}",
        )
    }

    fun formatVideoListOutput(header: String, items: List<BiliSearchVideoItem>, nextHint: String): String =
        buildString {
            appendLine("$header：")
            items.forEachIndexed { idx, item ->
                appendLine(
                    "${idx + 1}. [${item.bvid}] ${item.title} | UP: ${item.author} (mid:${item.mid}) | ${item.duration} | ${formatCount(item.play)}播放 | ${item.pubdate.ifBlank { "未知时间" }}"
                )
            }
            append("提示：查看详情 -> bili video info <BV号>；翻页 -> $nextHint")
        }

    fun formatSearchUsersOutput(res: BiliSearchUserResult): String {
        if (res.items.isEmpty()) return "未找到与「${res.query}」相关的 UP 主（第 ${res.page} 页）。"
        return buildString {
            appendLine("搜索 UP 主「${res.query}」（第 ${res.page} 页，共约 ${res.totalResults} 个，显示 ${res.items.size} 个）：")
            res.items.forEachIndexed { idx, u ->
                val sign = if (u.sign.isNotBlank()) " | ${u.sign.take(40)}" else ""
                appendLine("${idx + 1}. [mid:${u.mid}] ${u.uname} | ${formatCount(u.fans)}粉丝 | ${u.videos}投稿 | Lv${u.level}$sign")
            }
            append("提示：查看主页 -> bili user info <mid>；查看投稿 -> bili user videos <mid>")
        }
    }

    fun formatVideoInfoOutput(info: BiliVideoInfo): String = buildString {
        appendLine("标题：${info.title}")
        appendLine("标识：${info.bvid} (av${info.aid})")
        appendLine("UP主：${info.ownerName} (mid:${info.ownerMid})")
        if (info.isUpowerExclusive) appendLine("Type: charging-exclusive (充电专属)")
        if (info.tname.isNotBlank()) appendLine("分区：${info.tname}")
        appendLine("发布：${info.pubdate.ifBlank { "未知时间" }} | 时长：${formatDurationSec(info.durationSec)}")
        if (info.cover.isNotBlank()) {
            appendLine("封面：${info.cover} (referer: https://www.bilibili.com/)")
        }
        appendLine(
            "数据：${formatCount(info.view)}播放 · ${formatCount(info.like)}点赞 · " +
                "${formatCount(info.coin)}投币 · ${formatCount(info.favorite)}收藏 · " +
                "${formatCount(info.danmaku)}弹幕 · ${formatCount(info.reply)}评论"
        )
        if (info.desc.isNotBlank()) {
            val descPreview = if (info.desc.length > 600) info.desc.take(600) + "…" else info.desc
            appendLine("简介：$descPreview")
        }
        if (info.pages.size > 1) {
            appendLine("分P（共 ${info.pages.size} P）：")
            info.pages.take(20).forEach { p ->
                appendLine("  P${p.page}: ${p.partTitle} (${formatDurationSec(p.durationSec)})")
            }
            if (info.pages.size > 20) appendLine("  ...其余 ${info.pages.size - 20} P 已省略")
        }
        append("提示：字幕 -> bili video subtitle ${info.bvid}；评论 -> bili video comments ${info.bvid}")
    }

    fun formatSubtitleOutput(sub: BiliSubtitleResult, offset: Int, limit: Int, withTimestamps: Boolean): String {
        val fullText = if (withTimestamps) {
            sub.lines.joinToString("\n") { "[${formatDurationSec(it.sec)}] ${it.text}" }
        } else {
            sub.lines.joinToString("\n") { it.text }
        }
        val totalLen = fullText.length
        val safeOffset = offset.coerceIn(0, totalLen)
        val safeEnd = (safeOffset + limit).coerceAtMost(totalLen)
        val slice = fullText.substring(safeOffset, safeEnd)
        val langsNote = if (sub.availableLangs.size > 1) " | 可选语言: ${sub.availableLangs.joinToString(", ")}" else ""
        return buildString {
            appendLine("字幕：${sub.title} [${sub.bvid} P${sub.part}] (${sub.langDoc.ifBlank { sub.lang }}$langsNote)")
            appendLine("字符范围：$safeOffset..$safeEnd / $totalLen")
            appendLine(slice)
            if (safeEnd < totalLen) {
                val tsFlag = if (withTimestamps) " --timestamps" else ""
                append("[未完，继续读取：bili video subtitle ${sub.bvid} --part ${sub.part} --offset $safeEnd --limit $limit$tsFlag]")
            }
        }
    }

    fun sliceSubtitleJsonPage(sub: BiliSubtitleResult, offset: Int, limit: Int): BiliSubtitleJsonPage {
        val lineLengths = sub.lines.map { it.text.length + 1 }
        val totalChars = if (sub.lines.isEmpty()) 0 else lineLengths.sum() - 1
        val safeOffset = offset.coerceIn(0, totalChars)
        val selected = ArrayList<BiliSubtitleLine>()
        var cursor = 0
        var endCursor = safeOffset
        for (line in sub.lines) {
            val lineLen = line.text.length + 1
            val lineEnd = cursor + lineLen
            if (lineEnd <= safeOffset) {
                cursor = lineEnd
                continue
            }
            val addedChars = (cursor - safeOffset).coerceAtLeast(0) + line.text.length
            if (selected.isNotEmpty() && addedChars > limit) {
                break
            }
            selected.add(line)
            endCursor = (cursor + line.text.length).coerceAtMost(totalChars)
            cursor = lineEnd
            if (endCursor - safeOffset >= limit) {
                break
            }
        }
        val hasMore = endCursor < totalChars
        return BiliSubtitleJsonPage(
            bvid = sub.bvid,
            title = sub.title,
            part = sub.part,
            partTitle = sub.partTitle,
            lang = sub.lang,
            langDoc = sub.langDoc,
            availableLangs = sub.availableLangs,
            offset = safeOffset,
            nextOffset = if (hasMore) endCursor else null,
            totalChars = totalChars,
            hasMore = hasMore,
            lines = selected,
        )
    }

    fun formatUserVideosOutput(res: BiliUserVideosResult): String = buildString {
        val scope = if (res.keyword.isNotBlank()) "投稿搜索「${res.keyword}」" else "投稿"
        if (res.items.isEmpty()) {
            append("未找到该 UP 主（mid:${res.mid}）的匹配${scope}（第 ${res.page} 页）。")
        } else {
            appendLine("UP主 mid:${res.mid} $scope（第 ${res.page} 页，共 ${res.totalCount} 个，显示 ${res.items.size} 条）：")
            res.items.forEachIndexed { idx, v ->
                appendLine("${idx + 1}. [${v.bvid}] ${v.title} | ${v.length} | ${formatCount(v.play)}播放 | ${v.created.ifBlank { "未知时间" }}")
            }
            val kwFlag = if (res.keyword.isNotBlank()) " --keyword \"${res.keyword}\"" else ""
            append("提示：查看详情 -> bili video info <BV号>；翻页 -> bili user videos ${res.mid}$kwFlag --page ${res.page + 1}")
        }
    }

    fun formatCommentsOutput(res: BiliCommentResult, full: Boolean = false): String {
        if (res.items.isEmpty()) return "该视频暂无评论（第 ${res.page} 页）。"
        val anyTruncated = !full && res.items.any { it.isTruncated }
        return buildString {
            appendLine("评论：${res.title} [${res.bvid}]（${if (res.sort == "new") "最新" else "热门"} · 第 ${res.page} 页，共约 ${res.totalCount} 条）：")
            res.items.forEachIndexed { idx, c ->
                val text = if (full) c.message else c.message.replace('\n', ' ')
                val timePart = if (c.ctime.isNotBlank()) " · ${c.ctime}" else ""
                appendLine("${idx + 1}. ${c.author} (👍${formatCount(c.like)}, ${c.replyCount}回复$timePart)：$text")
                c.topReplies.forEach { sub ->
                    appendLine("   ↳ ${if (full) sub else sub.replace('\n', ' ')}")
                }
            }
            val fullHint = if (anyTruncated) "；完整评论 -> bili video comments ${res.bvid} --sort ${res.sort} --page ${res.page} --full" else ""
            append("提示：翻页 -> bili video comments ${res.bvid} --sort ${res.sort} --page ${res.page + 1}$fullHint")
        }
    }

    fun formatDynamicCommentsOutput(res: BiliDynamicCommentResult, full: Boolean = false): String {
        if (res.items.isEmpty()) return "该动态暂无评论（第 ${res.page} 页）。"
        val anyTruncated = !full && res.items.any { it.isTruncated }
        return buildString {
            appendLine("动态评论 [${res.dynamicId}]（${if (res.sort == "new") "最新" else "热门"} · 第 ${res.page} 页，共约 ${res.totalCount} 条）：")
            res.items.forEachIndexed { idx, c ->
                val text = if (full) c.message else c.message.replace('\n', ' ')
                val timePart = if (c.ctime.isNotBlank()) " · ${c.ctime}" else ""
                appendLine("${idx + 1}. ${c.author} (👍${formatCount(c.like)}, ${c.replyCount}回复$timePart)：$text")
                c.topReplies.forEach { sub ->
                    appendLine("   ↳ ${if (full) sub else sub.replace('\n', ' ')}")
                }
            }
            val fullHint = if (anyTruncated) "；完整评论 -> bili dynamic comments ${res.dynamicId} --sort ${res.sort} --page ${res.page} --full" else ""
            append("提示：翻页 -> bili dynamic comments ${res.dynamicId} --sort ${res.sort} --page ${res.page + 1}$fullHint")
        }
    }

    fun formatDanmakuOutput(res: BiliDanmakuResult): String {
        if (res.items.isEmpty()) return "该视频（P${res.part}）暂无弹幕。"
        return buildString {
            appendLine("弹幕：${res.title} [${res.bvid} P${res.part}]（共 ${res.totalCount} 条，按时间展示前 ${res.items.size} 条）：")
            res.items.forEach { d ->
                appendLine("[${formatDurationSec(d.sec)}] ${d.text}")
            }
        }
    }

    fun formatUserDynamicsOutput(res: BiliDynamicFeedResult): String {
        val scanLine = formatScanSummaryLine(res.pagesScanned, res.scannedCount, res.items.size, res.hitScanLimit)
        if (res.items.isEmpty()) {
            return buildString {
                if (scanLine != null) appendLine(scanLine)
                append("该 UP 主（mid:${res.mid}）暂无匹配动态。")
                if (res.hasMore && res.offset.isNotBlank()) {
                    append("\n提示：继续扫描 -> bili user dynamics ${res.mid} --offset ${res.offset}")
                }
            }
        }
        return buildString {
            appendLine("UP主 mid:${res.mid} 动态（本页 ${res.items.size} 条）：")
            if (scanLine != null) appendLine(scanLine)
            res.items.forEachIndexed { idx, d -> appendDynamicListItem(idx, d, showAuthor = false) }
            val hints = buildList {
                add("详情 -> bili dynamic detail <动态ID>")
                if (res.hasMore && res.offset.isNotBlank()) {
                    add("下一页 -> bili user dynamics ${res.mid} --offset ${res.offset}")
                }
            }
            append("提示：${hints.joinToString("；")}")
        }
    }

    fun formatFollowingTimelineOutput(res: BiliFollowingTimelineResult): String {
        val scanLine = formatScanSummaryLine(res.pagesScanned, res.scannedCount, res.items.size, res.hitScanLimit)
        val typeFlag = if (res.type != "all" && res.type.isNotBlank()) " --type ${res.type}" else ""
        if (res.items.isEmpty()) {
            return buildString {
                if (scanLine != null) appendLine(scanLine)
                append("暂无匹配的关注动态。")
                if (res.hasMore && res.offset.isNotBlank()) {
                    append("\n提示：继续扫描 -> bili me timeline$typeFlag --offset ${res.offset}")
                }
            }
        }
        return buildString {
            val typeLabel = when (res.type) {
                "video", "av" -> "视频"
                "pgc", "bangumi" -> "番剧"
                "article" -> "专栏"
                "word", "text" -> "文字"
                "draw", "image", "pic", "opus" -> "图文"
                "forward", "repost" -> "转发"
                "all", "" -> "全部"
                else -> res.type
            }
            appendLine("关注动态（$typeLabel · 本页 ${res.items.size} 条）：")
            if (scanLine != null) appendLine(scanLine)
            res.items.forEachIndexed { idx, d -> appendDynamicListItem(idx, d, showAuthor = true) }
            val hints = buildList {
                add("详情 -> bili dynamic detail <动态ID>")
                if (res.hasMore && res.offset.isNotBlank()) {
                    add("下一页 -> bili me timeline$typeFlag --offset ${res.offset}")
                }
            }
            append("提示：${hints.joinToString("；")}")
        }
    }

    private fun StringBuilder.appendDynamicListItem(idx: Int, d: BiliDynamicItem, showAuthor: Boolean) {
        val topTag = if (d.isTop) " [置顶]" else ""
        val timeText = d.pubTime.ifBlank { formatUnixDate(d.pubTs) }
        val authorPart = if (showAuthor && d.authorName.isNotBlank()) " @${d.authorName}" else ""
        appendLine("${idx + 1}. [${d.id}] [${d.typeLabel}]$topTag$authorPart $timeText")
        if (d.title.isNotBlank()) appendLine("   标题：${d.title}")
        if (d.videoTitle.isNotBlank()) appendLine("   视频：[${d.videoBvid}] ${d.videoTitle}")
        if (d.articleTitle.isNotBlank()) appendLine("   专栏：${d.articleTitle}")
        if (d.articleUrl.isNotBlank() && d.articleTitle.isBlank()) appendLine("   链接：${d.articleUrl}")
        if (d.text.isNotBlank()) {
            val snippet = d.text.replace('\n', ' ').trim()
            appendLine("   ${if (snippet.length > 220) snippet.take(220) + "…" else snippet}")
        }
        if (d.images.isNotEmpty()) {
            appendLine("   图片（${d.images.size} 张）：")
            d.images.take(9).forEachIndexed { i, img ->
                val dim = if (img.width > 0 && img.height > 0) " ${img.width}x${img.height}" else ""
                appendLine("     [${i + 1}] ${img.url} (referer: https://www.bilibili.com/)$dim")
            }
        }
        d.origin?.let { orig ->
            val origSummary = listOfNotNull(
                orig.title.takeIf { it.isNotBlank() },
                orig.videoTitle.takeIf { it.isNotBlank() }?.let { "[${orig.videoBvid}] $it" },
                orig.text.replace('\n', ' ').trim().takeIf { it.isNotBlank() }?.take(120),
                orig.articleUrl.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            appendLine("   ↳ 转发 @${orig.authorName.ifBlank { "原动态" }} [${orig.id}] [${orig.typeLabel}]：$origSummary")
            if (orig.images.isNotEmpty()) {
                appendLine("     原动态图片（${orig.images.size} 张）：${orig.images.take(3).joinToString(" ") { "${it.url} (referer: https://www.bilibili.com/)" }}")
            }
        }
        appendLine("   互动：${formatCount(d.forwardCount)}转发 · ${formatCount(d.commentCount)}评论 · ${formatCount(d.likeCount)}点赞")
    }

    fun formatDynamicDetailOutput(d: BiliDynamicItem): String = buildString {
        val timeText = d.pubTime.ifBlank { formatUnixDate(d.pubTs) }
        appendLine("动态：${d.id} [${d.typeLabel}]")
        appendLine("作者：${d.authorName.ifBlank { "未知用户" }} (mid:${d.authorMid}) · $timeText")
        if (d.title.isNotBlank()) appendLine("标题：${d.title}")
        if (d.videoTitle.isNotBlank()) appendLine("视频：[${d.videoBvid}] ${d.videoTitle}")
        if (d.articleTitle.isNotBlank()) {
            val urlPart = if (d.articleUrl.isNotBlank()) " (${d.articleUrl})" else ""
            appendLine("专栏：${d.articleTitle}$urlPart")
        } else if (d.articleUrl.isNotBlank()) {
            appendLine("链接：${d.articleUrl}")
        }
        if (d.text.isNotBlank()) {
            appendLine()
            appendLine(d.text)
        }
        if (d.images.isNotEmpty()) {
            appendLine()
            appendLine("图片（共 ${d.images.size} 张）：")
            d.images.forEachIndexed { i, img ->
                val dim = if (img.width > 0 && img.height > 0) " ${img.width}x${img.height}" else ""
                appendLine("  [${i + 1}] ${img.url} (referer: https://www.bilibili.com/)$dim")
            }
        }
        d.origin?.let { orig ->
            appendLine()
            appendLine("--- 转发原动态 ---")
            appendLine("@${orig.authorName.ifBlank { "原动态" }} [${orig.id}] [${orig.typeLabel}]")
            if (orig.title.isNotBlank()) appendLine("标题：${orig.title}")
            if (orig.videoTitle.isNotBlank()) appendLine("视频：[${orig.videoBvid}] ${orig.videoTitle}")
            if (orig.articleUrl.isNotBlank()) appendLine("链接：${orig.articleUrl}")
            if (orig.text.isNotBlank()) appendLine(orig.text)
            if (orig.images.isNotEmpty()) {
                appendLine("原动态图片（共 ${orig.images.size} 张）：")
                orig.images.forEachIndexed { i, img ->
                    val dim = if (img.width > 0 && img.height > 0) " ${img.width}x${img.height}" else ""
                    appendLine("  [${i + 1}] ${img.url} (referer: https://www.bilibili.com/)$dim")
                }
            }
        }
        appendLine()
        append("互动：${formatCount(d.forwardCount)}转发 · ${formatCount(d.commentCount)}评论 · ${formatCount(d.likeCount)}点赞")
    }

    fun formatCount(n: Long): String = when {
        n >= 100_000_000L -> String.format(Locale.US, "%.1f亿", n / 100_000_000.0)
        n >= 10_000L -> String.format(Locale.US, "%.1f万", n / 10_000.0)
        else -> n.toString()
    }

    fun formatDurationSec(totalSec: Int): String {
        val s = totalSec.coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
        else String.format(Locale.US, "%02d:%02d", m, sec)
    }

    fun formatUnixDate(unixSec: Long): String {
        return ConnectorTimeFormat.formatUnixSec(unixSec).ifBlank { "未知日期" }
    }
}
