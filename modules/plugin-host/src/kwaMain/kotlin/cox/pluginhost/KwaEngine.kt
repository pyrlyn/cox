package cox.pluginhost

import kwa.binary.ModuleDecodeException
import kwa.binary.decodeModule
import kwa.execution.Extern
import kwa.execution.FunctionInstance
import kwa.execution.ImportResolver
import kwa.execution.LinkException
import kwa.execution.MemoryInstance
import kwa.execution.ModuleInstance
import kwa.execution.Store
import kwa.execution.StoreLimits
import kwa.execution.Trap
import kwa.execution.Value
import kwa.execution.instantiate
import kwa.module.FunctionType
import kwa.module.ImportDescriptor
import kwa.module.Module
import kwa.module.ValueType
import kwa.validation.ModuleValidationException
import kwa.validation.validateModule
import kwa.wasi.HostClock
import kwa.wasi.HostFileSystem
import kwa.wasi.HostRandom
import kwa.wasi.MEMORY_EXPORT
import kwa.wasi.Preopen
import kwa.wasi.Wasi
import kwa.wasi.WasiConfig
import kwa.wasi.WasiException

// macOS and Linux run plugins on kwa.
internal actual fun platformEngine(): PluginEngine? = KwaEngine()

/**
 * Plugins on kwa. A plugin gets a store of its own, metered, with its memory cap; its `extism:host/env` imports link
 * to [ExtismKernel], `cox:host/v1` and `cox:desktop/v1` to its [HostFunctions], and `wasi_snapshot_preview1` to
 * kwa's WASI only when the manifest asks for it. Any other import fails the load, as it failed extism's link.
 */
internal class KwaEngine(
    /** What a WASI guest sees: no arguments and no environment, as extism gave it (P16), and its granted mounts. */
    private val wasiConfig: (List<Preopen>) -> WasiConfig = { preopens ->
        WasiConfig(clock = HostClock, random = HostRandom, preopens = preopens)
    },
) : PluginEngine {
    override fun load(
        wasm: ByteArray,
        setup: InstanceSetup,
    ): PluginInstance = instantiate(compile(wasm), setup)

    /** Decodes and validates [wasm]: the cold part of a start, which a host that keeps modules pays once. */
    fun compile(wasm: ByteArray): Module =
        try {
            decodeModule(wasm).also { validateModule(it) }
        } catch (bad: ModuleDecodeException) {
            throw PluginError.Load(bad.message ?: "the module does not decode", bad)
        } catch (bad: ModuleValidationException) {
            throw PluginError.Load(bad.message ?: "the module does not validate", bad)
        }

    /** Links [module] in a new store and runs its runtime's set-up: the warm part of a start. */
    fun instantiate(
        module: Module,
        setup: InstanceSetup,
    ): KwaInstance {
        val store = Store(StoreLimits(maxMemoryBytes = setup.memoryBytes, gas = setup.setupGas))
        val guest = GuestMemory()
        val kernel = ExtismKernel(room = { setup.memoryBytes - guest.bytes() }, log = setup.log)
        val call = CurrentCall(setup.pluginId)
        val resolver = Imports(module, store, kernel, setup.hostFunctions, call).resolver()
        val wasi = if (setup.wasi.wasi) Wasi(wasiConfig(preopens(setup.wasi.mounts))) else null
        val instance =
            try {
                store.instantiate(module, wasi?.imports(store, resolver) ?: resolver)
            } catch (bad: LinkException) {
                throw PluginError.Load(bad.message ?: "the module does not link", bad)
            } catch (trap: Trap) {
                throw PluginError.Load(trap.message ?: "the module traps while instantiating", trap)
            }
        guest.memory = instance.export(MEMORY_EXPORT) as? MemoryInstance
        if (wasi != null && guest.memory != null) wasi.bind(instance)
        initializeRuntime(instance)
        return KwaInstance(store, instance, kernel, call)
    }

    // extism's `detect_guest_runtime` and `initialize_guest_runtime`: Haskell's `hs_init`, then a WASI or reactor
    // `__wasm_call_ctors` or `_initialize`; each only with the signature extism accepts.
    private fun initializeRuntime(instance: ModuleInstance) {
        val haskell = instance.function(HS_INIT)?.takeIf { it.type.parameters == HS_INIT_PARAMETERS }
        val runtime =
            if (haskell != null) {
                listOfNotNull(instance.function(INITIALIZE)?.takeIf { it.type == NO_SIGNATURE }, haskell)
            } else {
                listOfNotNull(
                    (
                        instance.function(
                            CALL_CTORS,
                        ) ?: instance.function(INITIALIZE)
                    )?.takeIf { it.type == NO_SIGNATURE },
                )
            }
        for (function in runtime) {
            val arguments = function.type.parameters.map { Value.I32(0) }
            try {
                instance.store.invoke(function, arguments)
            } catch (trap: Trap) {
                throw PluginError.Load("failed to initialize the guest runtime: ${trap.message}", trap)
            }
        }
    }

    private companion object {
        const val HS_INIT = "hs_init"
        const val INITIALIZE = "_initialize"
        const val CALL_CTORS = "__wasm_call_ctors"
        val NO_SIGNATURE = FunctionType(emptyList(), emptyList())
        val HS_INIT_PARAMETERS = listOf(ValueType.I32, ValueType.I32)
    }
}

