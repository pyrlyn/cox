package cox.pluginapi

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

// The ABI v1 payloads: what every guest export takes and returns and what every `cox:host/v1` host function
// exchanges, as JSON. The `cox:protocol` types cross the ABI unchanged (events, hook events and outcomes, tool specs,
// calls and outputs, requests and provider events) and are JsonElement here: this module depends on no other, so the
// host converts them into the typed protocol values at the boundary.
//
// No type denies unknown fields: a minor addition keeps `api = 1` only because an older peer ignores what it does not
// know, in both directions. [AbiJson] is the Json that says so.

/**
 * The Json every ABI payload is read and written with. It ignores unknown keys, writes every field (the archive's
 * serializer did, so a guest in any language sees the same shape) and tags the closed unions with `kind`.
 */
public val AbiJson: Json =
    Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        classDiscriminator = "kind"
    }

/** `cox_init` input: once per session. */
@Serializable
public data class InitIn(
    /** The ABI major the host speaks. */
    val api: UInt,
    /** The plugin's own id. */
    @SerialName("plugin_id") val pluginId: String,
    /** The `[plugins.<id>]` config table; the plugin validates it itself. */
    val config: JsonElement,
    /** The session the plugin is loaded into. */
    val session: SessionInfo,
    /**
     * The granted subset of the manifest's `[capabilities]`, same keys. JSON rather than [Capabilities], which
     * denies unknown keys: a capability added in a later minor must not break an older guest.
     */
    val granted: JsonElement,
    /**
     * Who drives the session, so a plugin returns only its surface's parts. Absent from a cox older than surfaces; a
     * guest reads absence as `terminal`, the only surface plugins were written for.
     */
    val surface: Surface? = null,
)

/** The session a plugin is initialised for. */
@Serializable
public data class SessionInfo(
    /** The session id. */
    val id: String,
    /** The workspace root. */
    val cwd: String,
)

/**
 * `cox_init` output: what the plugin contributes. Anything not granted is dropped by the host with a notice; every
 * field may be omitted.
 */
@Serializable
public data class InitOut(
    /** Tool specs, frozen for the session. */
    val tools: List<JsonElement> = emptyList(),
    /** Slash commands, shown as `/<id>:<name>`. */
    val commands: List<CommandDecl> = emptyList(),
    /** Keys, reachable as `<leader> <key>`. */
    val keys: List<KeyDecl> = emptyList(),
    /** Status segments the plugin fills (`status.left`, `status.right`). */
    val status: List<Slot> = emptyList(),
    /** Panel and overlay slots the plugin fills (`panel`, `overlay`). */
    val panels: List<Slot> = emptyList(),
    /** Render targets it serves: `tool:<name>` or `item:assistant_message`. */
    val renderers: List<String> = emptyList(),
    /** `Event` tags it wants in `cox_on_event`. */
    val subscribe: List<String> = emptyList(),
    /** Desktop-only contributions; dropped with a notice on any other surface. */
    val desktop: DesktopOut = DesktopOut(),
)

/** A slash command a plugin offers. */
@Serializable
public data class CommandDecl(
    /** Name after `/<id>:`. */
    val name: String,
    /** One line for the palette. */
    val description: String = "",
)

/** A key under the plugin leader; pressing it calls `cox_key` with `name`. */
@Serializable
public data class KeyDecl(
    /** The key as `keybindings.toml` spells it. */
    val key: String,
    /** The name passed in [CommandIn]. */
    val name: String,
    /** One line for the help overlay. */
    val description: String = "",
)

/** A TUI slot. */
@Serializable
public enum class Slot {
    /** Left segment of the status row. */
    @SerialName("status.left")
    StatusLeft,

    /** Right segment of the status row. */
    @SerialName("status.right")
    StatusRight,

    /** Rows above the composer. */
    @SerialName("panel")
    Panel,

    /** Full-screen overlay. */
    @SerialName("overlay")
    Overlay,

    /** The desktop inspector tab; asked for only after the plugin declared `desktop.inspector`. */
    @SerialName("desktop.inspector")
    DesktopInspector,
}

/** `cox_on_event` input. */
@Serializable
public data class EventBatch(
    /** Sequence number of the first event in `events`. */
    @SerialName("first_seq") val firstSeq: ULong,
    /** Events dropped from the ring since the last batch. */
    val dropped: ULong,
    /** Scrubbed events, in rollout order. */
    val events: List<JsonElement>,
)

/** `cox_on_event` output. */
@Serializable
public data class Effects(
    /** Re-render this plugin's slots. */
    val redraw: Boolean = false,
    /** Notices to show. */
    val notices: List<PluginNotice> = emptyList(),
)

/** A notice from a plugin. */
@Serializable
public data class PluginNotice(
    /** Severity, capped at `warn`. */
    val level: NoticeLevel,
    /** Shown sanitized. */
    val text: String,
)

/** The notice levels a plugin may use. Not the protocol's level: that one has `budget` and `security`. */
@Serializable
public enum class NoticeLevel {
    /** Informational. */
    @SerialName("info")
    Info,

    /** Something degraded. */
    @SerialName("warn")
    Warn,
}

