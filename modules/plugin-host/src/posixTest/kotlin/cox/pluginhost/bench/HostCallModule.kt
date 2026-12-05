package cox.pluginhost.bench

import kwa.binary.decodeModule
import kwa.execution.ImportResolver
import kwa.execution.ModuleInstance
import kwa.execution.Store
import kwa.execution.Value
import kwa.execution.instantiate
import kwa.module.FunctionType
import kwa.module.ValueType
import kwa.validation.validateModule
import kotlin.time.Duration
import kotlin.time.measureTime

/**
 * A guest that only calls the host: how much one host-function round trip costs on kwa, the price every 8 bytes of
 * plugin input and output pay through the extism kernel. Its text, as `wasm-tools parse` 1.263.0 compiled it (then
 * `wasm-tools strip --all`):
 *
 * ```wat
 * (module
 *   (import "bench" "echo" (func $echo (param i64) (result i64)))
 *   (func (export "calls") (param $n i32) (result i64) (local $acc i64)
 *     (block $done (loop $next
 *       (br_if $done (i32.eqz (local.get $n)))
 *       (local.set $acc (call $echo (local.get $acc)))
 *       (local.set $n (i32.sub (local.get $n) (i32.const 1)))
 *       (br $next)))
 *     (local.get $acc))
 *   (func (export "loop") (param $n i32) (result i64) (local $acc i64)
 *     (block $done (loop $next
 *       (br_if $done (i32.eqz (local.get $n)))
 *       (local.set $acc (i64.add (local.get $acc) (i64.const 1)))
 *       (local.set $n (i32.sub (local.get $n) (i32.const 1)))
 *       (br $next)))
 *     (local.get $acc)))
 * ```
 *
 * `loop` does the same work without the call, so the difference of the two is the call alone.
 */
internal class HostCallModule {
    private val store = Store()
    private val echo =
        store.hostFunction(FunctionType(listOf(ValueType.I64), listOf(ValueType.I64))) { args ->
            listOf(Value.I64((args.single() as Value.I64).value + 1))
        }
    private val instance: ModuleInstance =
        store.instantiate(
            decodeModule(BYTES).also { validateModule(it) },
            ImportResolver { module, name -> if (module == "bench" && name == "echo") echo else null },
        )

    /** One host call's cost: the median of runs of [ROUND_TRIPS] calls, less the same loop without the call. */
    fun roundTrip(): Duration {
        repeat(WARMUP_RUNS) { calls(ROUND_TRIPS) }
        val withCalls = Samples()
        val bare = Samples()
        repeat(RUNS) {
            withCalls.add(measureTime { calls(ROUND_TRIPS) })
            bare.add(measureTime { loop(ROUND_TRIPS) })
        }
        return (withCalls.median - bare.median) / ROUND_TRIPS
    }

    /** Calls the host [times] times from one guest call; returns what the guest counted. */
    fun calls(times: Int): Long = run("calls", times)

    /** The same loop without the host call. */
    fun loop(times: Int): Long = run("loop", times)

    private fun run(
        export: String,
        times: Int,
    ): Long = (instance.invoke(export, listOf(Value.I32(times))).single() as Value.I64).value

    private companion object {
        const val ROUND_TRIPS = 1_000_000
        const val RUNS = 9
        const val WARMUP_RUNS = 3

        val BYTES =
            (
                "0061736d01000000010b0260017e017e60017f017e020e010562656e6368046563686f00000303020101071002056361" +
                    "6c6c730001046c6f6f7000020a44022001017e024003402000450d01200110002101200041016b21000c000b0b20010b" +
                    "2101017e024003402000450d01200142017c2101200041016b21000c000b0b20010b"
            ).hexToByteArray()
    }
}
