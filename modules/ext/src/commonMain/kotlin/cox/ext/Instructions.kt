package cox.ext

import kotlinx.io.files.Path
import kotlinx.io.files.SystemPathSeparator

/** Where the instruction files are looked for. Outside a repository [gitRoot] is `null` and only [cwd] is searched. */
public data class InstructionRoots(
    public val coxHome: Path?,
    public val claudeHome: Path?,
    public val gitRoot: Path?,
    public val cwd: Path,
)

/** The assembled block and what to tell the user about it. */
public data class LoadedInstructions(
    /** `# Instructions\n## <path>\n<body>…`; empty when no file exists. */
    public val block: String = "",
    /** The files that made it in, as the block names them, in load order. */
    public val files: List<String> = emptyList(),
    /** Dropped files and include cycles, one line each. */
    public val notices: List<String> = emptyList(),
)

/**
 * The `AGENTS.md` and `CLAUDE.md` chain: which files load, in what order, under what budget, and how `@path` includes
 * expand. The caller resolves the homes, the git root and the working directory; nothing here reads config or the
 * environment. The block is byte-stable for a given tree, which the cached prefix of every request relies on.
 */
public object Instructions {
    /** Per-directory candidates, in load order: `CLAUDE.local.md` last, so a personal file has the last word. */
    private val PER_DIR = listOf("AGENTS.md", "CLAUDE.md", ".cox/AGENTS.md", ".claude/CLAUDE.md", "CLAUDE.local.md")

    /** `@path` includes nest at most this deep; the top-level file is depth 0. */
    private const val MAX_DEPTH = 3

    /** One token per four bytes: a rough cut for a budget guard, the estimate cox uses before a provider counts. */
    private const val BYTES_PER_TOKEN = 4

    /** Loads the chain of [roots] under [budgetTokens]. */
    public fun load(
        roots: InstructionRoots,
        budgetTokens: Int,
    ): LoadedInstructions {
        val seen = mutableSetOf<String>()
        val sections = mutableListOf<String>()
        val files = mutableListOf<String>()
        val notices = mutableListOf<String>()
        var spent = 0
        // A file reached twice (a symlink, or the cwd being the git root) loads once, at its first place.
        val readable =
            candidates(roots)
                .mapNotNull { path -> Disk.canonical(path)?.let { path to it } }
                .filter { (_, canonical) -> seen.add(canonical.toString()) }
                .mapNotNull { (path, canonical) -> Disk.text(canonical)?.let { Triple(path, canonical, it) } }
        for ((path, canonical, raw) in readable) {
            val name = display(path, roots)
            val body = expand(raw, canonical, mutableListOf(canonical), notices)
            val section = "## $name\n${body.trimEnd()}\n"
            val cost = tokens(section)
            if (spent + cost > budgetTokens) {
                notices +=
                    "instruction file $name dropped: $cost tokens would exceed the $budgetTokens-token budget"
            } else {
                spent += cost
                files += name
                sections += section
            }
        }
        val block = if (sections.isEmpty()) "" else "# Instructions\n" + sections.joinToString("\n")
        return LoadedInstructions(block, files, notices)
    }

    /** The git root down to [InstructionRoots.cwd], inclusive; the working directory alone outside the root. */
    public fun directoryChain(roots: InstructionRoots): List<Path> {
        val root = roots.gitRoot ?: return listOf(roots.cwd)
        val rootText = root.toString()
        val cwdText = roots.cwd.toString()
        val prefix = rootText.trimEnd(SystemPathSeparator) + SystemPathSeparator
        return when {
            cwdText == rootText -> {
                listOf(root)
            }

            cwdText.startsWith(prefix) -> {
                val parts = cwdText.removePrefix(prefix).split(SystemPathSeparator).filter { it.isNotEmpty() }
                parts.runningFold(root) { dir, part -> Path(dir, part) }
            }

            else -> {
                listOf(roots.cwd)
            }
        }
    }

    private fun tokens(text: String): Int = (text.encodeToByteArray().size + BYTES_PER_TOKEN - 1) / BYTES_PER_TOKEN

    private fun candidates(roots: InstructionRoots): List<Path> =
        listOfNotNull(roots.coxHome?.let { Path(it, "AGENTS.md") }, roots.claudeHome?.let { Path(it, "CLAUDE.md") }) +
            directoryChain(roots).flatMap { dir -> PER_DIR.map { name -> name.split('/').fold(dir, ::Path) } }

    // As the block names it: relative to the git root when under it.
    private fun display(
        path: Path,
        roots: InstructionRoots,
    ): String {
        val text = path.toString()
        val root = roots.gitRoot?.toString()?.trimEnd(SystemPathSeparator) ?: return text
        return text.removePrefix(root + SystemPathSeparator).takeIf { it != text } ?: text
    }

    // `@path` words (Claude's include syntax), read against the folder of the file holding them. A word that names
    // no readable file stays as written, so an e-mail address or a decorator is never touched.
    private fun expand(
        text: String,
        file: Path,
        stack: MutableList<Path>,
        notices: MutableList<String>,
    ): String {
        val dir = file.parent ?: file
        return text.lines().joinToString("\n") { line -> expandLine(line, dir, stack, notices) }
    }

    private fun expandLine(
        line: String,
        dir: Path,
        stack: MutableList<Path>,
        notices: MutableList<String>,
    ): String {
        val out = StringBuilder()
        var rest = line
        while (true) {
            val at = rest.indexOf('@')
            if (at < 0) break
            val wordStart = at == 0 || rest[at - 1].isWhitespace()
            val end = (at until rest.length).firstOrNull { rest[it].isWhitespace() } ?: rest.length
            val word = rest.substring(at + 1, end)
            val target = if (wordStart) target(word, dir) else null
            if (target != null) {
                out.append(rest, 0, at).append(include(target, word, stack, notices))
            } else {
                out.append(rest, 0, end)
            }
            rest = rest.substring(end)
        }
        return out.append(rest).toString()
    }

    private fun target(
        word: String,
        dir: Path,
    ): Path? {
        if (word.isEmpty()) return null
        val raw = Path(word)
        return Disk.canonical(if (raw.isAbsolute) raw else Path(dir, word))?.takeIf(Disk::isFile)
    }

    private fun include(
        canonical: Path,
        word: String,
        stack: MutableList<Path>,
        notices: MutableList<String>,
    ): String {
        val refused =
            when {
                stack.any { it.toString() == canonical.toString() } -> {
                    "instruction include cycle: " + (stack + canonical).joinToString(" → ") { it.name }
                }

                stack.size > MAX_DEPTH -> {
                    "instruction include @$word skipped: deeper than $MAX_DEPTH levels"
                }

                else -> {
                    null
                }
            }
        refused?.let { notices += it }
        val text = Disk.text(canonical)?.takeIf { refused == null } ?: return "@$word"
        stack += canonical
        val body = expand(text, canonical, stack, notices)
        stack.removeAt(stack.lastIndex)
        return body.trimEnd()
    }
}
