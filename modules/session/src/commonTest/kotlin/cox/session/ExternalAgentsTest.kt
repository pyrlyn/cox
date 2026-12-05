package cox.session

import cox.pluginapi.AgentMode
import cox.pluginapi.ExternalAgentDecl
import cox.pluginhost.ExternalAgentCommand
import cox.pluginhost.ExternalAgentException
import cox.pluginhost.ProgramEntry
import cox.pluginhost.ProgramFiles
import cox.protocol.Config
import cox.protocol.CoreError
import cox.protocol.CoreException
import cox.protocol.Event
import cox.protocol.ExternalAgent
import cox.protocol.ItemKind
import cox.protocol.StopReason
import cox.protocol.TurnId
import cox.protocol.Usage
import cox.provider.Credentials
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A process whose stdout is [stdout], written once; [hold] keeps it open until it is closed, like a busy agent. */
internal class FakeProcess(
    stdout: String,
    private val tail: String = "",
    private val hold: Boolean = false,
) : AgentProcess {
    private var left = stdout.encodeToByteArray()
    val closed = CompletableDeferred<Unit>()
    val written = StringBuilder()

    override suspend fun read(buffer: ByteArray): Int {
        if (left.isEmpty()) {
            if (hold) closed.await()
            return -1
        }
        val count = minOf(buffer.size, left.size)
        left.copyInto(buffer, 0, 0, count)
        left = left.copyOfRange(count, left.size)
        return count
    }

    override suspend fun write(bytes: ByteArray) {
        written.append(bytes.decodeToString())
    }

    override suspend fun close() {
        closed.complete(Unit)
    }

    override fun stderrTail(): String = tail
}

/** Records each start and answers it with [answer] of the argv and environment it got. */
internal class FakeSpawner(
    private val answer: (argv: List<String>, env: Map<String, String>) -> FakeProcess,
) : AgentSpawner {
    val started = ArrayList<Triple<List<String>, String, Map<String, String>>>()
    val processes = ArrayList<FakeProcess>()

    override fun spawn(
        argv: List<String>,
        cwd: String,
        env: Map<String, String>,
    ): AgentProcess {
        started += Triple(argv, cwd, env)
        return answer(argv, env).also { processes += it }
    }
}

// Only `agent` is installed, in `/bin`, and the package holds nothing.
private object NoFiles : ProgramFiles {
    override fun entry(path: String): ProgramEntry? = null

    override fun isExecutable(path: String): Boolean = path == "/bin/agent"
}

class ExternalAgentsTest {
    private val key = Credentials({ if (it == "CURSOR_API_KEY") "test-key" else null }, { null })

    private fun agent(
        name: String = "cursor",
        command: String = "agent",
        keyEnv: String = "CURSOR_API_KEY",
        mode: AgentMode = AgentMode.StreamJson,
    ): ExternalAgentCommand {
        val decl = ExternalAgentDecl(name, command, listOf("-p"), mode, keyEnv = keyEnv)
        return ExternalAgentCommand.resolve("cur", "/pkg", decl, NoFiles) { p, a -> listOf("sandbox", p) + a }
    }

    private fun host(
        spawner: AgentSpawner,
        acp: AcpAgents? = null,
        environment: Map<String, String> = mapOf("PATH" to "/bin", "HOME" to "/home/me", "SECRET_TOKEN" to "s"),
    ): AgentHost {
        val parts = AgentParts(NoFiles, spawner, NoGit)
        return AgentHost(Places("/work", Path("/cox"), "/home/me"), environment, parts, key, acp, null)
    }

    private fun one(spawner: FakeSpawner): ExternalAgent {
        val (drivers, leftOut) = externalDrivers(listOf(agent()), Config(), host(spawner))
        assertEquals(emptyList(), leftOut)
        return drivers.single()
    }

    @Test
    fun streamJsonDriverAnswersATurnWithTheKeyFromKeyEnvOnly() =
        runTest {
            val spawner =
                FakeSpawner { argv, env ->
                    FakeProcess(
                        """{"type":"system","subtype":"init","model":"m","permissionMode":"default"}""" + "\n" +
                            """{"type":"assistant","message":{"role":"assistant","content":[{"type":"text",""" +
                            """"text":"did ${argv.last()} with ${env["CURSOR_API_KEY"]}"}]}}""" + "\n" +
                            """{"type":"result","subtype":"success","is_error":false,"result":"ok"}""" + "\n",
                    )
                }
            val events = ArrayList<Event>()
            val turn = TurnId.new()

            val usage = one(spawner).turn(turn, "work") { events += it }

            assertEquals(null, usage, "stream-json reports no tokens, and none are estimated")
            val (argv, cwd, env) = spawner.started.single()
            assertEquals(listOf("sandbox", "agent", "-p", "work"), argv)
            assertEquals("/work", cwd)
            assertEquals(mapOf("PATH" to "/bin", "HOME" to "/home/me", "CURSOR_API_KEY" to "test-key"), env)
            val answer = events.filterIsInstance<Event.ItemStarted>().single().kind
            assertEquals(ItemKind.AssistantMessage("did work with test-key"), answer)
            assertEquals(Event.TurnDone(turn, StopReason.EndTurn), events.last())
            assertTrue(
                spawner.processes
                    .single()
                    .closed.isCompleted,
                "the process is killed once the turn is done",
            )
        }

