package cox.search

import cox.glob.Glob
import cox.glob.GlobException

/** One output line as `rg -n --no-heading` prints it, and whether it counts toward a caller's match cap. */
public data class GrepLine(
    /** `path:line:text` for a match, `path-line-text` for context, a bare `--` between groups. */
    public val text: String,
    /** True for a match line; context and `--` lines do not count. */
    public val isMatch: Boolean,
)

private const val BREAK = "--"
private const val NUL: Byte = 0

/**
 * A compiled content search: the [regex], the file filter and the lines of context around each match.
 *
 * The regex is `kotlin.text.Regex`, matched against each line on its own with the line ending removed, so `^` and
 * `$` mean the start and end of a line. It is not Rust's `regex`: the JVM and Kotlin/Native engines accept
 * look-around and back-references, `\d`, `\w` and `\b` are ASCII, and `(?i)` folds ASCII only.
 */
public class GrepQuery private constructor(
    private val regex: Regex,
    private val glob: Glob?,
    private val context: Int,
) {
    /** Whether the file filter lets [path] through: its name or its whole path must match, as in the archive. */
    internal fun allows(path: String): Boolean = glob == null || glob.matches(baseName(path)) || glob.matches(path)

    /** The output lines for one file's [text]; a file holding a NUL byte is binary and has none. */
    internal fun lines(
        path: String,
        bytes: ByteArray,
    ): List<GrepLine> {
        if (bytes.contains(NUL)) return emptyList()
        val lines = splitLines(bytes.decodeToString())
        val hits = lines.indices.filter { regex.containsMatchIn(lines[it]) }.toSet()
        return if (hits.isEmpty()) emptyList() else Groups(path, lines, hits, context).render()
    }

    public companion object {
        /**
         * Compiles [pattern] and the optional [glob] filter, with [context] lines (none when null) before and after
         * each match. A pattern that does not compile throws [SearchPatternException].
         */
        public fun compile(
            pattern: String,
            glob: String?,
            context: Int?,
        ): GrepQuery {
            val regex =
                try {
                    Regex(pattern)
                } catch (failure: IllegalArgumentException) {
                    throw SearchPatternException("invalid pattern: ${failure.message}", failure)
                }
            return GrepQuery(regex, glob?.let(::compileGlob), context ?: 0)
        }
    }
}

internal fun compileGlob(pattern: String): Glob =
    try {
        Glob.compile(pattern)
    } catch (failure: GlobException) {
        throw SearchPatternException("invalid glob: ${failure.message}", failure)
    }

/** The lines of [text]: a final newline ends the last line, and every trailing CR of a line is dropped. */
private fun splitLines(text: String): List<String> {
    val pieces = text.split('\n')
    val whole = if (pieces.last().isEmpty()) pieces.dropLast(1) else pieces
    return whole.map { it.trimEnd('\r') }
}

/**
 * The matches of one file with their context, grouped as `grep-searcher` groups them: a context line is shown once
 * however many matches it is near, and `--` separates two groups that do not touch. Breaks are per file.
 */
private class Groups(
    private val path: String,
    private val lines: List<String>,
    private val hits: Set<Int>,
    private val context: Int,
) {
    fun render(): List<GrepLine> {
        val shown = BooleanArray(lines.size)
        for (hit in hits) {
            for (index in (hit - context).coerceAtLeast(0)..(hit + context).coerceAtMost(lines.lastIndex)) {
                shown[index] = true
            }
        }
        val out = mutableListOf<GrepLine>()
        var last = -1
        for (index in lines.indices.filter { shown[it] }) {
            if (context > 0 && last >= 0 && index > last + 1) out += GrepLine(BREAK, isMatch = false)
            out += line(index)
            last = index
        }
        return out
    }

    private fun line(index: Int): GrepLine {
        val match = index in hits
        val mark = if (match) ':' else '-'
        return GrepLine("$path$mark${index + 1}$mark${lines[index]}", match)
    }
}

/** Content search over a tree: the walk of [SearchWalk], each allowed file searched with a [GrepQuery]. */
public class Grep(
    private val files: SearchFiles,
) {
    /** Every output line under [root], files in path order; a file that cannot be read is skipped. */
    public suspend fun search(
        root: SearchRoot,
        query: GrepQuery,
    ): List<GrepLine> =
        buildList {
            for (path in SearchWalk(files).files(root).filter(query::allows)) {
                val bytes = files.read(path) ?: continue
                addAll(query.lines(path, bytes))
            }
        }
}
