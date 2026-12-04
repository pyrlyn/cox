package cox.cli

import cox.protocol.SessionId

/**
 * `cox stats [--session ID] [--cache] [--day | --month] [--project [SLUG]] [--json | --csv]`. A hand parser until
 * the command line moves to the kit's parser with the rest of the surface (K5).
 */
internal data class StatsArgs(
    /** One session's calls instead of the whole ledger. */
    val session: SessionId? = null,
    /** Only the cache diagnostics of [session]. */
    val cache: Boolean = false,
    val day: Boolean = false,
    val month: Boolean = false,
    /** Per-project totals; [project] names one, or every project when it is `null`. */
    val byProject: Boolean = false,
    val project: String? = null,
    val json: Boolean = false,
    val csv: Boolean = false,
) {
    /** What makes these flags unusable together, or `null` when they go together. */
    fun conflict(): String? =
        when {
            json && csv -> {
                "--json and --csv are mutually exclusive"
            }

            session != null && (day || month || byProject) -> {
                "--session cannot be combined with --day, --month or --project"
            }

            byProject && (day || month || cache) -> {
                "--project cannot be combined with --day, --month or --cache"
            }

            cache && session == null -> {
                "--cache needs --session"
            }

            else -> {
                null
            }
        }

    companion object {
        /** The flags after `stats`, checked to go together; the message for anything that does not. */
        fun parse(arguments: List<String>): Result<StatsArgs> =
            runCatching {
                var args = StatsArgs()
                var at = 0
                while (at < arguments.size) {
                    val word = arguments[at++]
                    val flag = word.substringBefore('=')
                    val inline = if ('=' in word) word.substringAfter('=') else null
                    val next = { inline ?: arguments.getOrNull(at)?.takeUnless { it.startsWith("-") }?.also { at++ } }
                    args =
                        when (flag) {
                            "--session" -> {
                                args.copy(
                                    session = sessionId(requireNotNull(next()) { "$flag needs a value" }),
                                )
                            }

                            "--project" -> {
                                args.copy(byProject = true, project = next())
                            }

                            "--cache" -> {
                                args.copy(cache = true)
                            }

                            "--day" -> {
                                args.copy(day = true)
                            }

                            "--month" -> {
                                args.copy(month = true)
                            }

                            "--json" -> {
                                args.copy(json = true)
                            }

                            "--csv" -> {
                                args.copy(csv = true)
                            }

                            else -> {
                                throw IllegalArgumentException("unexpected argument '$word'")
                            }
                        }
                }
                val conflict = args.conflict()
                require(conflict == null) { conflict.orEmpty() }
                args
            }

        private fun sessionId(text: String): SessionId =
            runCatching { SessionId(text) }.getOrElse { throw IllegalArgumentException("invalid session id '$text'") }
    }
}
