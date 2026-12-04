package cox.tui

/** Git's porcelain, offered where the subcommand goes. */
internal val GIT_COMMANDS: List<String> =
    listOf(
        "add",
        "bisect",
        "blame",
        "branch",
        "checkout",
        "cherry-pick",
        "clone",
        "commit",
        "diff",
        "fetch",
        "grep",
        "init",
        "log",
        "merge",
        "mv",
        "pull",
        "push",
        "rebase",
        "reset",
        "restore",
        "revert",
        "rm",
        "show",
        "stash",
        "status",
        "switch",
        "tag",
        "worktree",
    )

/** Subcommands whose next word names a branch; every other one takes a path. */
private val BRANCH_COMMANDS = setOf("checkout", "switch", "merge", "rebase", "branch")

/**
 * What `Tab` completes on a shell line: nothing unless it is a `git` line, then the subcommand, a branch or a path by
 * what stands before the word being typed. The branches and files were handed to the state by the runtime.
 */
internal fun shellCandidates(
    line: String,
    state: State,
): List<String> {
    val rest = line.removePrefix("git ").takeIf { line.startsWith("git ") }?.trimStart() ?: return emptyList()
    val sub = rest.takeWhile { !it.isWhitespace() }
    // The subcommand counts only once the user has moved past it.
    val pastSub = sub.isNotEmpty() && rest.length > sub.length
    return when {
        !pastSub -> GIT_COMMANDS
        sub in BRANCH_COMMANDS -> state.gitBranches
        else -> state.files
    }
}

/** The word being typed: empty right after a space. */
internal fun lastWord(line: String): String = line.takeLastWhile { !it.isWhitespace() }

/** A choice in the shell picker replaces the word being typed and leaves a space after it. */
internal fun completeShell(
    state: State,
    choice: String,
) {
    val line = state.composer.text
    state.composer.setText(line.dropLast(lastWord(line).length) + choice + " ")
}

/** `Tab` on a `git` line opens the shell picker on the word being typed; `false` when there is nothing to offer. */
internal fun openShellPicker(state: State): Boolean {
    val line = state.composer.text
    val found = shellCandidates(line, state)
    if (found.isEmpty()) return false
    state.modal = Modal.Choose(Picker(PickerKind.Shell, found).withQuery(lastWord(line)))
    return true
}
