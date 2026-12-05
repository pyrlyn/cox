package cox.pluginhost

import cox.pluginapi.AgentMode
import cox.pluginapi.ExternalAgentDecl

/** What a path in a package is, the path itself, a link not followed. */
public enum class ProgramEntry {
    FILE,
    DIR,
    LINK,
    OTHER,
}

/** The two questions the program checks ask of the disk; a test answers them from a table. */
public interface ProgramFiles {
    /** What [path] itself is, a link not followed; `null` when nothing is there. */
    public fun entry(path: String): ProgramEntry?

    /** Whether [path], links followed, is a file `exec` would run: a regular file with an execute bit. */
    public fun isExecutable(path: String): Boolean
}

/** Why a granted `[[external_agents]]` entry is not offered: its program does not resolve, or the wrap refused. */
public class ExternalAgentException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * A bare name is a `PATH` program, approved as the grant line shows it. Anything else must be a regular file inside
 * [dir], reached through no link: the package digest hashes regular files only, so a link would run bytes the grant
 * never covered. Throws [ExternalAgentException].
 */
public fun packageProgram(
    dir: String,
    command: String,
    files: ProgramFiles,
): String = if (isBareName(command)) command else packageFile(dir, command, files)

/** [rel] as a regular file inside [dir], reached through no link; never a `PATH` name. */
public fun packageFile(
    dir: String,
    rel: String,
    files: ProgramFiles,
): String {
    val parts = rel.split(SEPARATOR).filter { it.isNotEmpty() && it != CURRENT }
    if (rel.startsWith(SEPARATOR) || parts.isEmpty() || PARENT in parts) {
        throw ExternalAgentException("command \"$rel\" must be a PATH program or a path inside the package")
    }
    // Every step from the package root down, so a link anywhere on the way is caught, not only at the end.
    val steps = parts.runningFold(dir) { at, part -> "$at$SEPARATOR$part" }.drop(1)
    val program = steps.last()
    val problem =
        steps.firstNotNullOfOrNull { at ->
            when (files.entry(at)) {
                null -> "$at: no such file or directory"
                ProgramEntry.LINK -> "$at is a symlink, which the package digest does not cover"
                else -> null
            }
        } ?: "$program is not a file".takeIf { files.entry(program) != ProgramEntry.FILE }
    if (problem != null) throw ExternalAgentException(problem)
    return program
}

/**
 * Whether [program], as [packageProgram] resolved it, is a bare name found as an executable in no directory of
 * [path] (`PATH`'s value). The one lookup both the session, which leaves such an entry out, and `cox doctor`, which
 * reports it, read, so the two never disagree. A program inside the package was checked when it resolved.
 */
public fun missingOnPath(
    program: String,
    path: String?,
    files: ProgramFiles,
): Boolean =
    isBareName(program) &&
        path
            .orEmpty()
            .split(PATH_SEPARATOR)
            .filter { it.isNotEmpty() }
            .none { files.isExecutable("$it$SEPARATOR$program") }

/**
 * One granted `[[external_agents]]` entry, resolved inside its package and already wrapped by the session's sandbox:
 * what a driver spawns. The only way to one is [resolve], which takes the wrap, so an unwrapped external agent cannot
 * be built by accident; the session owns the sandbox policy, this module does not.
 */
public class ExternalAgentCommand private constructor(
    /** The plugin that declared it. */
    public val plugin: String,
    private val decl: ExternalAgentDecl,
    /** The agent's own program before the wrap: a bare `PATH` name or the in-package file [packageProgram] checked. */
    public val cli: String,
    /** The wrapped argv: the sandbox launcher first, the agent after it. */
    public val argv: List<String>,
) {
    /** The dispatch name. */
    public val name: String get() = decl.name

    /** Which driver speaks to the process. */
    public val mode: AgentMode get() = decl.mode

    /** The variable the host resolves the key from; a name, never a value. */
    public val keyEnv: String get() = decl.keyEnv

    /** The agent's own arguments, before the wrap. */
    public val cliArgs: List<String> get() = decl.args

    /** Where the entry came from, for a warning. */
    public val origin: String get() = "plugin $plugin"

    /** The line the agents list and a warning show: the program and its arguments, its key variable, its network. */
    public fun launchLine(): String = (listOf(cli) + cliArgs).joinToString(" ") + " · key $keyEnv · network"

    /** The program as the manifest names it, when it cannot run here: a bare name on no directory of [path]. */
    public fun missingCli(
        path: String?,
        files: ProgramFiles,
    ): String? = cli.takeIf { missingOnPath(it, path, files) }

    public companion object {
        /**
         * Resolves [decl]'s program inside the package [dir] of plugin [plugin] and hands it with its arguments to
         * [wrap], whose argv is what runs. A program that does not resolve never reaches the wrap; a wrap that refuses
         * (throws [ExternalAgentException]) or gives nothing refuses the entry. There is no unwrapped fallback.
         */
        public fun resolve(
            plugin: String,
            dir: String,
            decl: ExternalAgentDecl,
            files: ProgramFiles,
            wrap: (program: String, args: List<String>) -> List<String>,
        ): ExternalAgentCommand {
            val cli = packageProgram(dir, decl.command, files)
            val argv =
                try {
                    wrap(cli, decl.args)
                } catch (refused: ExternalAgentException) {
                    throw ExternalAgentException("cannot run under the sandbox: ${refused.message}", refused)
                }
            if (argv.isEmpty()) throw ExternalAgentException("cannot run under the sandbox: the wrap gave no program")
            return ExternalAgentCommand(plugin, decl, cli, argv)
        }
    }
}

private const val SEPARATOR = "/"
private const val PATH_SEPARATOR = ":"
private const val CURRENT = "."
private const val PARENT = ".."

private fun isBareName(command: String): Boolean =
    command.isNotEmpty() && SEPARATOR !in command && command != CURRENT && command != PARENT
