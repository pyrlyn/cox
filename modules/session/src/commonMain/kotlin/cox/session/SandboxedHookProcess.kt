package cox.session

import cox.ext.ExtException
import cox.ext.HookProcess
import cox.ext.HookRun
import cox.protocol.CHILD_ENV_ALLOWLIST
import cox.protocol.SandboxMode
import cox.protocol.SandboxPolicy
import cox.sandbox.Backend
import cox.sandbox.Sandbox
import cox.sandbox.SandboxScope
import kotlin.time.Duration

/**
 * The user's hook commands (`[[hooks.<Event>]]`, and Claude Code's `settings.json`, a repository's included) run as
 * `/bin/sh -c <line>` under the session's own sandbox policy, the confinement `bash` gets, on pipes: the payload on
 * stdin, the verdict on stdout. As with the status line and stdio MCP servers, a host that cannot wrap the line
 * (no backend, or Landlock, which confines in a hook an argv cannot carry) does not run it bare: the hook fails, and
 * the session fails open on it. Only the child allowlist of the environment reaches the command.
 */
public class SandboxedHookProcess(
    private val sandbox: Sandbox?,
    private val policy: SandboxPolicy,
    private val roots: List<String>,
    private val cwd: String,
    environment: Map<String, String>,
    private val runner: PipedRunner,
) : HookProcess {
    private val env = CHILD_ENV_ALLOWLIST.mapNotNull { name -> environment[name]?.let { name to it } }.toMap()

    override suspend fun run(
        command: String,
        stdin: String,
        timeout: Duration,
    ): HookRun {
        val argv = argv(command) ?: throw ExtException(UNWRAPPABLE)
        val run =
            runner.run(PipedCommand(argv, cwd, env, stdin.encodeToByteArray(), timeout, CAPS))
                ?: throw ExtException("could not start `$SHELL`")
        if (run.timedOut) throw ExtException("timed out after $timeout")
        return HookRun(run.code, run.stdout.decodeToString(), run.stderr.decodeToString())
    }

    private fun argv(command: String): List<String>? {
        val shell = listOf(SHELL, "-c", command)
        if (policy.mode == SandboxMode.DANGER_FULL_ACCESS) return shell
        val backend = sandbox?.active(policy)
        return if (sandbox == null || backend == null || backend == Backend.LANDLOCK) {
            null
        } else {
            sandbox.argv(SandboxScope(policy, roots, roots), shell)
        }
    }

    public companion object {
        private const val SHELL = "/bin/sh"

        /** The most of a hook's stdout and of its stderr that is read; a verdict is a line of JSON. */
        public const val OUTPUT_CAP: Int = 64 * 1024

        private val CAPS = PipedCaps(OUTPUT_CAP, OUTPUT_CAP)

        /** Why a hook did not run on a host whose sandbox cannot wrap it. */
        public const val UNWRAPPABLE: String = "this host's sandbox cannot wrap a hook command, so it does not run"
    }
}
