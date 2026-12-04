package cox.render

import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.parser.CancellationToken
import org.intellij.markdown.parser.MarkdownParser

/** [text] parsed as GitHub-flavoured Markdown into [emit]'s events, blocks in order. */
internal fun markdownEvents(
    text: String,
    emit: (MarkdownEvent) -> Unit,
) {
    val parser = MarkdownParser(GFMFlavourDescriptor(), cancellationToken = CancellationToken.NonCancellable)
    val root = parser.buildMarkdownTreeFromString(text as CharSequence)
    BlockWalker(text, definitions(root, text), emit).children(root)
}

/** Every `[label]: destination` in the document; the first definition of a label wins. */
private fun definitions(
    root: ASTNode,
    source: String,
): Map<String, String> {
    val out = mutableMapOf<String, String>()

    fun visit(node: ASTNode) {
        if (node.type == MarkdownElementTypes.LINK_DEFINITION) {
            val label = node.child(MarkdownElementTypes.LINK_LABEL)
            val destination = node.child(MarkdownElementTypes.LINK_DESTINATION)
            if (label != null && destination != null) {
                val key = normalLabel(label.textIn(source))
                if (key !in out) out[key] = destination.textIn(source)
            }
        }
        node.children.forEach(::visit)
    }
    visit(root)
    return out
}

/** The block structure as events; inline content goes through an [InlineWalker]. */
private class BlockWalker(
    private val source: String,
    private val definitions: Map<String, String>,
    private val emit: (MarkdownEvent) -> Unit,
) {
    fun children(node: ASTNode) = node.children.forEach(::block)

    private fun block(node: ASTNode) {
        when (node.type) {
            in HEADINGS -> heading(HEADINGS.getValue(node.type), node)

            MarkdownElementTypes.PARAGRAPH -> tagged(Tag.Paragraph) { inline(node.children) }

            MarkdownElementTypes.BLOCK_QUOTE, GFMElementTypes.ALERT -> tagged(Tag.BlockQuote) { children(node) }

            MarkdownElementTypes.UNORDERED_LIST, MarkdownElementTypes.ORDERED_LIST -> list(node)

            MarkdownElementTypes.CODE_FENCE -> code(fenceInfo(node, source), fenceBody(node, source))

            MarkdownElementTypes.CODE_BLOCK -> code("", indentedBody(node, source))

            MarkdownElementTypes.HTML_BLOCK -> html(node)

            MarkdownTokenTypes.HORIZONTAL_RULE -> emit(MarkdownEvent.Rule)

            GFMElementTypes.TABLE -> tagged(Tag.Table) { node.children.forEach(::row) }

            GFMTokenTypes.ALERT_TITLE, GFMElementTypes.BLOCK_MATH -> tagged(Tag.Paragraph) { inline(listOf(node)) }

            MarkdownElementTypes.LINK_DEFINITION -> Unit

            // A container this walker does not name: its blocks in order. A leaf has none.
            else -> children(node)
        }
    }

    private fun tagged(
        tag: Tag,
        body: () -> Unit,
    ) {
        emit(MarkdownEvent.Start(tag))
        body()
        emit(MarkdownEvent.End(tag))
    }

    private fun inline(nodes: List<ASTNode>) = InlineWalker(source, definitions, emit).run(nodes)

    private fun heading(
        level: Int,
        node: ASTNode,
    ) = tagged(Tag.Heading(level)) {
        val content = node.child(MarkdownTokenTypes.ATX_CONTENT) ?: node.child(MarkdownTokenTypes.SETEXT_CONTENT)
        inline(content?.children.orEmpty())
    }

    private fun list(node: ASTNode) {
        val number = node.children.firstOrNull()?.child(MarkdownTokenTypes.LIST_NUMBER)
        val start =
            number?.let {
                it
                    .textIn(source)
                    .trim()
                    .takeWhile(Char::isDigit)
                    .toLongOrNull()
            }
        tagged(Tag.List(start)) {
            node.children.filter { it.type == MarkdownElementTypes.LIST_ITEM }.forEach { item ->
                tagged(Tag.Item) { item.children.forEach(::itemPart) }
            }
        }
    }

    private fun itemPart(node: ASTNode) {
        when (node.type) {
            MarkdownTokenTypes.LIST_BULLET, MarkdownTokenTypes.LIST_NUMBER -> {}

            GFMTokenTypes.CHECK_BOX -> {
                emit(
                    MarkdownEvent.TaskMarker(node.textIn(source).contains('x', ignoreCase = true)),
                )
            }

            else -> {
                block(node)
            }
        }
    }

    private fun code(
        lang: String,
        body: String,
    ) = tagged(Tag.CodeBlock(lang)) { emit(MarkdownEvent.Text(body)) }

    /** An HTML block as a paragraph of its lines, so no run carries a line break. */
    private fun html(node: ASTNode) =
        tagged(Tag.Paragraph) {
            node.children.forEach {
                emit(
                    if (it.type ==
                        MarkdownTokenTypes.EOL
                    ) {
                        MarkdownEvent.HardBreak
                    } else {
                        MarkdownEvent.Text(it.textIn(source))
                    },
                )
            }
        }

    private fun row(node: ASTNode) {
        if (node.type != GFMElementTypes.HEADER && node.type != GFMElementTypes.ROW) return
        tagged(Tag.TableRow) {
            node.children.filter { it.type == GFMTokenTypes.CELL }.forEach { cell ->
                val plain = StringBuilder()
                InlineWalker(source, definitions) { event -> plainText(event)?.let(plain::append) }.run(cell.children)
                tagged(Tag.TableCell) { emit(MarkdownEvent.Text(plain.toString().trim())) }
            }
        }
    }

    companion object {
        private val HEADINGS: Map<IElementType, Int> =
            listOf(
                MarkdownElementTypes.ATX_1,
                MarkdownElementTypes.ATX_2,
                MarkdownElementTypes.ATX_3,
                MarkdownElementTypes.ATX_4,
                MarkdownElementTypes.ATX_5,
                MarkdownElementTypes.ATX_6,
            ).mapIndexed { i, type -> type to i + 1 }.toMap() +
                mapOf(MarkdownElementTypes.SETEXT_1 to 1, MarkdownElementTypes.SETEXT_2 to 2)
    }
}

/** What a table cell keeps of an inline event: its text, code included, and nothing of its styling. */
private fun plainText(event: MarkdownEvent): String? =
    when (event) {
        is MarkdownEvent.Text -> event.text
        is MarkdownEvent.Code -> event.text
        MarkdownEvent.SoftBreak -> " "
        else -> null
    }
