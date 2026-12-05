package cox.cli

import cox.pluginhost.pluginDir
import cox.pluginhost.removePlugin
import cox.pluginhost.removePluginData
import cox.protocol.Config
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString

/**
 * `cox plugin remove <id> [--keep-data] [--yes]`. Found by whether its directory exists, not through discovery, so a
 * plugin whose `plugin.toml` no longer parses can still be removed. Every grant row of the id goes first, which already
 * stops a concurrent session's next open from loading it at any digest. A project plugin's files are repository
 * content: only its grant and data go, and the path is printed for the user to delete with git.
 */
internal suspend fun PluginCli.remove(
    id: String,
    keepData: Boolean,
    yes: Boolean,
): Int {
    val userDir = Path(pluginDir(home, id))
    val projectDir = gitRoot()?.let { Path(it, ".cox", "plugins", id) }
    val userExists = SystemFileSystem.exists(userDir)
    val projectExists = projectDir != null && SystemFileSystem.exists(projectDir)
    when {
        !userExists && !projectExists -> {
            out("plugin $id not found")
        }

        !yes && !confirm("remove plugin $id?") -> {
            out("plugin $id not removed")
        }

        else -> {
            withStore { store ->
                store.grantsDelete(id)
                if (userExists) removePlugin(home, id)
                if (projectExists) {
                    out(
                        "plugin $id is a project plugin; its files at $projectDir stay — remove them with git if you " +
                            "want them gone",
                    )
                }
                if (keepData) {
                    out("plugin $id: kept its stored data (--keep-data)")
                } else {
                    store.kvDeleteAll(id)
                    // The archive left the `$PLUGIN_DATA` directory behind; it is the plugin's data as much as its kv.
                    removePluginData(home, id)
                }
            }
            out("plugin $id removed")
            configRefs(config, id).forEach { out("note: config still references $id: $it") }
            keybindingRefs(id).forEach { out("note: keybindings.toml still references $id: $it") }
        }
    }
    return EXIT_OK
}

/**
 * What the effective config still names [id] by after removal: reported, never edited. Read from the merged config,
 * so a reference through a project or environment layer is caught too.
 */
private fun configRefs(
    config: Config,
    id: String,
): List<String> {
    val ours = { name: String -> name == id || name.startsWith("$id-") }
    val providers =
        config.providers.sections.keys
            .filter(ours)
            .sorted()
    val tiers =
        listOf("cheap" to config.tiers.cheap, "code" to config.tiers.code, "think" to config.tiers.think)
            .filter { it.second.provider in providers }
            .map { "tiers.${it.first}.provider = \"${it.second.provider}\"" }
    return providers.map { "[providers.$it]" } + tiers +
        config.mcp.servers.keys
            .filter(ours)
            .sorted()
            .map { "[mcp.servers.$it]" }
}

// `keybindings.toml` is its own file, not merged into the config, so its `plugin.<id>.*` rows are found by text.
private fun PluginCli.keybindingRefs(id: String): List<String> {
    val file = Path(place.home, "keybindings.toml")
    if (!SystemFileSystem.exists(file)) return emptyList()
    val text = SystemFileSystem.source(file).buffered().use { it.readString() }
    return text.lines().map { it.trim() }.filter { it.startsWith("plugin.$id.") }
}
