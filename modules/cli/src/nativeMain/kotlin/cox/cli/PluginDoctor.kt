package cox.cli

import cox.config.findGitRoot
import cox.pluginapi.PluginManifest
import cox.pluginapi.ProviderApi
import cox.pluginhost.DiscoveredPlugin
import cox.pluginhost.GrantVerdict
import cox.pluginhost.PackageState
import cox.pluginhost.PluginError
import cox.pluginhost.discover
import cox.pluginhost.verdictFor
import cox.protocol.Config
import cox.protocol.StoreException
import cox.sanitize.sanitize
import cox.session.CheckResult
import cox.store.SqliteStore
import cox.store.plugins
import kotlinx.io.files.SystemFileSystem

/**
 * `cox doctor`'s plugin rows (the archive's `check_plugins` and `check_plugin_providers`): one per discovered plugin,
 * loaded, disabled, not granted or skipped with why, `dev` for a linked one and the models a granted one brings; then
 * one `provider <name>` row per section a granted plugin serves; none when nothing is discovered. Never a failure: a
 * plugin that cannot load leaves cox working. Where plugins do not run, one row says so instead.
 */
internal suspend fun pluginRows(
    place: RunPlace,
    config: Config,
): List<CheckResult> {
    if (!place.host.devices.plugins) {
        return listOf(CheckResult.warn("plugins", PluginError.Unavailable().message.orEmpty(), ""))
    }
    val root = findGitRoot(SystemFileSystem.resolve(place.cwd))?.toString()
    val checked = checked(discover(place.home.toString(), root).plugins, place, root)
    val granted = checked.filter { it.verdict == GrantVerdict.Granted }.mapNotNull { it.manifest }
    return checked.map(Checked::row) + providerRows(granted, config, place.host.environment)
}

/** One discovered plugin as the doctor sees it: its manifest when it reads, and its grant. */
private class Checked(
    val plugin: DiscoveredPlugin,
    val manifest: PluginManifest?,
    val verdict: GrantVerdict?,
) {
    fun row(): CheckResult {
        val check = "plugin ${plugin.id}"
        val state = plugin.state
        if (state is PackageState.Skipped) return CheckResult.warn(check, "skipped: ${sanitize(state.reason)}", "")
        val word =
            when (verdict) {
                GrantVerdict.Granted -> "loaded"
                GrantVerdict.Disabled -> "disabled"
                is GrantVerdict.NeedsApproval, null -> "not granted"
            }
        // The same word `cox plugin list` shows for a linked package.
        val parts = listOfNotNull(word, "dev".takeIf { plugin.dev }, models())
        val detail = parts.joinToString("; ")
        return if (verdict ==
            GrantVerdict.Granted
        ) {
            CheckResult.ok(check, detail)
        } else {
            CheckResult.warn(check, detail, "")
        }
    }

    // A granted plugin's `[[models]]` rows, which price its calls.
    private fun models(): String? =
        manifest
            ?.models
            ?.map { it.id }
            ?.sorted()
            ?.takeIf { verdict == GrantVerdict.Granted && it.isNotEmpty() }
            ?.let { "models from plugin:${plugin.id}: ${it.joinToString(", ")}" }
}

private suspend fun checked(
    found: List<DiscoveredPlugin>,
    place: RunPlace,
    root: String?,
): List<Checked> {
    if (found.isEmpty()) return emptyList()
    val store =
        try {
            SqliteStore.open(place.home)
        } catch (_: StoreException) {
            null
        }
    return try {
        found.map { plugin ->
            when (val state = plugin.state) {
                is PackageState.Skipped -> {
                    Checked(plugin, null, null)
                }

                is PackageState.Loaded -> {
                    Checked(
                        plugin,
                        state.manifest,
                        verdictFor(plugin, state, store?.plugins(), root),
                    )
                }
            }
        }
    } finally {
        store?.close()
    }
}

/**
 * One `provider <name>` row per `api = "plugin"` section a granted plugin declares, the lowest id serving a contested
 * name as in a session, and the user's `[providers.<name>]` key variable over the manifest's, as at session open. The
 * key is looked up in the environment only, as the doctor's `API keys` row does; a missing one is a warning, since a
 * plugin's provider failing leaves cox working.
 */
private fun providerRows(
    granted: List<PluginManifest>,
    config: Config,
    environment: Map<String, String>,
): List<CheckResult> {
    val served = linkedMapOf<String, Pair<String, String?>>()
    for (manifest in granted.sortedBy { it.id }) {
        for (decl in manifest.provider.filter { it.api == ProviderApi.Plugin }) {
            val table =
                config.providers.sections[decl.name]
                    ?.apiKeyEnv
                    ?.takeIf { it.isNotEmpty() }
            if (decl.name !in served) served[decl.name] = manifest.id to (table ?: decl.apiKeyEnv)
        }
    }
    return served.entries.sortedBy { it.key }.map { (name, entry) ->
        val (plugin, keyEnv) = entry
        val check = "provider $name"
        val by = "served by the $plugin plugin"
        when {
            keyEnv.isNullOrEmpty() -> {
                CheckResult.ok(check, "$by; no key configured")
            }

            !environment[keyEnv].isNullOrEmpty() -> {
                CheckResult.ok(check, "$by; key $keyEnv found")
            }

            else -> {
                CheckResult.warn(
                    check,
                    "$by; $keyEnv is not set and keyring entry 'cox/$name' not found",
                    "set $keyEnv",
                )
            }
        }
    }
}
