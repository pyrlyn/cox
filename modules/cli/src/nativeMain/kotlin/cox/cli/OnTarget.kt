package cox.cli

import cli.Matches
import cox.protocol.Config
import cox.session.resolveTarget
import cox.target.HostOs
import cox.target.TargetException
import cox.target.Tty
import cox.target.command
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.serialization.json.JsonPrimitive
import kotlin.experimental.ExperimentalNativeApi
import cox.target.Host as TargetHost

// `--on <target>`: the TUI or `cox run` on a target through its launcher. Nothing here opens a session: the model,
// tools, sandbox and keys all stay on the target, and this side builds one remote argv and passes the terminal (or the
// prompt and stdin) through. That argv is the trust boundary: only an allow-list of flags crosses, each value checked
// by `:target`'s `command`, and the prompt travels on stdin, never on the command line.

/** What to start on the target: the remote `cox` line, whether it needs a terminal, and `cox run`'s prompt. */
internal data class OnTarget(
    val remote: List<String>,
    val tty: Tty,
    val prompt: String?,
)

/**
 * What [root] starts on the target, with [cwd] the target's starting directory. A flag the target would never see
 * is refused by name, so nobody believes a `--budget` set here holds there.
 */
internal fun plan(
    root: Matches,
    cwd: String?,
): OnTarget {
    val command = root.subcommand
    if (command != null && command.name != RUN) throw Refused("--on works with the TUI and `cox run` only")
    val run = command?.matches
    val dropped = dropped(root, run)
    if (dropped.isNotEmpty()) {
        throw Refused("--on does not forward ${dropped.joinToString(", ")}; set them in the target's own config")
    }
    val deepest = run ?: root
    val remote =
        listOf(BIN) + pair("--cwd", cwd) + pair("--model", deepest.value("model")) +
            pair("--mode", deepest.value("mode")) + pair("--permission-mode", deepest.value("permission_mode")) +
            pair("--sandbox", deepest.value("sandbox"))
    return if (run == null) OnTarget(remote + resumed(root), Tty.Yes, null) else runPlan(run, remote)
}

private fun runPlan(
    run: Matches,
    remote: List<String>,
): OnTarget {
    val prompt = run.value("prompt") ?: throw Refused("--on needs a prompt: `cox run --on <target> -p <text>`")
    val forwarded =
        listOf(RUN, "--prompt-stdin") + pair("--max-turns", run.value("max_turns")) +
            pair("--output-format", run.value("output_format")) + resumed(run)
    return OnTarget(remote + forwarded, Tty.No, prompt)
}

private fun pair(
    name: String,
    value: String?,
): List<String> = if (value == null) emptyList() else listOf(name, value)

private fun resumed(matches: Matches): List<String> =
    pair("--resume", matches.value("resume")) + if (matches.flag("continue")) listOf("--continue") else emptyList()

/** The flags set on this line that the target would never see, by name. */
private fun dropped(
    root: Matches,
    run: Matches?,
): List<String> {
    val deepest = run ?: root
    val flags =
        listOf(
            "--provider" to (deepest.value("provider") != null),
            "--tier" to deepest.values("tier").isNotEmpty(),
            "--approve" to (deepest.value("approve") != null),
            "--budget" to (deepest.value("budget") != null),
            "--profile" to (deepest.value("profile") != null),
            "--cwd" to (deepest.value("cwd") != null),
            "--add-dir" to deepest.values("add_dir").isNotEmpty(),
            "--worktree" to (deepest.value("worktree") != null),
            "--home" to (deepest.value("home") != null),
            "--no-hooks" to deepest.flag("no_hooks"),
            "--no-mcp" to deepest.flag("no_mcp"),
            "--no-plugins" to deepest.flag("no_plugins"),
            "--plain" to root.flag("plain"),
        )
    val own =
        if (run == null) {
            listOf("<PROMPT>" to (root.value("prompt") != null))
        } else {
            listOf(
                "--prompt-stdin" to run.flag("prompt_stdin"),
                "--allowed-tools" to (run.value("allowed_tools") != null),
                "--answer" to (run.value("answer") != null),
                "--deep" to run.flag("deep"),
                "--resume" to (root.value("resume") != null),
                "--continue" to root.flag("continue"),
            )
        }
    return (flags + own).filter { it.second }.map { it.first }
}

/** Runs the line on [on] and returns the remote exit code; a refused line or target prints `Error:` and exits 1. */
internal suspend fun runOn(
    root: Matches,
    config: Config,
    on: String,
    host: Host,
): Int =
    try {
        val targetHost = targetHost(host.environment)
        val resolved = resolveTarget(config, on, targetHost, ::isFile)
        val plan = plan(root, resolved.cwd)
        val launch = command(resolved.target, resolved.launcher, plan.remote, plan.tty, targetHost)
        host.devices.targets.run(launch, plan.prompt?.let { promptThen(it, host.stdin) }, host.console)
    } catch (e: Refused) {
        fail(e.message.orEmpty(), host.console)
    } catch (e: TargetException) {
        fail(e.message.orEmpty(), host.console)
    }

/** The prompt as a JSON string on the first line, as the remote `--prompt-stdin` reads it, then [stdin] itself. */
private fun promptThen(
    prompt: String,
    stdin: suspend () -> String?,
): suspend () -> String? {
    var sent = false
    return {
        if (sent) {
            stdin()
        } else {
            sent = true
            JsonPrimitive(prompt).toString()
        }
    }
}

@OptIn(ExperimentalNativeApi::class)
private fun targetHost(environment: Map<String, String>): TargetHost =
    if (Platform.osFamily == OsFamily.WINDOWS) {
        // Windows reads variable names without regard to case.
        TargetHost(
            HostOs.Windows,
        ) { key -> environment.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value }
    } else {
        TargetHost(HostOs.Posix) { environment[it] }
    }

private fun isFile(path: String): Boolean = SystemFileSystem.metadataOrNull(Path(path))?.isRegularFile == true
