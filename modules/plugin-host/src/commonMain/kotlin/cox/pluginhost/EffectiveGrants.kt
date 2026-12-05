package cox.pluginhost

import cox.pluginapi.PluginManifest
import cox.protocol.PluginStore

/**
 * The capability lines a plugin may use at run time: what its host functions check a call against (`kv`, `net:<host>`,
 * `model:cheap`, ...). In the archive a plugin loaded only when its grant check said [GrantVerdict.Granted], and then
 * its host functions were bound to [capabilityList] of its manifest; that is what [granted] gives.
 */
public fun interface EffectiveGrants {
    /** The lines [manifest]'s plugin may use; empty when it may use none. */
    public fun lines(manifest: PluginManifest): Set<String>

    public companion object {
        /** Everything the manifest asks for, with no grant consulted: the default until a grant store is wired. */
        public val ManifestOnly: EffectiveGrants = EffectiveGrants { capabilityList(it).toSet() }

        /**
         * The grants on file: a plugin of [found] whose verdict is [GrantVerdict.Granted] gets its manifest's lines,
         * any other manifest none. A manifest that is not the one discovered, by id and content, gets none either, so
         * changed bytes never run under an old grant.
         */
        public suspend fun granted(
            found: Discovered,
            store: PluginStore?,
            projectRoot: String?,
        ): EffectiveGrants {
            val granted = mutableMapOf<String, PluginManifest>()
            for (plugin in found.plugins) {
                val loaded = plugin.state as? PackageState.Loaded ?: continue
                if (verdictFor(plugin, loaded, store, projectRoot) == GrantVerdict.Granted) {
                    granted[plugin.id] = loaded.manifest
                }
            }
            return EffectiveGrants { manifest ->
                if (granted[manifest.id] == manifest) capabilityList(manifest).toSet() else emptySet()
            }
        }
    }
}
