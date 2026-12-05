package cox.cli

import cox.tools.gitOutput
import cox.tui.GitStatus
import cox.tui.KeymapLoader
import cox.tui.LoadedKeymap
import cox.tui.keybindingsToml
import kotlinx.io.IOException
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString

// What the terminal UI reads from outside the state: the keybinding files and git. All of it fails open, since a
// missing or broken file or a missing git must never stop the UI from starting.

/** The text of [path], or `null` when it is not there or cannot be read. */
private fun readText(path: Path): String? =
    try {
        if (SystemFileSystem.exists(path)) SystemFileSystem.source(path).buffered().use { it.readString() } else null
    } catch (_: IOException) {
        null
    }

/**
 * The keymap from `keybindings.toml` in the cox [home] and Claude Code's `keybindings.json` in the user's home, with
 * what could not be used as notices. Neither file is required.
 */
internal fun loadKeymap(
    home: Path,
    userHome: String?,
): Pair<LoadedKeymap, List<String>> {
    val toml = readText(Path(home, "keybindings.toml"))?.let(::keybindingsToml)
    val claudePath = userHome?.let { Path(it, ".claude", "keybindings.json") }
    val claude = claudePath?.let(::readText)?.let { KeymapLoader.claudeKeybindings(it, claudePath.toString()) }
    val loaded = KeymapLoader.load(toml, claude?.bindings.orEmpty())
    return loaded to claude?.notices.orEmpty() + loaded.warnings
}

/** The branch and the lines changed against `HEAD`, or `null` outside a repository. */
internal suspend fun gitStatus(cwd: String): GitStatus? {
    val branch = gitOutput(cwd, listOf("rev-parse", "--abbrev-ref", "HEAD")) ?: return null
    return GitStatus.of(branch, gitOutput(cwd, listOf("diff", "--numstat", "HEAD")).orEmpty())
}

/** Local branches, most recently committed first, for `Tab` after `git checkout`; none outside a repository. */
internal suspend fun gitBranches(cwd: String): List<String> =
    gitOutput(cwd, listOf("for-each-ref", "--sort=-committerdate", "--format=%(refname:short)", "refs/heads"))
        ?.lines()
        ?.filter { it.isNotEmpty() }
        .orEmpty()

/** `git diff HEAD` for `Ctrl+G`, or `null` outside a repository. */
internal suspend fun gitDiff(cwd: String): String? = gitOutput(cwd, listOf("diff", "HEAD"))
