package cox.cli

import cli.CommandBuilder
import cli.Matches
import cox.config.LoadedConfig
import cox.pluginhost.PluginError
import cox.protocol.StoreException
import kotlinx.io.IOException

internal const val PLUGIN = "plugin"
private const val ID = "id"
private const val YES = "yes"
private const val PROJECT = "project"
private const val ID_DOC = "The plugin id, as its directory is named."
private const val YES_DOC = "Skip the stdin prompt and grant what the manifest asks for."

/**
 * `cox plugin`: the archive's `PluginArgs` without the `new` scaffold. A bare `cox plugin` lists, as the archive's did.
 */
internal fun CommandBuilder.pluginCommand() {
    subcommand(PLUGIN) {
        doc("Discovered plugins and their declared capabilities (T33.4).")
        subcommand("list") {
            doc("Discovered plugins: source, version, digest, grant state, declared capabilities.")
            flag("json") { doc("Machine-readable JSON output.") }
        }
        subcommand("install") {
            doc(
                "Validate a package, copy it into `versions/<digest12>/`, write\n" +
                    "`current`, then ask for its capabilities (PL§1).",
            )
            positional("source") {
                required = true
                valueName = "SOURCE"
                doc(
                    "A local plugin package directory, an https:// URL of a `.tar.gz` archive (with\n" +
                        "--sha256), or `git+<url>` of a repository (with --rev).",
                )
            }
            option("sha256") {
                valueName = "HEX"
                doc("The SHA-256 of the archive at an https:// URL; required with one.")
            }
            option("rev") {
                valueName = "TAG|COMMIT"
                doc("The tag or full commit hash of a `git+<url>` source; a branch is refused.")
            }
            option("path") {
                valueName = "DIR"
                doc("The package's folder inside a `git+<url>` clone (default: its root).")
            }
            flag(YES) { doc(YES_DOC) }
        }
        grantCommands()
        updateCommand()
        removeCommand()
        subcommand("link") {
            doc(
                "Use a built plugin from `<dir>` in place, without installing it\n" +
                    "(PL§13's dev loop): the grant re-asks only when its capabilities widen.",
            )
            positional("dir") {
                required = true
                doc("The built plugin's package directory (holds `plugin.toml`).")
            }
            flag(YES) { doc(YES_DOC) }
        }
    }
}

private fun CommandBuilder.grantCommands() {
    subcommand("enable") {
        doc("Show a discovered plugin's capabilities in words and, on approval,\ngrant it (PL§3).")
        positional(ID) {
            required = true
            doc(ID_DOC)
        }
        flag(PROJECT) {
            doc(
                "Look for a project plugin in this repository instead of a user\n" +
                    "one; the grant is scoped to the repository root.",
            )
        }
        flag(YES) { doc(YES_DOC) }
    }
    subcommand("disable") {
        doc("Clear `enabled` on the grant; files and stored data stay.")
        positional(ID) {
            required = true
            doc(ID_DOC)
        }
        flag(PROJECT) { doc("The grant to clear is the project one, not the user one.") }
    }
}

private fun CommandBuilder.updateCommand() {
    subcommand("update") {
        doc(
            "Re-read each plugin's recorded source, show the capability diff\n" +
                "and, on approval, switch to it; one previous version is kept (PL§1b).",
        )
        positional("ids") {
            multiple = true
            requiredUnlessPresent("all")
            conflictsWith("all")
            doc("The plugin ids to update.")
        }
        flag("all") { doc("Update every installed user plugin.") }
        flag("check") {
            conflictsWith("rollback")
            doc("Print what would change and change nothing.")
        }
        flag("rollback") { doc("Switch back to the kept previous version.") }
        flag(YES) { doc("Skip the stdin prompt and grant what the new manifest asks for.") }
    }
}

private fun CommandBuilder.removeCommand() {
    subcommand("remove") {
        doc(
            "Disable, delete the plugin's own directory and grants, and delete\n" +
                "its stored data unless `--keep-data` (PL§1c). A project plugin's files are\n" +
                "repository content and stay; only its grant and data go.",
        )
        positional(ID) {
            required = true
            doc(ID_DOC)
        }
        flag("keep_data") { doc("Keep the plugin's stored data.") }
        flag(YES) { doc("Skip the confirmation prompt.") }
    }
}

/**
 * Runs one `cox plugin` line. Where plugins do not run (Windows until kwa builds there) every action says so and
 * exits 1, before anything is read. A failure prints `Error:` and exits 1.
 */
internal suspend fun pluginAction(
    matches: Matches,
    json: Boolean,
    loaded: LoadedConfig,
    place: RunPlace,
): Int {
    val console = place.host.console
    if (!place.host.devices.plugins) return fail(PluginError.Unavailable().message.orEmpty(), console)
    val cli = PluginCli(loaded.config, place)
    return try {
        cli.run(matches, json)
    } catch (e: PluginCommandException) {
        fail(e.message.orEmpty(), console)
    } catch (e: StoreException) {
        fail(e.message.orEmpty(), console)
    } catch (e: IOException) {
        fail(e.message.orEmpty(), console)
    }
}

private suspend fun PluginCli.run(
    matches: Matches,
    json: Boolean,
): Int {
    val action = matches.subcommand
    val args = action?.matches ?: matches
    return when (action?.name) {
        null -> list(json)
        "list" -> list(json || args.flag("json"))
        "install" -> install(args.required("source"), installFlags(args), args.flag(YES))
        "link" -> link(args.required("dir"), args.flag(YES))
        "enable" -> enable(args.required(ID), args.flag(PROJECT), args.flag(YES))
        "disable" -> disable(args.required(ID), args.flag(PROJECT))
        "update" -> update(updateArgs(args))
        else -> remove(args.required(ID), args.flag("keep_data"), args.flag(YES))
    }
}

private fun installFlags(args: Matches) = InstallFlags(args.value("sha256"), args.value("rev"), args.value("path"))

private fun updateArgs(args: Matches) =
    UpdateArgs(
        ids = args.values("ids"),
        all = args.flag("all"),
        check = args.flag("check"),
        rollback = args.flag("rollback"),
        yes = args.flag(YES),
    )

private fun Matches.required(id: String): String = checkNotNull(value(id)) { "the parser requires $id" }

/** The options that tell `install` how to fetch what its source names. */
internal class InstallFlags(
    val sha256: String?,
    val rev: String?,
    val path: String?,
)

/** `cox plugin update`'s arguments. */
internal class UpdateArgs(
    val ids: List<String>,
    val all: Boolean,
    val check: Boolean,
    val rollback: Boolean,
    val yes: Boolean,
)

/** A `cox plugin` failure worded for the user: printed as `Error: <message>`, exit 1. */
internal class PluginCommandException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)
