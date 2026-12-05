package cox.pluginhost.bench

import cox.pluginapi.Limits
import cox.pluginhost.CallBudget
import cox.pluginhost.HostCall
import cox.pluginhost.HostEnv
import cox.pluginhost.HostFunctions
import cox.pluginhost.HostImport
import cox.pluginhost.HostServices
import cox.pluginhost.InstanceSetup
import cox.pluginhost.KwaEngine
import cox.pluginhost.PluginLimits
import cox.pluginhost.ToolInvoker
import cox.pluginhost.WasiMounts
import cox.protocol.ToolResult
import kotlinx.serialization.json.JsonElement
import kotlin.time.measureTime

/**
 * A guest that invokes a tool and reads the whole result, as a plugin built with the SDK does: the cost of a large
 * tool result crossing `cox_invoke_tool`, which K7k left to K7h. The host encodes the reply into a kernel block; the
 * guest copies it out 8 bytes per `load_u64` call (the PDK's loop), then the rest a byte at a time, and outputs the
 * last 8 bytes it read, so a test can tell it read to the end. Its text, as `wasm-tools parse` 1.263.0 compiled it
 * (then `wasm-tools strip --all`):
 *
 * ```wat
 * (module
 *   (import "extism:host/env" "input_offset" (func $input_offset (result i64)))
 *   (import "extism:host/env" "length" (func $length (param i64) (result i64)))
 *   (import "extism:host/env" "load_u64" (func $load_u64 (param i64) (result i64)))
 *   (import "extism:host/env" "load_u8" (func $load_u8 (param i64) (result i32)))
 *   (import "extism:host/env" "alloc" (func $alloc (param i64) (result i64)))
 *   (import "extism:host/env" "store_u64" (func $store_u64 (param i64 i64)))
 *   (import "extism:host/env" "output_set" (func $output_set (param i64 i64)))
 *   (import "cox:host/v1" "cox_invoke_tool" (func $invoke (param i64) (result i64)))
 *   (memory (export "memory") 32)
 *   (func (export "cox_command") (result i32) (local $reply i64) (local $n i64) (local $i i64) (local $out i64)
 *     (local.set $reply (call $invoke (call $input_offset)))
 *     (local.set $n (call $length (local.get $reply)))
 *     (block $done (loop $words
 *       (br_if $done (i64.gt_u (i64.add (local.get $i) (i64.const 8)) (local.get $n)))
 *       (i64.store (i32.wrap_i64 (local.get $i)) (call $load_u64 (i64.add (local.get $reply) (local.get $i))))
 *       (local.set $i (i64.add (local.get $i) (i64.const 8)))
 *       (br $words)))
 *     (block $done (loop $bytes
 *       (br_if $done (i64.ge_u (local.get $i) (local.get $n)))
 *       (i32.store8 (i32.wrap_i64 (local.get $i)) (call $load_u8 (i64.add (local.get $reply) (local.get $i))))
 *       (local.set $i (i64.add (local.get $i) (i64.const 1)))
 *       (br $bytes)))
 *     (local.set $out (call $alloc (i64.const 8)))
 *     (call $store_u64 (local.get $out) (i64.load (i32.wrap_i64 (i64.sub (local.get $n) (i64.const 8)))))
 *     (call $output_set (local.get $out) (i64.const 8))
 *     (i32.const 0)))
 * ```
 */
internal class LargeResultModule(
    resultBytes: Int = RESULT_BYTES,
) {
    /** The tool's visible text: lines of output, about [resultBytes] long. */
    val text: String =
        buildString {
            var line = 0
            while (length < resultBytes) append("src/Main.kt:${++line}: a line of the tool's output\n")
        }

    private val env =
        HostEnv(
            "bench",
            granted = setOf("invoke:probe"),
            services =
                HostServices(
                    tools = Invoker(ToolResult(true, text, bytes = text.length.toLong(), durationMs = 1)),
                ),
        )
    private val functions = env.functions()
    private val engine = KwaEngine()
    private val limits = PluginLimits.of(Limits())
    private val instance =
        engine.instantiate(
            engine.compile(BYTES),
            InstanceSetup(
                "bench",
                limits.memoryBytes,
                CallBudget.gas(limits.callCap),
                WasiMounts(false),
                functions,
                null,
            ),
        )

    /** One `cox_command` that invokes the tool and reads its reply; answers the last 8 bytes the guest read. */
    fun call(): ByteArray =
        checkNotNull(instance.call(EXPORT, INPUT, CallBudget.gas(limits.callCap))) { "$EXPORT is absent" }

    /** The host's half alone: the invoke, the reply's JSON and its bytes, with no guest to read them. */
    fun reply(): ByteArray = checkNotNull(functions[INVOKE]).invoke(HostCall("bench", EXPORT), INPUT)

    /** [runs] of the whole crossing, and of the host's half alone. */
    fun measure(runs: Int): Pair<Samples, Samples> {
        repeat(WARMUP_RUNS) { call() }
        val whole = Samples()
        val host = Samples()
        repeat(runs) {
            whole.add(measureTime { call() })
            host.add(measureTime { reply() })
        }
        return whole to host
    }

    private class Invoker(
        val result: ToolResult,
    ) : ToolInvoker {
        override suspend fun invoke(
            pluginId: String,
            name: String,
            input: JsonElement,
        ): ToolResult = result
    }

    companion object {
        /** About a megabyte, the size K7k deferred. */
        const val RESULT_BYTES = 1_000_000
        private const val WARMUP_RUNS = 3
        private const val EXPORT = "cox_command"
        private val INVOKE = HostImport(HostFunctions.HOST_MODULE, "cox_invoke_tool")
        private val INPUT = """{"name":"probe","input":{}}""".encodeToByteArray()

        private val BYTES =
            (
                "0061736d010000000118056000017e60017e017e60017e017f60027e7e006000017f02dd01080f65787469736d3a686f" +
                    "73742f656e760c696e7075745f6f666673657400000f65787469736d3a686f73742f656e76066c656e67746800010f65" +
                    "787469736d3a686f73742f656e76086c6f61645f75363400010f65787469736d3a686f73742f656e76076c6f61645f75" +
                    "3800020f65787469736d3a686f73742f656e7605616c6c6f6300010f65787469736d3a686f73742f656e760973746f72" +
                    "655f75363400030f65787469736d3a686f73742f656e760a6f75747075745f73657400030b636f783a686f73742f7631" +
                    "0f636f785f696e766f6b655f746f6f6c0001030201040503010020071802066d656d6f727902000b636f785f636f6d6d" +
                    "616e6400080a76017401047e10001007210020001001210102400340200242087c2001560d012002a7200020027c1002" +
                    "370300200242087c21020c000b0b02400340200220015a0d012002a7200020027c10033a0000200242017c21020c000b" +
                    "0b4208100421032003200142087da7290300100520034208100641000b"
            ).hexToByteArray()
    }
}
