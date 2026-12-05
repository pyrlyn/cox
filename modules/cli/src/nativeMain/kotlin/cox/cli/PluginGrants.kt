package cox.cli

import cox.pluginhost.DiscoveredPlugin
import cox.pluginhost.Fetched
import cox.pluginhost.GrantVerdict
import cox.pluginhost.InstallSource
import cox.pluginhost.LINK_DIGEST
import cox.pluginhost.PackageState
import cox.pluginhost.PackageUnreadable
import cox.pluginhost.PluginSource
import cox.pluginhost.Staging
import cox.pluginhost.activateVersion
import cox.pluginhost.checkGrant
import cox.pluginhost.discover
import cox.pluginhost.grantScope
import cox.pluginhost.linkPackage
import cox.pluginhost.loadManifest
import cox.pluginhost.parseInstallSource
import cox.pluginhost.pluginDir
import cox.pluginhost.recordOf
import cox.pluginhost.shortDigest
import cox.pluginhost.stagePackage
import cox.protocol.GrantScope
import cox.protocol.PluginStore
import cox.protocol.StoreError
import cox.protocol.StoreException
import cox.sanitize.sanitize
import kotlinx.io.IOException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private const val NO_ROOT = "no repository root to scope the grant to"

/**
 * `cox plugin link <dir> [--yes]`: uses a built package in place, copying nothing, and runs the same approval as
 * `install` keyed to the fixed link digest: a rebuild changes the package digest on every save, and linking exists so
 * that alone never asks again.
 */
internal suspend fun PluginCli.link(
    source: String,
    yes: Boolean,
): Int {
    val dir = resolved("link", source)
    val manifest = loadedOrRefused("link", dir, expectId = null).manifest
    linkPackage(pluginDir(home, manifest.id), dir)
    out("linked ${manifest.id} v${sanitize(manifest.version)} (dev) -> $dir")
    withStore { store ->
        val lines = ArrayList<String>()
        decide(lines, store, Decision(manifest, GrantScope.User, LINK_DIGEST, sourceOf("link", dir), yes))
        lines.forEach(::out)
    }
    return EXIT_OK
}

/**
 * `cox plugin enable <id> [--project] [--yes]`. Only `--project` makes discovery look under the repository's
 * `.cox/plugins/`, so a repository never gains a grant just by being visited, and the grant is scoped to its root.
 */
internal suspend fun PluginCli.enable(
    id: String,
    project: Boolean,
    yes: Boolean,
): Int {
    val root = if (project) gitRoot() else null
    if (project && root == null) {
        out("plugin $id: --project needs a git repository at ${place.cwd}")
        return EXIT_OK
    }
    val plugin = discover(home, root).plugins.firstOrNull { it.id == id }
    val loaded = plugin?.state as? PackageState.Loaded
    val scope = plugin?.let { grantScope(it.source, root) }
    when {
        plugin == null -> {
            out(
                "plugin $id not found${if (project) "" else " (pass --project to grant a project plugin)"}",
            )
        }

        loaded == null -> {
            out("plugin $id skipped: ${sanitize((plugin.state as PackageState.Skipped).reason)}")
        }

        scope == null -> {
            out("plugin $id: $NO_ROOT")
        }

        else -> {
            enableLoaded(plugin, loaded, scope, yes)
        }
    }
    return EXIT_OK
}

private suspend fun PluginCli.enableLoaded(
    plugin: DiscoveredPlugin,
    loaded: PackageState.Loaded,
    scope: GrantScope,
    yes: Boolean,
) {
    // A linked plugin's grant lives under the link digest; the check still gets the real digest.
    val key = plugin.grantDigest() ?: loaded.digest
    withStore { store ->
        val stored = storedOrNone { store.grantGet(plugin.id, scope, key) }
        if (checkGrant(loaded.manifest, loaded.digest, stored) == GrantVerdict.Granted) {
            out("plugin ${plugin.id} is already granted")
        } else {
            val source = stored?.source ?: defaultSource(plugin)
            val lines = ArrayList<String>()
            decide(lines, store, Decision(loaded.manifest, scope, key, source, yes))
            lines.forEach(::out)
        }
    }
}

/** `cox plugin disable <id> [--project]`: clears `enabled` on the grant; the files and stored data stay. */
internal suspend fun PluginCli.disable(
    id: String,
    project: Boolean,
): Int {
    val root = if (project) gitRoot() else null
    val plugin = discover(home, root).plugins.firstOrNull { it.id == id }
    val key = plugin?.grantDigest()
    val scope = plugin?.let { grantScope(it.source, root) }
    when {
        plugin == null -> out("plugin $id not found")
        key == null -> out("plugin $id is skipped; nothing to disable")
        scope == null -> out("plugin $id: $NO_ROOT")
        else -> withStore { store -> disableAt(store, id, scope, key) }
    }
    return EXIT_OK
}

private suspend fun PluginCli.disableAt(
    store: PluginStore,
    id: String,
    scope: GrantScope,
    key: String,
) {
    try {
        store.grantSetEnabled(id, scope, key, false)
        out("plugin $id disabled")
    } catch (missing: StoreException) {
        if (missing.error != StoreError.NotFound) throw missing
        out("plugin $id has no grant to disable")
    }
}

/**
 * The source a grant records when none was stored: a project plugin is repository content with no outside path; a
 * linked one is a link, so the check still sees it as linked; any other user plugin's is its version directory.
 */
internal fun defaultSource(plugin: DiscoveredPlugin): JsonElement =
    when {
        plugin.source == PluginSource.PROJECT -> JsonObject(mapOf("kind" to JsonPrimitive("project")))
        plugin.dev -> sourceOf("link", plugin.dir)
        else -> sourceOf("path", plugin.dir)
    }

internal fun PluginCli.resolved(
    verb: String,
    source: String,
): String =
    try {
        canonical(source).toString()
    } catch (missing: IOException) {
        throw PluginCommandException("cannot $verb $source: ${missing.message}", missing)
    }

/** [loadManifest], a refusal worded as the command's. */
internal fun loadedOrRefused(
    verb: String,
    dir: String,
    expectId: String?,
): PackageState.Loaded =
    try {
        loadManifest(dir, expectId)
    } catch (unreadable: PackageUnreadable) {
        throw PluginCommandException("cannot $verb $dir: ${sanitize(unreadable.reason)}", unreadable)
    }
