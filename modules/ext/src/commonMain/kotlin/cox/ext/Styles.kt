package cox.ext

import kotlinx.io.files.Path

/** One output style: the Markdown the model sees once `/style` picks it. The file name is its name by default. */
public data class Style(
    public val name: String,
    public val description: String,
    public val body: String,
    public val path: String,
)

/**
 * Output styles: Markdown files that change tone without touching the cached prefix. The core appends the chosen body
 * after the cache breakpoint; this only finds the files.
 */
public object Styles {
    private const val MAX_NAME = 64

    /** `~/.cox/output-styles`, `<project>/.claude/output-styles`, `<project>/.cox/output-styles`; later wins. */
    public fun dirs(
        coxHome: Path?,
        project: Path?,
    ): List<Path> =
        listOfNotNull(
            coxHome?.let { Path(it, "output-styles") },
            project?.let { Path(it, ".claude", "output-styles") },
            project?.let { Path(it, ".cox", "output-styles") },
        )

    /** Every `*.md` of each folder. A file without a header is a plain body named for the file. */
    public fun discover(
        dirs: List<Path>,
        headers: HeaderReader,
    ): Found<Style> {
        val found =
            discoverIn(kind = "output style", dirs = dirs, paths = Disk::markdown, name = Style::name) {
                parse(it, headers)
            }
        return found
    }

    private fun parse(
        path: Path,
        headers: HeaderReader,
    ): Style {
        val text = readOrThrow(path)
        val (header, body) =
            try {
                FrontMatter.parse(text, headers)
            } catch (_: NoFrontMatter) {
                Header(kotlinx.serialization.json.JsonObject(emptyMap())) to text
            }
        val name = header.string("name") ?: path.name.removeSuffix(".md")
        if (!validName(name)) {
            throw ExtException("name `$name` must be 1–64 letters, digits, spaces, hyphens or underscores")
        }
        val trimmed = body.trim()
        if (trimmed.isEmpty()) throw ExtException("empty body")
        return Style(name, header.string("description").orEmpty(), trimmed, path.toString())
    }

    // A name travels in `/style <name>` and inside an attribute, so it stays one token the parser joins back.
    private fun validName(name: String): Boolean =
        name.isNotEmpty() &&
            name.length <= MAX_NAME &&
            !name.startsWith(' ') &&
            !name.endsWith(' ') &&
            name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in " -_" }
}
