package cox.mcp

// RFC 3339 dates, checked by hand: the elicitation formats are the only dates cox reads, and the server validates
// again whatever it receives.

private const val YEAR_DIGITS = 4
private const val PAIR = 2
private const val MONTHS = 12
private const val DAYS = 31
private const val DATE_LENGTH = 10
private const val CLOCK_LENGTH = 8
private const val HOURS = 24
private const val MINUTES = 60

/** Leap seconds make 60 a valid second. */
private const val MAX_SECOND = 60

/** `full-date`: `yyyy-mm-dd`. */
internal fun isDate(text: String): Boolean {
    val parts = text.split('-')
    if (parts.size != PAIR + 1) return false
    val (year, month, day) = parts
    return year.length == YEAR_DIGITS && month.length == PAIR && day.length == PAIR && digits(year) != null &&
        digits(month) in 1..MONTHS && digits(day) in 1..DAYS
}

/** `date-time`: a date, `T`, `hh:mm:ss`, an optional fraction, and `Z` or a `+hh:mm` / `-hh:mm` offset. */
internal fun isDateTime(text: String): Boolean {
    if (text.length <= DATE_LENGTH || !isDate(text.take(DATE_LENGTH)) ||
        !text[DATE_LENGTH].equals('t', true)
    ) {
        return false
    }
    val rest = text.substring(DATE_LENGTH + 1)
    val zoneAt = rest.indexOfFirst { it in "Zz+-" }
    return zoneAt >= 0 && isClock(rest.take(zoneAt)) && isZone(rest.substring(zoneAt))
}

private fun isClock(time: String): Boolean {
    val fraction = time.substringAfter('.', "")
    val clock =
        if ('.' !in
            time
        ) {
            time
        } else {
            time.substringBefore('.').takeIf { fraction.isNotEmpty() && digits(fraction) != null }
        }
    val parts = clock.orEmpty().split(':').map(::digits)
    val (hour, minute, second) = parts.takeIf { clock?.length == CLOCK_LENGTH && it.size == PAIR + 1 } ?: return false
    return hour != null && minute != null && second != null && hour < HOURS && minute < MINUTES && second <= MAX_SECOND
}

private fun isZone(zone: String): Boolean {
    if (zone.equals("z", ignoreCase = true)) return true
    val hours = zone.drop(1).substringBefore(':', "")
    val minutes = zone.drop(1).substringAfter(':', "")
    return hours.length == PAIR && minutes.length == PAIR && (digits(hours) ?: HOURS) < HOURS &&
        (digits(minutes) ?: MINUTES) < MINUTES
}

/** The number [text] spells in ASCII digits only; `null` for anything else. */
private fun digits(text: String): Int? = text.takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }?.toIntOrNull()
