package app.rho.core.protocol

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
                    "${idx + 1}. [${item.bvid}] ${item.title} | UP: ${item.author} (mid:${item.mid}) | ${item.duration} | ${formatCount(item.play)}播放 | ${formatUnixDate(item.pubdate)}"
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
        if (info.tname.isNotBlank()) appendLine("分区：${info.tname}")
        appendLine("发布：${formatUnixDate(info.pubdate)} | 时长：${formatDurationSec(info.durationSec)}")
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
            sub.lines.joinToString("\n") { "[${formatDurationSec(it.fromSec.toInt())}] ${it.content}" }
        } else {
            sub.lines.joinToString("\n") { it.content }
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

    fun formatUserVideosOutput(res: BiliUserVideosResult): String = buildString {
        val scope = if (res.keyword.isNotBlank()) "投稿搜索「${res.keyword}」" else "投稿"
        if (res.items.isEmpty()) {
            append("未找到该 UP 主（mid:${res.mid}）的匹配${scope}（第 ${res.page} 页）。")
        } else {
            appendLine("UP主 mid:${res.mid} $scope（第 ${res.page} 页，共 ${res.totalCount} 个，显示 ${res.items.size} 条）：")
            res.items.forEachIndexed { idx, v ->
                appendLine("${idx + 1}. [${v.bvid}] ${v.title} | ${v.length} | ${formatCount(v.play)}播放 | ${formatUnixDate(v.created)}")
            }
            val kwFlag = if (res.keyword.isNotBlank()) " --keyword \"${res.keyword}\"" else ""
            append("提示：查看详情 -> bili video info <BV号>；翻页 -> bili user videos ${res.mid}$kwFlag --page ${res.page + 1}")
        }
    }

    fun formatCommentsOutput(res: BiliCommentResult): String {
        if (res.items.isEmpty()) return "该视频暂无评论（第 ${res.page} 页）。"
        return buildString {
            appendLine("评论：${res.title} [${res.bvid}]（${if (res.sort == "new") "最新" else "热门"} · 第 ${res.page} 页，共约 ${res.totalCount} 条）：")
            res.items.forEachIndexed { idx, c ->
                val text = c.message.replace('\n', ' ').take(220)
                appendLine("${idx + 1}. ${c.author} (👍${formatCount(c.like)}, ${c.replyCount}回复)：$text")
                c.topReplies.forEach { sub ->
                    appendLine("   ↳ ${sub.replace('\n', ' ').take(120)}")
                }
            }
            append("提示：翻页 -> bili video comments ${res.bvid} --sort ${res.sort} --page ${res.page + 1}")
        }
    }

    fun formatDanmakuOutput(res: BiliDanmakuResult): String {
        if (res.items.isEmpty()) return "该视频（P${res.part}）暂无弹幕。"
        return buildString {
            appendLine("弹幕：${res.title} [${res.bvid} P${res.part}]（共 ${res.totalCount} 条，按时间展示前 ${res.items.size} 条）：")
            res.items.forEach { d ->
                appendLine("[${formatDurationSec(d.timeSec.toInt())}] ${d.text}")
            }
        }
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
        if (unixSec <= 0L) return "未知日期"
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(unixSec * 1000L))
    }
}
