package cox.render

/** What a client knows about the element under the pointer. */
public data class Interaction(
    /** A click does something: a button, a link, a row that opens. */
    public val clickable: Boolean = false,
    /** Its text can be selected and copied. */
    public val selectable: Boolean = false,
    /** Already chosen or running, so a click would change nothing. */
    public val pressed: Boolean = false,
    /** Disabled or locked. */
    public val blocked: Boolean = false,
)

/** Which way a drag handle moves. */
public enum class Edge {
    /** Along the vertical axis: a horizontal divider. */
    VERTICAL,

    /** Along the horizontal axis: a vertical divider. */
    HORIZONTAL,
}

/** The pointer shape a client draws; [cssName] is what OSC 22 takes. */
public sealed class Pointer(
    public val cssName: String,
) {
    public data object Default : Pointer("default")

    public data object Action : Pointer("pointer")

    public data object Text : Pointer("text")

    public data object NotAllowed : Pointer("not-allowed")

    /** A drag handle, which a client names directly: it is not an [Interaction]. */
    public data class Resize(
        public val edge: Edge,
    ) : Pointer(if (edge == Edge.VERTICAL) "ns-resize" else "ew-resize")

    public companion object {
        /**
         * Blocked, then pressed, then clickable, then selectable: the first fact that holds decides. Pressed outranks
         * clickable so the element already chosen does not invite a click; blocked outranks both so a locked control
         * never looks live.
         */
        public fun of(i: Interaction): Pointer =
            when {
                i.blocked -> NotAllowed
                i.pressed -> Default
                i.clickable -> Action
                i.selectable -> Text
                else -> Default
            }
    }
}
