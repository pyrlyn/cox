package cox.cli

import cox.protocol.CHILD_ENV_ALLOWLIST
import cox.protocol.SandboxMode
import cox.protocol.SandboxPolicy
import cox.protocol.SessionId
import cox.sandbox.Backend
import cox.sandbox.Sandbox
import cox.sandbox.SandboxScope
import cox.sanitize.sanitize
import cox.session.KitPipedRunner
import cox.session.PipedCaps
import cox.session.PipedCommand
import cox.session.PipedRunner
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// The user's status command (`[tui.status_line]`): the archive's `status_line.rs`. The command is the user's own (a
// project config cannot set it), but what it prints is untrusted, so the line is sanitized; it runs read-only and
// offline unless the session is danger-full-access, and never bare.

private const val POSIX_SHELL = "/bin/sh"
private const val DEFAULT_TIMEOUT_MS = 2000

/** The most stdout kept from one run; the row shows only the first line. */
internal const val STATUS_LINE_STDOUT_CAP: Int = 4 * 1024

/** `[tui.status_line]`: the command (empty is off), the re-run period in seconds (0 is off) and the run's deadline. */
internal class StatusLineSettings(
    val command: String,
    val refreshS: Int = 0,
    val timeoutMs: Int = DEFAULT_TIMEOUT_MS,
) {
    /** The period the last input re-runs on, or `null` without one. */
    val refresh: Duration? get() = refreshS.takeIf { it > 0 }?.seconds

    companion object {
        /** The table under `[tui]`; the loader already checked the ranges and kept a project's command out. */
        fun of(tui: JsonElement?): StatusLineSettings {
            val table = (tui as? JsonObject)?.get("status_line") as? JsonObject
            val command = (table?.get("command") as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
            val refresh = (table?.get("refresh_s") as? JsonPrimitive)?.intOrNull ?: 0
            val timeout = (table?.get("timeout_ms") as? JsonPrimitive)?.intOrNull ?: DEFAULT_TIMEOUT_MS
            return StatusLineSettings(command.trim(), refresh, timeout)
        }
    }
}

/** How the command would run on this host: its argv, or why it does not run at all. */
internal sealed interface StatusLineShell {
    class Runs(
        val argv: List<String>,
    ) : StatusLineShell

    class Off(
        val why: String,
    ) : StatusLineShell
}

/** Read-only and offline, unless the session itself is danger-full-access, the user's own choice. */
internal fun statusLinePolicy(policy: SandboxPolicy): SandboxPolicy =
    if (policy.mode == SandboxMode.DANGER_FULL_ACCESS) {
        policy
    } else {
        policy.copy(mode = SandboxMode.READ_ONLY, network = false, writable = emptyList())
    }

/**
 * `/bin/sh -c [command]` under [sandbox] over [roots]. A host with nothing to confine it ([sandbox] `null` or no
 * backend) is refused rather than run bare, and so is Landlock, which confines the child in a hook an argv cannot
 * carry.
 */
internal fun statusLineShell(
    sandbox: Sandbox?,
    policy: SandboxPolicy,
    roots: List<String>,
    command: String,
): StatusLineShell {
    val confined = statusLinePolicy(policy)
    val shell = listOf(POSIX_SHELL, "-c", command)
    if (confined.mode == SandboxMode.DANGER_FULL_ACCESS) return StatusLineShell.Runs(shell)
    return when (sandbox?.active(confined)) {
        null -> {
            StatusLineShell.Off("no sandbox backend on this host, so the status line command does not run")
        }

        Backend.LANDLOCK -> {
            StatusLineShell.Off("the Landlock sandbox cannot wrap the status line command yet, so it does not run")
        }

        else -> {
            StatusLineShell.Runs(sandbox.argv(SandboxScope(confined, roots, roots), shell))
        }
    }
}

/**
 * The terminal UI's status value plus what only the runtime knows, under Claude Code's statusline names so an
 * existing script runs unchanged.
 */
internal fun statusLineInput(
    tui: JsonObject,
    session: SessionId,
    cwd: String,
    project: String,
): JsonObject =
    buildJsonObject {
        tui.forEach { (key, value) -> put(key, value) }
        put("session_id", session.value)
        put("cwd", cwd)
        put(
            "workspace",
            buildJsonObject {
                put("current_dir", cwd)
                put("project_dir", project)
            },
        )
        put("version", COX_VERSION)
    }

/** One run's argv, where it runs, the environment it may see, and how long it may take. */
internal class StatusLineRun(
    val argv: List<String>,
    val cwd: String,
    val environment: Map<String, String>,
    val timeout: Duration,
)

/**
 * Runs the command once with [input] on stdin and [columns] as `COLUMNS`: its first stdout line, sanitized and
 * trimmed, or `null` for empty output, a non-zero exit, a timeout or a spawn failure (the row goes blank). Only
 * [CHILD_ENV_ALLOWLIST] of [StatusLineRun.environment] reaches it; stderr is read and dropped. A timeout, or the
 * caller being cancelled for a newer input, kills the command and everything it started.
 */
internal suspend fun runStatusLine(
    run: StatusLineRun,
    input: JsonObject,
    columns: Int,
    runner: PipedRunner = KitPipedRunner,
): String? {
    // A key of this process must not follow the status command: API keys above all.
    val env = CHILD_ENV_ALLOWLIST.mapNotNull { key -> run.environment[key]?.let { key to it } }.toMap()
    val command =
        PipedCommand(
            run.argv,
            run.cwd,
            env + ("COLUMNS" to columns.toString()),
            input.toString().encodeToByteArray(),
            run.timeout,
            PipedCaps(STATUS_LINE_STDOUT_CAP, stderr = 0),
        )
    val out = runner.run(command)?.takeIf { it.code == 0 && !it.timedOut }?.stdout
    return out?.let {
        sanitize(it.decodeToString())
            .lineSequence()
            .firstOrNull()
            .orEmpty()
            .trim()
            .takeIf(String::isNotEmpty)
    }
}
