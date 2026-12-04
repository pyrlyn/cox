package cox.tools

import cox.protocol.ArchivePut
import cox.protocol.CHILD_ENV_ALLOWLIST
import cox.protocol.Concurrency
import cox.protocol.Risk
import cox.protocol.SandboxPolicy
import cox.protocol.Segments
import cox.protocol.StoreException
import cox.protocol.TaskId
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolException
import cox.protocol.ToolOutput
import cox.protocol.ToolSpec
import cox.protocol.Workspace
import cox.protocol.denied
import cox.protocol.stringOrNull
import cox.sandbox.CommandRun
import cox.sandbox.CommandRunner
import cox.sandbox.Sandbox
import cox.sandbox.SandboxScope
import cox.sandbox.child
import cox.tools.shell.BACKGROUND
import cox.tools.shell.COMMAND
import cox.tools.shell.DEFAULT_TIMEOUT_S
import cox.tools.shell.SHELL
import cox.tools.shell.ShellClassifier
import cox.tools.shell.ShellHost
import cox.tools.shell.ShellLookup
import cox.tools.shell.ShellName
import cox.tools.shell.TIMEOUT_S
import cox.tools.shell.defaultShellLabel
import cox.tools.shell.denial
import cox.tools.shell.parseBashInput
import cox.tools.shell.plain
import cox.tools.shell.render
import cox.tools.shell.resolveShell
import cox.tools.shell.searchedPlaces
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.time.Duration

private const val NAME = "bash"

// Windows has no way to start a command yet: that needs ConPTY inside a job object. A `Denied`, so the model reads
// the reason and tries another tool.
private const val UNAVAILABLE = "`bash` is not available on Windows yet"

// Fewer escape sequences to strip, and no pager waiting on a terminal.
private val FIXED_ENV: Map<String, String> = mapOf("NO_COLOR" to "1", "PAGER" to "cat", "GIT_PAGER" to "cat")

private fun description(defaultShell: String): String =
    "Runs a shell command line in the workspace and returns its output (stdout and stderr interleaved, ANSI " +
        "stripped) followed by `[exit <code> in <ms>]`. Output streams while the command runs; a long-running " +
        "command is stopped after `$TIMEOUT_S` seconds (default $DEFAULT_TIMEOUT_S). Prefer the dedicated `read`, " +
        "`grep`, `glob` and `edit` tools for file work; use `bash` for builds, tests, git and anything that needs " +
        "a process. `$SHELL` picks the interpreter ($defaultShell by default, or " +
        ShellName.entries.filter { it != ShellName.SH }.joinToString(", ") { "`${it.id}`" } +
        " when the command line needs that shell's syntax); it errors if the shell is not installed. Pass " +
        "`$BACKGROUND: true` for a server or watcher you do not want to wait for."

private fun inputSchema(): JsonObject =
    buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject(COMMAND) {
                put("type", "string")
                put("description", "The command line, run with `<shell> -c` in the session's working directory.")
            }
            putJsonObject(SHELL) {
                put("type", "string")
                putJsonArray("enum") { ShellName.entries.forEach { add(it.id) } }
                put("default", ShellName.SH.id)
                put("description", "Which shell interprets the command line (default `${ShellName.SH.id}`).")
            }
            putJsonObject(TIMEOUT_S) {
                put("type", "integer")
                put("minimum", 0)
                put(
                    "description",
                    "Seconds before the command is sent SIGTERM, then SIGKILL (default $DEFAULT_TIMEOUT_S).",
                )
            }
            putJsonObject(BACKGROUND) {
                put("type", "boolean")
                put("default", false)
                put(
                    "description",
                    "Run as a background task and return its id at once; the exit code and the archived output " +
                        "arrive as a notice when it finishes.",
                )
            }
        }
        putJsonArray("required") { add(COMMAND) }
    }

/** What `bash` knows about the machine it runs on. It is given, so a test drives the tool as any host. */
public class BashHost(
    /** The host family shells are resolved for. */
    public val family: ShellHost,
    /** How a shell is looked for on this machine. */
    public val lookup: ShellLookup,
    /** This process's environment; only the names on the child allowlist are passed on to a command. */
    public val environment: Map<String, String>,
)

// A command line and the shell that runs it, kept together so every hop down to the sandbox carries both.
private class Line(
    val text: String,
    val shell: String,
)

