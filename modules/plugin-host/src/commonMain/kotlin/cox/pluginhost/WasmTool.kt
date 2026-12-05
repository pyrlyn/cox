package cox.pluginhost

import cox.glob.Utf8Order
import cox.pluginapi.AbiJson
import cox.pluginapi.ToolCallIn
import cox.protocol.Concurrency
import cox.protocol.Risk
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.protocol.ToolOutput
import cox.protocol.ToolSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration

/**
 * One granted plugin tool (the archive's `WasmTool`): the guest's `cox_tool_call` on the plugin's one instance, named
 * `wasm__<id>__<tool>`. Its spec is fixed when it is built from the session's one `cox_init`, so every request of the
 * session carries the same bytes for it. Nothing here decides or shortens a call: the permission engine decides before
 * [call], and the core archives the full text before it truncates what the model sees, as for every tool.
 */
public class WasmTool internal constructor(
    override val spec: ToolSpec,
    /** The tool's name inside the plugin. */
    public val tool: String,
    private val host: PluginHost,
    private val env: HostEnv,
    private val serial: Mutex,
    private val calls: CoroutineScope,
) : Tool {
    /** The qualified name, as an MCP tool's: rules match on `wasm__<id>__<tool>`. */
    override fun subject(input: JsonElement): String = spec.name

    @OptIn(ExperimentalAtomicApi::class)
    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput {
        // A removed plugin's tool is still in this session's frozen specs; a call already queued answers instead of
        // running against deleted files. Not a second permission check: the engine already allowed the call.
        if (host.isStopped()) throw ToolException(ToolError.Denied(REMOVED))
        val cancelled = AtomicBoolean(false)
        // A full channel drops the line rather than block the plugin's worker.
        val lines = Channel<String>(OUTPUT_LINES)
        val bytes = AbiJson.encodeToString(ToolCallIn.serializer(), ToolCallIn(tool, input)).encodeToByteArray()
        serial.lock()
        // The slot and the lock are given back only once the guest is done, even when the caller stopped waiting,
        // so a queued call never binds its slot over one the guest is still running.
        val running =
            calls.async {
                try {
                    env.bindTool(ToolSlot({ lines.trySend(it) }, { cancelled.load() }))
                    runCatching { host.call(Lane.CONTROL, EXPORT, bytes, Duration.INFINITE) }
                } finally {
                    env.bindTool(null)
                    lines.close()
                    serial.unlock()
                }
            }
        val answer =
            try {
                coroutineScope {
                    launch { for (line in lines) cx.output(line) }
                    running.await()
                }
            } catch (stop: CancellationException) {
                // The guest learns of it through `cox_cancelled`; its deadline still bounds one that never asks.
                cancelled.store(true)
                throw stop
            }
        return output(answer)
    }

    private fun output(answer: Result<ByteArray?>): ToolOutput {
        val error = answer.exceptionOrNull()
        if (error is PluginError.Timeout) throw ToolException(ToolError.Timeout)
        val bytes = answer.getOrNull()
        return when {
            error != null -> failed(error.message.orEmpty())
            bytes == null -> failed("the plugin has no $EXPORT export")
            else -> parsed(bytes)
        }
    }

    private fun parsed(bytes: ByteArray): ToolOutput =
        try {
            val parsed = AbiJson.decodeFromString(Answer.serializer(), bytes.decodeToString())
            ToolOutput(parsed.text, parsed.isError)
        } catch (bad: SerializationException) {
            failed(PluginError.Payload(bad.message.orEmpty()).message.orEmpty())
        } catch (bad: IllegalArgumentException) {
            failed(PluginError.Payload(bad.message.orEmpty()).message.orEmpty())
        }

    private fun failed(why: String): ToolOutput = ToolOutput("${spec.name}: $why", isError = true)

    /**
     * What `cox_tool_call` answers. `diff` and `structured` are not read: the core treats `structured.discovered` as a
     * `tool_search` result, which a plugin must not be able to forge.
     */
    @Serializable
    private class Answer(
        val text: String,
        @SerialName("is_error") val isError: Boolean = false,
    )

    public companion object {
        /** The guest export a plugin tool runs; `cox_output` and `cox_cancelled` work only inside it. */
        public const val EXPORT: String = Exports.TOOL_CALL

        /** The prefix of every plugin tool's model-facing name. */
        public const val PREFIX: String = "wasm__"

        /** The grant line prefix of a tool (`tools:<name>`). */
        public const val GRANT_PREFIX: String = "tools:"

        /** What a call to the tool of a removed plugin is denied with. */
        public const val REMOVED: String = "plugin removed"

        // Progress lines a slow surface may fall behind by before lines are dropped.
        private const val OUTPUT_LINES = 64

        /** The model-facing name of plugin [id]'s tool [tool]; plugin ids have no `_`, so the second `__` ends it. */
        public fun qualified(
            id: String,
            tool: String,
        ): String = "$PREFIX${id}__$tool"

        /**
         * [plugin]'s tools from its `InitOut.tools` [specs], sorted by tool name: only granted names count, and the
         * first declaration of a name wins; each dropped entry is a warning. All of them share one lock and [calls],
         * the scope a call runs in until the guest is done.
         */
        public fun declared(
            plugin: LivePlugin,
            specs: List<JsonElement>,
            calls: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        ): Pair<List<WasmTool>, List<String>> {
            val serial = Mutex()
            val tools = ArrayList<WasmTool>()
            val warnings = ArrayList<String>()
            for (raw in specs) {
                when (val read = read(plugin, raw, tools)) {
                    is Read.Kept -> {
                        val spec = spec(plugin.id, read.declared)
                        tools += WasmTool(spec, read.declared.name, plugin.host, plugin.env, serial, calls)
                    }

                    is Read.Dropped -> {
                        warnings += "plugin ${plugin.id}: ${read.why}"
                    }
                }
            }
            return tools.sortedWith(compareBy(Utf8Order) { it.tool }) to warnings
        }

        // The declaration in [raw] if it may become a tool, or why it is dropped.
        private fun read(
            plugin: LivePlugin,
            raw: JsonElement,
            kept: List<WasmTool>,
        ): Read {
            val read =
                try {
                    Read.Kept(AbiJson.decodeFromJsonElement(Declared.serializer(), raw))
                } catch (bad: SerializationException) {
                    Read.Dropped("a tool spec is not valid: ${bad.message}")
                } catch (bad: IllegalArgumentException) {
                    Read.Dropped("a tool spec is not valid: ${bad.message}")
                }
            if (read !is Read.Kept) return read
            val name = read.declared.name
            // A granted name passed manifest validation, so the qualified name is a valid tool name everywhere.
            return when {
                "$GRANT_PREFIX$name" !in plugin.granted -> Read.Dropped("tool `$name` dropped: not granted")
                kept.any { it.tool == name } -> Read.Dropped("tool `$name` dropped: declared twice")
                else -> read
            }
        }

        private fun spec(
            id: String,
            declared: Declared,
        ): ToolSpec =
            ToolSpec(
                name = qualified(id, declared.name),
                description = declared.description,
                inputSchema = declared.inputSchema,
                deferred = true,
                risk = declared.risk ?: Risk.WRITE,
                // Calls into one plugin run one at a time anyway.
                concurrency = Concurrency.EXCLUSIVE,
            )
    }
}

// What one entry of `InitOut.tools` comes to.
private sealed interface Read {
    class Kept(
        val declared: Declared,
    ) : Read

    class Dropped(
        val why: String,
    ) : Read
}

/**
 * One entry of `InitOut.tools`. Only these fields are read: `deferred` and `concurrency` are the host's to set, never
 * the plugin's. A missing risk is `write`, as for an MCP tool without `readOnlyHint`.
 */
@Serializable
private class Declared(
    val name: String,
    val description: String = "",
    @SerialName("input_schema")
    val inputSchema: JsonElement = JsonObject(mapOf("type" to JsonPrimitive("object"))),
    val risk: Risk? = null,
)
