package cox.pluginhost

import kwa.execution.Extern
import kwa.execution.FunctionInstance
import kwa.execution.ImportResolver
import kwa.execution.ModuleInstance
import kwa.execution.Store
import kwa.execution.StoreLimits
import kwa.execution.Value
import kwa.execution.instantiate
import kwa.module.FunctionType
import kwa.module.ImportDescriptor
import kwa.module.Module
import kwa.module.ValueType
import kwa.wasi.ManualClock
import kwa.wasi.SeededRandom
import kwa.wasi.Wasi
import kwa.wasi.WasiConfig

/** The outcome of one export: its return code, its output and, when it failed, its error text. */
internal class CallResult(
    val code: Int,
    val output: ByteArray,
    val error: String?,
)

/**
 * One plugin instance for the readiness benchmark: a validated module linked in its own store against
 * [ExtismKernel], no-op `cox:host/v1` and `cox:desktop/v1` functions, and WASI when the module imports it.
 *
 * Every cox host function answers `{"Ok":null}`, the reply of a call with nothing to return, so the SDKs see a
 * host that grants everything and stores nothing.
 */
internal class GuestPlugin private constructor(
    private val store: Store,
    private val kernel: ExtismKernel,
    private val counter: HostCallCounter,
    val instance: ModuleInstance,
) {
    /** Host functions the guest has called so far, kernel and cox ones alike. */
    val hostCalls: Long get() = counter.calls

    /** The gas the last [call] used, about its Wasm instructions; null in a store without gas. */
    var lastGas: Long? = null
        private set

    /** Runs [export] on [input] the way extism does: a fresh kernel, the input, the call, then the output. */
    fun call(
        export: String,
        input: ByteArray,
    ): CallResult {
        store.gas?.let { store.gas = GAS_PER_CALL }
        kernel.reset()
        kernel.setInput(input)
        val code = (instance.invoke(export).single() as Value.I32).value
        lastGas = store.gas?.let { GAS_PER_CALL - it }
        return CallResult(code, kernel.output(), if (code == 0) null else kernel.error())
    }

    fun exports(name: String): Boolean = instance.export(name) is FunctionInstance

    companion object {
        /** Enough instructions for any one call of the fixtures; a guest that loops forever still stops. */
        const val GAS_PER_CALL: Long = 10_000_000_000

        private const val EXTISM = "extism:host/env"
        private val COX_MODULES = setOf("cox:host/v1", "cox:desktop/v1")
        private val OK_NULL = "{\"Ok\":null}".encodeToByteArray()

        // A reactor's set-up, run once per instance before any export; extism probes the same names.
        private val INIT_EXPORTS = listOf("_initialize", "__wasm_call_ctors", "hs_init")

        /**
         * Instantiates [module] (already validated) in a new store, metered when [gas] is on, and runs its set-up.
         * Instantiating, linking and the set-up are what a warm start pays before `cox_init`.
         */
        fun load(
            module: Module,
            gas: Boolean,
        ): GuestPlugin {
            val store = Store(StoreLimits(gas = if (gas) GAS_PER_CALL else null))
            val kernel = ExtismKernel()
            val counter = HostCallCounter()
            val hosts = hostFunctions(module, store, kernel, counter)
            val resolver = ImportResolver { from, name -> hosts[from to name] }
            val wasi = if (module.imports.any { it.module == WASI }) Wasi(wasiConfig()) else null
            val instance = store.instantiate(module, wasi?.imports(store, resolver) ?: resolver)
            if (wasi != null) {
                wasi.initialize(instance)
            } else {
                INIT_EXPORTS.firstOrNull { instance.export(it) is FunctionInstance }?.let { instance.invoke(it) }
            }
            return GuestPlugin(store, kernel, counter, instance)
        }

        // What the archive gave a WASI plugin: no arguments, no environment, no preopens; the clock and the
        // random bytes are fixed so runs repeat.
        private fun wasiConfig(): WasiConfig = WasiConfig(clock = ManualClock(), random = SeededRandom(0))

        private fun hostFunctions(
            module: Module,
            store: Store,
            kernel: ExtismKernel,
            counter: HostCallCounter,
        ): Map<Pair<String, String>, Extern> =
            module.imports
                .mapNotNull { import ->
                    val typeIndex = (import.descriptor as? ImportDescriptor.Function)?.typeIndex
                    val type = typeIndex?.let { module.types[it.toInt()] }
                    val body =
                        when {
                            type == null -> null
                            import.module == EXTISM -> KERNEL_FUNCTIONS[import.name]
                            import.module in COX_MODULES -> coxFunction(type)
                            else -> null
                        }
                    if (type == null || body == null) return@mapNotNull null
                    val function =
                        store.hostFunction(type) { args ->
                            counter.calls++
                            body(kernel, args)
                        }
                    (import.module to import.name) to function
                }.toMap()

        private fun coxFunction(type: FunctionType): HostBody? {
            // Every cox host function is `(i64) -> i64` at the wasm level; another shape would not link in cox either.
            if (type != FunctionType(listOf(ValueType.I64), listOf(ValueType.I64))) return null
            return { kernel, _ -> i64(kernel.blocks.write(OK_NULL)) }
        }

        private const val WASI = "wasi_snapshot_preview1"
    }
}

