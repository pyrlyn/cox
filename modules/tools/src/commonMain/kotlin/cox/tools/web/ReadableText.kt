package cox.tools.web

import cox.sanitize.appendCp

private const val COMMENT_OPEN = "<!--"
private const val COMMENT_CLOSE = "-->"
private const val MAX_ENTITY_LENGTH = 10
private const val HEX = 16
private const val LAST_CODE_POINT = 0x10FFFF

// Half a character each; a page that names one alone names nothing.
private val SURROGATES = Char.MIN_SURROGATE.code..Char.MAX_SURROGATE.code

/** Elements whose content is the site's furniture, not the page. */
private val DROPPED =
    setOf(
        "script",
        "style",
        "noscript",
        "nav",
        "header",
        "footer",
        "aside",
        "svg",
        "template",
        "iframe",
        "form",
        "button",
    )

private val HEADING = Regex("h[1-6]")
private val PARAGRAPHS =
    setOf("p", "div", "section", "blockquote", "tr", "ul", "ol", "table", "dl", "dd", "dt")
private val ENTITIES = mapOf("amp" to '&', "lt" to '<', "gt" to '>', "quot" to '"', "apos" to '\'', "nbsp" to ' ')

/**
 * [html] as text to read: its headings, paragraphs, lists and code, without the navigation, scripts and styles
 * around them. A walk over the tags, not an HTML parser; broken markup costs structure, never a failure.
 */
internal fun readableText(html: String): String {
    val title = between(html, "title")?.substringAfter('>')?.let { unescaped(it).trim() }.orEmpty()
    val body = listOf("main", "article", "body").firstNotNullOfOrNull { between(html, it) } ?: html
    val text = TagWalk(body).run()
    return if (title.isEmpty()) text else "# $title\n\n$text"
}

/** From the first `<name` to the `</name>` after it; the opening tag's attributes come along. */
private fun between(
    html: String,
    name: String,
): String? {
    val start = html.indexOf("<$name", ignoreCase = true)
    val end = if (start < 0) -1 else html.indexOf("</$name>", start, ignoreCase = true)
    return if (end < 0) null else html.substring(start, end)
}

private class TagWalk(
    private val html: String,
) {
    private val out = StringBuilder()
    private var at = 0
    private var preformatted = false

    fun run(): String {
        while (at < html.length) {
            val open = html.indexOf('<', at).let { if (it < 0) html.length else it }
            text(html.substring(at, open))
            at = open
            if (at < html.length) markup()
        }
        return tidy(out)
    }

    private fun markup() {
        if (html.startsWith(COMMENT_OPEN, at)) {
            at = past(COMMENT_CLOSE, at)
            return
        }
        val end = past(">", at)
        val tag = html.substring(at + 1, end).removeSuffix(">")
        at = end
        val closing = tag.startsWith('/')
        val name = tag.removePrefix("/").takeWhile { !it.isWhitespace() && it != '/' }.lowercase()
        if (name in DROPPED && !closing) {
            val close = html.indexOf("</$name", at, ignoreCase = true)
            at = if (close < 0) html.length else past(">", close)
        } else {
            tag(name, closing)
        }
    }

    // The index after the next [mark]; the end of the page when it never comes.
    private fun past(
        mark: String,
        from: Int,
    ): Int = html.indexOf(mark, from).let { if (it < 0) html.length else it + mark.length }

    private fun tag(
        name: String,
        closing: Boolean,
    ) {
        when {
            HEADING.matches(name) -> {
                out.append("\n\n")
                if (!closing) out.append("#".repeat(name.last().digitToInt())).append(' ')
            }

            name in PARAGRAPHS -> {
                out.append("\n\n")
            }

            name == "br" -> {
                out.append('\n')
            }

            name == "li" && !closing -> {
                out.append("\n- ")
            }

            name == "td" || name == "th" -> {
                out.append('\t')
            }

            name == "pre" -> {
                fence(closing)
            }

            name == "code" && !preformatted -> {
                out.append('`')
            }
        }
    }

    private fun fence(closing: Boolean) {
        preformatted = !closing
        if (closing) out.setLength(out.indexOfLast { it != '\n' } + 1)
        out.append("\n```\n")
    }

    private fun text(raw: String) {
        if (preformatted) {
            out.append(unescaped(raw))
            return
        }
        // White space collapses to one space, and stays only where it was: `First <b>bold</b> word`.
        val words = raw.split(' ', '\n', '\t', '\r').filter { it.isNotEmpty() }
        val startsApart = raw.firstOrNull()?.isWhitespace() == true
        if (startsApart && out.isNotEmpty() && !out.last().isWhitespace()) out.append(' ')
        out.append(words.joinToString(" ") { unescaped(it) })
        if (words.isNotEmpty() && raw.last().isWhitespace()) out.append(' ')
    }
}

/** [text] without trailing spaces and with one blank line at most between two others. */
private fun tidy(text: CharSequence): String {
    val kept = ArrayList<String>()
    for (line in text.lineSequence().map { it.trimEnd() }) {
        if (line.isNotEmpty() || kept.lastOrNull()?.isNotEmpty() == true) kept += line
    }
    return kept.joinToString("\n").trim()
}

/** The entities that matter in prose and code, and the numeric ones; any other stays as written. */
private fun unescaped(text: String): String {
    if ('&' !in text) return text
    val out = StringBuilder(text.length)
    var at = 0
    while (at < text.length) {
        val end = if (text[at] == '&') entityEnd(text, at) else -1
        val decoded = if (end < 0) null else entity(text.substring(at + 1, end))
        if (decoded == null) out.append(text[at]) else out.appendCp(decoded)
        at = if (decoded == null) at + 1 else end + 1
    }
    return out.toString()
}

// The `;` that ends the entity at [start], looked for only as far as an entity can reach.
private fun entityEnd(
    text: String,
    start: Int,
): Int = (start + 1..minOf(start + MAX_ENTITY_LENGTH, text.lastIndex)).firstOrNull { text[it] == ';' } ?: -1

private fun entity(name: String): Int? {
    val digits = name.removePrefix("#")
    return when {
        digits == name -> ENTITIES[name]?.code
        digits.startsWith('x', ignoreCase = true) -> digits.drop(1).toIntOrNull(HEX)
        else -> digits.toIntOrNull()
    }?.takeIf { it in 0..LAST_CODE_POINT && it !in SURROGATES }
}
