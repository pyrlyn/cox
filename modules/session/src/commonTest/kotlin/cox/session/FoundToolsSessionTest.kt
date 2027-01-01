package cox.session

import cox.protocol.Config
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
import kotlin.test.assertTrue

private const val SEARCH_THEN_DONE =
    """{"turn":[{"tool_calls":[{"name":"tool_search","input":{"query":"ask_user"}}]},{"text":"done"}]}"""

private class OfferRecorder(
    private val inner: Provider = Scripted(Scenario.parse(SEARCH_THEN_DONE)),
) : Provider by inner {
    val offered = ArrayList<List<String>>()

    override fun stream(request: Request): Flow<ProviderEvent> {
        offered += request.tools.map { it.name }
        return inner.stream(request)
    }
}

/** The real `tool_search` over the session's own deferred tools. */
class FoundToolsSessionTest {
    @Test
    fun whatToolSearchFindsIsOfferedFromTheNextRequestOn() =
        withHome { home ->
            val recorder = OfferRecorder()
            val machine = Machine(FakeTransport(), parser = null, host = FakeHost.MAC, files = null, shell = null)
            val places = Places(Path(home, "project").toString(), Path(home, "cox"), userHome = null)
            coroutineScope {
                val spec = SessionSpec(Config(), places, standIns = StandIns(provider = recorder))
                val opened = openSession(spec, machine, Credentials({ null }, { null }), this)
                try {
                    opened.session.submit(Submission.UserTurn("ask me", emptyList(), confirmThink = false))
                } finally {
                    opened.close()
                }
            }

            val (before, after) = recorder.offered
            assertTrue("tool_search" in before && "ask_user" !in before, "$before")
            assertEquals(before, after.take(before.size))
            assertEquals("ask_user", after[before.size])
        }
}
