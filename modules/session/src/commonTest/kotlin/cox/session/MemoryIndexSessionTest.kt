package cox.session

import cox.memory.memoryHome
import cox.memory.saveFact
import cox.protocol.Config
import cox.protocol.ContextConfig
import cox.protocol.MemoryConfig
import cox.protocol.Provider
import cox.protocol.ProviderEvent
import cox.protocol.Request
import cox.protocol.Submission
import cox.provider.Credentials
import cox.provider.testkit.FakeTransport
import cox.provider.testkit.Scenario
import cox.provider.testkit.Scripted
import cox.sandbox.testkit.FakeHost
import cox.store.testkit.withHome
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val TWO_ANSWERS = """{"turn":[{"text":"one"},{"text":"two"}]}"""
private const val INSTRUCTIONS_BLOCK = 2
private const val INDEX = "Memory index:\n- auth-flow: Login goes through auth.rs.\n"
private const val BODY = "The session cookie is set in middleware and nowhere else."

private class Recorder(
    private val inner: Provider = Scripted(Scenario.parse(TWO_ANSWERS)),
) : Provider by inner {
    val sent = ArrayList<Request>()

    override fun stream(request: Request): Flow<ProviderEvent> {
        sent += request
        return inner.stream(request)
    }
}

class MemoryIndexSessionTest {
    // A cox home with one fact about the project, and the places of a session in that project.
    private fun places(home: Path): Places {
        val places = Places(Path(home, "project").toString(), Path(home, "cox"), userHome = null)
        save(places, "auth-flow", "Login goes through auth.rs.")
        return places
    }

    private fun save(
        places: Places,
        name: String,
        description: String,
    ) {
        saveFact(memoryHome(places.home, places.cwd).dir, name, description, "decision", BODY)
    }

    // Opens a session, sends [turns] with [between] run after each, and returns the system prompts that went out.
    private suspend fun prompts(
        places: Places,
        config: Config,
        turns: Int = 1,
        between: () -> Unit = {},
    ): List<List<String>> {
        val recorder = Recorder()
        val machine = Machine(FakeTransport(), parser = null, host = FakeHost.MAC, files = null, shell = null)
        coroutineScope {
            val spec = SessionSpec(config, places, standIns = StandIns(provider = recorder))
            val opened = openSession(spec, machine, Credentials({ null }, { null }), this)
            try {
                repeat(turns) {
                    opened.session.submit(Submission.UserTurn("hi", emptyList(), confirmThink = false))
                    between()
                }
            } finally {
                opened.close()
            }
        }
        return recorder.sent.map { request -> request.system.map { it.text } }
    }

    @Test
    fun theIndexReachesTheInstructionsBlockWithoutTheBody() =
        withHome { home ->
            val system = prompts(places(home), Config()).single()
            assertTrue(system[INSTRUCTIONS_BLOCK].endsWith("\n$INDEX"), system[INSTRUCTIONS_BLOCK])
            system.forEachIndexed { index, block ->
                assertFalse(BODY in block, block)
                if (index != INSTRUCTIONS_BLOCK) assertFalse("auth-flow" in block, block)
            }
        }

    @Test
    fun aFactSavedDuringTheSessionWaitsForTheNextOne() =
        withHome { home ->
            val places = places(home)
            val live = prompts(places, Config(), turns = 2) { save(places, "build", "Gradle builds it.") }
            assertEquals(2, live.size)
            assertEquals(live[0], live[1], "the cached blocks stay byte for byte the same")
            val next = prompts(places, Config()).single()[INSTRUCTIONS_BLOCK]
            assertTrue(next.endsWith("$INDEX- build: Gradle builds it.\n"), next)
        }

    @Test
    fun nothingIsAddedWhenMemoryIsOffOrHasNothingToSay() =
        withHome { home ->
            val empty = Places(Path(home, "project").toString(), Path(home, "other"), userHome = null)
            val bare = prompts(empty, Config()).single()
            val places = places(home)
            val silent =
                listOf(
                    Config(memory = MemoryConfig(enabled = false)),
                    Config(context = ContextConfig(memoryBudgetTokens = 0)),
                    // Room for the header only.
                    Config(context = ContextConfig(memoryBudgetTokens = 1)),
                )
            for (config in silent) {
                assertEquals(bare[INSTRUCTIONS_BLOCK], prompts(places, config).single()[INSTRUCTIONS_BLOCK])
            }
        }
}
