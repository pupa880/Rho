package app.rho.core.protocol.connectors.zhihu

import app.rho.core.protocol.cli.ReadContentText

internal object ZhihuCliFormatters {
    fun item(item: ZhihuItem): String = buildString {
        appendLine("${item.type} ${item.id}: ${item.title}")
        if (item.url.isNotBlank()) appendLine(item.url)
        val timePart = item.updatedAt.ifBlank { item.createdAt }.takeIf { it.isNotBlank() }?.let { " | $it" }.orEmpty()
        appendLine("Author: ${item.author} | Votes: ${item.voteCount} | Comments: ${item.commentCount}$timePart")
        if (item.type == "question") appendLine("Answers: ${item.answerCount} | Followers: ${item.followerCount}")
        if (item.questionId.isNotBlank()) appendLine("Question ID: ${item.questionId}")
        appendLine(item.text)
        if (item.hasMore && item.nextOffset != null) {
            appendLine("[Showing chars ${item.offset}..${item.nextOffset} of ${item.totalChars}; continue with --offset ${item.nextOffset}]")
        } else if (item.isTruncated) {
            val how = when (item.type) {
                "answer" -> "zhihu answer ${item.id}"
                "article" -> "zhihu article ${item.id}"
                "question" -> "zhihu question info ${item.id}"
                "comment" -> "re-run with --full"
                else -> "fetch detail"
            }
            appendLine("[Content truncated; full text: $how]")
        }
        if (item.images.isNotEmpty()) {
            ReadContentText.appendImages(this, item.images, "https://www.zhihu.com/")
        } else if (item.imageCount > 0) {
            appendLine("Images: ${item.imageCount}")
        }
    }.trimEnd()

    fun page(page: ZhihuPage): String = buildString {
        if (page.items.isEmpty()) appendLine("No results.")
        page.items.forEach { appendLine(item(it)); appendLine() }
        append("hasMore=${page.hasMore}; nextOffset=${page.nextOffset}")
    }
}
