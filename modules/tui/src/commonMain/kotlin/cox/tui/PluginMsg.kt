package cox.tui

import cox.pluginapi.CommandDecl
import cox.pluginapi.CommandOut
import cox.pluginapi.KeyDecl
import cox.pluginapi.RenderIn
import cox.pluginapi.Slot
import cox.pluginapi.Widget
import cox.protocol.CallId
import cox.protocol.GrantScope
import cox.protocol.ItemId
import cox.protocol.ToolCall
import cox.protocol.ToolResult

/**
 * The runtime's side of plugin UI (PL§8). The UI never holds a plugin: every render arrives as one of these and is
 * cached in [State], so drawing a frame never calls a plugin.
 */
public sealed interface PluginMsg {
    /**
     * A plugin's granted slots, commands, keys and render targets after `cox_init`. The current, full set: a plugin
     * declared again replaces what it declared before.
     */
    public data class Declare(
        val plugin: String,
        val slots: List<Slot>,
        val commands: List<CommandDecl> = emptyList(),
        val keys: List<KeyDecl> = emptyList(),
        val renderers: List<String> = emptyList(),
    ) : PluginMsg

    /** `Effects.redraw` or `cox_redraw`: render this plugin's visible slots again. */
    public data class Redraw(
        val plugin: String,
    ) : PluginMsg

    /** A `cox_render` answer that came back inside its deadline. */
    public data class Rendered(
        val plugin: String,
        val slot: Slot,
        val widget: Widget,
    ) : PluginMsg

    /** A `cox_render` that ran out of gas, failed or does not exist: the last good render stays, the miss counts. */
    public data class Missed(
        val plugin: String,
        val slot: Slot,
    ) : PluginMsg

    /** A `cox_command` or `cox_key` answer; `null` is a failure, which does nothing. */
    public data class Command(
        val plugin: String,
        val out: CommandOut?,
    ) : PluginMsg

    /** A `cox_render_item` answer; `null` keeps the built-in look. */
    public data class ItemRendered(
        val cell: CellRef,
        val widget: Widget?,
    ) : PluginMsg
}

/** What the UI asks of a plugin; the runtime serves it and answers with [Msg.Plugin]. */
public sealed interface PluginRequest {
    public val plugin: String

    /** `cox_render` of [input]. */
    public data class Render(
        override val plugin: String,
        val input: RenderIn,
    ) : PluginRequest

    /** `/<plugin>:<name> <args>`. */
    public data class Command(
        override val plugin: String,
        val name: String,
        val args: String,
    ) : PluginRequest

    /** `<leader> <key>`. */
    public data class Key(
        override val plugin: String,
        val name: String,
    ) : PluginRequest

    /** A finished cell's `cox_render_item`, [width] columns wide. */
    public data class RenderItem(
        override val plugin: String,
        val cell: CellRef,
        val target: String,
        val source: RenderSource,
        val width: Int,
    ) : PluginRequest

    /** `/plugin remove` went through: the plugin is called no more, and its frozen tools say it was removed. */
    public data class Stop(
        override val plugin: String,
    ) : PluginRequest
}

/** Which cell a render belongs to: its call or its item. */
public sealed interface CellRef {
    public data class Call(
        val id: CallId,
    ) : CellRef

    public data class Item(
        val id: ItemId,
    ) : CellRef
}

/** What `cox_render_item` renders; the runtime turns it into the ABI's JSON. */
public sealed interface RenderSource {
    public data class Tool(
        val call: ToolCall,
        val result: ToolResult,
    ) : RenderSource

    public data class Assistant(
        val text: String,
    ) : RenderSource
}

/** How a finished tool or assistant cell is drawn. */
public sealed interface ItemRender {
    /** The cell's own look: no renderer, or it fell back. */
    public data object Builtin : ItemRender

    /** Asked at tick [since]; the cell is not done meanwhile, so it stays in view rather than reach scrollback. */
    public data class Pending(
        val since: Long,
    ) : ItemRender

    /** The plugin's answer, drawn through the widget renderer, the one sanitizing boundary for plugin text. */
    public data class Plugin(
        val widget: Widget,
    ) : ItemRender
}

/**
 * A plugin the session did not load until the user approves it (PL§3), as the grant dialog shows it. Every string
 * comes from a `plugin.toml`, repository or download content, so it is sanitized where it is drawn.
 */
public data class PluginGrantDialog(
    val pluginId: String,
    /** The key a yes is stored under: the package digest, or a linked plugin's fixed one. */
    val digest: String,
    val scope: GrantScope,
    /** The whole requested list: what a yes grants, not only what is new. */
    val capabilities: List<String>,
    val name: String,
    val description: String,
    val added: List<String>,
    val removed: List<String>,
    /** A project plugin's repository root, shown in the warning colour; `null` for a user plugin. */
    val repo: String? = null,
    /** A `cox plugin link`ed plugin, which asks again only when its capabilities widen. */
    val dev: Boolean = false,
)

/** The grant dialog's yes: [capabilities] stored for [pluginId] at [digest] in [scope]. */
public data class GrantDecision(
    val pluginId: String,
    val digest: String,
    val scope: GrantScope,
    val capabilities: List<String>,
)

/** `/plugin`'s management requests, run by the same code `cox plugin` runs; answered with [Msg.PluginMgmt]. */
public sealed interface PluginMgmtRequest {
    /** `/plugin new <name> --lang <lang> [--with <cap,...>]`; [lang] is checked where the package is written. */
    public data class New(
        val name: String,
        val lang: String,
        val with: List<String>,
    ) : PluginMgmtRequest

    /** Always pre-approved: the terminal UI has no line to prompt a widened capability list on. */
    public data class Update(
        val ids: List<String>,
        val all: Boolean,
        val check: Boolean,
        val rollback: Boolean,
    ) : PluginMgmtRequest

    /** Reached only through the confirmation modal, so it never prompts. */
    public data class Remove(
        val id: String,
        val keepData: Boolean,
    ) : PluginMgmtRequest

    /** `/plugin list [--json]`. */
    public data class Listing(
        val json: Boolean,
    ) : PluginMgmtRequest
}
