package cox.render

import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMTokenTypes

/**
 * The inline content of one block as events: text with entities and escapes resolved, code spans, emphasis and
 * links. Whitespace is trimmed at the start and end of every line, as CommonMark does; a line break inside the block
 * is a soft break, two trailing spaces or a backslash a hard one.
 */
internal class InlineWalker(
    private val source: String,
    private val definitions: Map<String, String>,
    private val emit: (MarkdownEvent) -> Unit,
) {
    private val text = StringBuilder()
    private var space = ""
    private var lineStart = true
    private var skipEol = false

    fun run(nodes: List<ASTNode>) {
        lineStart = true
        nodes.forEach(::node)
        space = ""
        flush()
    }

    private fun node(node: ASTNode) {
        when (node.type) {
            MarkdownTokenTypes.EOL -> eol()

            MarkdownTokenTypes.WHITE_SPACE -> if (!lineStart) space += node.textIn(source)

            MarkdownTokenTypes.BLOCK_QUOTE -> if (!lineStart) literal(node.textIn(source))

            MarkdownTokenTypes.HARD_LINE_BREAK -> hardBreak()

            MarkdownElementTypes.CODE_SPAN -> structural(MarkdownEvent.Code(codeSpan(node, source)))

            in MARKS -> MARKS.getValue(node.type).let { (tag, marker) -> wrapped(tag, inner(node, marker)) }

            MarkdownElementTypes.AUTOLINK -> autolink(node)

            MarkdownElementTypes.IMAGE -> linkText(node.children.last())?.forEach(::node)

            in LINKS -> link(node)

            // A leaf is literal text; an element nothing above names (math, highlight) is printed as written.
            else -> literal(node.textIn(source))
        }
    }

    private fun eol() {
        if (!skipEol) {
            space = ""
            structural(MarkdownEvent.SoftBreak)
            lineStart = true
        }
        skipEol = false
    }

    private fun hardBreak() {
        space = ""
        structural(MarkdownEvent.HardBreak)
        lineStart = true
        skipEol = true
    }

    private fun literal(value: String) {
        text.append(space).append(value)
        space = ""
        lineStart = false
        skipEol = false
    }

    /** Ends the text so far and emits [event] after it; a space before it is kept. */
    private fun structural(event: MarkdownEvent) {
        if (event !is MarkdownEvent.SoftBreak && event !is MarkdownEvent.HardBreak) literal("")
        flush()
        emit(event)
    }

    private fun wrapped(
        tag: Tag,
        inner: List<ASTNode>,
    ) {
        structural(MarkdownEvent.Start(tag))
        inner.forEach(::node)
        flush()
        emit(MarkdownEvent.End(tag))
    }

    private fun link(node: ASTNode) {
        val destination =
            when (node.type) {
                MarkdownElementTypes.INLINE_LINK -> {
                    node.child(MarkdownElementTypes.LINK_DESTINATION)?.textIn(source).orEmpty()
                }

                else -> {
                    node.child(MarkdownElementTypes.LINK_LABEL)?.let { definitions[normalLabel(it.textIn(source))] }
                }
            }
        val inner = linkText(node)
        if (destination == null || inner == null) return literal(node.textIn(source))
        wrapped(Tag.Link(decodeEntities(destination.removeSurrounding("<", ">"))), inner)
    }

    private fun autolink(node: ASTNode) {
        val address = node.children.firstOrNull { it.type == MarkdownTokenTypes.AUTOLINK }
        val email = node.children.firstOrNull { it.type == MarkdownTokenTypes.EMAIL_AUTOLINK }
        val shown = (address ?: email)?.textIn(source) ?: return literal(node.textIn(source))
        val tag = Tag.Link(if (address == null) "mailto:$shown" else shown)
        structural(MarkdownEvent.Start(tag))
        emit(MarkdownEvent.Text(shown))
        emit(MarkdownEvent.End(tag))
    }

    private fun flush() {
        if (text.isEmpty()) return
        emit(MarkdownEvent.Text(decodeEntities(text.toString())))
        text.clear()
    }

    companion object {
        // Emphasis, strong emphasis and strikethrough: the tag each opens and the marker around its content.
        private val MARKS =
            mapOf(
                MarkdownElementTypes.EMPH to (Tag.Emphasis to MarkdownTokenTypes.EMPH),
                MarkdownElementTypes.STRONG to (Tag.Strong to MarkdownTokenTypes.EMPH),
                GFMElementTypes.STRIKETHROUGH to (Tag.Strikethrough to GFMTokenTypes.TILDE),
            )

        private val LINKS =
            setOf(
                MarkdownElementTypes.INLINE_LINK,
                MarkdownElementTypes.FULL_REFERENCE_LINK,
                MarkdownElementTypes.SHORT_REFERENCE_LINK,
            )
    }
}
