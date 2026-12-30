package app.rho.ui.components.markdown

import app.rho.ui.components.isSafeMarkdownImageUrl
import app.rho.ui.components.normalizeImageReferer
import com.mikepenz.markdown.model.ReferenceLinkHandler
import com.mikepenz.markdown.model.ReferenceLinkHandlerImpl
import com.mikepenz.markdown.utils.getUnescapedTextInNode
import com.mikepenz.markdown.utils.resolveImageAlt
import com.mikepenz.markdown.utils.resolveImageLink
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.findChildOfType
import java.util.Base64
import java.util.WeakHashMap

internal data class MarkdownImageTarget(val url: String, val alt: String, val referer: String? = null)

// The renderer passes only a string to ImageTransformer. Carry request metadata in its
// private annotation key so repeated URLs with different Referers remain independent.
private const val IMAGE_KEY_PREFIX = "rho-image:"

internal fun MarkdownImageTarget.inlineKey(): String = referer?.let {
    "$IMAGE_KEY_PREFIX${Base64.getUrlEncoder().withoutPadding().encodeToString(it.toByteArray())}:$url"
} ?: url

internal fun decodeMarkdownImageKey(key: String): MarkdownImageTarget? {
    if (!key.startsWith(IMAGE_KEY_PREFIX)) return MarkdownImageTarget(key, "")
    val separator = key.indexOf(':', IMAGE_KEY_PREFIX.length)
    if (separator < 0) return null
    return runCatching {
        val ref = Base64.getUrlDecoder().decode(key.substring(IMAGE_KEY_PREFIX.length, separator)).toString(Charsets.UTF_8)
        MarkdownImageTarget(key.substring(separator + 1), "", normalizeImageReferer(ref) ?: return null)
    }.getOrNull()
}

private fun imageReferer(title: String?): String? {
    val text = title?.trim() ?: return null
    if (!text.startsWith("referer:", ignoreCase = true)) return null
    return normalizeImageReferer(text.substringAfter(':'))
}

private fun ASTNode.descendant(type: org.intellij.markdown.IElementType): ASTNode? {
    if (this.type == type) return this
    for (child in children) child.descendant(type)?.let { return it }
    return null
}

// When an inline image expands into a card, the renderer splits one paragraph into
// separate Text layouts but shares a single ExtendedSpans draw state across them.
internal fun ASTNode.needsNativeCodeBackground(): Boolean =
    descendant(MarkdownElementTypes.IMAGE) != null && descendant(MarkdownElementTypes.CODE_SPAN) != null

private fun ASTNode.linkTitle(content: String): String? =
    findChildOfType(MarkdownElementTypes.LINK_TITLE)?.getUnescapedTextInNode(content)?.let {
        it.removeSurrounding("\"").removeSurrounding("'").removeSurrounding("(", ")")
    }

internal class MarkdownReferenceLinks : ReferenceLinkHandler by ReferenceLinkHandlerImpl() {
    private val titles = mutableMapOf<String, String?>()
    var hasReferences: Boolean = false
        private set

    fun storeDefinition(label: String, destination: String, title: String?) {
        store(label, destination)
        titles[label.lowercase()] = title
        hasReferences = true
    }

    fun title(label: String): String? = titles[label.lowercase()]
}

// Values contain strings only, so they cannot keep parser roots alive.
// Parsing and rendering share one reference catalog, including optional image titles.
private val referenceCatalogs = WeakHashMap<ASTNode, MarkdownReferenceLinks>()

internal fun markdownReferenceLinks(content: String, node: ASTNode): MarkdownReferenceLinks {
    var root = node
    while (root.parent != null) root = root.parent!!
    return synchronized(referenceCatalogs) {
        referenceCatalogs[root] ?: MarkdownReferenceLinks().also { links ->
            fun collect(current: ASTNode) {
                if (current.type == MarkdownElementTypes.LINK_DEFINITION) {
                    val label = current.findChildOfType(MarkdownElementTypes.LINK_LABEL)?.getUnescapedTextInNode(content)
                    val destination = current.findChildOfType(MarkdownElementTypes.LINK_DESTINATION)?.getUnescapedTextInNode(content)
                    if (!label.isNullOrEmpty() && !destination.isNullOrEmpty()) {
                        links.storeDefinition(label, destination, current.linkTitle(content))
                    }
                    return
                }
                current.children.forEach(::collect)
            }
            collect(root)
            referenceCatalogs[root] = links
        }
    }
}

internal fun extractMarkdownImageTarget(
    content: String,
    imageNode: ASTNode,
    referenceLinkHandler: ReferenceLinkHandler = markdownReferenceLinks(content, imageNode),
): MarkdownImageTarget? {
    val destination = imageNode.resolveImageLink(content, referenceLinkHandler)
        ?: imageNode.descendant(MarkdownElementTypes.INLINE_LINK)
            ?.findChildOfType(MarkdownElementTypes.AUTOLINK)?.getUnescapedTextInNode(content)
        ?: return null
    val url = destination.trim().removeSurrounding("<", ">").ifEmpty { return null }
    val inline = imageNode.descendant(MarkdownElementTypes.INLINE_LINK)
    val reference = imageNode.descendant(MarkdownElementTypes.FULL_REFERENCE_LINK)
        ?: imageNode.descendant(MarkdownElementTypes.SHORT_REFERENCE_LINK)
    val label = reference?.findChildOfType(MarkdownElementTypes.LINK_LABEL)?.getUnescapedTextInNode(content)
    val title = inline?.linkTitle(content) ?: label?.let {
        (referenceLinkHandler as? MarkdownReferenceLinks ?: markdownReferenceLinks(content, imageNode)).title(it)
    }
    val referer = imageReferer(title).takeIf { isSafeMarkdownImageUrl(url) && !url.startsWith("data:", true) }
    return MarkdownImageTarget(url, imageNode.resolveImageAlt(content).orEmpty(), referer)
}
