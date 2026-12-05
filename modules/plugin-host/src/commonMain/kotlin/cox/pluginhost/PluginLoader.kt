package cox.pluginhost

import cox.pluginapi.PluginManifest
import cox.pluginapi.validate

/**
 * Loads a plugin from its manifest and module bytes into a [PluginHost]. Finding packages, their digests, grants and
 * mounts belong to the loader above this one (K7g); this one takes what it is given.
 */
public class PluginLoader internal constructor(
    private val engine: PluginEngine?,
) {
    public constructor() : this(platformEngine())

    /** Whether plugins run on this platform; false on Windows until kwa builds there. */
    public val available: Boolean get() = engine != null

    /**
     * Validates [manifest], instantiates [wasm] under its limits, with WASI only when it asks for it and no
     * directories, and checks for `cox_init`. Throws [PluginError]: [PluginError.Unavailable] where plugins do not
     * run, [PluginError.Manifest], [PluginError.Load] or [PluginError.MissingExport].
     */
    public fun load(
        manifest: PluginManifest,
        wasm: ByteArray,
        hostFunctions: HostFunctions = HostFunctions.stubs(),
        log: PluginLog? = null,
    ): PluginHost {
        val engine = engine ?: throw PluginError.Unavailable()
        val limits = PluginLimits.of(checked(manifest).limits)
        val setup =
            InstanceSetup(
                pluginId = manifest.id,
                memoryBytes = limits.memoryBytes,
                setupGas = CallBudget.gas(limits.callCap),
                wasi = manifest.wasi,
                hostFunctions = hostFunctions,
                log = log,
            )
        return PluginHost(manifest.id, withInit(engine.load(wasm, setup)), limits.callCap)
    }

    private fun checked(manifest: PluginManifest): PluginManifest {
        val problem =
            manifest.validate()?.message
                ?: "the package has no wasm module to load".takeIf { manifest.wasm == null }
        if (problem != null) throw PluginError.Manifest(problem)
        return manifest
    }

    private fun withInit(instance: PluginInstance): PluginInstance {
        if (!instance.exports(PluginHost.INIT_EXPORT)) throw PluginError.MissingExport(PluginHost.INIT_EXPORT)
        return instance
    }
}
