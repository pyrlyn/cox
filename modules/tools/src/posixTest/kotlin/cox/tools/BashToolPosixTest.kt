package cox.tools

import cox.protocol.CallId
import cox.protocol.SandboxMode
import cox.protocol.SandboxPolicy
import cox.protocol.SessionId
import cox.protocol.ToolCx
import cox.protocol.ToolOutput
import cox.protocol.Workspace
import cox.sandbox.ChildCommand
import cox.sandbox.PosixCommandRunner
import cox.sandbox.PosixHostProbe
import cox.sandbox.PosixPathProbe
import cox.sandbox.Sandbox
import cox.tools.shell.SHELL_DIRS
import cox.tools.shell.ShellClassifier
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import kotlinx.cinterop.toKString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import platform.posix.getenv
import platform.posix.getpid
import platform.posix.mkdir
import platform.posix.setenv
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private const val OWNER_ONLY = 0x1C0
private const val LEAK = "COX_BASH_TEST_LEAK"

// Polls for two seconds: an init process may take a moment to reap a killed orphan.
private const val GONE =
    "for i in 1 2 3 4 5 6 7 8 9 10; do kill -0 \$(cat pid) 2>/dev/null || { echo gone; exit 0; }; sleep 0.2; done; " +
        "echo alive"

private val PROMPT = 8.seconds

private fun line(
    command: String,
    more: Map<String, JsonElement> = emptyMap(),
): JsonObject = JsonObject(mapOf("command" to JsonPrimitive(command)) + more)

/**
 * `bash` through the real runner and the host's real sandbox: streaming, the environment allowlist, every sandbox
 * mode, and that a timeout or a cancelled call takes the whole process group down, not only the shell. The root
 * lives under `$HOME`, because the temp directory is writable in every mode and bubblewrap hides a root inside it.
 */
@OptIn(ExperimentalForeignApi::class)
class BashToolPosixTest {
    private val root: String = "${getenv("HOME")?.toKString()}/.cox-bash-test-${getpid()}"
    private val chunks = mutableListOf<String>()

    init {
        check(mkdir(root, OWNER_ONLY.convert()) == 0) { "mkdir $root" }
    }

    @AfterTest
    fun removeRoot() =
        runTest {
            PosixCommandRunner.run(ChildCommand(listOf("/bin/rm", "-rf", root), "/", emptyMap()), PROMPT) {}
        }

    private fun tool(detached: CoroutineScope) =
        BashTool(
            ShellClassifier(parser = null),
            Sandbox(PosixHostProbe, PosixPathProbe),
            PosixCommandRunner,
            posixBashHost(),
            detached,
        )

    private fun cx(mode: SandboxMode): ToolCx =
        ToolCx(
            session = SessionId.new(),
            call = CallId.new(),
            workspace = Workspace(cwd = root, roots = listOf(root), sandbox = SandboxPolicy(mode = mode)),
            archive = MapArchive(),
            output = { chunks += it },
        )

    private suspend fun CoroutineScope.bash(
        input: JsonObject,
        mode: SandboxMode = SandboxMode.WORKSPACE_WRITE,
    ): ToolOutput = tool(this).call(input, cx(mode))

    @Test
    fun bashStreamsWhileTheCommandRuns() =
        runTest {
            val out = bash(line("printf 'one\\n'; sleep 0.3; printf 'two\\n'"))
            assertFalse(out.isError, out.text)
            assertTrue(chunks.size >= 2, "streamed in pieces: $chunks")
            assertEquals("one\ntwo\n", chunks.joinToString(""))
            assertTrue(out.text.startsWith("one\ntwo\n[exit 0 in "), out.text)
            assertTrue(out.text.endsWith("ms]"), out.text)
        }

    @Test
    fun bashEnvIsAnAllowlistAndCwdIsTheWorkspace() =
        runTest {
            setenv(LEAK, "1", 1)
            val out = bash(line("pwd; env"))
            assertTrue("PATH=" in out.text, out.text)
            assertFalse(LEAK in out.text, "the environment of this process must not leak: ${out.text}")
            assertTrue(out.text.startsWith(root), out.text)
        }

    @Test
    fun bashRunsUnderEverySandboxMode() =
        runTest {
            for (mode in SandboxMode.entries) {
                val out = bash(line("echo ok"), mode)
                assertTrue(out.text.startsWith("ok\n[exit 0"), "$mode: ${out.text}")
            }
        }

    @Test
    fun bashTimeoutKillsProcessGroup() =
        runTest {
            val start = TimeSource.Monotonic.markNow()
            val out =
                bash(line("sleep 30 & echo \$! > pid; echo started; wait", mapOf("timeout_s" to JsonPrimitive(1))))
            assertTrue(start.elapsedNow() < PROMPT, "${start.elapsedNow()}")
            assertTrue(out.isError)
            assertTrue("started\n[timed out after" in out.text, out.text)
            val after = bash(line(GONE), SandboxMode.DANGER_FULL_ACCESS)
            assertTrue(after.text.startsWith("gone\n"), "the backgrounded sleep survived the timeout: ${after.text}")
        }

    @Test
    fun bashCancelStopsTheCommand() =
        runTest {
            val start = TimeSource.Monotonic.markNow()
            // A real clock, because under the test scheduler a delay would not wait at all; one thread at a time,
            // because the call appends to the chunks this loop reads.
            withContext(Dispatchers.Default.limitedParallelism(1)) {
                val call = launch { bash(line("echo \$\$ > pid; echo go; sleep 30")) }
                while ("go\n" !in chunks.joinToString("")) delay(50.milliseconds)
                call.cancelAndJoin()
            }
            assertTrue(start.elapsedNow() < PROMPT, "${start.elapsedNow()}")
            val after = bash(line(GONE), SandboxMode.DANGER_FULL_ACCESS)
            assertTrue(after.text.startsWith("gone\n"), "the shell survived its cancelled call: ${after.text}")
        }

    @Test
    fun bashRunsTheCommandLineUnderTheShellItWasWrittenFor() =
        runTest {
            // fish writes a command substitution as `(cmd)`; under `sh` that is a syntax error.
            val cases = listOf("zsh" to "echo \${ZSH_VERSION:+zsh}", "fish" to "echo (echo fish)")
            for ((shell, command) in cases) {
                if (SHELL_DIRS.none { PosixShellLookup.isFile("$it/$shell") }) continue
                val out = bash(line(command, mapOf("shell" to JsonPrimitive(shell))))
                assertFalse(out.isError, "$shell: ${out.text}")
                assertTrue(out.text.startsWith(shell), "$shell: ${out.text}")
            }
        }
}
