package app.rho.core.protocol.connectors.coolapk

import app.rho.core.protocol.cli.ReadContentText

internal object CoolapkCliFormatters {
    fun item(item: CoolapkItem): String = buildString {
        appendLine("${item.type} ${item.id}: ${item.title}")
        if (item.url.isNotBlank()) appendLine(item.url)
        val timePart = item.createdAt.takeIf { it.isNotBlank() }?.let { " | $it" }.orEmpty()
        appendLine("Author: ${item.author} (${item.authorId}) | Likes: ${item.likeCount} | Replies: ${item.replyCount}$timePart")
        if (item.packageName.isNotBlank()) appendLine("Package: ${item.packageName} | Version: ${item.version} | Rating: ${item.rating}")
        appendLine(item.text)
        if (item.isTruncated) appendLine("[Content truncated]")
        ReadContentText.appendImages(this, item.images, "https://www.coolapk.com/")
        item.forwarded?.let { appendLine("Forwarded:"); appendLine(item(it)) }
    }.trimEnd()
    fun page(page: CoolapkPage): String = buildString {
        if (page.items.isEmpty()) appendLine("No results.")
        page.items.forEach { appendLine(item(it)); appendLine() }
        append("hasMore=${page.hasMore}; nextPage=${page.nextPage}; lastId=${page.lastId}")
    }
}
