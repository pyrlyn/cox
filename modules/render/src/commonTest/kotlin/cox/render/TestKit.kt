package cox.render

import cox.sanitize.DisplayWidth

/**
 * Display width close enough to the terminal's for these tests: combining marks and joiners take no column, East
 * Asian wide letters and emoji two, everything else one.
 */
internal val COLUMNS: DisplayWidth =
    DisplayWidth { text -> text.codePointTexts().sumOf { columnsOf(codePoint(it)) } }

private fun codePoint(text: String): Int =
    if (text.length == 2) (text[0].code - 0xD800 shl 10) + (text[1].code - 0xDC00) + 0x10000 else text[0].code

private fun columnsOf(c: Int): Int =
    when {
        c in 0x300..0x36F || c == 0x200D || c in 0xFE00..0xFE0F -> 0
        c in 0x1100..0x115F || c in 0x2E80..0xA4CF || c in 0xAC00..0xD7A3 || c in 0xF900..0xFAFF -> 2
        c in 0xFF00..0xFF60 || c in 0xFFE0..0xFFE6 || c in 0x1F300..0x1FAFF || c >= 0x20000 -> 2
        else -> 1
    }

private val WORDS = Regex("""\w+|\s+|[^\w\s]""")
private val KEYWORDS = setOf("fn", "let", "const")

/**
 * A highlighter for Rust only: keywords get `keyword`, a name before `(` gets `function`, the rest no capture, each
 * word and each punctuation mark its own run, as tree-sitter cuts them.
 */
internal val SCRIPTED: Highlighter =
    Highlighter { token, rows ->
        if (token !in setOf("rs", "rust")) return@Highlighter null
        rows.map { row ->
            val words = WORDS.findAll(row).map { it.value }.toList()
            words.mapIndexed { i, word ->
                val capture =
                    when {
                        word in KEYWORDS -> "keyword"
                        words.getOrNull(i + 1) == "(" -> "function"
                        else -> null
                    }
                HighlightRun(word, capture)
            }
        }
    }

internal fun look(
    glyphs: Glyphs = Glyphs.UNICODE,
    width: Int = 80,
): Look = Look(width = width, columns = COLUMNS, highlighter = SCRIPTED, glyphs = glyphs, showDiffs = true)

internal fun List<Line>.texts(): List<String> = map { it.text }
