package cox.cli

import cox.protocol.SessionId

/** `cox stats [--session ID] [--cache] [--day | --month] [--project [SLUG]] [--json | --csv]`, as read. */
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
}