private fun ModuleInstance.function(name: String): FunctionInstance? = export(name) as? FunctionInstance

/** The granted mounts as kwa preopens, a read-only one behind [ReadOnlyFileSystem]; a missing one fails the load. */
internal fun preopens(mounts: List<Mount>): List<Preopen> =
    mounts.map { mount ->
        val host =
            try {
                HostFileSystem(mount.host)
            } catch (bad: WasiException) {
                throw PluginError.Load("cannot mount ${mount.host}: ${bad.message}", bad)
            }
        Preopen(mount.guest, if (mount.readOnly) ReadOnlyFileSystem(host) else host)
    }

/** The guest's exported memory, once there is an instance: what it holds counts against the cap with the kernel's. */
internal class GuestMemory {
    var memory: MemoryInstance? = null

    fun bytes(): Long = memory?.let { it.pages.toLong() * kwa.execution.PAGE_SIZE } ?: 0
}

/** The export the worker is running, for the host functions' [HostCall]. */
internal class CurrentCall(
    val pluginId: String,
) {
    var export: String = ""
}

/** Builds the host functions one plugin's imports resolve to. */
private class Imports(
    private val module: Module,
    private val store: Store,
    private val kernel: ExtismKernel,
    private val hostFunctions: HostFunctions,
    private val call: CurrentCall,
) {
    fun resolver(): ImportResolver {
        val externs = HashMap<Pair<String, String>, Extern>()
        for (import in module.imports) {
            val key = import.module to import.name
            when (import.module) {
                EXTISM_MODULE -> {
                    externs[key] = kernelFunction(import.name, import.descriptor)
                }

                HostFunctions.HOST_MODULE, HostFunctions.DESKTOP_MODULE -> {
                    hostFunctions[HostImport(import.module, import.name)]?.let { externs[key] = coxFunction(it) }
                }
            }
        }
        return ImportResolver { module, name -> externs[module to name] }
    }

    private fun kernelFunction(
        name: String,
        descriptor: ImportDescriptor,
    ): Extern {
        if (descriptor !is ImportDescriptor.Function) {
            throw PluginError.Load("linked modules cannot access non-function exports of extism kernel")
        }
        val function =
            KERNEL_FUNCTIONS[name] ?: throw PluginError.Load("Invalid function import from $EXTISM_MODULE: $name")
        val type = FunctionType(function.parameters.map { it.valueType() }, listOfNotNull(function.result?.valueType()))
        return store.hostFunction(type) { args ->
            val result = function.body(kernel, LongArray(args.size) { args[it].long() })
            when (function.result) {
                null -> NOTHING
                WasmType.I32 -> listOf(Value.I32(result.toInt()))
                WasmType.I64 -> listOf(Value.I64(result))
            }
        }
    }

    // The archive's `memory_get_val` and `memory_set_val`: the argument is the block at the offset, the reply a new
    // block.
    private fun coxFunction(function: HostFunction): Extern =
        store.hostFunction(COX_SIGNATURE) { args ->
            val argument = kernel.memory.block(args.single().long())
            val reply = function.invoke(HostCall(call.pluginId, call.export), argument)
            listOf(Value.I64(kernel.memory.write(reply)))
        }

    private companion object {
        const val EXTISM_MODULE = "extism:host/env"
        val COX_SIGNATURE = FunctionType(listOf(ValueType.I64), listOf(ValueType.I64))
        val NOTHING = emptyList<Value>()
    }
}

private fun WasmType.valueType(): ValueType =
    when (this) {
        WasmType.I32 -> ValueType.I32
        WasmType.I64 -> ValueType.I64
    }

private fun Value.long(): Long =
    when (this) {
        is Value.I32 -> value.toLong()
        is Value.I64 -> value
        else -> throw KernelFailure("Invalid input type")
    }
