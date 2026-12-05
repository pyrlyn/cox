package cox.pluginhost

import cox.pluginapi.ManifestParseException
import cox.pluginapi.parseManifestToml

/** [PluginLoader.load] from the text of `plugin.toml`; text that does not parse is [PluginError.Manifest]. */
public fun PluginLoader.load(
    manifestToml: String,
    wasm: ByteArray,
    hostFunctions: HostFunctions = HostFunctions.stubs(),
    log: PluginLog? = null,
): PluginHost {
    val manifest =
        try {
            parseManifestToml(manifestToml)
        } catch (bad: ManifestParseException) {
            throw PluginError.Manifest(bad.message ?: "plugin.toml does not parse", bad)
        }
    return load(manifest, wasm, hostFunctions, log)
}
