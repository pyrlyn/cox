package cox.pluginapi

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** At most this many frames on one canvas. */
public const val MAX_CANVAS_FRAMES: Int = 12

/** At most this many bytes of HTML in one frame. */
public const val MAX_FRAME_HTML: Int = 1024 * 1024

/** At most this many bytes of HTML in one [CanvasOut]. */
public const val MAX_CANVAS_HTML: Int = 4 * 1024 * 1024

/** The widths a frame is drawn at, in points; others are clamped. */
public val FRAME_WIDTHS: UIntRange = 200u..2560u

/** At most this many bytes of text in a selection's attachment. */
public const val MAX_ATTACH_TEXT: Int = 8 * 1024

private const val TITLE_MAX = 64
private const val ID_MAX = 64
private const val ATTR_MAX = 48
private const val VALUE_MAX = 256
private const val NAME_CUT = 80
private const val DATA_PREFIX = "data-"

/**
 * The canvas pane a plugin adds. Its pages are static HTML the app shows with page script, loads and navigation off;
 * only the app's own script reports a click.
 */
@Serializable
public data class CanvasDecl(
    /** The pane's title, 1-64 characters. */
    val title: String,
    /** An SF Symbol name; see [isSymbolName]. */
    val symbol: String,
    /** The attribute a click reports, from the nearest element carrying it: `data-` and 1-48 of `[a-z0-9-]`. */
    @SerialName("select_attr") val selectAttr: String,
) {
    /** Whether the app may show this pane: forms only, the strings are sanitized where they are shown. */
    public fun check(): CanvasError? {
        val name = if (selectAttr.startsWith(DATA_PREFIX)) selectAttr.removePrefix(DATA_PREFIX) else ""
        val attrOk = name.length in 1..ATTR_MAX && name.all { it.isAsciiLower() || it.isAsciiDigit() || it == '-' }
        return when {
            title.codePointLength() !in 1..TITLE_MAX -> CanvasError.Title
            !isSymbolName(symbol) -> CanvasError.Symbol(symbol)
            !attrOk -> CanvasError.SelectAttr(selectAttr)
            else -> null
        }
    }
}

/** `cox_canvas` input: the pane's size, in points. */
@Serializable
public data class CanvasIn(
    /** The pane's width. */
    @SerialName("width_pt") val widthPt: UInt,
    /** The pane's height. */
    @SerialName("height_pt") val heightPt: UInt,
)

/** `cox_canvas` output: the frames, in the order the pane shows them. */
@Serializable
public data class CanvasOut(
    /** At most [MAX_CANVAS_FRAMES]. */
    val frames: List<Frame> = emptyList(),
) {
    /**
     * The frames the app may show, in order, and why each other one was dropped. Both the host and an app-server
     * client call it, since the wire is a boundary too.
     */
    public fun capped(): Pair<CanvasOut, List<CanvasError>> {
        val kept = mutableListOf<Frame>()
        val dropped = mutableListOf<CanvasError>()
        var total = 0
        for (frame in frames) {
            val reason = refusal(frame, kept, total)
            if (reason == null) {
                total += frame.html.utf8Length()
                kept +=
                    frame.copy(
                        title = frame.title.takeCodePoints(NAME_CUT),
                        widthPt = frame.widthPt.coerceIn(FRAME_WIDTHS.first, FRAME_WIDTHS.last),
                    )
            } else if (reason != CanvasError.TooManyFrames || reason !in dropped) {
                // One notice for the whole overflow, not one per frame.
                dropped += reason
            }
        }
        return CanvasOut(kept) to dropped
    }

    private fun refusal(
        frame: Frame,
        kept: List<Frame>,
        total: Int,
    ): CanvasError? {
        val size = frame.html.utf8Length()
        return when {
            kept.size == MAX_CANVAS_FRAMES -> CanvasError.TooManyFrames
            !isFrameId(frame.id) -> CanvasError.FrameId(frame.id)
            kept.any { it.id == frame.id } -> CanvasError.DuplicateFrame(frame.id)
            size > MAX_FRAME_HTML -> CanvasError.FrameTooLarge(frame.id)
            total + size > MAX_CANVAS_HTML -> CanvasError.CanvasTooLarge(frame.id)
            else -> null
        }
    }
}

