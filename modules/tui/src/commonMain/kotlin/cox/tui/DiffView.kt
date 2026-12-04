package cox.tui

/**
 * The `Ctrl+G` view moved [lines] down (negative: up), kept between its first line and its last, so a key or the wheel
 * past either end costs nothing to come back from.
 */
internal fun Modal.Diff.scrolledBy(lines: Int): Modal.Diff {
    val last = (text.lines().size - 1).coerceAtLeast(0)
    return copy(scroll = (scroll + lines).coerceIn(0, last))
}
