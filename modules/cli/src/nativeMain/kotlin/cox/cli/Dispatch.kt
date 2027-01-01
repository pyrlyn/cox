package cox.cli

import cli.Matches
import cli.Parsed
import cli.Settings
import cli.help
import cli.parse
import cox.config.ConfigException
import cox.config.GuardViolation
import cox.config.LoadedConfig
import cox.config.loadConfigFiles
import cox.jsonrpc.LineTransport
import cox.jsonrpc.ProcessStdio
import cox.protocol.SessionId
import kotlinx.io.files.Path
import kotlin.time.Clock

/** The exit code clap uses for a usage error. */
internal const val EXIT_USAGE = 2

/** How help, a version line and a usage error reach a terminal: clap's settings and the printer that colours them. */
internal class Terminal(
    val settings: Settings,
    val printExit: (Parsed.Exit) -> Unit,
)

/**
 * What the command line runs against: the streams, the environment, the folder it started in, and the [devices]
 * beyond them. A test's host has plain text, no stdin and devices that reach nothing real.
 */
internal class Host(
    val console: Console,
    val environment: Map<String, String>,
    val cwd: Path,
    /** The next line of standard input, `null` at its end; a test's is empty unless it says otherwise. */
    val stdin: suspend () -> String? = { null },
    terminal: Terminal? = null,
    val devices: Devices = Devices(),
) {
    val settings: Settings = terminal?.settings ?: Settings(BIN)

    /** Prints help, a version line or a usage error; the real one colours what a terminal shows. */
    val printExit: (Parsed.Exit) -> Unit = terminal?.printExit ?: { exit -> printPlain(exit, console) }
}

/** One parsed line: the deepest level (where every global is visible), the root, and where it runs. */
private class Line(
    val root: Matches,
    val deepest: Matches,
    val cwd: Path,
    val home: Path,
)

/**
 * Runs the `cox` command line and returns the exit code. Like the archive's main, the config is loaded before any
 * command but `completions`, so a broken config file stops every command with the key it names, yet a shell's
 * startup file can still print its script.
 */
internal suspend fun runCli(
    arguments: List<String>,
    host: Host,
): Int =
    when (val parsed = parse(coxCommand(), withProjectValue(arguments), host.settings)) {
        is Parsed.Exit -> {
            host.printExit(parsed)
            parsed.code
        }

        is Parsed.Run -> {
            val command = parsed.matches.subcommand
            if (command?.name ==
                COMPLETIONS
            ) {
                printCompletions(command.matches, host.console)
            } else {
                configured(parsed, arguments, host)
            }
        }
    }

private suspend fun configured(
    parsed: Parsed.Run,
    arguments: List<String>,
    host: Host,
): Int =
    try {
        run(parsed.matches, arguments, host)
    } catch (e: FlagException) {
        host.printExit(Parsed.Exit(e.text, stderr = true, code = EXIT_USAGE))
        EXIT_USAGE
    } catch (e: ConfigException) {
        val error = e.error
        fail(if (error.key.isEmpty()) error.message else error.describe(), host.console)
    }

