package cox.tui

import cox.sanitize.sanitize
import kotlin.io.encoding.Base64

private const val ESC = "\u001b"
private const val ST = "$ESC\\"
private const val BEL = "\u0007"

/** Where a turn is, as OSC 9;4 shows it on the tab or taskbar. */
public enum class Progress(
    internal val state: Int,
) {
    Idle(0),

    /** A turn runs; its length is unknown, so the bar is indeterminate. */
    Busy(3),

    /** A turn waits on the user: an approval, a question. */
    Paused(4),
}

/**
 * The escape sequences the UI writes beside tessera's frames. Each feature is the caller's to check against [Caps]:
 * a terminal without one may print the bytes as text.
 */
public object TerminalEscapes {
    /** The kitty keyboard flags the UI pushes: escape codes without ambiguity, and press, repeat and release. */
    public const val KITTY_FLAGS: Int = 3

    /**
     * OSC 52 clipboard write to `c`, the default clipboard. The payload is RFC 4648 base64 with padding, which
     * every terminal expects; the sequence ends with ST.
     */
    public fun copy(text: String): String = "$ESC]52;c;${Base64.encode(text.encodeToByteArray())}$ST"

    /** OSC 9;4 in ConEmu and Windows Terminal numbering: 0 clears, 3 is indeterminate, 4 is paused. */
    public fun progress(p: Progress): String = "$ESC]9;4;${p.state};0$ST"

    /** OSC 22: the mouse pointer takes the CSS shape [css] (`pointer`, `text`, `default`, `ns-resize`). */
    public fun pointer(css: String): String = "$ESC]22;${clean(css)}$ST"

    /** The pointer the UI puts back on exit. */
    public val defaultPointer: String get() = pointer("default")

    /** Whether the terminal is VTE-based (GNOME Terminal, Tilix), which shows OSC 777 notifications, not OSC 9. */
    public fun isVte(env: (String) -> String?): Boolean = env("VTE_VERSION") != null

    /** What [notification] writes on this terminal, for `doctor`. */
    public fun notifyVia(
        caps: Caps,
        vte: Boolean,
    ): String =
        when {
            vte -> "OSC 777 + BEL"
            caps.osc9 -> "OSC 9 + BEL"
            else -> "BEL"
        }

    /**
     * The bytes that ring the terminal: an OSC 777 (VTE) or OSC 9 desktop notification when the terminal shows one,
     * then a BEL, so a terminal without either still flags the tab. [title] and [body] can carry tool and model text,
     * so every control character goes: one left in would end the OSC early and turn the rest into terminal input.
     */
    public fun notification(
        caps: Caps,
        vte: Boolean,
        title: String,
        body: String,
    ): String {
        val osc =
            when {
                vte -> "$ESC]777;notify;${clean(title)};${clean(body)}$BEL"
                caps.osc9 -> "$ESC]9;${clean(body)}$BEL"
                else -> ""
            }
        return osc + BEL
    }

    private fun clean(s: String): String = sanitize(s).map { if (it.isISOControl()) ' ' else it }.joinToString("")
}