/** `cox_hook` input; the output is a hook outcome. */
@Serializable
public data class HookCall(
    /** Which hook fired, as a `HookEvent`. */
    val event: JsonElement,
    /** The hook's JSON input, as shell hooks get it on stdin. */
    val payload: JsonElement,
)

/** `cox_tool_subject`, `cox_tool_risk` and `cox_tool_call` input: the `Tool` trait serialised. */
@Serializable
public data class ToolCallIn(
    /** The tool's name inside the plugin, without `wasm__<id>__`. */
    val name: String,
    /** The model's input. */
    val input: JsonElement,
)

/** `cox_command` and `cox_key` input. */
@Serializable
public data class CommandIn(
    /** The command or key name the plugin declared. */
    val name: String,
    /** Text after the command; empty for a key. */
    val args: String = "",
)

/**
 * `cox_command` and `cox_key` output. Closed on purpose: there is no submission variant, so a plugin cannot switch
 * the permission mode, approve a call or switch the model up.
 */
@Serializable
public sealed interface CommandOut {
    /** Submitted as a user turn, like a markdown command. */
    @Serializable
    @SerialName("prompt")
    public data class Prompt(
        val text: String,
    ) : CommandOut

    /** Compact now. */
    @Serializable
    @SerialName("compact")
    public data class Compact(
        /** What the summary should keep. */
        val focus: String? = null,
    ) : CommandOut

    /** Show or hide the plugin's panel. */
    @Serializable
    @SerialName("toggle_panel")
    public data object TogglePanel : CommandOut

    /** Open the plugin's overlay. */
    @Serializable
    @SerialName("open_overlay")
    public data object OpenOverlay : CommandOut

    /**
     * Select the plugin's inspector tab: the desktop counterpart of [OpenOverlay], dropped with a notice on the
     * terminal.
     */
    @Serializable
    @SerialName("open_inspector")
    public data object OpenInspector : CommandOut

    /** Show a notice; the notice's own fields sit beside the tag, as the archive's newtype variant wrote them. */
    @Serializable
    @SerialName("notice")
    public data class Notice(
        val level: NoticeLevel,
        val text: String,
    ) : CommandOut {
        /** The same notice as a [PluginNotice]. */
        public fun toNotice(): PluginNotice = PluginNotice(level, text)
    }

    /** Do nothing. */
    @Serializable
    @SerialName("nothing")
    public data object Nothing : CommandOut
}

/** `cox_render` input; the output is a [Widget]. */
@Serializable
public data class RenderIn(
    /** The slot to fill. */
    val slot: Slot,
    /** Columns available. */
    val width: UShort,
    /** Rows available. */
    val height: UShort,
)

/** `cox_render_item` input; the output is an optional [Widget]. */
@Serializable
public data class RenderItemIn(
    /** The renderer target that matched. */
    val target: String,
    /** The call, for a `tool:<name>` target. */
    val call: JsonElement? = null,
    /** The tool's output, or the assistant item for `item:assistant_message`. */
    val result: JsonElement,
    /** Columns available. */
    val width: UShort,
)

/** Why a host function refused or failed. */
@Serializable
public sealed interface AbiError {
    /** What the guest and the log read; the archive's messages. */
    public val display: String

    /** Not allowed from the calling export (deadlock and render caps). */
    @Serializable
    @SerialName("not_in_this_context")
    public data object NotInThisContext : AbiError {
        override val display: String get() = "not allowed in this context"
    }

    /**
     * A surface-only host function called on another surface. Checked before the grant: "not granted" would mislead
     * for something that can never work here.
     */
    @Serializable
    @SerialName("not_on_this_surface")
    public data class NotOnThisSurface(
        /** The surface the session runs on. */
        val surface: Surface,
    ) : AbiError {
        override val display: String get() = "not available on the ${surface.wireName} surface"
    }

    /** The capability is not granted. */
    @Serializable
    @SerialName("not_granted")
    public data class NotGranted(
        /** The missing capability. */
        val capability: String,
    ) : AbiError {
        override val display: String get() = "capability $capability is not granted"
    }

    /** The permission engine, a hook or the user said no. */
    @Serializable
    @SerialName("denied")
    public data class Denied(
        /** Why. */
        val reason: String,
    ) : AbiError {
        override val display: String get() = "denied: $reason"
    }

    /** The budget gate refused a model call. */
    @Serializable
    @SerialName("budget")
    public data object Budget : AbiError {
        override val display: String get() = "budget exhausted"
    }

    /** The kv quota or a size cap was hit. */
    @Serializable
    @SerialName("too_large")
    public data class TooLarge(
        /** The cap. */
        val limit: ULong,
    ) : AbiError {
        override val display: String get() = "over the limit of $limit bytes"
    }

    /** The call's deadline passed. */
    @Serializable
    @SerialName("timeout")
    public data object Timeout : AbiError {
        override val display: String get() = "timed out"
    }

    /** Worth retrying (a 429 or 529 or a dropped connection). */
    @Serializable
    @SerialName("transient")
    public data class Transient(
        /** Detail. */
        val message: String,
    ) : AbiError {
        override val display: String get() = "transient failure: $message"
    }

    /** Malformed input or any other failure. */
    @Serializable
    @SerialName("failed")
    public data class Failed(
        /** Detail. */
        val message: String,
    ) : AbiError {
        override val display: String get() = message
    }
}
