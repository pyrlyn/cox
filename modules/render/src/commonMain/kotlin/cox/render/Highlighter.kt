package cox.render

import cox.syntax.Grammar
import cox.syntax.HighlightEngine

/** A stretch of one row and the highlight capture that names it, or null for none. */
public data class HighlightRun(
    public val text: String,
    public val capture: String?,
)

/**
 * What highlighting rendering needs: rows of source read as a language [token] names (a name, an extension or a
 * file name), as runs per row. Null when no grammar reads the token, and the rows print plain, as the archive printed
 * a language syntect did not know.
 */
public fun interface Highlighter {
    public fun highlight(
        token: String,
        rows: List<String>,
    ): List<List<HighlightRun>>?

    public companion object {
        /** Highlights nothing: every row prints plain. */
        public val NONE: Highlighter = Highlighter { _, _ -> null }
    }
}

/**
 * [Highlighter] over a `:syntax` engine. The rows go through as one source so a string or comment spanning rows keeps
 * its colour, and come back cut at every newline.
 */
public class SyntaxHighlighter(
    private val engine: HighlightEngine,
) : Highlighter {
    override fun highlight(
        token: String,
        rows: List<String>,
    ): List<List<HighlightRun>>? {
        val stretches = Grammar.forToken(token)?.let { engine.highlight(it, rows.joinToString("\n")) } ?: return null
        val out = mutableListOf(mutableListOf<HighlightRun>())
        for (stretch in stretches) {
            stretch.text.split('\n').forEachIndexed { i, piece ->
                if (i > 0) out += mutableListOf<HighlightRun>()
                if (piece.isNotEmpty()) out.last() += HighlightRun(piece, stretch.capture)
            }
        }
        return out
    }
}

/**
 * The token a file is highlighted by: its extension, or its name when it has none (`Dockerfile`); null for a dotfile
 * or a path without a name.
 */
public fun fileToken(path: String): String? {
    val name = path.substringAfterLast('/').substringAfterLast('\\')
    val dot = name.lastIndexOf('.')
    return when {
        name.isEmpty() || dot == 0 -> null
        dot < 0 -> name
        else -> name.substring(dot + 1).ifEmpty { null }
    }
}

/**
 * [rows] highlighted as [token] in [theme], one styled line per row; with [light], every run also carries its colour
 * under that theme. Shared by fenced blocks, file-shaped tool output and diff bodies, so all three colour alike. A
 * token no grammar reads gives each row as one plain run, and an empty row no run.
 */
public fun highlightRuns(
    token: String,
    rows: List<String>,
    highlighter: Highlighter,
    theme: SyntaxTheme,
    light: SyntaxTheme? = null,
): List<StyledLine> =
    highlighted(token, rows, highlighter, theme, light)
        ?: rows.map { if (it.isEmpty()) emptyList() else listOf(StyledSpan(it)) }

/** [rows] highlighted as [highlightRuns] does, or null when no grammar reads [token]. */
internal fun highlighted(
    token: String,
    rows: List<String>,
    highlighter: Highlighter,
    theme: SyntaxTheme,
    light: SyntaxTheme? = null,
): List<StyledLine>? {
    val runs = highlighter.highlight(token, rows)?.takeIf { it.size == rows.size } ?: return null
    return runs.map { row ->
        row.map { StyledSpan(it.text, rgb = theme.color(it.capture), light = light?.color(it.capture)) }
    }
}
