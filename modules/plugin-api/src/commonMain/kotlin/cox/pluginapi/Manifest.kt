package cox.pluginapi

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** The ABI major this module describes. The host refuses any other `api`. */
public const val API_MAJOR: UInt = 1u

/**
 * A whole `plugin.toml`. Unknown keys are an error at every level, which [parseManifest] enforces: the manifest is
 * ours, and a misspelt capability must not silently grant less (or be read later as more) than the author meant.
 */
@Serializable
public data class PluginManifest(
    /** ABI major the package was built against. */
    val api: UInt,
    /**
     * Where the plugin loads. Absent means every surface, so a manifest written before surfaces existed keeps
     * loading everywhere; an empty list is an error, not "nowhere".
     */
    val surfaces: List<Surface>? = null,
    /** Package id, `^[a-z][a-z0-9-]{1,23}$`. */
    val id: String,
    /** Package version as the author writes it. */
    val version: String,
    /** Human-readable name shown at approval. */
    val name: String,
    /** One-line description shown at approval. */
    val description: String = "",
    /**
     * The module to load, relative to the package directory. Absent only for a data-only package: `[[mcp]]`
     * servers, `[[language_servers]]`, `[[debug_adapters]]`, `[[agents]]` files and `[[skills]]` folders. [validate]
     * then requires `capabilities` to be its default and `provider`, `models`, `external_agents` and
     * `cloud_agents` to be empty, since every other capability class needs a wasm export to back it.
     */
    val wasm: String? = null,
    /** True for wasip1 guests; no preopens unless `capabilities.fs` grants them. */
    val wasi: Boolean = false,
    /** Resource requests; the host clamps them to its maxima. */
    val limits: Limits = Limits(),
    /** Everything the plugin asks for; each entry is one approval line. */
    val capabilities: Capabilities = Capabilities(),
    /** `[[provider]]` sections. */
    val provider: List<ProviderDecl> = emptyList(),
    /** `[[models]]` catalog rows. */
    val models: List<ModelDecl> = emptyList(),
    /** `[[mcp]]` server declarations. */
    val mcp: List<McpDecl> = emptyList(),
    /** `[[language_servers]]`: a process the plugin declares and the host spawns; the guest never starts one. */
    @SerialName("language_servers") val languageServers: List<LanguageServerDecl> = emptyList(),
    /** `[[debug_adapters]]`: a Debug Adapter Protocol process the plugin declares and the host spawns. */
    @SerialName("debug_adapters") val debugAdapters: List<DebugAdapterDecl> = emptyList(),
    /** `[[external_agents]]`: a plugin-brought external agent CLI driven over ACP or `stream-json`. */
    @SerialName("external_agents") val externalAgents: List<ExternalAgentDecl> = emptyList(),
    /**
     * `[[cloud_agents]]`: a background task run as a hosted cloud agent. The host drives it; no wasm export backs it.
     */
    @SerialName("cloud_agents") val cloudAgents: List<CloudAgentDecl> = emptyList(),
    /** `[[agents]]` subagent definition files the package ships; a local definition of the same name wins. */
    val agents: List<AgentDecl> = emptyList(),
    /** `[[skills]]` Agent Skills folders the package ships; a local skill of the same name wins. */
    val skills: List<SkillDecl> = emptyList(),
) {
    /** Whether the plugin loads on [surface]; an absent `surfaces` is all. */
    public fun runsOn(surface: Surface): Boolean = surfaces?.contains(surface) ?: true
}

/** `[limits]`. Absent means "the host default". */
@Serializable
public data class Limits(
    /** Linear memory in MiB. */
    @SerialName("memory_mib") val memoryMib: UInt? = null,
    /** Default per-call budget in milliseconds. */
    @SerialName("call_ms") val callMs: UInt? = null,
)

