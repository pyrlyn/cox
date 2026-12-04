package cox.render

import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode

// What the walkers read off the parser's tree: a node's text, a link's parts, a code block's body. The tree keeps
// offsets into the source, not text, so each takes the source it was built from.

private const val INDENTED_CODE = 4

/** The source text [this] spans. */
internal fun ASTNode.textIn(source: String): String = source.substring(startOffset, endOffset)

/** The first child of type [type]. */
internal fun ASTNode.child(type: IElementType): ASTNode? = children.firstOrNull { it.type == type }

/** A link label as references match it: without brackets, case folded, inner whitespace collapsed. */
internal fun normalLabel(label: String): String =
    label
        .removePrefix("[")
        .removeSuffix("]")
        .trim()
        .lowercase()
        .replace(Regex("\\s+"), " ")

/** The nodes a link shows: its text without the brackets, or the label of a `[label]` link. */
internal fun linkText(node: ASTNode): List<ASTNode>? {
    val holder = node.child(MarkdownElementTypes.LINK_TEXT) ?: node.child(MarkdownElementTypes.LINK_LABEL)
    return holder?.children?.drop(1)?.dropLast(1)
}

/** [node]'s children inside the [marker] runs that open and close it. */
internal fun inner(
    node: ASTNode,
    marker: IElementType,
): List<ASTNode> = node.children.dropWhile { it.type == marker }.dropLastWhile { it.type == marker }

/** A code span's content: line ends as spaces, and one space stripped from each end when both have one. */
internal fun codeSpan(
    node: ASTNode,
    source: String,
): String {
    val ticks = node.children.filter { it.type == MarkdownTokenTypes.BACKTICK }
    val from = ticks.firstOrNull()?.endOffset ?: node.startOffset
    val to = ticks.lastOrNull()?.takeIf { it !== ticks.first() }?.startOffset ?: node.endOffset
    val body = source.substring(from, to).replace('\n', ' ')
    val padded = body.length > 1 && body.startsWith(' ') && body.endsWith(' ') && body.isNotBlank()
    return if (padded) body.substring(1, body.length - 1) else body
}

/** A fence's info string: the language token and anything after it. */
internal fun fenceInfo(
    node: ASTNode,
    source: String,
): String =
    node
        .child(MarkdownTokenTypes.FENCE_LANG)
        ?.textIn(source)
        ?.trim()
        .orEmpty()

/** The lines after the opening fence, each ended by a newline, up to the closing fence or the end. */
internal fun fenceBody(
    node: ASTNode,
    source: String,
): String {
    val parts = node.children.dropWhile { it.type != MarkdownTokenTypes.EOL }.drop(1)
    return parts
        .takeWhile { it.type != MarkdownTokenTypes.CODE_FENCE_END }
        .joinToString("") { if (it.type == MarkdownTokenTypes.EOL) "\n" else it.textIn(source) }
        .let { if (it.isEmpty() || it.endsWith('\n')) it else "$it\n" }
}

/** An indented block's lines without the four columns of indent that made them code. */
internal fun indentedBody(
    node: ASTNode,
    source: String,
): String =
    node.children.joinToString("") {
        if (it.type == MarkdownTokenTypes.EOL) "\n" else unindent(it.textIn(source))
    } + "\n"

private fun unindent(line: String): String =
    line.removePrefix(" ".repeat(minOf(INDENTED_CODE, line.takeWhile { it == ' ' }.length)))
