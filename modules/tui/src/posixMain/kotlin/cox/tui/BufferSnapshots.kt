package cox.tui

import tessera.core.Buffer
import tessera.core.Color
import tessera.core.Style
import tessera.core.graphemeWidth

/**
 * The two text forms the archive kept its screen snapshots in, written from a tessera [Buffer] so a test compares a
 * frame with an archive snapshot byte for byte (k6-tui.md, "The exit check is a ledger").
 *
 * ratatui reset the cells a wide character covers (a space in the default style), where tessera leaves an empty
 * continuation cell in the character's style; both forms write such a cell as ratatui held it.
 */
public object BufferSnapshots {
    private val ansiNames =
        listOf(
            "Black",
            "Red",
            "Green",
            "Yellow",
            "Blue",
            "Magenta",
            "Cyan",
            "Gray",
            "DarkGray",
            "LightRed",
            "LightGreen",
            "LightYellow",
            "LightBlue",
            "LightMagenta",
            "LightCyan",
            "White",
        )

    /** ratatui's modifier flags in their bit order. */
    private val modifiers: List<Pair<String, (Style) -> Boolean>> =
        listOf(
            "BOLD" to Style::isBold,
            "DIM" to Style::isDim,
            "ITALIC" to Style::isItalic,
            "UNDERLINED" to Style::isUnderline,
            "REVERSED" to Style::isReverse,
            "CROSSED_OUT" to Style::isStrikethrough,
        )

    private fun symbol(
        buffer: Buffer,
        x: Int,
        y: Int,
    ): String = buffer.symbol(x, y).ifEmpty { " " }

    /** The plain form (the archive's `buffer_to_string`): every row's symbols, trailing spaces trimmed. */
    public fun plain(buffer: Buffer): String =
        (0 until buffer.height).joinToString("\n") { y ->
            (0 until buffer.width).joinToString("") { x -> symbol(buffer, x, y) }.trimEnd()
        }

    /**
     * ratatui's `Debug` form of a buffer: the rows quoted, then each change of style with its position. The snapshots
     * that keep it are the ones whose point is each cell's colour.
     */
    public fun debug(buffer: Buffer): String {
        val out =
            StringBuilder("Buffer {\n    area: Rect { x: 0, y: 0, width: ${buffer.width}, height: ${buffer.height} }")
        if (buffer.width == 0 || buffer.height == 0) return out.append("\n}").toString()
        out.append(",\n    content: [\n")
        val styles = mutableListOf<String>()
        var last: String? = null
        for (y in 0 until buffer.height) {
            val hidden = mutableListOf<String>()
            var skip = 0
            out.append("        \"")
            for (x in 0 until buffer.width) {
                val sym = symbol(buffer, x, y)
                if (skip == 0) out.append(sym) else hidden += "($x, ${quoted(sym)})"
                skip = (maxOf(skip, graphemeWidth(sym)) - 1).coerceAtLeast(0)
                // Compared as printed: tessera tells an unset attribute from a false one, ratatui does not.
                val covered = buffer.symbol(x, y) == Buffer.CONTINUATION
                val style = styleText(if (covered) Style.Default else buffer.style(x, y))
                if (style != last) styles += "x: $x, y: $y, $style,"
                last = style
            }
            out.append("\",")
            if (hidden.isNotEmpty()) out.append(" // hidden by multi-width symbols: [${hidden.joinToString(", ")}]")
            out.append('\n')
        }
        out.append("    ],\n    styles: [\n")
        styles.forEach { out.append("        ").append(it).append('\n') }
        return out.append("    ]\n}").toString()
    }

    private fun styleText(style: Style): String {
        val flags = modifiers.filter { (_, on) -> on(style) }.joinToString(" | ") { it.first }.ifEmpty { "NONE" }
        return "fg: ${color(style.fg)}, bg: ${color(style.bg)}, underline: Reset, modifier: $flags"
    }

    private fun color(c: Color?): String =
        when (c) {
            null, Color.Default -> "Reset"
            is Color.Ansi -> ansiNames[c.index]
            is Color.Indexed -> "Indexed(${c.index})"
            is Color.Rgb -> "Rgb(${c.r}, ${c.g}, ${c.b})"
        }

    /** Rust's `Debug` of a string. */
    private fun quoted(s: String): String =
        buildString {
            append('"')
            for (ch in s) {
                when {
                    ch == '"' || ch == '\\' -> append('\\').append(ch)
                    ch == '\n' -> append("\\n")
                    ch == '\r' -> append("\\r")
                    ch == '\t' -> append("\\t")
                    ch == '\u0000' -> append("\\0")
                    ch.isISOControl() -> append("\\u{").append(ch.code.toString(HEX)).append('}')
                    else -> append(ch)
                }
            }
            append('"')
        }

    private const val HEX = 16
}
