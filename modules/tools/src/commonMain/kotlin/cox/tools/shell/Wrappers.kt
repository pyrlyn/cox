package cox.tools.shell

/**
 * Prefix commands whose risk is that of the command they run. `xargs` and `timeout` need [wrapperArgs] because
 * their own arguments are not all flags.
 */
private val WRAPPERS =
    setOf("env", "command", "builtin", "noglob", "nohup", "time", "nice", "timeout", "stdbuf", "xargs", "exec")

/** Shells whose `-c` runs a string the split cannot see into on its own. */
internal val SHELLS: Set<String> = setOf("sh", "bash", "zsh", "dash", "ksh", "fish", "csh", "tcsh")

private const val DURATION_UNITS = "smhd"

/** The last path component: `/bin/rm` is judged as `rm`. */
internal fun base(name: String): String = name.substringAfterLast('/')

/** A short option cluster holding [letter]: `-rf` has `r`; `--recursive` is not a cluster. */
internal fun hasShortFlag(
    argument: String,
    letter: Char,
): Boolean = argument.startsWith('-') && !argument.startsWith("--") && letter in argument

/**
 * [args] past [name]'s own (its flags, plus `timeout`'s duration) when [name] is a wrapper; null when it is not one,
 * including `xargs` with a flag of its own, which is then the command that reads stdin and runs it. The one place
 * risk and segment extraction agree on what a wrapper hides.
 */
internal fun wrapperArgs(
    name: String,
    args: List<String>,
): List<String>? {
    val wraps = name in WRAPPERS && !(name == "xargs" && args.firstOrNull()?.startsWith('-') == true)
    return if (!wraps) {
        null
    } else {
        val flags = args.takeWhile { it.startsWith('-') || '=' in it }.size
        val own = if (name == "timeout" && args.getOrNull(flags)?.let(::isDuration) == true) flags + 1 else flags
        args.drop(own)
    }
}

/** `eval …` or `sh -c …`, possibly behind a wrapper: a string run as code. */
internal fun runsCodeString(words: List<String>): Boolean {
    val name = words.firstOrNull()?.let(::base)
    val args = words.drop(1)
    return when (name) {
        null -> false
        "eval" -> true
        in SHELLS -> args.any { hasShortFlag(it, 'c') }
        else -> wrapperArgs(name, args)?.let(::runsCodeString) == true
    }
}

/** A number-like duration (`5`, `5s`, `1.5m`): `timeout`'s own positional argument. */
private fun isDuration(word: String): Boolean {
    val digits = if (word.lastOrNull()?.let { it in DURATION_UNITS } == true) word.dropLast(1) else word
    return digits.isNotEmpty() && digits.all { it in '0'..'9' || it == '.' }
}
