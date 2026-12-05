package cox.pluginhost

import cox.pluginapi.PluginManifest
import cox.protocol.GrantScope
import cox.protocol.PluginGrant
import cox.protocol.PluginStore
import cox.protocol.Rollout
import cox.protocol.StoreException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Clock

/** A discovered plugin's manifest state. */
public sealed interface PackageState {
    /** The manifest parsed and validated, and the package was digested: ready for the grant check. */
    public data class Loaded(
        public val manifest: PluginManifest,
        /** SHA-256 over the package tree ([packageDigestOf]). */
        public val digest: String,
    ) : PackageState

    /** Missing, unreadable or invalid: listed with [reason], never fatal. */
    public data class Skipped(
        public val reason: String,
    ) : PackageState
}

/** One discovered plugin id, loaded or skipped. */
public data class DiscoveredPlugin(
    /** The directory name it was found under. */
    public val id: String,
    public val source: PluginSource,
    /** The package directory: the version a user plugin's `current` names, or its `cox plugin link` target. */
    public val dir: String,
    public val state: PackageState,
    /**
     * A user plugin opened with `cox plugin link`: read in place, never staged, and its grant is keyed to
     * [LINK_DIGEST], since a rebuild changes the package digest on every save.
     */
    public val dev: Boolean = false,
) {
    /** The digest a grant for this plugin is stored and looked up under; null when nothing loaded to digest. */
    public fun grantDigest(): String? =
        when (state) {
            is PackageState.Loaded -> if (dev) LINK_DIGEST else state.digest
            is PackageState.Skipped -> null
        }
}

/** One discovery pass: every plugin found, sorted by id, and notices such as a shadowed project plugin. */
public data class Discovered(
    public val plugins: List<DiscoveredPlugin>,
    public val notices: List<String>,
)

/**
 * The grant verdict of one discovered, loaded plugin: the row at its [DiscoveredPlugin.grantDigest] in its scope, run
 * through [checkGrant] with the real digest. A missing store, a read error or a project plugin with no root count as
 * no grant, never a wider one.
 */
public suspend fun verdictFor(
    plugin: DiscoveredPlugin,
    loaded: PackageState.Loaded,
    store: PluginStore?,
    projectRoot: String?,
): GrantVerdict {
    val scope = grantScope(plugin.source, projectRoot)
    val key = plugin.grantDigest() ?: loaded.digest
    val stored =
        if (scope == null || store == null) {
            null
        } else {
            try {
                store.grantGet(plugin.id, scope, key)
            } catch (_: StoreException) {
                null
            }
        }
    return checkGrant(loaded.manifest, loaded.digest, stored)
}

/**
 * The scope a discovered plugin's grant is checked under: a project plugin's is keyed on its repository root, so the
 * same id in another clone asks again. Null for a project plugin with no root.
 */
public fun grantScope(
    source: PluginSource,
    projectRoot: String?,
): GrantScope? =
    when (source) {
        PluginSource.USER -> GrantScope.User
        PluginSource.PROJECT -> projectRoot?.let(GrantScope::Project)
    }

/**
 * Writes the grant of [capabilities] for plugin [id] at [digest] in [scope], enabled and decided now: the one place a
 * grant row is assembled, so the command line and a later grant dialog store the same shape. [source] is where the
 * package came from (`{"kind": "path" | "link" | "project", ...}`), which update re-reads and the link check reads.
 */
public suspend fun PluginStore.writeGrant(
    id: String,
    scope: GrantScope,
    digest: String,
    capabilities: List<String>,
    source: JsonElement,
) {
    val decidedAt = Rollout.timestamp(Clock.System.now().toEpochMilliseconds())
    grantPut(PluginGrant(id, scope, digest, JsonArray(capabilities.map(::JsonPrimitive)), true, source, decidedAt))
}
