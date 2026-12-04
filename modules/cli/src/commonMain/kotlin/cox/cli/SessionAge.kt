package cox.cli

import kotlin.time.Instant

private const val SECONDS_PER_MINUTE = 60L
private const val SECONDS_PER_HOUR = 3600L
private const val SECONDS_PER_DAY = 86_400L
private const val NOW_BELOW = 90L
private const val HOURS_BELOW = 48 * SECONDS_PER_HOUR
private const val DAYS_BELOW = 45 * SECONDS_PER_DAY

/** `YYYY-MM-DD`, the part of a timestamp the listing falls back to for an old session. */
private const val DATE_LENGTH = 10

/** `YYYY-MM-DDTHH:MM:SS`, what [unixOfRfc3339] reads of a timestamp. */
private const val SECOND_LENGTH = 19

/** Coarse human age of an RFC 3339 timestamp; `?` when it does not parse. */
internal fun ageOf(
    updatedAt: String,
    nowSecs: Long,
): String {
    val then = unixOfRfc3339(updatedAt) ?: return "?"
    val secs = (nowSecs - then).coerceAtLeast(0)
    return when {
        secs < NOW_BELOW -> "now"
        secs < SECONDS_PER_HOUR -> "${secs / SECONDS_PER_MINUTE}m"
        secs < HOURS_BELOW -> "${secs / SECONDS_PER_HOUR}h"
        secs < DAYS_BELOW -> "${secs / SECONDS_PER_DAY}d"
        else -> updatedAt.take(DATE_LENGTH)
    }
}

/**
 * The `YYYY-MM-DDTHH:MM:SS` start of [text] as unix seconds (UTC); a fraction or zone after it is ignored, as the
 * writer emits both, and a time before 1970 reads as no time.
 */
internal fun unixOfRfc3339(text: String): Long? =
    text
        .takeIf { it.length >= SECOND_LENGTH }
        ?.let { runCatching { Instant.parse(it.take(SECOND_LENGTH) + "Z").epochSeconds }.getOrNull() }
        ?.takeIf { it >= 0 }