/** `[capabilities]`: the unit of approval. */
@Serializable
public data class Capabilities(
    /** `Event` tags the plugin subscribes to. */
    val events: List<String> = emptyList(),
    /** `HookEvent` names the plugin handles. */
    val hooks: List<String> = emptyList(),
    /** Tools it exports; each becomes `wasm__<id>__<tool>`. */
    val tools: List<String> = emptyList(),
    /** Tools it may call; each call still passes the permission engine. */
    val invoke: List<String> = emptyList(),
    /** The event-folded context snapshot. */
    val context: Boolean = false,
    /** The per-plugin key-value store. */
    val kv: Boolean = false,
    /** Tier ceiling for `cox_model_call`; absent means no model access. */
    val model: ModelTier? = null,
    /** Host patterns `cox_http` may reach. */
    val net: List<String> = emptyList(),
    /** WASI preopens. */
    val fs: FsCaps = FsCaps(),
    /** Decision points the plugin can answer. */
    val decide: List<String> = emptyList(),
    /** Contributions both surfaces draw; `ui.keys` is the pre-surface spelling of [TerminalCaps.keys]. */
    val ui: UiCaps = UiCaps(),
    /** Terminal-only contributions. */
    val terminal: TerminalCaps = TerminalCaps(),
    /** Desktop-only contributions. */
    val desktop: DesktopCaps = DesktopCaps(),
    /**
     * IDE permission classes: the buffer, LSP, DAP, index, terminal-panel and git gates. Nested so a cox-only
     * manifest stays valid: an absent table is every field false.
     */
    val ide: IdeCaps = IdeCaps(),
) {
    /**
     * Whether leader keys are requested, under either spelling: `ui.keys` stays an alias of `terminal.keys` under
     * `api = 1`, so every consumer asks this instead of reading one field.
     */
    public fun terminalKeys(): Boolean = terminal.keys || ui.keys

    /**
     * Whether [host] is in `net`: an exact name, or a strict subdomain of a `*.` pattern (`*.github.com` does not
     * cover `github.com`). The one matcher for every `net` check, an `[[mcp]]` url and `cox_http` alike.
     */
    public fun netAllows(host: String): Boolean {
        val name = host.asciiLowercase()
        return net.any { entry ->
            val pattern = entry.asciiLowercase()
            if (pattern.startsWith("*.")) {
                val base = pattern.removePrefix("*")
                name.endsWith(base) && name.length > base.length
            } else {
                name == pattern
            }
        }
    }
}

/** A place a plugin can run: who drives the session. */
@Serializable
public enum class Surface(
    /** The manifest and approval-line spelling. */
    public val wireName: String,
) {
    /** The TUI and `cox --plain`. */
    @SerialName("terminal")
    Terminal("terminal"),

    /** The macOS app, local or over `cox app-server`. */
    @SerialName("desktop")
    Desktop("desktop"),

    /** `cox run -p`. */
    @SerialName("headless")
    Headless("headless"),

    /** `cox acp`. */
    @SerialName("acp")
    Acp("acp"),
}

/** The highest tier a plugin may ask the router for. `think` is not a variant, so no manifest can request it. */
@Serializable
public enum class ModelTier {
    /** The low-cost tier. */
    @SerialName("cheap")
    Cheap,

    /** The coding tier; must be named explicitly. */
    @SerialName("code")
    Code,
}

/** `capabilities.fs`: roots are `$WORKSPACE`, `$PLUGIN_DATA` or inside them. */
@Serializable
public data class FsCaps(
    /** Read-only preopens. */
    val read: List<String> = emptyList(),
    /** Read-write preopens. */
    val write: List<String> = emptyList(),
)

/** `capabilities.ui`. */
@Serializable
public data class UiCaps(
    /** Status-line segments. */
    val status: Boolean = false,
    /** A bottom panel. */
    val panel: Boolean = false,
    /** An overlay. */
    val overlay: Boolean = false,
    /** Slash commands. */
    val commands: Boolean = false,
    /** Alias of [TerminalCaps.keys]; read it through [Capabilities.terminalKeys]. */
    val keys: Boolean = false,
    /** Render targets: `tool:<name>` or `item:assistant_message`. */
    val render: List<String> = emptyList(),
)

/** `capabilities.terminal`: what only a terminal has. */
@Serializable
public data class TerminalCaps(
    /** Keys under the plugin leader. */
    val keys: Boolean = false,
)

/** `capabilities.desktop`: what only the app has. */
@Serializable
public data class DesktopCaps(
    /** An inspector tab. */
    val inspector: Boolean = false,
    /** Toolbar items. */
    val toolbar: Boolean = false,
    /** Command-palette actions. */
    val palette: Boolean = false,
    /** Actionable notifications. */
    val notify: Boolean = false,
    /** The canvas pane of static HTML frames. */
    val canvas: Boolean = false,
)

/**
 * `capabilities.ide`: the IDE permission classes the Kerf IDE adds to cox's model. Each flag is a class, not a
 * process: a plugin that holds `lsp` or `dap` is a client of servers the host spawned from a declared command. None
 * of these lets a WASM guest spawn a process. `buffer` and `git` are levels rather than flags because their write
 * half is the dangerous one: a plugin that only reads must not hold the right to change.
 */
