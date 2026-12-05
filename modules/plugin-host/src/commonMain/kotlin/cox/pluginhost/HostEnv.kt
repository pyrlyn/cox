package cox.pluginhost

import cox.pluginapi.AbiError
import cox.pluginapi.AbiJson
import cox.pluginapi.DesktopNotice
import cox.pluginapi.NoticeLevel
import cox.pluginapi.Surface
import cox.protocol.Level
import cox.provider.HttpTransport
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlin.time.Duration
import kotlin.time.TimeSource

/**
 * The session's ends of one plugin's host functions, each optional: a function whose seam is missing answers the
 * plugin `Failed` with the archive's "not available in this cox" message, as a cox without that part did.
 */
public class HostServices(
    /** `cox_kv_*`: the plugin's key-value store; without it every kv call is `NotGranted("kv")`. */
    public val kv: PluginKv? = null,
    /** `cox_context`: the session's folded context, shared by all of its plugins. */
    public val context: SessionContext = SessionContext(),
    /** `cox_invoke_tool`. */
    public val tools: ToolInvoker? = null,
    /** `cox_model_call`. */
    public val models: ModelCaller? = null,
    /** `cox_http`. It must not follow redirects: a 3xx to a host outside the allow-list would skip the check. */
    public val http: HttpTransport? = null,
    /** `cox_redraw`: marks the plugin's slots and canvas dirty. Called on the plugin's worker; must not block. */
    public val redraw: (() -> Unit)? = null,
)

/**
 * What one plugin's `cox:host/v1` and `cox:desktop/v1` functions act on (the archive's `HostEnv` in `hostfn.rs`):
 * its id, the surface, the capability lines in effect, and the session's [services]. [functions] binds them for
 * [PluginLoader.load]. Every call is checked against [granted] and the export it is called from, exactly where the
 * archive checked, and a refusal is a value the plugin handles (`{"Err": AbiError}`), never a trap.
 *
 * [granted] is the grant in effect, as capability lines (`kv`, `net:api.github.com`, `invoke:bash`, ...). Which lines
 * a user granted is the loader's decision (K7g); until it makes one, [forManifest] grants what the manifest asks.
 */
public class HostEnv(
    public val pluginId: String,
    public val surface: Surface = Surface.Terminal,
    granted: Set<String> = emptySet(),
    services: HostServices = HostServices(),
    /** Where `cox_log` lines go; none drops them. */
    log: PluginLog? = null,
    /** The clock of the rate limits; a test passes its own. */
    clock: TimeSource.WithComparableMarks = TimeSource.Monotonic,
) {
    internal val state = HostState(pluginId, surface, granted, services, log, clock)
    private val providerGate = Mutex()

    /** Every ABI v1 import bound to this environment. */
    public fun functions(): HostFunctions =
        HANDLERS.fold(HostFunctions.stubs()) { functions, (import, handler) ->
            functions.with(import) { call, argument -> answer(handler, call, argument) }
        }

    /** Takes the notices `cox_notify` and [notify] queued, capped at `warn` and cleaned, for the session to show. */
    public fun takeNotices(): List<Pair<Level, String>> =
        state.notices.modify { emptyList<Pair<Level, String>>() to it }

    /** Queues one notice as `cox_notify` does; also how the adapters pass on `Effects.notices`. Refuses past 16. */
    public fun notify(
        level: NoticeLevel,
        text: String,
    ): AbiError? =
        try {
            state.notify(level, text)
            null
        } catch (refused: Refused) {
            refused.error
        }

    /** Binds where `cox_desktop_notify` posts, and hands it what the plugin posted before; a second bind is ignored. */
    public fun bindDesktopSink(sink: (DesktopNotice) -> Unit) {
        state.bindDesktopSink(sink)
    }

    /** Binds (or with null releases) the tool call `cox_output` and `cox_cancelled` act on, for one call. */
    public fun bindTool(slot: ToolSlot?) {
        state.tool.modify { slot to Unit }
    }

    /**
     * Binds the plugin's provider section [name] at [baseUrl]: `cox_http` reaches its host only from inside
     * `cox_provider_stream` while [withProvider] holds it, with [header] added by the host. False when the URL or
     * the header cannot be used.
     */
    public fun bindProvider(
        name: String,
        baseUrl: String,
        header: Pair<String, String>?,
        timeout: Duration?,
    ): Boolean = state.net.bindSection(name, baseUrl, header, timeout)

    /** Whether [name] is a provider section bound to this plugin, so a call-out never reaches another plugin's. */
    public fun ownsProvider(name: String): Boolean = state.net.hasSection(name)

    /**
     * Runs [block] with [name] the section `cox_http` may reach, one section at a time per plugin, and closes it
     * again however [block] ends.
     */
    public suspend fun <T> withProvider(
        name: String,
        block: suspend () -> T,
    ): T =
        providerGate.withLock {
            state.net.activate(name)
            try {
                block()
            } finally {
                state.net.deactivate()
            }
        }

    private fun answer(
        handler: Handler,
        call: HostCall,
        argument: ByteArray,
    ): ByteArray =
        try {
            HostReplies.ok(handler(state, call.export, argument(argument)))
        } catch (refused: Refused) {
            HostReplies.err(refused.error)
        }

    public companion object {
        private val HANDLERS: List<Pair<HostImport, Handler>> =
            NoticeFunctions.HANDLERS + KvFunctions.HANDLERS + SessionFunctions.HANDLERS + CallFunctions.HANDLERS

        private fun argument(bytes: ByteArray): JsonElement =
            try {
                Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true))
            } catch (_: SerializationException) {
                failed(NOT_JSON)
            } catch (_: CharacterCodingException) {
                failed(NOT_JSON)
            }

        private const val NOT_JSON = "the argument is not JSON"
    }
}

/** One host function's body: the plugin's state, the export it runs in and its argument, to the `Ok` value. */
internal typealias Handler = (state: HostState, export: String, argument: JsonElement) -> JsonElement

internal fun host(name: String) = HostImport(HostFunctions.HOST_MODULE, name)

/** [argument] as [strategy] reads it, or the archive's `bad argument` refusal. */
internal fun <T> parse(
    strategy: DeserializationStrategy<T>,
    argument: JsonElement,
): T =
    try {
        AbiJson.decodeFromJsonElement(strategy, argument)
    } catch (bad: SerializationException) {
        failed("bad argument: ${bad.message}")
    } catch (bad: IllegalArgumentException) {
        failed("bad argument: ${bad.message}")
    }

/** The exports whose calls the host functions treat apart. */
internal object Exports {
    const val TOOL_CALL = "cox_tool_call"
    const val PROVIDER_STREAM = "cox_provider_stream"

    /** A render has a strict time cap, so it may only read; the canvas exports draw and read like one. */
    val RENDER_LIKE = setOf("cox_render", "cox_render_item", "cox_canvas", "cox_canvas_select")

    /** Where `cox_invoke_tool` cannot deadlock: the loop never waits on these. */
    val MAY_INVOKE = setOf("cox_on_event", "cox_command", "cox_key", TOOL_CALL)
}
