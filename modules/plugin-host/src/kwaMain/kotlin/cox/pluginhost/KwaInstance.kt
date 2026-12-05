package cox.pluginhost

import kwa.execution.FunctionInstance
import kwa.execution.ModuleInstance
import kwa.execution.Store
import kwa.execution.Trap
import kwa.execution.TrapKind
import kwa.execution.Value
import kwa.module.ValueType
import kwa.wasi.WasiExit

/**
 * One plugin on kwa, called as extism's `Plugin::call` does (`extism/runtime/src/plugin.rs`, `raw_call`): refill
 * the gas, reset the kernel, set the input, call, then read the error or the output.
 */
internal class KwaInstance(
    private val store: Store,
    private val instance: ModuleInstance,
    private val kernel: ExtismKernel,
    private val current: CurrentCall,
) : PluginInstance {
    /** The gas the last call used: about its WebAssembly instructions. */
    var lastGas: Long = 0
        private set

    override fun exports(export: String): Boolean = callable(export) != null

    private fun callable(export: String): FunctionInstance? =
        (instance.export(export) as? FunctionInstance)?.takeIf { function ->
            function.type.parameters.isEmpty() && function.type.results in ACCEPTED_RESULTS
        }

    override fun call(
        export: String,
        input: ByteArray,
        gas: Long,
    ): ByteArray? {
        val function = callable(export) ?: return null
        store.gas = gas
        kernel.reset()
        try {
            kernel.setInput(input)
        } catch (full: KernelOutOfMemory) {
            throw PluginError.OutOfMemory(export, full)
        }
        current.export = export
        val outcome =
            try {
                Ended.Returned((store.invoke(function, emptyList()).singleOrNull() as? Value.I32)?.value ?: 0)
            } catch (trap: Trap) {
                Ended.Trapped(trap)
            } catch (exit: WasiExit) {
                Ended.Exited(exit.code)
            } finally {
                current.export = ""
            }
        lastGas = gas - (store.gas ?: 0)
        return finish(export, outcome)
    }

    private sealed interface Ended {
        class Returned(
            val code: Int,
        ) : Ended

        class Trapped(
            val trap: Trap,
        ) : Ended

        class Exited(
            val code: Int,
        ) : Ended
    }

    // extism's order: out of fuel first, then an error the guest set (it wins over a trap and over any return
    // code), then the trap or the exit, then a non-zero return code.
    private fun finish(
        export: String,
        outcome: Ended,
    ): ByteArray {
        val error =
            if (store.gas == 0L) {
                PluginError.Timeout(export, (outcome as? Ended.Trapped)?.trap)
            } else {
                kernel.error()?.let { PluginError.Trap(export, it) } ?: outcome.failure(export)
            }
        if (error != null) throw error
        return kernel.output() ?: throw PluginError.Trap(export, "the output is outside the kernel's memory")
    }

    private fun Ended.failure(export: String): PluginError? =
        when (this) {
            is Ended.Trapped -> failure(export, trap)
            is Ended.Exited -> PluginError.Trap(export, "exit with status $code").takeIf { code != 0 }
            is Ended.Returned -> PluginError.Trap(export, "Returned non-zero exit code: $code").takeIf { code != 0 }
        }

    private fun failure(
        export: String,
        trap: Trap,
    ): PluginError =
        when {
            trap.kind == TrapKind.OutOfGas -> {
                PluginError.Timeout(export, trap)
            }

            trap.cause is KernelOutOfMemory || trap.kind == TrapKind.ResourceLimit -> {
                PluginError.OutOfMemory(export, trap)
            }

            // A kernel or cox function failed: its own message, as extism reports the root cause.
            trap.kind == TrapKind.HostFunction && trap.cause != null -> {
                PluginError.Trap(export, trap.cause?.message ?: "", trap)
            }

            else -> {
                PluginError.Trap(export, trap.message ?: trap.kind.message, trap)
            }
        }

    private companion object {
        val ACCEPTED_RESULTS = setOf(emptyList(), listOf(ValueType.I32))
    }
}
