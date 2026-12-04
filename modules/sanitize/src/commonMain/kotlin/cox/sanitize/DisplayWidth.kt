package cox.sanitize

/**
 * How many terminal columns a piece of text takes: two for a wide East Asian character, none for a combining mark.
 * The table behind it belongs to whoever draws on the terminal, so the surface hands it in and this module carries
 * no Unicode data of its own.
 */
public fun interface DisplayWidth {
    /** The columns [text] takes. */
    public fun of(text: String): Int
}