internal class HostCallCounter {
    var calls = 0L
}

private val NOTHING = emptyList<Value>()

private fun List<Value>.long(index: Int): Long = (this[index] as Value.I64).value

private fun List<Value>.i32AsLong(index: Int): Long = (this[index] as Value.I32).value.toLong()

private fun i64(value: Long): List<Value> = listOf(Value.I64(value))

private fun i32(value: Int): List<Value> = listOf(Value.I32(value))

private typealias HostBody = (ExtismKernel, List<Value>) -> List<Value>

/** The kernel exports and the extism built-ins the benchmark provides, by import name. */
private val KERNEL_FUNCTIONS: Map<String, HostBody> =
    buildMap {
        put("alloc") { kernel, args -> i64(kernel.blocks.alloc(args.long(0))) }
        put("free") { kernel, args -> NOTHING.also { kernel.blocks.free(args.long(0)) } }
        put("length") { kernel, args -> i64(kernel.blocks.length(args.long(0))) }
        put("length_unsafe") { kernel, args -> i64(kernel.blocks.length(args.long(0))) }
        put("load_u8") { kernel, args -> i32(kernel.blocks.load(args.long(0), Byte.SIZE_BYTES).toInt()) }
        put("load_u64") { kernel, args -> i64(kernel.blocks.load(args.long(0), Long.SIZE_BYTES)) }
        put("store_u8") { kernel, args ->
            NOTHING.also { kernel.blocks.store(args.long(0), Byte.SIZE_BYTES, args.i32AsLong(1)) }
        }
        put("store_u64") { kernel, args ->
            NOTHING.also { kernel.blocks.store(args.long(0), Long.SIZE_BYTES, args.long(1)) }
        }
        put("input_length") { kernel, _ -> i64(kernel.inputLength()) }
        put("input_load_u8") { kernel, args -> i32(kernel.inputLoad(args.long(0), Byte.SIZE_BYTES).toInt()) }
        put("input_load_u64") { kernel, args -> i64(kernel.inputLoad(args.long(0), Long.SIZE_BYTES)) }
        put("output_set") { kernel, args -> NOTHING.also { kernel.outputSet(args.long(0), args.long(1)) } }
        put("error_set") { kernel, args -> NOTHING.also { kernel.errorSet(args.long(0)) } }
        // Built-ins no cox SDK calls; a plugin on raw extism-pdk could, and finds no config, no vars and no log.
        put("config_get") { _, _ -> i64(ExtismKernel.NONE) }
        put("var_get") { _, _ -> i64(ExtismKernel.NONE) }
        for (name in listOf("var_set", "log_warn", "log_info", "log_debug", "log_error", "log_trace")) {
            put(name) { _, _ -> NOTHING }
        }
    }
