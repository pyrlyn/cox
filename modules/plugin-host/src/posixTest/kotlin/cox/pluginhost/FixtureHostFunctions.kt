package cox.pluginhost

import cox.pluginapi.parseManifestToml

/** The host functions cox gives [this] plugin: every line its manifest asks for, over a scratch kv. */
internal fun PluginFixture.hostFunctions(kv: PluginKv = ScratchKv()): HostFunctions =
    HostEnv.forManifest(parseManifestToml(manifest()), services = HostServices(kv = kv)).functions()
