package app.rho.core.protocol

internal object ZhihuCliFormatters {
    fun item(item: ZhihuItem): String = buildString {
        appendLine("${item.type} ${item.id}: ${item.title}")
        if (item.url.isNotBlank()) appendLine(item.url)
        val timePart = item.updatedAt.ifBlank { item.createdAt }.takeIf { it.isNotBlank() }?.let { " | $it" }.orEmpty()
        appendLine("Author: ${item.author} | Votes: ${item.voteCount} | Comments: ${item.commentCount}$timePart")
        if (item.type == "question") appendLine("Answers: ${item.answerCount} | Followers: ${item.followerCount}")
        if (item.questionId.isNotBlank()) appendLine("Question ID: ${item.questionId}")
        appendLine(item.text)
        if (item.isTruncated) appendLine("[Content truncated]")
        ReadContentText.appendImages(this, item.images, "https://www.zhihu.com/")
    }.trimEnd()

    fun page(page: ZhihuPage): String = buildString {
        if (page.items.isEmpty()) appendLine("No results.")
        page.items.forEach { appendLine(item(it)); appendLine() }
        append("hasMore=${page.hasMore}; nextOffset=${page.nextOffset}")
    }
}
