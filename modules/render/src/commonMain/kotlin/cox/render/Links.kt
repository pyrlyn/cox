package cox.render

// Which drawn text is a hyperlink. A renderer marks a span; the terminal layer rewrites the marked cells into OSC 8
// once the frame is drawn. The target comes from the drawn text (an http(s) URL, or a path under the workspace), so
// a link never points anywhere the user cannot read on screen; a plugin's declared target passes the same check.

/** Longest plugin link accepted. */
private const val MAX_LINK_CHARS = 2048
private const val HTTPS = "https://"
private const val HTTP = "http://"

/** This span marked as a link whose target is its own text. */
public fun Span.marked(): Span = copy(link = Link.Shown)

/**
 * This span as a link to [target], a plugin's declared link: an `https://` URL or a relative path with an optional
 * `:line`. Any other form leaves the span plain. The workspace check waits for [linkTarget], which knows the folder.
 */
public fun Span.linkedTo(target: String): Span = if (pluginForm(target)) copy(link = Link.To(target)) else this

/**
 * The target [link] resolves to for the run [drawn] in the workspace [cwd], or null when it may not be linked. A
 * declared target hides where it goes, so [hidesTarget] tells the surface to underline it when it cannot emit OSC 8.
 */
public fun resolveLink(
    link: Link,
    drawn: String,
    cwd: String,
): String? =
    when (link) {
        Link.Shown -> linkTarget(drawn.trimEnd(), cwd)
        is Link.To -> if (pluginForm(link.target)) linkTarget(link.target, cwd) else null
    }

/** Whether a surface without OSC 8 should underline the run: its target is not the drawn text. */
public val Link.hidesTarget: Boolean get() = this is Link.To

/**
 * The link target for drawn [text]: the URL itself, or `file://` and the path under [cwd] with `#L<n>` from a `:n`
 * suffix. Null for anything else, including a character that could end the escape early, and a path that leaves
 * [cwd] once `.` and `..` are resolved.
 */
public fun linkTarget(
    text: String,
    cwd: String,
): String? {
    if (text.isEmpty() || text.any { it.isISOControl() || it.isWhitespace() }) return null
    return if (text.startsWith(HTTPS) || text.startsWith(HTTP)) text else fileTarget(text, cwd)
}

private fun fileTarget(
    text: String,
    cwd: String,
): String? {
    val (path, line) = splitLine(text)
    val full = normalize(if (path.startsWith('/')) path else "$cwd/$path")
    val inside = cwd.startsWith('/') && (full == normalize(cwd) || full.startsWith(normalize(cwd).trimEnd('/') + "/"))
    return if (inside) "file://$full" + line?.let { "#L$it" }.orEmpty() else null
}

private fun splitLine(text: String): Pair<String, String?> {
    val colon = text.lastIndexOf(':')
    val number = text.substring(colon + 1)
    val isLine = colon > 0 && number.isNotEmpty() && number.all(Char::isDigit) && number.toUIntOrNull() != null
    return if (isLine) text.substring(0, colon) to number else text to null
}

/** `.` and `..` resolved lexically: nothing here touches the disk. */
private fun normalize(path: String): String {
    val parts = ArrayDeque<String>()
    for (part in path.split('/')) {
        when (part) {
            "", "." -> Unit
            ".." -> parts.removeLastOrNull()
            else -> parts.addLast(part)
        }
    }
    return parts.joinToString("/", prefix = "/")
}

private fun pluginForm(link: String): Boolean {
    val clean =
        link.isNotEmpty() && link.length <= MAX_LINK_CHARS && link.none { it.isISOControl() || it.isWhitespace() }
    return clean && if (link.startsWith(HTTPS)) link.length > HTTPS.length else relativePath(splitLine(link).first)
}

/** A path that stays a path relative to the workspace: no root, no scheme or drive, no Windows separator. */
private fun relativePath(path: String): Boolean =
    path.isNotEmpty() && !path.startsWith('/') && ':' !in path && '\\' !in path