private suspend fun run(
    root: Matches,
    arguments: List<String>,
    host: Host,
): Int {
    val deepest = generateSequence(root) { it.subcommand?.matches }.last()
    val line =
        Line(
            root = root,
            deepest = deepest,
            cwd = deepest.value("cwd")?.let(::Path) ?: host.cwd,
            home = deepest.value("home")?.let(::Path) ?: coxHome(host.environment),
        )
    val flags = flagLayer(deepest, root, verbosity(arguments))
    val claude = claudeImport(host.environment) { host.console.err("cox: warning: $it") }
    val loaded = loadConfigFiles(line.cwd, line.home, host.environment, flags, claude)
    loaded.violations.forEach { host.console.err("cox: warning: ${guardWarning(it)}") }
    // Nothing opens here: the target runs the session with its own config.
    deepest.value("on")?.let { return runOn(root, loaded.config, it, host) }
    val command = root.subcommand
    return when (command?.name) {
        RUN -> {
            runHeadless(command.matches, loaded, RunPlace(line.cwd, line.home, host))
        }

        SESSIONS, EXPAND, STATS -> {
            stored(command.name, command.matches, line, host.console)
        }

        DOCTOR -> {
            runDoctor(deepest.flag("json"), loaded, RunPlace(line.cwd, line.home, host))
        }

        MCP, PLUGIN -> {
            extension(command.name, command.matches, deepest.flag("json"), loaded, RunPlace(line.cwd, line.home, host))
        }

        ACP -> {
            val load = { cwd: Path -> loadConfigFiles(cwd, line.home, host.environment, flags, claude) }
            serveAcp(RunPlace(line.cwd, line.home, host), load, LineTransport(ProcessStdio()))
        }

        "config" -> {
            val action = checkNotNull(command.matches.subcommand) { "the parser requires a config subcommand" }
            configAction(action.name, action.matches, loaded, line.home, host.console)
        }

        APP_SERVER -> {
            appServer(line.home, host)
        }

        // A bare `cox`, with or without a first prompt.
        else -> {
            bare(root, loaded, RunPlace(line.cwd, line.home, host))
        }
    }
}

// `cox mcp` and `cox plugin`, the two ways cox is extended.
private suspend fun extension(
    name: String,
    matches: Matches,
    json: Boolean,
    loaded: LoadedConfig,
    place: RunPlace,
): Int =
    if (name == MCP) {
        mcpAction(matches, loaded, place)
    } else {
        pluginAction(matches, json, loaded, place)
    }

// The commands that only read the store.
private suspend fun stored(
    name: String,
    matches: Matches,
    line: Line,
    console: Console,
): Int =
    when (name) {
        SESSIONS -> sessions(matches, line, console)
        EXPAND -> expand(matches, line.home, console)
        else -> stats(matches, line, console)
    }

private suspend fun sessions(
    matches: Matches,
    line: Line,
    console: Console,
): Int {
    val id =
        matches.value("id")?.let { text ->
            runCatching { SessionId(text) }.getOrNull() ?: return fail("invalid session id '$text'", console)
        }
    val args = SessionsArgs(id, matches.value("grep"), matches.flag("json"), sessionsLimit(matches.value("limit")))
    return runSessions(args, console, { Clock.System.now().epochSeconds }) { line.home }
}

private suspend fun stats(
    matches: Matches,
    line: Line,
    console: Console,
): Int {
    val session =
        matches.value("session")?.let { text ->
            runCatching { SessionId(text) }.getOrNull() ?: return fail("invalid session id '$text'", console)
        }
    val args =
        StatsArgs(
            session = session,
            cache = matches.flag("cache"),
            day = matches.flag("day"),
            month = matches.flag("month"),
            byProject = matches.present("project"),
            project = matches.value("project")?.ifEmpty { null },
            json = matches.flag("json"),
            csv = matches.flag("csv"),
        )
    return runStats(args, console) { line.home }
}

/**
 * clap reads `--project` with or without a slug (`num_args = 0..=1`); the kit's parser wants a value, so a bare
 * `--project` (last, or before another flag) is given an empty one, which means every project. Only under `stats`:
 * `cox plugin enable --project` is a plain flag, and an empty value there would be a usage error.
 */
internal fun withProjectValue(arguments: List<String>): List<String> {
    val end = arguments.indexOf("--").takeIf { it >= 0 } ?: arguments.size
    val command = arguments.subList(0, end).firstOrNull { it == STATS || it == PLUGIN }
    if (command != STATS) return arguments
    return arguments.mapIndexed { at, word ->
        val bare = word == "--project" && at < end && arguments.getOrNull(at + 1)?.startsWith("-") != false
        if (bare) "--project=" else word
    }
}

/** A project config key the guard reverted, as every surface words it. */
internal fun guardWarning(violation: GuardViolation): String =
    "project config ignores ${violation.key} = ${violation.projectValue} (guard); using ${violation.revertedTo}"

private fun printPlain(
    exit: Parsed.Exit,
    console: Console,
) {
    val text = exit.text.removeSuffix("\n")
    if (exit.stderr) console.err(text) else console.out(text)
}
