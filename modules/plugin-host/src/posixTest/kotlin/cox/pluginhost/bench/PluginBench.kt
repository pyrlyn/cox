package cox.pluginhost.bench

import cox.pluginapi.Limits
import cox.pluginapi.parseManifestToml
import cox.pluginhost.CallBudget
import cox.pluginhost.GuestModules
import cox.pluginhost.HostFunctions
import cox.pluginhost.InstanceSetup
import cox.pluginhost.KwaEngine
import cox.pluginhost.KwaInstance
import cox.pluginhost.Lane
import cox.pluginhost.Payloads
import cox.pluginhost.PluginCall
import cox.pluginhost.PluginError
import cox.pluginhost.PluginFixture
import cox.pluginhost.PluginHost
import cox.pluginhost.PluginLimits
import cox.pluginhost.WasiMounts
import cox.pluginhost.hostFunctions
import kotlinx.coroutines.runBlocking
import kwa.binary.decodeModule
import kwa.module.Module
import kwa.validation.validateModule
import kotlin.time.Duration
import kotlin.time.TimeSource

/**
 * The plugin benchmark: start and call times of every archive plugin through the host cox ships, against the
 * archive's budgets (k7-extensions.md, "Readiness benchmark (K7b)" and "The host on kwa (K7k)"). `mise run
 * bench:plugins` links it as a release executable and runs it on the host; it prints Markdown tables.
 *
 * A cold start decodes, validates, links (with the runtime's set-up) and runs `cox_init` through a [PluginHost]'s
 * worker. A warm start does the same from a module already decoded and validated. Calls are timed on the instance
 * alone and through the worker, both metered as cox always meters them.
 */
