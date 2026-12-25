package app.rho.core.protocol

internal object TiebaCliFormatters {
    fun item(item: TiebaItem): String = buildString {
        appendLine("${item.type} ${item.id}${if (item.floor > 0) " (floor ${item.floor})" else ""}: ${item.title}")
        if (item.url.isNotBlank()) appendLine(item.url)
        val timePart = item.createdAt.takeIf { it.isNotBlank() }?.let { " | $it" }.orEmpty()
        appendLine("Forum: ${item.forum} | Author: ${item.author} (${item.authorId}) | Replies: ${item.replyCount} | Likes: ${item.likeCount}$timePart${if (item.isPinned) " | Pinned" else ""}")
        appendLine(item.text)
        if (item.isTruncated) appendLine("[Content truncated]")
        ReadContentText.appendImages(this, item.images, "https://tieba.baidu.com/")
    }.trimEnd()
    fun page(page: TiebaPage): String = buildString {
        appendLine("${page.title} | Target: ${page.targetId} | Page: ${page.page}")
        if (page.items.isEmpty()) appendLine("No results.")
        page.items.forEach { appendLine(item(it)); appendLine() }
        append("hasMore=${page.hasMore}; nextPage=${page.nextPage}; total=${page.total}")
    }
}
