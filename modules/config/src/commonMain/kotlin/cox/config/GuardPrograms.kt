package cox.config

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

// Tables that name a program cox runs, a place it connects to or the machine a session goes to. Which ones exist
// and what they run is the user's call alone, so any project difference reverts the whole table.

/** The `[hooks]` keys that are not hook events, which a project may still set. */
internal val HOOK_SCALARS: Set<String> = setOf("timeout_s", "fail_open", "enabled")

internal fun guardPrograms(guarding: Guarding) {
    // An MCP server is a program cox spawns or a URL it contacts, and the sandbox is what contains a stdio one.
    guardNamedTable(guarding, "mcp.servers")
    guardNamedTable(guarding, "lsp.servers")
    guardHooks(guarding)
    // `[voice]` switches the microphone on and picks the model file; the gates are shell commands the headless
    // driver runs, and the limits go with them so a project cannot stretch a run either.
    guardWholeTable(guarding, "voice")
    guardWholeTable(guarding, "autonomous")
    // The collector learns when, how much and on which model the user works, so only the user names it.
    guardWholeTable(guarding, "telemetry")
    // The status-line command runs on every TUI start, before any prompt.
    val statusLine = "tui.status_line.command"
    guarding.revertChanged(statusLine, { text(guarding.mine(statusLine)) }, { text(guarding.theirs(statusLine)) })
    // The app opens an ssh session to each saved host.
    guarding.revertChanged(
        "desktop.remote_hosts",
        { strings(guarding.mine("desktop.remote_hosts")).joinToString(", ") },
        { ruleList(strings(guarding.theirs("desktop.remote_hosts"))) },
    )
    // A target names the machine that receives the session and its files.
    guarding.revertChanged(
        "targets",
        { changedNames(guarding.mine("targets"), guarding.theirs("targets")).joinToString(", ") },
        { ruleList(names(guarding.theirs("targets"))) },
    )
    guarding.revertChanged("launchers", { "a launcher path" }, { "your own [launchers] settings" })
}

private fun guardNamedTable(
    guarding: Guarding,
    key: String,
) {
    guarding.revertChanged(
        key,
        { changedNames(guarding.mine(key), guarding.theirs(key)).sorted().joinToString(", ") },
        { ruleList(names(guarding.theirs(key)).sorted()) },
    )
}

// A hook command is `/bin/sh -c` with no sandbox. The events share `[hooks]` with scalars that are not commands.
private fun guardHooks(guarding: Guarding) {
    val mine = events(guarding.mine("hooks"))
    val theirs = events(guarding.theirs("hooks"))
    if (mine == theirs) return
    val changed = (changedNames(mine, theirs) + theirs.keys.filter { it !in mine }).distinct().sorted()
    guarding.violations +=
        GuardViolation("hooks", ruleList(changed), ruleList(theirs.keys.sorted()))
    val scalars = (guarding.mine("hooks") as? JsonObject).orEmpty().filterKeys { it in HOOK_SCALARS }
    guarding.set("hooks", JsonObject(theirs + scalars))
}

private fun guardWholeTable(
    guarding: Guarding,
    key: String,
) {
    val mine = (guarding.mine(key) as? JsonObject).orEmpty()
    val theirs = (guarding.theirs(key) as? JsonObject).orEmpty()
    if (mine == theirs) return
    val changed = (theirs.keys + mine.keys).distinct().filter { mine[it] != theirs[it] }
    guarding.revert(key, changed.joinToString(", "), "your own [$key] settings")
}

private fun events(hooks: JsonElement?): JsonObject =
    JsonObject((hooks as? JsonObject).orEmpty().filterKeys { it !in HOOK_SCALARS })

/** The names in [mine] that [theirs] does not have with the same value, in [mine]'s order. */
internal fun changedNames(
    mine: JsonElement?,
    theirs: JsonElement?,
): List<String> {
    val base = (theirs as? JsonObject).orEmpty()
    return (mine as? JsonObject)
        .orEmpty()
        .filter { (name, value) -> base[name] != value }
        .keys
        .toList()
}