@Serializable
public data class IdeCaps(
    /** Open text buffers through the host's buffer API: `"read"` or `"edit"` (edit implies read). */
    val buffer: BufferAccess? = null,
    /** Language-server client against servers the host spawned. */
    val lsp: Boolean = false,
    /** Debug-adapter client against adapters the host spawned. */
    val dap: Boolean = false,
    /** Symbol and reference queries against the host's semantic index. */
    val index: Boolean = false,
    /** Terminal-panel I/O through the host's terminal; distinct from [TerminalCaps]. */
    val terminal: Boolean = false,
    /**
     * The repository through the host's git facade: `"read"` (status, diff, log) or `"write"` (stage and commit
     * only; implies read). Checkout, branch, reset and push are not grantable.
     */
    val git: GitAccess? = null,
) {
    /**
     * The grant-line names of every requested class, in declaration order. `ide.` prefixes the class so
     * `ide.terminal` never reads as the unrelated `terminal.keys`. A write level also lists its read line, so
     * widening read to edit or write adds a line and the digest-bound grant asks again.
     */
    public fun grantLines(): List<String> =
        listOf(
            "ide.buffer.read" to (buffer != null),
            "ide.buffer.edit" to (buffer == BufferAccess.Edit),
            "ide.lsp" to lsp,
            "ide.dap" to dap,
            "ide.index" to index,
            "ide.terminal" to terminal,
            "ide.git.read" to (git != null),
            "ide.git.write" to (git == GitAccess.Write),
        ).filter { it.second }.map { it.first }
}

/** `capabilities.ide.buffer`: how far a plugin may touch open buffers. */
@Serializable
public enum class BufferAccess {
    /** Read buffer text. */
    @SerialName("read")
    Read,

    /** Read, and apply edits through the host's undoable edit path. */
    @SerialName("edit")
    Edit,
}

/** `capabilities.ide.git`: how far a plugin may touch the repository. */
@Serializable
public enum class GitAccess {
    /** Status, diff and log. */
    @SerialName("read")
    Read,

    /** Read, plus stage and commit. */
    @SerialName("write")
    Write,
}

/** A `[[provider]]` section. */
@Serializable
public data class ProviderDecl(
    /** Section name, as a tier's `provider` refers to it. */
    val name: String,
    /** Which wire drives it. */
    val api: ProviderApi,
    /** Endpoint; for `plugin`, the only host its `cox_http` may reach. */
    @SerialName("base_url") val baseUrl: String,
    /** Env var the host resolves the key from; the key never enters wasm. */
    @SerialName("api_key_env") val apiKeyEnv: String? = null,
    /** How the host attaches the key. */
    val auth: ProviderAuth = ProviderAuth.Bearer,
)

/** The wire a provider section speaks. */
@Serializable
public enum class ProviderApi {
    /** OpenAI Chat Completions, driven by cox's own client. */
    @SerialName("chat")
    Chat,

    /** OpenAI Responses, driven by cox's own client. */
    @SerialName("responses")
    Responses,

    /** The plugin's `cox_provider_stream` export. */
    @SerialName("plugin")
    Plugin,
}

/** The auth header the host adds. */
@Serializable
public enum class ProviderAuth {
    /** `Authorization: Bearer <key>`. */
    @SerialName("bearer")
    Bearer,

    /** `x-api-key: <key>`. */
    @SerialName("x-api-key")
    XApiKey,

    /** No key. */
    @SerialName("none")
    None,
}

/** A `[[models]]` row: a fill-only catalog layer. */
@Serializable
public data class ModelDecl(
    /** Model id as sent on the wire. */
    val id: String,
    /** The provider section serving it. */
    val provider: String? = null,
    /** Context window in tokens. */
    @SerialName("context_window") val contextWindow: UInt? = null,
    /** Max output tokens. */
    @SerialName("max_output") val maxOutput: UInt? = null,
    /** USD per million tokens. */
    val price: PriceDecl? = null,
)

/** A `[[models]]` price, USD per million tokens. */
@Serializable
public data class PriceDecl(
    /** Input tokens. */
    val input: Double,
    /** Output tokens. */
    val output: Double,
    /** Cache-read tokens. */
    @SerialName("cache_read") val cacheRead: Double? = null,
    /** Cache-write tokens. */
    @SerialName("cache_write") val cacheWrite: Double? = null,
)

/** A `[[mcp]]` server: a stdio `command` or an HTTP `url`. */
@Serializable
public data class McpDecl(
    /** Server name; tools appear as `mcp__<id>-<name>__<tool>`. */
    val name: String,
    /** Program inside the package or on PATH. */
    val command: String? = null,
    /** Arguments for `command`. */
    val args: List<String> = emptyList(),
    /** Streamable-HTTP endpoint. */
    val url: String? = null,
)

/**
 * A `[[language_servers]]` entry: a language server the plugin declares and the host spawns, never a wasm export.
 * The command is a program inside the package (covered by the digest) or on PATH (shown verbatim at approval); the
 * host wraps it under the session sandbox and caps its stdout and stderr buffers.
 */