/**
 * `bash`: one shell command line under the session's sandbox policy, on a terminal, with streamed output, an
 * environment allowlist and a timeout. The only tool that starts a process, and it does not start it itself: the
 * [sandbox] decides the program that confines the line and the [runner] runs it, so everything here is tested without
 * one. [classifier] rates a line and splits it for the permission engine before anything runs.
 *
 * A run asked for with `background` goes to [detached] and outlives the call; whoever owns that scope ends it.
 */
public class BashTool(
    private val classifier: ShellClassifier,
    private val sandbox: Sandbox,
    private val runner: CommandRunner,
    private val host: BashHost,
    private val detached: CoroutineScope,
) : Tool {
    // The description names the default shell, and it is resolved once: the tool's shape is part of the prompt prefix
    // a provider caches.
    override val spec: ToolSpec =
        ToolSpec(
            name = NAME,
            description = description(defaultShellLabel(host.family, host.lookup)),
            inputSchema = inputSchema(),
            deferred = false,
            risk = Risk.EXEC,
            concurrency = Concurrency.EXCLUSIVE,
        )

    override fun subject(input: JsonElement): String = input.stringOrNull(COMMAND).orEmpty()

    override fun segments(input: JsonElement): Segments = classifier.segments(subject(input))

    override fun risk(input: JsonElement): Risk = input.stringOrNull(COMMAND)?.let(classifier::classify) ?: Risk.EXEC

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput {
        val asked = parseBashInput(input)
        // Before `background`, which would otherwise report a started task.
        if (host.family == ShellHost.WINDOWS) throw denied(UNAVAILABLE)
        val line = Line(asked.command, path(asked.shell))
        return if (asked.background) {
            startDetached(line, asked.timeout, cx)
        } else {
            finished(run(line, cx.workspace, asked.timeout, cx.output), cx.workspace.sandbox)
        }
    }

    private fun path(shell: ShellName): String =
        resolveShell(shell.id, host.family, host.lookup)
            ?: throw denied("shell `${shell.id}` is not installed here (looked in ${searchedPlaces(host.family)})")

    private suspend fun run(
        line: Line,
        workspace: Workspace,
        timeout: Duration,
        output: suspend (String) -> Unit,
    ): CommandRun {
        val scope = SandboxScope(workspace.sandbox, workspace.roots, workspace.writableRoots)
        val command = sandbox.command(scope, line.shell, line.text).child(workspace.cwd, environment())
        return runner.run(command, timeout) { bytes ->
            plain(bytes).takeIf { it.isNotEmpty() }?.let { output(it) }
        }
    }

    private fun environment(): Map<String, String> =
        CHILD_ENV_ALLOWLIST.mapNotNull { name -> host.environment[name]?.let { name to it } }.toMap() + FIXED_ENV

    private fun finished(
        run: CommandRun,
        policy: SandboxPolicy,
    ): ToolOutput {
        val text = render(run)
        val failed = run.stopped != null || run.code != 0
        // Only a command the sandbox really confined can have been denied by it; the loop turns this into an approval
        // request when the policy asks on failure.
        val denied = if (failed && run.stopped == null && sandbox.active(policy) != null) denial(text) else null
        val structured =
            buildJsonObject {
                put("exit_code", run.code)
                if (denied != null) put("sandbox_denied", denied)
            }
        return ToolOutput(text = text, isError = failed, structured = structured)
    }

    private fun startDetached(
        line: Line,
        timeout: Duration,
        cx: ToolCx,
    ): ToolOutput {
        val task = TaskId.new()
        detached.launch {
            try {
                // The turn's output is gone once this call returns, so the run streams to nobody.
                val run = run(line, cx.workspace, timeout) {}
                cx.archive.put(ArchivePut(cx.session, cx.call, NAME, line.text, render(run).encodeToByteArray()))
            } catch (ignored: ToolException) {
                // Nobody waits for a detached run: one that cannot start leaves nothing behind.
            } catch (ignored: StoreException) {
                // The same for one whose output cannot be stored.
            }
        }
        return ToolOutput(
            text =
                "background task $task started: ${line.text}\n" +
                    "its output is archived under call ${cx.call} when it finishes",
            isError = false,
        )
    }
}
