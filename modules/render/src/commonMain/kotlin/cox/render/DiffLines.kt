package cox.render

import cox.protocol.Diff
import cox.sanitize.DisplayWidth

// A unified diff as coloured lines under a `± path  +n −m` header, collapsible to the header alone. A replaced line
// pair shows which words changed; a wide viewport splits old and new into two panes. The edit card, the approval
// modal and the `Ctrl+G` view all print through here; the parse, the pairing and the word diff are the model's.

private const val TAB = "    "

/** The header, and the hunks when [Look.showDiffs], laid out for [Look.width] and [Look.diff]. */
public fun diffLines(
    diff: Diff,
    look: Look,
): List<Line> {
    val (added, removed) = diffCounts(diff.unified)
    val g = look.glyphs
    val header = Line.styled("  ${g.diff} ${diff.path}  +$added ${g.minus}$removed", Style.BOLD)
    return if (look.showDiffs) {
        listOf(
            header,
        ) + diffBody(diff, look, DiffLayout.pick(look.diff, look.width))
    } else {
        listOf(header)
    }
}

/**
 * The hunks of [diff] without the header, in [layout]. Bodies are highlighted by the file's name, as a fenced block
 * is; a replaced pair shows its word diff instead. The add and remove colour stays on the marker column, so a theme
 * can never hide what a line does.
 */
public fun diffBody(
    diff: Diff,
    look: Look,
    layout: DiffLayout,
): List<Line> {
    val (rows, texts) = parseDiff(diff.unified)
    val aligned = align(rows)
    val token = fileToken(diff.path)
    val bodies: MutableList<List<Span>?> =
        (token?.let { highlighted(it, texts, look.highlighter, look.syntax) }?.map(::styledSpans) ?: emptyList())
            .let { lines -> MutableList(texts.size) { lines.getOrNull(it) } }
    val del = Style(fg = look.colors.diffDel)
    val add = Style(fg = look.colors.diffAdd)
    for (pair in replaced(rows, aligned, texts)) {
        val (o, n) = pair.words ?: (null to null)
        bodies[pair.old] = o?.let { marked(texts[pair.old], it, del) }
        bodies[pair.new] = n?.let { marked(texts[pair.new], it, add) }
    }
    val printer = DiffPrinter(rows, bodies, look)
    return when (layout) {
        DiffLayout.Stacked -> rows.map(printer::stacked)
        is DiffLayout.Side -> aligned.map { printer.side(it, layout) }
    }
}

private fun styledSpans(line: StyledLine): List<Span> =
    line.map {
        Span(
            it.text,
            it.rgb?.let { rgb -> Style(fg = rgb) } ?: Style.PLAIN,
        )
    }

/** One side of a replaced pair: its changed [words] in [changed] (the add or remove colour), the shared words dim. */
private fun marked(
    text: String,
    words: List<WordRange>,
    changed: Style,
): List<Span> {
    val spans = mutableListOf<Span>()
    var at = 0
    for (w in words) {
        merge(spans, text.substring(at, w.start), Style.DIM)
        merge(spans, text.substring(w.start, w.end), changed)
        at = w.end
    }
    merge(spans, text.substring(at), Style.DIM)
    return spans
}

/** Appends [text] to the last span when it has the same style, so a word diff is a handful of spans. */
private fun merge(
    spans: MutableList<Span>,
    text: String,
    style: Style,
) {
    if (text.isEmpty()) return
    val last = spans.lastOrNull()
    if (last != null &&
        last.style == style
    ) {
        spans[spans.lastIndex] = last.copy(text = last.text + text)
    } else {
        spans += Span(text, style)
    }
}

/** The style of a whole line by its first characters. */
internal fun diffLineStyle(
    l: String,
    look: Look,
): Style =
    when {
        l.startsWith("+++") || l.startsWith("---") || l.startsWith('\\') -> Style.DIM
        l.startsWith("@@") -> Style(fg = look.colors.diffHunk)
        l.startsWith('+') -> Style(fg = look.colors.diffAdd)
        l.startsWith('-') -> Style(fg = look.colors.diffDel)
        else -> Style.PLAIN
    }

/**
 * [spans] cut or padded to exactly [width] columns, with [ellipsis] where it was cut; tabs become four spaces first
 * so a pane's width is what the terminal draws.
 */
internal fun fit(
    spans: List<Span>,
    width: Int,
    ellipsis: String,
    columns: DisplayWidth,
): List<Span> {
    val expanded = spans.map { it.copy(text = it.text.replace("\t", TAB)) }
    val total = expanded.sumOf { columns.of(it.text) }
    val room = if (total > width) (width - columns.of(ellipsis)).coerceAtLeast(0) else width
    val out = mutableListOf<Span>()
    var used = 0
    for (span in expanded) {
        val kept = StringBuilder()
        var full = false
        for (point in span.text.codePointTexts()) {
            val w = columns.of(point)
            full = used + w > room
            if (full) break
            used += w
            kept.append(point)
        }
        out += span.copy(text = kept.toString())
        if (full) break
    }
    if (total > width) {
        out += Span(ellipsis)
        used += columns.of(ellipsis)
    }
    out += Span(" ".repeat((width - used).coerceAtLeast(0)))
    return out
}

/**
 * A whole-tree patch split at its `diff --git a/x b/y` headers into one [Diff] per file. The path is `y`; the
 * `index` and mode lines stay in the text, where [diffLines] prints them plain.
 */
public fun splitPatch(text: String): List<Diff> {
    val out = mutableListOf<Pair<String, StringBuilder>>()
    for (l in rustLines(text)) {
        if (l.startsWith("diff --git ")) {
            val rest = l.removePrefix("diff --git ")
            val at = rest.lastIndexOf(" b/")
            out += (if (at < 0) rest else rest.substring(at + " b/".length)) to StringBuilder()
        } else {
            out
                .lastOrNull()
                ?.second
                ?.append(l)
                ?.append('\n')
        }
    }
    return out.map { (path, unified) -> Diff(path, unified.toString()) }
}

/** The `Ctrl+G` view: a key line, then every file's headed block, or `no changes`; always expanded. */
public fun diffViewLines(
    text: String,
    look: Look,
): List<Line> {
    val expanded = look.copy(showDiffs = true)
    val sep = look.glyphs.sep
    val out = mutableListOf(Line.styled(" git diff HEAD $sep PageUp/PageDown scroll $sep Esc closes", Style.DIM))
    val files = splitPatch(text)
    if (files.isEmpty()) out += Line.styled("  no changes", Style.DIM)
    files.flatMapTo(out) { diffLines(it, expanded) }
    return out
}
