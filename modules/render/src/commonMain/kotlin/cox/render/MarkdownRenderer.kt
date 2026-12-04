package cox.render

/** The archive's rules from parse events to [Block]s, over a [DocBuilder]. */
internal class MarkdownRenderer(
    private val doc: DocBuilder,
    private val highlight: (lang: String, rows: List<String>) -> List<StyledLine>,
) {
    fun event(event: MarkdownEvent) {
        when (event) {
            is MarkdownEvent.Start -> {
                start(event.tag)
            }

            is MarkdownEvent.End -> {
                end(event.tag)
            }

            is MarkdownEvent.Text -> {
                doc.text(event.text)
            }

            is MarkdownEvent.Code -> {
                code(event.text)
            }

            MarkdownEvent.SoftBreak -> {
                doc.text(" ")
            }

            MarkdownEvent.HardBreak -> {
                doc.flush()
            }

            MarkdownEvent.Rule -> {
                doc.blank()
                doc.close(Block.Rule)
            }

            is MarkdownEvent.TaskMarker -> {
                doc.text(if (event.done) "[x] " else "[ ] ")
            }
        }
    }

    private fun code(text: String) {
        if (doc.table != null) return doc.text(text)
        doc.append(doc.run(text).copy(token = StyleToken.ACCENT))
    }

    private fun start(tag: Tag) {
        when (tag) {
            is Tag.Heading -> {
                doc.blank()
                doc.kind = TextKind.Heading(tag.level)
                doc.push { it.copy(bold = true) }
                doc.due = true
            }

            Tag.Paragraph -> {
                if (doc.lists.isEmpty() && doc.quote == 0) doc.kind = TextKind.Paragraph
            }

            Tag.BlockQuote -> {
                doc.blank()
                doc.quote++
                if (doc.quote == 1) doc.kind = TextKind.Quote
            }

            is Tag.CodeBlock -> {
                doc.blank()
                doc.code = tag.lang to StringBuilder()
            }

            is Tag.List -> {
                openList(tag.start)
            }

            Tag.Item -> {
                doc.openItem()
            }

            else -> {
                startInline(tag)
            }
        }
    }

    private fun startInline(tag: Tag) {
        when (tag) {
            Tag.Emphasis -> {
                doc.push { it.copy(italic = true) }
            }

            Tag.Strong -> {
                doc.push { it.copy(bold = true) }
            }

            Tag.Strikethrough -> {
                doc.push { it.copy(strike = true) }
            }

            is Tag.Link -> {
                doc.push { it.copy(underline = true) }
                if (tag.destination.startsWith("https://") || tag.destination.startsWith("http://")) {
                    doc.link = tag.destination to doc.lineLength
                }
            }

            Tag.Table -> {
                doc.blank()
                doc.table = mutableListOf()
            }

            Tag.TableRow -> {
                doc.table?.add(mutableListOf())
            }

            else -> {}
        }
    }

    private fun openList(start: Long?) {
        if (doc.lists.isEmpty()) {
            doc.blank()
            doc.kind = TextKind.List
        }
        doc.lists += start
    }

    private fun end(tag: Tag) {
        when (tag) {
            is Tag.Heading -> {
                doc.pens.removeLastOrNull()
                doc.blank()
                // What follows is not the heading: only its first line takes the `#` run.
                doc.kind = null
            }

            // Inside a list or quote a paragraph break is just a line break.
            Tag.Paragraph -> {
                if (doc.lists.isEmpty() && doc.quote == 0) doc.blank() else doc.flush()
            }

            Tag.Item -> {
                doc.flush()
            }

            Tag.BlockQuote -> {
                doc.flush()
                doc.quote = (doc.quote - 1).coerceAtLeast(0)
                doc.blank()
            }

            is Tag.CodeBlock -> {
                closeCode()
            }

            is Tag.List -> {
                closeList()
            }

            else -> {
                endInline(tag)
            }
        }
    }

    private fun endInline(tag: Tag) {
        when (tag) {
            Tag.Emphasis, Tag.Strong, Tag.Strikethrough -> {
                doc.pens.removeLastOrNull()
            }

            is Tag.Link -> {
                doc.pens.removeLastOrNull()
                doc.endLink()
            }

            Tag.TableCell -> {
                doc.table?.lastOrNull()?.add(doc.cell.toString())
                doc.cell.clear()
            }

            Tag.Table -> {
                doc.table?.let { rows -> doc.close(Block.Table(rows.map { it.toList() })) }
                doc.table = null
            }

            else -> {}
        }
    }

    private fun closeCode() {
        val (lang, body) = doc.code ?: return
        doc.code = null
        doc.close(Block.Code(lang, highlight(lang, rustLines(body.toString()))))
    }

    private fun closeList() {
        doc.flush()
        doc.lists.removeLastOrNull()
        if (doc.lists.isEmpty()) {
            doc.blank()
            // A quote the list sat in goes on as a quote.
            doc.kind = if (doc.quote > 0) TextKind.Quote else null
        }
    }
}

/** [text]'s lines as Rust's `str::lines` cuts them: no last empty line after a final newline, `\r\n` as one end. */
internal fun rustLines(text: String): List<String> {
    if (text.isEmpty()) return emptyList()
    val lines = text.split('\n').map { it.removeSuffix("\r") }
    return if (text.endsWith('\n')) lines.dropLast(1) else lines
}