internal class PluginBench(
    private val starts: Int,
    private val calls: Int,
) {
    private val engine = KwaEngine()

    fun run(): String =
        buildString {
            appendLine(START_HEADER)
            val callRows = ArrayList<String>()
            for (fixture in PluginFixture.entries) {
                val bytes = fixture.bytes()
                val setup = setup(fixture)
                appendLine(startRow(fixture, bytes.size, measureStarts(bytes, setup)))
                measureCalls(bytes, setup).forEach { (call, measure) -> callRows += callRow(fixture, call, measure) }
            }
            appendLine()
            appendLine(CALL_HEADER)
            callRows.forEach(::appendLine)
            appendLine()
            appendLine("A bare loop runs ${spinRate()} instructions per millisecond until its gas runs out.")
            val roundTrip = HostCallModule().roundTrip().inWholeNanoseconds
            appendLine("Host function round trip (the same guest loop with and without the call): $roundTrip ns.")
            val (whole, host) = LargeResultModule().measure(LARGE_RUNS)
            appendLine(
                "A ${LargeResultModule.RESULT_BYTES / BYTES_PER_KIB} KiB tool result through `cox_invoke_tool`, " +
                    "read whole by the guest: ${whole.cell()} ms; the host's half alone: ${host.cell()} ms.",
            )
        }

    private fun setup(fixture: PluginFixture): InstanceSetup {
        val manifest = parseManifestToml(fixture.manifest())
        val limits = PluginLimits.of(manifest.limits)
        return InstanceSetup(
            pluginId = manifest.id,
            memoryBytes = limits.memoryBytes,
            setupGas = CallBudget.gas(limits.callCap),
            wasi = WasiMounts(manifest.wasi),
            hostFunctions = fixture.hostFunctions(),
            log = null,
        )
    }

    private fun measureStarts(
        bytes: ByteArray,
        setup: InstanceSetup,
    ): Starts {
        val starts = Starts()
        repeat(WARMUP_STARTS) { coldStart(bytes, setup, Starts()) }
        repeat(this.starts) { coldStart(bytes, setup, starts) }
        val module = engine.compile(bytes)
        repeat(WARMUP_STARTS) { warmStart(module, setup, Starts()) }
        repeat(this.starts) { warmStart(module, setup, starts) }
        return starts
    }

    private fun coldStart(
        bytes: ByteArray,
        setup: InstanceSetup,
        into: Starts,
    ) {
        val module = timed(into.decode) { decodeModule(bytes) }
        timed(into.validate) { validateModule(module) }
        val instance = timed(into.instantiate) { engine.instantiate(module, setup) }
        timed(into.init) { init(instance) }
    }

    private fun warmStart(
        module: Module,
        setup: InstanceSetup,
        into: Starts,
    ) {
        val instance = timed(into.warmInstantiate) { engine.instantiate(module, setup) }
        timed(into.warmInit) { init(instance) }
    }

    // `cox_init` through a worker of its own, as a session's first call runs.
    private fun init(instance: KwaInstance) {
        PluginHost("bench", instance, CALL_CAP).use { host ->
            runBlocking { host.call(Lane.CONTROL, PluginCall.INIT.export, Payloads.INIT, CALL_CAP) }
        }
    }

    private fun measureCalls(
        bytes: ByteArray,
        setup: InstanceSetup,
    ): Map<PluginCall, CallMeasure> {
        val module = engine.compile(bytes)
        val direct = engine.instantiate(module, setup).also { it.checked(PluginCall.INIT) }
        val worked = engine.instantiate(module, setup)
        return PluginHost("bench", worked, CALL_CAP).use { host ->
            runBlocking { host.call(Lane.CONTROL, PluginCall.INIT.export, Payloads.INIT, CALL_CAP) }
            PluginCall.entries.filter { direct.exports(it.export) }.associateWith { call ->
                val alone = timeCalls { direct.checked(call) }
                val gas = direct.lastGas
                val throughWorker =
                    timeCalls { runBlocking { host.call(Lane.CONTROL, call.export, call.input, CALL_CAP) } }
                CallMeasure(alone, throughWorker, gas)
            }
        }
    }

    private fun timeCalls(call: () -> Unit): Samples {
        repeat(WARMUP_CALLS) { call() }
        val times = Samples()
        repeat(calls) { timed(times) { call() } }
        return times
    }

    private fun KwaInstance.checked(call: PluginCall) {
        checkNotNull(call(call.export, call.input, CallBudget.gas(CALL_CAP))) { "${call.export} is absent" }
    }

    // Instructions per millisecond of a guest that never returns, timed until its gas is gone.
    private fun spinRate(): Long {
        val setup =
            InstanceSetup(
                "bench",
                PluginLimits.of(Limits()).memoryBytes,
                SPIN_GAS,
                WasiMounts(false),
                HostFunctions.stubs(),
                null,
            )
        val instance = engine.instantiate(engine.compile(GuestModules.FAILURES), setup)
        val times = Samples()
        repeat(SPIN_RUNS) {
            timed(times) {
                try {
                    instance.call("spin", ByteArray(0), SPIN_GAS)
                } catch (expected: PluginError.Timeout) {
                    check(expected.export == "spin")
                }
            }
        }
        return SPIN_GAS / times.median.inWholeMicroseconds.coerceAtLeast(1) * MICROS_PER_MS
    }

    private companion object {
        const val WARMUP_STARTS = 3
        const val WARMUP_CALLS = 50
        const val SPIN_RUNS = 5
        const val LARGE_RUNS = 20
        const val SPIN_GAS = 200_000_000L
        const val MICROS_PER_MS = 1000L
        val CALL_CAP: Duration = PluginLimits.of(Limits()).callCap

        const val START_HEADER =
            "| Module | KiB | Decode | Validate | Instantiate | `cox_init` | Cold start | Warm start |\n" +
                "|---|---:|---:|---:|---:|---:|---:|---:|"
        const val CALL_HEADER =
            "| Module | Call | Instance | Through the worker | Gas (Wasm instructions) | Instructions per ms |\n" +
                "|---|---|---:|---:|---:|---:|"
    }
}

private const val BYTES_PER_KIB = 1024
private const val NANOS_PER_MS = 1_000_000L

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

/** One export of one plugin, timed on the instance and through the worker, with the gas one call used. */
private class CallMeasure(
    val alone: Samples,
    val throughWorker: Samples,
    val gas: Long,
)

private fun startRow(
    fixture: PluginFixture,
    size: Int,
    starts: Starts,
): String =
    row(
        fixture.wasm.substringAfter('/'),
        "${size / BYTES_PER_KIB}",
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
        measure.alone.cell(),
        measure.throughWorker.cell(),
        "${measure.gas}",
        "${measure.gas * NANOS_PER_MS /
            measure.alone.median.inWholeNanoseconds
                .coerceAtLeast(1)
        }",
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
