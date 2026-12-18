package cox.core

import cox.glob.Glob
import cox.glob.GlobException

/** Paths as rules see them: plain `/`-separated text, folded by name alone, never looked up on a disk. */
internal object RulePaths {
    private const val SEPARATOR = '/'
    private const val HOME = "~/"
    private const val HERE = "."
    private const val UP = ".."

    /**
     * The globs a path rule's [pattern] compiles to: `~/` expanded with [home] (left as written without one), an
     * absolute pattern as it is, and a relative one both as written and under [cwd].
     */
    fun globs(
        pattern: String,
        home: String?,
        cwd: String,
    ): List<Glob> {
        val patterns =
            when {
                pattern.startsWith(HOME) && home != null -> listOf(join(home, pattern.removePrefix(HOME)))
                pattern.startsWith(HOME) || pattern.startsWith(SEPARATOR) -> listOf(pattern)
                else -> listOf(pattern, join(cwd, pattern))
            }
        return try {
            patterns.map(Glob::compile)
        } catch (error: GlobException) {
            throw RuleException(error.message.orEmpty(), error)
        }
    }

    /**
     * The absolute path a command [token] names: shell punctuation and quotes trimmed from its ends, `~` expanded,
     * a relative token resolved against [cwd], `.` and `..` folded. `null` when it cannot name a file (a flag, an
     * operator) or cannot be made absolute. A bare word resolves too: the guard fails closed, and only a path
     * inside a denied tree can match.
     */
    fun tokenPath(
        token: String,
        home: String?,
        cwd: String,
    ): String? {
        val trimmed = token.trim { !keeps(it) }
        val path =
            when {
                trimmed.isEmpty() || trimmed.startsWith('-') -> null
                trimmed.startsWith(HOME) -> home?.let { join(it, trimmed.removePrefix(HOME)) }
                else -> join(cwd, trimmed)
            }
        return path?.takeIf { it.startsWith(SEPARATOR) }?.let(::normalize)
    }

    /**
     * Every absolute path [token] may name: the token itself, plus the right-hand side of a `flag=path` or `key=path`
     * operand (`--file=~/.ssh/id_rsa`, `if=/etc/shadow`).
     */
    fun tokenPaths(
        token: String,
        home: String?,
        cwd: String,
    ): List<String> {
        val rhs = token.substringAfter('=', "").takeIf { '=' in token && it.isNotEmpty() }
        return listOfNotNull(tokenPath(token, home, cwd), rhs?.let { tokenPath(it, home, cwd) }).distinct()
    }

    /** [rest] under [base]; an absolute [rest] replaces [base], as a path join does. */
    fun join(
        base: String,
        rest: String,
    ): String =
        when {
            rest.startsWith(SEPARATOR) || base.isEmpty() -> rest
            base.endsWith(SEPARATOR) -> base + rest
            else -> "$base$SEPARATOR$rest"
        }

    /** Folds `.` and `..` in the absolute [path]; `..` at the root stays at the root. */
    fun normalize(path: String): String {
        val parts = ArrayList<String>()
        for (part in path.split(SEPARATOR)) {
            when (part) {
                "", HERE -> {}

                UP -> {
                    parts.removeLastOrNull()
                }

                else -> {
                    parts += part
                }
            }
        }
        return parts.joinToString(SEPARATOR.toString(), prefix = SEPARATOR.toString())
    }

    private fun keeps(char: Char): Boolean =
        char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char in "/~.-_="
}