/** One page on the canvas. */
@Serializable
public data class Frame(
    /** Unique on the canvas: 1-64 of `[a-z0-9_.-]`. */
    val id: String,
    /** Shown above the frame; cut to 80 characters. */
    val title: String,
    /** The frame's width; see [FRAME_WIDTHS]. */
    @SerialName("width_pt") val widthPt: UInt,
    /** The page. Untrusted: the app isolates it, so it is not filtered. */
    val html: String,
)

/** `cox_canvas_select` input: a click on a frame. The output is a [CanvasAttach] or nothing. */
@Serializable
public data class CanvasSelect(
    /** The frame's id. */
    val frame: String,
    /**
     * The `select_attr` value of the clicked element or its nearest ancestor: 1-256 characters, no control characters.
     */
    val value: String,
) {
    /** Whether the click may reach the plugin. A page's DOM can hold any value in the attribute, so this runs first. */
    public fun check(): CanvasError? =
        if (isFrameId(frame) && value.codePointLength() in 1..VALUE_MAX && value.none { it.isControlCode() }) {
            null
        } else {
            CanvasError.Selection
        }
}

/**
 * What a selection adds to the composer: a `text/plain` attachment the person sends with their next turn or removes.
 */
@Serializable
public data class CanvasAttach(
    /** The chip's label; cut to 80 characters. */
    val name: String,
    /** At most [MAX_ATTACH_TEXT] bytes. */
    val text: String,
) {
    /**
     * The attachment the composer may take: the name cut to 80 characters. Text over [MAX_ATTACH_TEXT] gives `null`
     * ([CanvasError.AttachTooLarge]), since a cut note could say something the plugin did not mean.
     */
    public fun capped(): CanvasAttach? =
        if (text.utf8Length() > MAX_ATTACH_TEXT) null else copy(name = name.takeCodePoints(NAME_CUT))
}

/** Whether [id] names a frame: 1-64 of `[a-z0-9_.-]`. */
private fun isFrameId(id: String): Boolean =
    id.length in 1..ID_MAX && id.all { it.isAsciiLower() || it.isAsciiDigit() || it == '_' || it == '.' || it == '-' }

/** Why a canvas part was dropped; the host shows each as a notice. */
public sealed interface CanvasError {
    /** What the person reads. */
    public val message: String

    /** The pane's title is empty or too long. */
    public data object Title : CanvasError {
        override val message: String get() = "canvas title must be 1-64 characters"
    }

    /** The symbol fails [isSymbolName]. */
    public data class Symbol(
        val symbol: String,
    ) : CanvasError {
        override val message: String get() = "canvas symbol ${symbol.debugQuoted()} is not a symbol name"
    }

    /** The selection attribute is not a short `data-` name. */
    public data class SelectAttr(
        val attr: String,
    ) : CanvasError {
        override val message: String
            get() = "canvas select_attr ${attr.debugQuoted()} is not data- and 1-48 of [a-z0-9-]"
    }

    /** Frames past [MAX_CANVAS_FRAMES]. */
    public data object TooManyFrames : CanvasError {
        override val message: String get() = "canvas has more than $MAX_CANVAS_FRAMES frames; the rest are dropped"
    }

    /** A frame id outside its form. */
    public data class FrameId(
        val id: String,
    ) : CanvasError {
        override val message: String get() = "frame id ${id.debugQuoted()} is not 1-64 of [a-z0-9_.-]"
    }

    /** A second frame with an id already shown. */
    public data class DuplicateFrame(
        val id: String,
    ) : CanvasError {
        override val message: String get() = "frame id ${id.debugQuoted()} is used twice"
    }

    /** A frame over [MAX_FRAME_HTML]. */
    public data class FrameTooLarge(
        val id: String,
    ) : CanvasError {
        override val message: String get() = "frame ${id.debugQuoted()} is over 1 MiB of HTML"
    }

    /** A frame past [MAX_CANVAS_HTML] in all. */
    public data class CanvasTooLarge(
        val id: String,
    ) : CanvasError {
        override val message: String get() = "frame ${id.debugQuoted()} would take the canvas over 4 MiB of HTML"
    }

    /** A click whose frame or value is outside its form. */
    public data object Selection : CanvasError {
        override val message: String get() = "selection is not a frame id and a value of 1-256 characters"
    }

    /** An attachment over [MAX_ATTACH_TEXT]. */
    public data object AttachTooLarge : CanvasError {
        override val message: String get() = "canvas attachment is over 8 KiB"
    }
}
