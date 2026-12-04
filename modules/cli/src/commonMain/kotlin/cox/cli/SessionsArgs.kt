package cox.cli

import cox.protocol.SessionId

/** How many sessions `cox sessions` lists when `--limit` is not given. */
internal const val DEFAULT_LIMIT = 20

/** A grep reads this many hits per listed session, so the limit is capped where that product still fits an `Int`. */
internal const val GREP_HITS_PER_SESSION = 5

/** `cox sessions [ID] [--grep QUERY] [--json] [--limit N]`, as read. */
internal data class SessionsArgs(
    /** One session's record instead of the list. */
    val id: SessionId? = null,
    /** Full-text search over the indexed rollout text. */
    val grep: String? = null,
    val json: Boolean = false,
    val limit: Int = DEFAULT_LIMIT,
)

/** `--limit` as the archive read it: at least one, and a number past what a list can hold means all of it. */
internal fun sessionsLimit(text: String?): Int {
    val asked = text?.toLongOrNull() ?: if (text == null) DEFAULT_LIMIT.toLong() else Long.MAX_VALUE
    return asked.coerceIn(1, (Int.MAX_VALUE / GREP_HITS_PER_SESSION).toLong()).toInt()
}
