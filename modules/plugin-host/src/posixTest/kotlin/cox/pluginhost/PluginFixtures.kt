package cox.pluginhost

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray
import kwa.binary.decodeModule
import kwa.module.Module
import kwa.validation.validateModule
import platform.posix.getenv

/** One package of `fixtures/plugins`, written by `scripts/plugin_fixtures.py` from the archive's sources. */
internal enum class PluginFixture(
    val wasm: String,
) {
    EXAMPLE("example/example.wasm"),
    SURFACES("surfaces/surfaces.wasm"),
    JEV("jev/jev.wasm"),
    CURSOR("cursor/cursor.wasm"),
    EXAMPLE_GO("example-go/example_go.wasm"),
    CURSOR_CLOUD("cursor-cloud/plugin.wasm"),
    ;

    @OptIn(ExperimentalForeignApi::class)
    fun bytes(): ByteArray {
        // The build sets it on every native test task (modules/plugin-host/build.gradle.kts) and on the benchmark.
        val root = getenv(FIXTURES_VARIABLE)?.toKString() ?: error("$FIXTURES_VARIABLE is not set")
        return SystemFileSystem.source(Path(root, wasm)).buffered().use { it.readByteArray() }
    }

    /** The binary decoded and validated, ready to instantiate. */
    fun module(): Module = decodeModule(bytes()).also { validateModule(it) }

    private companion object {
        const val FIXTURES_VARIABLE = "COX_PLUGIN_FIXTURES"
    }
}

/**
 * The inputs the archive's plugin benchmark (`crates/cox/examples/plugin_bench.rs`) sent, as the JSON the ABI
 * `api = 1` puts in the input block.
 */
internal object Payloads {
    val INIT =
        """{"api":1,"plugin_id":"bench","config":{},"session":{"id":"bench","cwd":"/workspace"},"granted":{}}"""
            .encodeToByteArray()

    // A batch of 16 `turn_started` events, the archive's event-call measure.
    val EVENT =
        List(EVENT_BATCH) { """{"type":"turn_started","seq":${it + 1}}""" }
            .joinToString(",", """{"first_seq":1,"dropped":0,"events":[""", "]}")
            .encodeToByteArray()

    val RENDER = """{"slot":"status.right","width":80,"height":1}""".encodeToByteArray()

    // A failed tool call: the example plugins count it, write the count to kv and post a notice, two host calls.
    val HOOK =
        (
            """{"event":"PostToolUseFailure","payload":{"tool_name":"read",""" +
                """"tool_response":{"text":"no such file","is_error":true}}}"""
        ).encodeToByteArray()

    private const val EVENT_BATCH = 16
}

/**
 * The calls the benchmark times on an instance that has run `cox_init`, each only where the plugin exports it.
 * `cox_init` again is there to tell how much of the first one was kwa compiling the functions it touched.
 */
internal enum class PluginCall(
    val export: String,
    val input: ByteArray,
) {
    INIT(INIT_EXPORT, Payloads.INIT),
    EVENT("cox_on_event", Payloads.EVENT),
    RENDER("cox_render", Payloads.RENDER),
    HOOK("cox_hook", Payloads.HOOK),
}

internal const val INIT_EXPORT = "cox_init"
