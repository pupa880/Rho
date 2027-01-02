package app.rho.core.protocol.connectors.tieba

import app.rho.core.protocol.cli.ReadContentText

internal object TiebaCliFormatters {
    fun item(item: TiebaItem): String = buildString {
        appendLine("${item.type} ${item.id}${if (item.floor > 0) " (floor ${item.floor})" else ""}: ${item.title}")
        if (item.url.isNotBlank()) appendLine(item.url)
        val timePart = item.createdAt.takeIf { it.isNotBlank() }?.let { " | $it" }.orEmpty()
        appendLine("Forum: ${item.forum} | Author: ${item.author} (${item.authorId}) | Replies: ${item.replyCount} | Likes: ${item.likeCount}$timePart${if (item.isPinned) " | Pinned" else ""}")
        appendLine(item.text)
        if (item.isTruncated) {
            val how = if (item.type == "thread") "tieba thread ${item.id}" else "re-run with --full"
            appendLine("[Content truncated; full text: $how]")
        }
        if (item.images.isNotEmpty()) {
            ReadContentText.appendImages(this, item.images, "https://tieba.baidu.com/")
        } else if (item.imageCount > 0) {
            appendLine("Images: ${item.imageCount}")
        }
    }.trimEnd()
    fun page(page: TiebaPage): String = buildString {
        appendLine("${page.title} | Target: ${page.targetId} | Page: ${page.page}")
        if (page.items.isEmpty()) appendLine("No results.")
        page.items.forEach { appendLine(item(it)); appendLine() }
        append("hasMore=${page.hasMore}; nextPage=${page.nextPage}; total=${page.total}")
    }
}
