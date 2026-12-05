package cox.pluginapi

import kotlinx.serialization.Serializable

/** At most this many toolbar actions per plugin. */
public const val MAX_TOOLBAR_ACTIONS: Int = 2

/** At most this many actions on one desktop notification. */
public const val MAX_NOTICE_ACTIONS: Int = 2

private const val SYMBOL_MAX = 64

/**
 * What `InitOut.desktop` carries. The app draws each one natively from this data; a plugin never supplies UI code.
 */
@Serializable
public data class DesktopOut(
    /** One inspector tab, filled by `cox_render` with [Slot.DesktopInspector]. */
    val inspector: TabDecl? = null,
    /** Toolbar items, at most [MAX_TOOLBAR_ACTIONS]. */
    val toolbar: List<ActionDecl> = emptyList(),
    /** Command-palette actions. */
    val palette: List<ActionDecl> = emptyList(),
    /** The canvas pane, filled by `cox_canvas`. */
    val canvas: CanvasDecl? = null,
)

/** The inspector tab a plugin adds. */
@Serializable
public data class TabDecl(
    /** The tab's title. */
    val title: String,
    /** An SF Symbol name; see [isSymbolName]. */
    val symbol: String,
)

/**
 * A toolbar item or palette action. A click goes through `cox_command`, so it cannot submit anything a command could
 * not.
 */
@Serializable
public data class ActionDecl(
    /** One of the plugin's `InitOut.commands` names. */
    val command: String,
    /** The label, or the tooltip for a toolbar icon. */
    val title: String,
    /** An SF Symbol name; see [isSymbolName]. */
    val symbol: String,
)

/**
 * Whether [name] is a symbol name the host passes on: `[a-z0-9.]{1,64}`. Checked in the host because the name reaches
 * AppKit, which would take any string; a name that is valid but unknown draws a fallback glyph there.
 */
public fun isSymbolName(name: String): Boolean =
    name.length in 1..SYMBOL_MAX && name.all { it.isAsciiLower() || it.isAsciiDigit() || it == '.' }

/** `cox_desktop_notify` input: a notification whose buttons run the plugin's own commands. */
@Serializable
public data class DesktopNotice(
    /** Severity, capped at `warn` like every plugin notice. */
    val level: NoticeLevel,
    /** The headline. */
    val title: String,
    /** The detail. */
    val body: String = "",
    /** Buttons, at most [MAX_NOTICE_ACTIONS]. */
    val actions: List<NoticeAction> = emptyList(),
)

/** A button on a [DesktopNotice]. */
@Serializable
public data class NoticeAction(
    /** The button's label. */
    val label: String,
    /** One of the plugin's `InitOut.commands` names. */
    val command: String,
)
