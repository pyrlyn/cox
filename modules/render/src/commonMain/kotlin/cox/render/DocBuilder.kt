package cox.render

/**
 * The blocks being built and where the parse stands: the open line, the inherited run style, the open lists, code
 * block, table, quote depth and link. [MarkdownRenderer] drives it from the events.
 */
internal class DocBuilder(
    private val glyphs: Glyphs,
) {
    val blocks = mutableListOf<Block>()

    /** Whether the last block is a [Block.Text] still taking lines. */
    private var open = false

    /** What the next [Block.Text] opens as; null reads as a paragraph. */
    var kind: TextKind? = null
    private var line = mutableListOf<StyledSpan>()

    /**
     * The next line is flushed even with no runs: a heading's or an item's first line, still printed for its
     * marker.
     */
    var due = false

    /** The open item's depth and marker, until its first line is flushed. */
    private var item: Pair<Int, String>? = null

    /** Inherited run style, innermost last; its text is unused. */
    val pens = mutableListOf<StyledSpan>()

    /** Next number per open ordered list (null for bullets), innermost last. */
    val lists = mutableListOf<Long?>()

    /** The open code block's language and body. */
    var code: Pair<String, StringBuilder>? = null

    /** The open table's rows; the last row is the one being filled. */
    var table: MutableList<MutableList<String>>? = null

    /** The table cell being filled. */
    val cell = StringBuilder()
    var quote = 0

    /** The open `http(s)` link: its URL and where its text starts in the line. */
    var link: Pair<String, Int>? = null

    fun run(text: String): StyledSpan = (pens.lastOrNull() ?: StyledSpan("")).copy(text = text)

    fun push(set: (StyledSpan) -> StyledSpan) {
        pens += set(run(""))
    }

    fun text(s: String) {
        val body = code?.second
        when {
            body != null -> body.append(s)
            table != null -> cell.append(s)
            else -> line += run(s)
        }
    }

    /** Opens an item of the innermost list: a bullet, or the list's next number. */
    fun openItem() {
        flush()
        val next = lists.lastOrNull()
        val marker =
            if (next == null) {
                glyphs.bullet
            } else {
                lists[lists.lastIndex] = next + 1
                "$next."
            }
        item = (lists.size - 1).coerceAtLeast(0) to marker
        due = true
    }

    fun append(span: StyledSpan) {
        line += span
    }

    /**
     * Ends the open link. The URL is what becomes a hyperlink, so it is always on screen: an autolink is its own text,
     * any other link gets ` (url)` after its words, so a link cannot hide where it goes.
     */
    fun endLink() {
        val (url, at) = link ?: return
        link = null
        val shown = line.drop(at).joinToString("") { it.text }
        if (shown == url) {
            for (i in at until line.size) line[i] = line[i].copy(link = url)
            return
        }
        line += run(" (")
        line += run(url).copy(link = url)
        line += run(")")
    }

    fun flush() {
        if (line.isEmpty() && !due) return
        due = false
        val (depth, marker) = item ?: ((lists.size - 1).coerceAtLeast(0) to "")
        item = null
        val done = TextLine(quote, depth, marker, line)
        line = mutableListOf()
        if (!open) {
            blocks += Block.Text(kind ?: TextKind.Paragraph, emptyList())
            open = true
        }
        val last = blocks.last() as Block.Text
        blocks[blocks.lastIndex] = last.copy(lines = last.lines + done)
    }

    /** Ends the open line and the block it belongs to. */
    fun blank() {
        flush()
        open = false
    }

    /** Adds a block laid out whole; its start already ended the one before it. */
    fun close(block: Block) {
        blocks += block
        open = false
    }

    val lineLength: Int get() = line.size
}
