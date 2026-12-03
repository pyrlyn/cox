package cox.tools.shell

import cox.protocol.Risk

/** Commands that cannot change anything cox does not already show the model. */
private val READ_ONLY_COMMANDS =
    setOf(
        "ls",
        "cat",
        "head",
        "tail",
        "grep",
        "rg",
        "egrep",
        "fgrep",
        "pwd",
        "echo",
        "printf",
        "wc",
        "which",
        "whereis",
        "type",
        "stat",
        "file",
        "tree",
        "diff",
        "sort",
        "uniq",
        "cut",
        "tr",
        "basename",
        "dirname",
        "realpath",
        "readlink",
        "date",
        "whoami",
        "id",
        "uname",
        "printenv",
        "cd",
        "true",
        "false",
        "test",
        "[",
        "du",
        "df",
        "ps",
        "jq",
        "less",
        "more",
        "md5sum",
        "sha256sum",
        "shasum",
        "hexdump",
        "xxd",
        "strings",
        "column",
        "nl",
        "fold",
        "paste",
        "comm",
        "tac",
        "rev",
        "seq",
        "expr",
    )

private val ALWAYS_DESTRUCTIVE = setOf("sudo", "doas", "dd", "shutdown", "reboot", "halt")
private val OWNERSHIP = setOf("chmod", "chown", "chgrp")
private val FIND_ACTIONS = listOf("-delete", "-exec", "-execdir", "-ok")

/** `metadata` and `tree` only read manifests; every other cargo subcommand compiles and runs build scripts. */
private val CARGO_READERS = setOf("metadata", "tree")
private val GIT_READERS = setOf("status", "diff", "log", "show", "blame", "rev-parse", "ls-files")
private val GIT_FORCE = listOf("--force", "-f", "--force-with-lease")

/** Git options that take the next word as their value, so that word is not the subcommand. */
private val GIT_VALUE_OPTIONS = setOf("-C", "-c")

private const val PS_UNSAFE = "$`(){}"
private const val RECURSIVE = "--recursive"

/** What running the simple command [words] (name first) can do. */
internal fun commandRisk(words: List<String>): Risk {
    val name = words.firstOrNull()?.let(::base)
    val args = words.drop(1)
    val inner = name?.let { wrapperArgs(it, args) }
    return when {
        name == null -> Risk.EXEC

        inner == null -> plainRisk(name, args)

        inner.isNotEmpty() -> commandRisk(inner)

        // A bare `env` prints the environment; any other bare wrapper waits for a command or does its own thing.
        name == "env" -> Risk.READ_ONLY

        else -> Risk.EXEC
    }
}

/**
 * PowerShell's file readers. `type` and `more` are shared with cmd and already read-only; these two are
 * PowerShell-only, and cmdlet names ignore case there. Without this a read of a denied file would classify as
 * [Risk.EXEC], which skips the read-path guard and only asks.
 */
internal fun isPsReader(name: String): Boolean =
    name.equals("get-content", ignoreCase = true) || name.equals("gc", ignoreCase = true)

private fun plainRisk(
    name: String,
    args: List<String>,
): Risk =
    when {
        isDestructive(name, args) -> Risk.DESTRUCTIVE
        name == "git" -> gitRisk(args)
        name == "cargo" -> if (args.firstOrNull() in CARGO_READERS) Risk.READ_ONLY else Risk.EXEC
        name == "find" -> if (FIND_ACTIONS.any { it in args }) Risk.EXEC else Risk.READ_ONLY
        name in READ_ONLY_COMMANDS -> Risk.READ_ONLY
        isPsReader(name) && plainPsArgs(args) -> Risk.READ_ONLY
        else -> Risk.EXEC
    }

private fun isDestructive(
    name: String,
    args: List<String>,
): Boolean {
    val recursive = RECURSIVE in args || args.any { hasShortFlag(it, 'R') }
    return when {
        name in ALWAYS_DESTRUCTIVE || name.startsWith("mkfs") -> true
        name == "rm" -> recursive || args.any { hasShortFlag(it, 'r') }
        else -> name in OWNERSHIP && recursive
    }
}

private fun gitRisk(args: List<String>): Risk {
    val sub = gitSubcommand(args)
    return when {
        sub in GIT_READERS -> Risk.READ_ONLY
        sub == "push" && GIT_FORCE.any { it in args } -> Risk.DESTRUCTIVE
        sub == "reset" && "--hard" in args -> Risk.DESTRUCTIVE
        sub == "clean" -> Risk.DESTRUCTIVE
        else -> Risk.EXEC
    }
}

/** The first word that is neither an option nor the value of `-C`/`-c`. */
private fun gitSubcommand(args: List<String>): String? {
    var skip = false
    return args.firstOrNull { arg ->
        val value = skip
        skip = arg in GIT_VALUE_OPTIONS && !value
        !value && !arg.startsWith('-')
    }
}

/**
 * Whether a PowerShell reader's arguments are all plain words the path guard can read: no variables or escapes (the
 * guard would see `$HOME`, not the path) and no `-Path:value` form (the guard skips every token that starts with
 * `-`, so a path glued to a flag would slip past it).
 */
private fun plainPsArgs(args: List<String>): Boolean =
    args.all { arg ->
        arg.none { it in PS_UNSAFE } && (!arg.startsWith('-') || arg.drop(1).all { it in 'a'..'z' || it in 'A'..'Z' })
    }