@Serializable
public data class LanguageServerDecl(
    /** Server name; unique in the package, joined as `<id>-<name>`. */
    val name: String,
    /** Language ids it serves, matched against the buffer language. `languages` and `globs` may not both be empty. */
    val languages: List<String> = emptyList(),
    /** Glob patterns it serves, matched against workspace-relative paths. */
    val globs: List<String> = emptyList(),
    /** Program inside the package or on PATH. Non-empty. */
    val command: String,
    /** Arguments for `command`. */
    val args: List<String> = emptyList(),
    /**
     * Environment the host sets on the child. Keys are env var names and values are literals; the host starts from
     * an empty environment plus these. Secrets stay out: a key is named through `key_env`, never written here.
     */
    @Serializable(with = SortedStringMapSerializer::class) val env: Map<String, String> = emptyMap(),
    /** Optional server configuration the host passes on initialize. Opaque to the host. */
    val config: JsonElement? = null,
)

/** A `[[debug_adapters]]` entry: a Debug Adapter Protocol process the host spawns, with the same spawn rule. */
@Serializable
public data class DebugAdapterDecl(
    /** Adapter name; unique in the package, joined as `<id>-<name>`. */
    val name: String,
    /** Language ids it debugs. Non-empty. */
    val languages: List<String> = emptyList(),
    /** Program inside the package or on PATH. Non-empty. */
    val command: String,
    /** Arguments for `command`. */
    val args: List<String> = emptyList(),
    /** Environment the host sets on the child; see [LanguageServerDecl.env]. */
    @Serializable(with = SortedStringMapSerializer::class) val env: Map<String, String> = emptyMap(),
    /** Optional adapter configuration the host passes at launch. Opaque. */
    val config: JsonElement? = null,
)

/** A `[[external_agents]]` entry: a host-spawned external agent CLI, never a WASM export. */
@Serializable
public data class ExternalAgentDecl(
    /** The `agent(preset: "<name>")` dispatch name. */
    val name: String,
    /** Program inside the package or on PATH. */
    val command: String,
    /** Arguments for `command`. */
    val args: List<String> = emptyList(),
    /** Which headless protocol the process speaks. */
    val mode: AgentMode,
    /** Env var the host resolves the key from; a name, never a value. */
    @SerialName("key_env") val keyEnv: String,
)

/**
 * A `[[cloud_agents]]` entry: a background task run as a hosted cloud agent. There is deliberately no URL field: the
 * host for a backend is fixed in cox, so a plugin cannot point the user's key at another server.
 */
@Serializable
public data class CloudAgentDecl(
    /** The `agent(preset: "<name>")` dispatch name. */
    val name: String,
    /** Which hosted service runs it. */
    val backend: CloudBackend,
    /** Env var the host resolves the key from; a name, never a value. */
    @SerialName("key_env") val keyEnv: String = DEFAULT_CLOUD_KEY_ENV,
    /** The backend's model id; the backend's own default when absent. */
    val model: String? = null,
    /** One-line description shown at approval. */
    val description: String? = null,
) {
    public companion object {
        /** The key variable of the only backend there is. */
        public const val DEFAULT_CLOUD_KEY_ENV: String = "CURSOR_API_KEY"
    }
}

/**
 * The hosted services a `[[cloud_agents]]` entry can name. Closed: each variant fixes a host, so adding one is a
 * reviewed code change rather than a manifest string.
 */
@Serializable
public enum class CloudBackend(
    /** The name the manifest and the approval line use. */
    public val wireName: String,
    /** The one host this backend's requests go to. */
    public val host: String,
) {
    /** Cursor Cloud Agents. */
    @SerialName("cursor")
    Cursor("cursor", "api.cursor.com"),
}

/** An `[[agents]]` entry: a subagent definition (`.md` with front matter) inside the package. Data, not code. */
@Serializable
public data class AgentDecl(
    /** The `agent(preset: "<name>")` dispatch name. */
    val name: String,
    /** The definition file, relative to the package directory, ending in `.md`; no `..` component. */
    val file: String,
)

/** A `[[skills]]` entry: a folder inside the package holding a `SKILL.md`. Data, not code. */
@Serializable
public data class SkillDecl(
    /** The skill's name: 1-64 lowercase letters, digits and `-`, as its `SKILL.md` front matter says. */
    val name: String,
    /** The folder, relative to the package directory, whose last component is `name`; no `..` component. */
    val dir: String,
)

/** The headless protocol an `[[external_agents]]` entry speaks. */
@Serializable
public enum class AgentMode {
    /** Agent Client Protocol over stdio: cox is the client. */
    @SerialName("acp")
    Acp,

    /** The line-oriented `stream-json` protocol: a pure host-side line mapper onto events and items. */
    @SerialName("stream-json")
    StreamJson,
}
