package cox.pluginhost

/**
 * What an instance is made with: the plugin's id, its caps, whether it gets WASI and which directories it sees, and its
 * host functions.
 */
internal class InstanceSetup(
    val pluginId: String,
    val memoryBytes: Long,
    /** The gas the guest runtime's own set-up may use: the plugin's call cap. */
    val setupGas: Long,
    /** Whether the WASI imports link, and the directories they open. */
    val wasi: WasiMounts,
    val hostFunctions: HostFunctions,
    val log: PluginLog?,
)

/** A WebAssembly engine that runs plugins: kwa on macOS and Linux. */
internal interface PluginEngine {
    /** Decodes, validates, links and initializes [wasm]; a failure is [PluginError.Load]. */
    fun load(
        wasm: ByteArray,
        setup: InstanceSetup,
    ): PluginInstance
}

/** One instantiated plugin. Not thread-safe: only its [PluginHost]'s worker calls it. */
internal interface PluginInstance {
    /** Whether [export] is a function extism would call: no parameters, and no result or one `i32`. */
    fun exports(export: String): Boolean

    /**
     * Runs [export] on [input] the way extism does: the kernel reset, the input set, the call with [gas], then the
     * output, or a [PluginError]. Null when the plugin does not have [export].
     */
    fun call(
        export: String,
        input: ByteArray,
        gas: Long,
    ): ByteArray?
}

/** This platform's engine, or null where plugins do not run yet. */
internal expect fun platformEngine(): PluginEngine?
