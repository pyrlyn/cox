package cox.cli

import cox.pluginapi.AbiJson
import cox.pluginapi.Capabilities
import cox.pluginapi.PluginManifest
import cox.pluginapi.Surface
import cox.pluginhost.DiscoveredPlugin
import cox.pluginhost.GrantVerdict
import cox.pluginhost.PackageState
import cox.pluginhost.discover
import cox.pluginhost.shortDigest
import cox.pluginhost.verdictFor
import cox.protocol.PluginStore
import cox.sanitize.sanitize
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * `cox plugin list [--json]`: what discovery found, with the real grant state, and never a module compiled or run: a
 * project plugin is untrusted repository content and must not load before the user grants it.
 */
internal suspend fun PluginCli.list(json: Boolean): Int {
    val root = gitRoot()
    val found = discover(home, root)
    withStoreOrNone { store ->
        if (json) {
            val rows = found.plugins.map { rowJson(it, store, root) }
            val notices = found.notices.map(::JsonPrimitive)
            out(JsonObject(mapOf("plugins" to JsonArray(rows), "notices" to JsonArray(notices))).toString())
        } else {
            if (found.plugins.isEmpty()) out("plugins: none")
            found.plugins.forEach { out(rowLine(it, store, root)) }
            found.notices.forEach { out("notice: $it") }
        }
    }
    return EXIT_OK
}

private suspend fun rowLine(
    plugin: DiscoveredPlugin,
    store: PluginStore?,
    root: String?,
): String {
    val where = "${plugin.source.wireName}${devTag(plugin.dev)}"
    return when (val state = plugin.state) {
        is PackageState.Skipped -> {
            "${plugin.id} ($where): skipped — ${sanitize(state.reason)}"
        }

        is PackageState.Loaded -> {
            val (grant, loaded) = grantWords(verdictFor(plugin, state, store, root))
            val manifest = state.manifest
            "${plugin.id} ($where, v${sanitize(
                manifest.version,
            )}, digest ${shortDigest(state.digest)}, grant $grant, " +
                "$loaded, surfaces ${surfaceNames(
                    manifest,
                ).joinToString("+")}): ${declaredSummary(manifest.capabilities)}"
        }
    }
}

private suspend fun rowJson(
    plugin: DiscoveredPlugin,
    store: PluginStore?,
    root: String?,
): JsonObject =
    when (val state = plugin.state) {
        is PackageState.Skipped -> {
            buildJsonObject {
                put("id", JsonPrimitive(plugin.id))
                put("source", JsonPrimitive(plugin.source.wireName))
                put("state", JsonPrimitive("skipped"))
                put("reason", JsonPrimitive(state.reason))
                put("dev", JsonPrimitive(plugin.dev))
            }
        }

        is PackageState.Loaded -> {
            loadedJson(plugin, state, verdictFor(plugin, state, store, root))
        }
    }

private fun loadedJson(
    plugin: DiscoveredPlugin,
    state: PackageState.Loaded,
    verdict: GrantVerdict,
): JsonObject {
    val manifest = state.manifest
    return buildJsonObject {
        put("id", JsonPrimitive(plugin.id))
        put("source", JsonPrimitive(plugin.source.wireName))
        put("version", JsonPrimitive(manifest.version))
        put("digest", JsonPrimitive(state.digest))
        put("digest12", JsonPrimitive(shortDigest(state.digest)))
        put("grant", JsonPrimitive(grantState(verdict)))
        put("loaded", JsonPrimitive(verdict == GrantVerdict.Granted))
        put("state", JsonPrimitive("discovered"))
        put("dev", JsonPrimitive(plugin.dev))
        put("surfaces", JsonArray(surfaceNames(manifest).map(::JsonPrimitive)))
        put("declared", AbiJson.encodeToJsonElement(Capabilities.serializer(), manifest.capabilities))
        // Contributions outside `capabilities`.
        put("providers", JsonArray(manifest.provider.map { JsonPrimitive(it.name) }))
        put("models", JsonArray(manifest.models.map { JsonPrimitive(it.id) }))
        if (verdict is GrantVerdict.NeedsApproval) {
            put("grant_added", JsonArray(verdict.added.map(::JsonPrimitive)))
            put("grant_removed", JsonArray(verdict.removed.map(::JsonPrimitive)))
        }
    }
}

private fun grantState(verdict: GrantVerdict): String =
    when (verdict) {
        GrantVerdict.Granted -> "granted"
        GrantVerdict.Disabled -> "disabled"
        is GrantVerdict.NeedsApproval -> "needs_approval"
    }

/** The grant state and whether it loads, in the words a listing and `cox doctor` share. */
private fun grantWords(verdict: GrantVerdict): Pair<String, String> =
    when (verdict) {
        GrantVerdict.Granted -> "granted" to "loaded"
        GrantVerdict.Disabled -> "disabled" to NOT_LOADED
        is GrantVerdict.NeedsApproval -> needsApproval(verdict) to NOT_LOADED
    }

private const val NOT_LOADED = "not loaded"

private fun needsApproval(verdict: GrantVerdict.NeedsApproval): String =
    if (verdict.added.isEmpty()) {
        "needs approval (package changed)"
    } else {
        "needs approval (${verdict.added.joinToString(", ") { sanitize(it) }})"
    }

/** Counts of what `[capabilities]` declares, never what the plugin does: nothing here ran its module. */
private fun declaredSummary(caps: Capabilities): String {
    val counted =
        listOf(
            "tools" to caps.tools.size,
            "events" to caps.events.size,
            "hooks" to caps.hooks.size,
            "invoke" to caps.invoke.size,
            "decide" to caps.decide.size,
            "render" to caps.ui.render.size,
        ).filter { it.second > 0 }.map { "${it.first}=${it.second}" }
    val flags =
        listOf(
            "status" to caps.ui.status,
            "panel" to caps.ui.panel,
            "overlay" to caps.ui.overlay,
            "commands" to caps.ui.commands,
            "keys" to caps.terminalKeys(),
        ).filter { it.second }.map { it.first }
    return (counted + flags).ifEmpty { listOf("no declared capabilities") }.joinToString(" ")
}

/** The surfaces [manifest] loads on in listing order; an absent `surfaces` is every one, never an empty answer. */
internal fun surfaceNames(manifest: PluginManifest): List<String> =
    listOf(Surface.Terminal, Surface.Desktop, Surface.Headless, Surface.Acp)
        .filter(manifest::runsOn)
        .map { it.wireName }

/** `, dev` for a `cox plugin link`ed plugin, in every listing. */
internal fun devTag(dev: Boolean): String = if (dev) ", dev" else ""
