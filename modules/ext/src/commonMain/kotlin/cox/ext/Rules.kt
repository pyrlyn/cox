package cox.ext

import cox.glob.Glob
import cox.glob.GlobException
import cox.sanitize.sanitize
import kotlinx.io.files.Path
import kotlinx.io.files.SystemPathSeparator

/** One path rule that parsed. [body] is sanitized and framed already: repository text, not a system instruction. */
public class Rule internal constructor(
    public val globs: List<String>,
    public val body: String,
    /** The rule file, relative to its project root, `/`-separated. */
    public val source: String,
    private val compiled: List<Glob>,
) {
    /** Whether [path] or any of its trailing parts matches a glob, so an absolute path matches like a relative one. */
    public fun matches(path: String): Boolean {
        var rest = normalize(path)
        while (true) {
            if (rest.isNotEmpty() && compiled.any { it.matches(rest) }) return true
            val slash = rest.indexOf('/')
            if (slash < 0 || slash == rest.lastIndex) return false
            rest = rest.substring(slash + 1)
        }
    }

    private fun normalize(path: String): String {
        var rest = path.replace('\\', '/')
        while (rest.startsWith("./")) rest = rest.removePrefix("./")
        return rest.trimStart('/')
    }
}

/**
 * Path-scoped project rules: `.cox/rules/<name>.md` and `.claude/rules/<name>.md` stay out of the cached prefix until a
 * tool touches a file their `paths` globs name. They are apart from the instruction files, which load once, because a
 * rule that joined that block would change the cached prefix the first time a matching file was touched.
 */
public object Rules {
    private val DIRS = listOf(".cox", ".claude")
    private const val RULES_DIR = "rules"

    /** Every rule file under [roots]. Read again on each request, so a file added during the session counts. */
    public fun load(
        roots: List<Path>,
        headers: HeaderReader,
    ): Found<Rule> {
        val rules = mutableListOf<Rule>()
        val notices = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        val files =
            roots.mapNotNull(Disk::canonical).flatMap { root ->
                DIRS
                    .flatMap { dir -> Disk.list(Path(root, dir, RULES_DIR)).filter { it.name.endsWith(".md") } }
                    .map { root to it }
            }
        for ((root, path) in files) {
            val canonical = underRoot(root, path)
            when {
                canonical == null -> {
                    notices += "$path: skipped (not a file under the project root)"
                }

                seen.add(canonical.toString()) -> {
                    readInto(relative(root, canonical), canonical, headers, rules, notices)
                }
            }
        }
        return Found(rules, notices)
    }

    private fun readInto(
        source: String,
        path: Path,
        headers: HeaderReader,
        rules: MutableList<Rule>,
        notices: MutableList<String>,
    ) {
        try {
            rules += read(source, path, headers)
        } catch (e: ExtException) {
            notices += "$source: ${e.message}"
        }
    }

    /** The rules any of [touched] matches. */
    public fun matching(
        touched: List<String>,
        rules: List<Rule>,
    ): List<Rule> = rules.filter { rule -> touched.any(rule::matches) }

    // A symlink out of the root would otherwise put a file the repository does not hold into the prompt.
    private fun underRoot(
        root: Path,
        path: Path,
    ): Path? {
        val canonical = Disk.canonical(path)?.takeIf(Disk::isFile) ?: return null
        val prefix = root.toString().trimEnd(SystemPathSeparator) + SystemPathSeparator
        return canonical.takeIf { it.toString().startsWith(prefix) }
    }

    private fun relative(
        root: Path,
        path: Path,
    ): String =
        path
            .toString()
            .removePrefix(root.toString().trimEnd(SystemPathSeparator) + SystemPathSeparator)
            .replace('\\', '/')

    private fun read(
        source: String,
        path: Path,
        headers: HeaderReader,
    ): Rule {
        val (header, body) = FrontMatter.parse(readOrThrow(path), headers)
        val globs = header.names("paths")
        val text = body.trim()
        val problem =
            when {
                globs.isEmpty() -> "no paths globs"
                text.isEmpty() -> "empty body"
                else -> null
            }
        if (problem != null) throw ExtException(problem)
        return Rule(globs, frame(source, text), source, globs.map(::compile))
    }

    private fun compile(glob: String): Glob =
        try {
            Glob.compile(glob)
        } catch (e: GlobException) {
            throw ExtException(e.message ?: "bad glob", e)
        }

    // The model sees a project rule, never a block that looks like the system prompt.
    private fun frame(
        source: String,
        body: String,
    ): String {
        val name = source.map { if (it in "\"\n\r<>") '_' else it }.joinToString("")
        return "<project_rule source=\"$name\">\n${sanitize(body).trimEnd()}\n</project_rule>\n"
    }
}