    @Test
    fun aRunThatEndsWithoutAResultIsTheAgentsErrorWithItsStderr() =
        runTest {
            val spawner = FakeSpawner { _, _ -> FakeProcess("", tail = "quota exceeded\n") }

            val failed = assertFailsWith<CoreException> { one(spawner).turn(TurnId.new(), "work") {} }

            assertEquals(CoreError.ExternalAgent("cursor", "exited with no result: quota exceeded"), failed.error)
        }

    @Test
    fun aStartThatFailsIsTheAgentsError() =
        runTest {
            val spawner = FakeSpawner { _, _ -> throw ExternalAgentException("no such file") }

            val failed = assertFailsWith<CoreException> { one(spawner).turn(TurnId.new(), "work") {} }

            assertEquals(CoreError.ExternalAgent("cursor", "cannot start: no such file"), failed.error)
        }

    @Test
    fun cancellingATurnKillsTheAgent() =
        runTest {
            val spawner = FakeSpawner { _, _ -> FakeProcess("", hold = true) }
            val driver = one(spawner)

            val running = async { driver.turn(TurnId.new(), "work") {} }
            testScheduler.runCurrent()
            running.cancel()
            running.join()

            assertTrue(
                spawner.processes
                    .single()
                    .closed.isCompleted,
                "the agent outlived the cancel",
            )
        }

    @Test
    fun aMissingCliOrKeyLeavesThatEntryOutWithOneWarningEach() {
        val spawner = FakeSpawner { _, _ -> FakeProcess("") }
        val agents =
            listOf(
                agent("cursor", command = "cox-no-such-agent-cli"),
                agent("nokey", keyEnv = "COX_TEST_UNSET_KEY"),
                agent("ok"),
            )
        val environment = mapOf("PATH" to "/bin")

        val (drivers, leftOut) = externalDrivers(agents, Config(), host(spawner, environment = environment))

        assertEquals(listOf("ok"), drivers.map { it.name })
        assertEquals(
            listOf(
                "external agent cursor (plugin cur) left out: `cox-no-such-agent-cli` is not on PATH",
                "external agent nokey (plugin cur) left out: COX_TEST_UNSET_KEY is not set",
            ),
            leftOut,
        )
        assertEquals(emptyList(), spawner.started, "nothing starts before a turn")
    }

    @Test
    fun anAcpEntryGoesToTheSurfacesClientOrIsLeftOut() {
        val spawner = FakeSpawner { _, _ -> FakeProcess("") }
        val acp = listOf(agent(mode = AgentMode.Acp))

        val (none, leftOut) = externalDrivers(acp, Config(), host(spawner))
        assertEquals(emptyList(), none)
        assertEquals(listOf("external agent cursor (plugin cur) left out: this surface has no ACP client"), leftOut)

        val handed = ArrayList<String>()
        val client =
            AcpAgents { launch, host ->
                handed += "${launch.name} in ${host.cwd}"
                StubAgent(launch.name)
            }
        val (drivers, _) = externalDrivers(acp, Config(), host(spawner, client))
        assertEquals(listOf("cursor"), drivers.map { it.name })
        assertEquals(listOf("cursor in /work"), handed)
    }

    @Test
    fun badPermissionRulesLeaveEveryAgentOut() {
        val config = Config().let { it.copy(permissions = it.permissions.copy(allow = listOf("Bash(unclosed"))) }

        val (drivers, leftOut) = externalDrivers(listOf(agent()), config, host(FakeSpawner { _, _ -> FakeProcess("") }))

        assertEquals(emptyList(), drivers)
        assertTrue(leftOut.single().startsWith("external agents left out: "), leftOut.single())
    }
}

private class StubAgent(
    override val name: String,
) : ExternalAgent {
    override suspend fun turn(
        turn: TurnId,
        prompt: String,
        emit: suspend (Event) -> Unit,
    ): Usage? = null
}

private val NoGit = GitRead { _, _ -> null }
