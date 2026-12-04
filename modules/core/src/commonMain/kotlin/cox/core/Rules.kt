package cox.core

import cox.glob.Glob

/** A rule that does not parse; the message says why. */
internal class RuleException(
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)

/** The subject half of a rule, `Tool(subject)`. */
internal sealed interface Subject {
    /** `Tool`: any subject. */
    data object Any : Subject

    /** `Tool(exact text)`. */
    data class Exact(
        val text: String,
    ) : Subject

    /** `Tool(prefix:*)`: the prefix alone or followed by whitespace. */
    data class Prefix(
        val prefix: String,
    ) : Subject

    /** `WebFetch(domain:example.com)`: the URL's host or a subdomain of it. */
    data class Domain(
        val domain: String,
    ) : Subject

    /** A path glob of a file tool; a relative glob also matches under the working directory. */
    data class Path(
        val globs: List<Glob>,
    ) : Subject
}

/**
 * One permission rule in Claude Code's grammar: a tool name (or an `mcp__server__*` prefix) and what the subject
 * must look like. [raw] is the rule as written, for approval reasons and denials.
 */
internal data class Rule(
    val raw: String,
    val tool: String,
    val subject: Subject,
) {
    /** Whether the rule names one exact subject: a cloud agent allow counts only then. */
    val isExact: Boolean get() = subject is Subject.Exact

    /**
     * Whether this is a `read` path rule. Such a deny also applies to the paths a read-only command names, so a
     * `Read` deny on the SSH directory stops `cat ~/.ssh/id_rsa` as well.
     */
    val isReadPathRule: Boolean get() = tool == READ && subject is Subject.Path

    /** Whether the rule's globs cover [path], already absolute; only a path rule can say yes. */
    fun coversFile(path: String): Boolean = subject is Subject.Path && subject.globs.any { it.matches(path) }

    /** Whether this rule covers the call [tool] with [subject]. */
    fun matches(
        tool: String,
        subject: String,
    ): Boolean = RuleText.toolMatches(this.tool, tool) && subjectMatches(subject)

    /**
     * Whether this rule covers a whole command line on its own: only a bare or exact rule may, since a prefix
     * says nothing about what is chained after it.
     */
    fun matchesLine(
        tool: String,
        line: String,
    ): Boolean = (subject is Subject.Any || subject is Subject.Exact) && matches(tool, line)

    private fun subjectMatches(text: String): Boolean =
        when (subject) {
            Subject.Any -> {
                true
            }

            // GitHub names ignore case, so a deny for `Acme/Widgets` also stops `acme/widgets`.
            is Subject.Exact -> {
                if (tool == CloudAgent.NAME) sameAscii(subject.text, text) else subject.text == text
            }

            is Subject.Prefix -> {
                subject.prefix.isEmpty() || RuleText.wordPrefix(subject.prefix, text)
            }

            is Subject.Domain -> {
                val host = RuleText.host(text)
                host != null && (host == subject.domain || host.endsWith(".${subject.domain}"))
            }

            is Subject.Path -> {
                subject.globs.any { it.matches(text) }
            }
        }

    private fun sameAscii(
        first: String,
        second: String,
    ): Boolean = RuleText.asciiLowercase(first) == RuleText.asciiLowercase(second)

    companion object {
        private const val READ = "read"
        private const val PREFIX_MARK = ":*"
        private const val DOMAIN_MARK = "domain:"
        private const val OPEN = '('
        private const val CLOSE = ')'
        private val PATH_TOOLS = setOf(READ, "edit", "write", "grep", "glob", "outline", "apply_patch")

        /** Parses [text]; [home] expands a leading `~/`, [cwd] anchors relative path globs. */
        fun parse(
            text: String,
            home: String?,
            cwd: String,
        ): Rule {
            val raw = RuleText.trim(text)
            val name = raw.substringBefore(OPEN)
            val inner =
                if (OPEN in raw) {
                    val rest = raw.substringAfter(OPEN)
                    if (!rest.endsWith(CLOSE)) throw RuleException("missing closing ')'")
                    rest.dropLast(1)
                } else {
                    null
                }
            if (RuleText.trim(name).isEmpty()) throw RuleException("empty tool name")
            val tool = Permission.canonicalTool(name)
            return Rule(raw, tool, subject(tool, inner?.let(RuleText::trim), home, cwd))
        }

        private fun subject(
            tool: String,
            inner: String?,
            home: String?,
            cwd: String,
        ): Subject =
            when {
                inner.isNullOrEmpty() -> Subject.Any

                // A prefix or a domain says nothing about one repository, so a rule that could not be exact is
                // refused rather than half honoured.
                tool == CloudAgent.NAME -> Subject.Exact(inner.also(::requireRepository))

                inner.endsWith(PREFIX_MARK) -> Subject.Prefix(prefix(inner))

                inner.startsWith(DOMAIN_MARK) -> Subject.Domain(domain(inner))

                tool in PATH_TOOLS -> Subject.Path(RulePaths.globs(inner, home, cwd))

                else -> Subject.Exact(inner)
            }

        private fun prefix(inner: String): String = inner.removeSuffix(PREFIX_MARK).trimEnd(RuleText::isWhiteSpace)

        private fun domain(inner: String): String =
            RuleText.asciiLowercase(RuleText.trim(inner.removePrefix(DOMAIN_MARK)))

        private fun requireRepository(subject: String) {
            if (!CloudAgent.isGithubRepo(subject)) throw RuleException("CloudAgent takes a GitHub <owner>/<repo>")
        }
    }
}
