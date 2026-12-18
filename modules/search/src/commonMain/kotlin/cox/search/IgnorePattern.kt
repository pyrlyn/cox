package cox.search

import cox.glob.Glob
import cox.glob.GlobException

/** What one ignore file says about a path. */
internal enum class IgnoreMatch {
    NONE,
    IGNORE,
    WHITELIST,
}

private const val DOUBLE_STAR = "**"
private const val ESCAPED_SPACE = "\\ "
private const val BYTE_ORDER_MARK = "﻿"

/**
 * One line of a `.gitignore` or `.ignore` file, read as git reads it. `*` must not cross a `/` here, which `:glob`
 * (`globset` at its defaults) lets it do, so the pattern is matched one path component at a time: each component is
 * its own [Glob] and a whole `**` component spans zero or more directories. A `/` inside a character class or a
 * brace alternative is therefore read as a separator, which git never meant either.
 */
internal class IgnorePattern private constructor(
    private val whitelist: Boolean,
    private val directoryOnly: Boolean,
    // null stands for a `**` component.
    private val parts: List<Glob?>,
) {
    val result: IgnoreMatch get() = if (whitelist) IgnoreMatch.WHITELIST else IgnoreMatch.IGNORE

    /** Whether [components], a path relative to the ignore file's directory, matches. */
    fun matches(
        components: List<String>,
        directory: Boolean,
    ): Boolean = (directory || !directoryOnly) && matchParts(components)

    private fun matchParts(path: List<String>): Boolean {
        var reachable = BooleanArray(path.size + 1)
        reachable[0] = true
        for (glob in parts) {
            reachable = step(reachable, path, glob)
            if (reachable.none { it }) return false
        }
        return reachable[path.size]
    }

    private fun step(
        reachable: BooleanArray,
        path: List<String>,
        glob: Glob?,
    ): BooleanArray {
        val next = BooleanArray(path.size + 1)
        if (glob == null) {
            val first = reachable.indexOfFirst { it }
            if (first >= 0) next.fill(true, first, next.size)
        } else {
            for (i in path.indices) {
                if (reachable[i] && glob.matches(path[i])) next[i + 1] = true
            }
        }
        return next
    }

    companion object {
        /** The pattern on [line], or null for a blank line, a comment, or a pattern that does not compile. */
        fun parse(line: String): IgnorePattern? {
            if (line.startsWith('#')) return null
            val trimmed = if (line.endsWith(ESCAPED_SPACE)) line else line.trimEnd()
            return Spelling(trimmed).takeIf { it.text.isNotEmpty() }?.compile()
        }
    }

    /** The prefix and suffix marks of a line taken off, and the text widened as git widens it. */
    private class Spelling(
        line: String,
    ) {
        var whitelist = false
        var directoryOnly = false
        var text: String = line

        init {
            var anchored = false
            if (text.startsWith("\\!") || text.startsWith("\\#")) {
                text = text.drop(1)
            } else {
                if (text.startsWith('!')) {
                    whitelist = true
                    text = text.drop(1)
                }
                if (text.startsWith('/')) {
                    anchored = true
                    text = text.drop(1)
                }
            }
            if (text.endsWith('/')) {
                directoryOnly = true
                text = text.dropLast(1)
            }
            // A pattern without a slash matches at any depth; one with a slash is relative to its file's directory.
            if (!anchored && '/' !in text && text != DOUBLE_STAR) text = "$DOUBLE_STAR/$text"
            // A trailing `/**` means everything inside, not the directory itself.
            if (text.endsWith("/$DOUBLE_STAR")) text = "$text/*"
        }

        fun compile(): IgnorePattern? =
            try {
                val parts = text.split('/').map { if (it == DOUBLE_STAR) null else Glob.compile(it) }
                IgnorePattern(whitelist, directoryOnly, parts)
            } catch (_: GlobException) {
                // git skips a line it cannot read and keeps the rest of the file.
                null
            }
    }
}

/** The patterns of one ignore file, the last matching line deciding as in git. */
internal class IgnoreRules(
    private val patterns: List<IgnorePattern>,
) {
    fun match(
        components: List<String>,
        directory: Boolean,
    ): IgnoreMatch = patterns.lastOrNull { it.matches(components, directory) }?.result ?: IgnoreMatch.NONE

    companion object {
        fun parse(text: String): IgnoreRules =
            IgnoreRules(text.removePrefix(BYTE_ORDER_MARK).lines().mapNotNull(IgnorePattern::parse))
    }
}
