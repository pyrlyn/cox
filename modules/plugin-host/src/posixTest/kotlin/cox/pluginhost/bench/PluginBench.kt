package cox.pluginhost.bench

import cox.pluginhost.GuestPlugin
import cox.pluginhost.INIT_EXPORT
import cox.pluginhost.Payloads
import cox.pluginhost.PluginCall
import cox.pluginhost.PluginFixture
import kwa.binary.decodeModule
import kwa.module.Module
import kwa.validation.validateModule
import kotlin.time.TimeSource

/**
 * The K7b readiness benchmark: start and call times of every archive plugin on kwa, against the archive's budgets
 * (k7-extensions.md, "Readiness benchmark (K7b)"). `mise run bench:plugins` links it as a release executable and
 * runs it on the host; it prints Markdown tables.
 *
 * A cold start decodes, validates, instantiates (with the reactor's set-up) and runs `cox_init`. A warm start
 * instantiates and runs `cox_init` from a module that is already decoded and validated, which is all a host that
 * keeps modules can save today: kwa compiles a function on its first call in each instance.
 */
internal class PluginBench(
    private val starts: Int,
    private val calls: Int,
) {
    fun run(): String =
        buildString {
            appendLine(START_HEADER)
            val callRows = ArrayList<String>()
            for (fixture in PluginFixture.entries) {
                val bytes = fixture.bytes()
                for (gas in listOf(false, true)) {
                    appendLine(startRow(fixture, bytes.size, gas, measureStarts(bytes, gas)))
                }
                measureCalls(bytes).forEach { (call, measure) -> callRows += callRow(fixture, call, measure) }
            }
            appendLine()
            appendLine(CALL_HEADER)
            callRows.forEach(::appendLine)
            appendLine()
            val roundTrip = HostCallModule().roundTrip().inWholeNanoseconds
            appendLine("Host function round trip (the same guest loop with and without the call): $roundTrip ns.")
        }

    private fun measureStarts(
        bytes: ByteArray,
        gas: Boolean,
    ): Starts {
        val starts = Starts()
        repeat(WARMUP_STARTS) { coldStart(bytes, gas, Starts()) }
        repeat(this.starts) { coldStart(bytes, gas, starts) }
        val module = decodeModule(bytes).also { validateModule(it) }
        repeat(WARMUP_STARTS) { warmStart(module, gas, Starts()) }
        repeat(this.starts) { warmStart(module, gas, starts) }
        return starts
    }

    private fun coldStart(
        bytes: ByteArray,
        gas: Boolean,
        into: Starts,
    ) {
        val module = timed(into.decode) { decodeModule(bytes) }
        timed(into.validate) { validateModule(module) }
        val plugin = timed(into.instantiate) { GuestPlugin.load(module, gas) }
        timed(into.init) { plugin.checked(INIT_EXPORT, Payloads.INIT) }
    }

    private fun warmStart(
        module: Module,
        gas: Boolean,
        into: Starts,
    ) {
        val plugin = timed(into.warmInstantiate) { GuestPlugin.load(module, gas) }
        timed(into.warmInit) { plugin.checked(INIT_EXPORT, Payloads.INIT) }
    }

    private fun measureCalls(bytes: ByteArray): Map<PluginCall, CallMeasure> {
        val module = decodeModule(bytes).also { validateModule(it) }
        val off = GuestPlugin.load(module, gas = false).also { it.checked(INIT_EXPORT, Payloads.INIT) }
        val on = GuestPlugin.load(module, gas = true).also { it.checked(INIT_EXPORT, Payloads.INIT) }
        return PluginCall.entries.filter { off.exports(it.export) }.associateWith { call ->
            val offTimes = timeCalls(off, call)
            val before = on.hostCalls
            on.checked(call.export, call.input)
            val hostCalls = on.hostCalls - before
            val gas = checkNotNull(on.lastGas)
            CallMeasure(offTimes, timeCalls(on, call), hostCalls, gas)
        }
    }

    private fun timeCalls(
        plugin: GuestPlugin,
        call: PluginCall,
    ): Samples {
        repeat(WARMUP_CALLS) { plugin.checked(call.export, call.input) }
        val times = Samples()
        repeat(calls) { timed(times) { plugin.checked(call.export, call.input) } }
        return times
    }

    private fun GuestPlugin.checked(
        export: String,
        input: ByteArray,
    ) {
        val result = call(export, input)
        check(result.code == 0) { "$export failed: ${result.error}" }
    }

    private companion object {
        const val WARMUP_STARTS = 3
        const val WARMUP_CALLS = 50

        const val START_HEADER =
            "| Module | KiB | Gas | Decode | Validate | Instantiate | `cox_init` | Cold start | Warm start |\n" +
                "|---|---:|---|---:|---:|---:|---:|---:|---:|"
        const val CALL_HEADER =
            "| Module | Call | Gas off | Gas on | Host calls | Gas (Wasm instructions) |\n" +
                "|---|---|---:|---:|---:|---:|"
    }
}

private const val BYTES_PER_KIB = 1024

private class Starts {
    val decode = Samples()
    val validate = Samples()
    val instantiate = Samples()
    val init = Samples()
    val warmInstantiate = Samples()
    val warmInit = Samples()

    val cold: Samples get() = decode + validate + instantiate + init
    val warm: Samples get() = warmInstantiate + warmInit
}

/** One export of one plugin, timed without and with gas; the counts come from the metered run. */
private class CallMeasure(
    val off: Samples,
    val on: Samples,
    val hostCalls: Long,
    val gas: Long,
)

private fun startRow(
    fixture: PluginFixture,
    size: Int,
    gas: Boolean,
    starts: Starts,
): String =
    row(
        fixture.wasm.substringAfter('/'),
        "${size / BYTES_PER_KIB}",
        if (gas) "on" else "off",
        starts.decode.cell(),
        starts.validate.cell(),
        starts.instantiate.cell(),
        starts.init.cell(),
        starts.cold.cell(),
        starts.warm.cell(),
    )

private fun callRow(
    fixture: PluginFixture,
    call: PluginCall,
    measure: CallMeasure,
): String =
    row(
        fixture.wasm.substringAfter('/'),
        "`${call.export}`",
        measure.off.cell(),
        measure.on.cell(),
        "${measure.hostCalls}",
        "${measure.gas}",
    )

private fun row(vararg cells: String): String = cells.joinToString(" | ", "| ", " |")

private inline fun <T> timed(
    into: Samples,
    block: () -> T,
): T {
    val mark = TimeSource.Monotonic.markNow()
    val result = block()
    into.add(mark.elapsedNow())
    return result
}

/** Runs the benchmark: `[starts] [calls]`, by default the archive's 20 starts and 1000 calls per measure. */
fun main(args: Array<String>) {
    val starts = args.getOrNull(0)?.toInt() ?: DEFAULT_STARTS
    val calls = args.getOrNull(1)?.toInt() ?: DEFAULT_CALLS
    println("Median / p95 in ms; $starts starts and $calls calls per measure; event calls carry 16 events.")
    println()
    print(PluginBench(starts, calls).run())
}

private const val DEFAULT_STARTS = 20
private const val DEFAULT_CALLS = 1000
