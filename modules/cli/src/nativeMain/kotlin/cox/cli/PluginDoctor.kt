package cox.cli

import cox.config.findGitRoot
import cox.pluginhost.DiscoveredPlugin
import cox.pluginhost.GrantVerdict
import cox.pluginhost.PackageState
import cox.pluginhost.PluginError
import cox.pluginhost.discover
import cox.pluginhost.verdictFor
import cox.protocol.StoreException
import cox.sanitize.sanitize
import cox.session.CheckResult
import cox.store.SqliteStore
import cox.store.plugins
import kotlinx.io.files.SystemFileSystem

/**
 * `cox doctor`'s plugin rows (the archive's `check_plugins`): one per discovered plugin, loaded, disabled, not granted
 * or skipped with why, and `dev` for a linked one; none when nothing is discovered. Never a failure: a plugin that
 * cannot load leaves cox working. Where plugins do not run, one row says so instead.
 */
internal suspend fun pluginRows(place: RunPlace): List<CheckResult> {
    if (!place.host.devices.plugins) {
        return listOf(CheckResult.warn("plugins", PluginError.Unavailable().message.orEmpty(), ""))
    }
    val root = findGitRoot(SystemFileSystem.resolve(place.cwd))?.toString()
    val found = discover(place.home.toString(), root).plugins
    return if (found.isEmpty()) emptyList() else rows(found, place, root)
}

private suspend fun rows(
    found: List<DiscoveredPlugin>,
    place: RunPlace,
    root: String?,
): List<CheckResult> {
    val store =
        try {
            SqliteStore.open(place.home)
        } catch (_: StoreException) {
            null
        }
    return try {
        found.map { plugin ->
            val check = "plugin ${plugin.id}"
            when (val state = plugin.state) {
                is PackageState.Skipped -> CheckResult.warn(check, "skipped: ${sanitize(state.reason)}", "")
                is PackageState.Loaded -> row(check, verdictFor(plugin, state, store?.plugins(), root), plugin.dev)
            }
        }
    } finally {
        store?.close()
    }
}

private fun row(
    check: String,
    verdict: GrantVerdict,
    dev: Boolean,
): CheckResult {
    val word =
        when (verdict) {
            GrantVerdict.Granted -> "loaded"
            GrantVerdict.Disabled -> "disabled"
            is GrantVerdict.NeedsApproval -> "not granted"
        }
    // The same word `cox plugin list` shows for a linked package.
    val detail = if (dev) "$word; dev" else word
    return if (verdict == GrantVerdict.Granted) CheckResult.ok(check, detail) else CheckResult.warn(check, detail, "")
}
