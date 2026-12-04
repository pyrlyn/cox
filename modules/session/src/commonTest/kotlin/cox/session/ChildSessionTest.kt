package cox.session

import cox.protocol.Config
import cox.protocol.SessionId
import cox.protocol.StoreError
import cox.protocol.StoreException
import cox.protocol.Submission
import cox.provider.Credentials
import cox.provider.testkit.FakeTransport
import cox.provider.testkit.Scenario
import cox.provider.testkit.Scripted
import cox.sandbox.testkit.FakeConfinedFiles
import cox.sandbox.testkit.FakeHost
import cox.sandbox.testkit.FakeTree
import cox.store.SqliteStore
import cox.store.children
import cox.store.testkit.withHome
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

private const val ROOT = "/work"
private const val ANSWER = """{"turn":[{"text":"hello from scripted"}]}"""

/** A session opened as the child of another: the archive's `/fork` and `/handoff` after the terminal UI quits. */
class ChildSessionTest {
    private val machine =
        Machine(
            http = FakeTransport(),
            parser = null,
            host = FakeHost.MAC,
            files = FakeConfinedFiles(FakeTree().dir(ROOT)),
            shell = null,
        )

    private suspend fun open(
        home: Path,
        origin: Origin? = null,
    ): Opened =
        coroutineScope {
            val spec =
                SessionSpec(
                    Config(),
                    Places(ROOT, home),
                    origin = origin,
                    standIns = StandIns(provider = Scripted(Scenario.parse(ANSWER))),
                )
            openSession(spec, machine, Credentials({ null }, { null }), this)
        }

    /** A closed parent with one finished turn. */
    private suspend fun parent(home: Path): SessionId {
        val opened = open(home)
        coroutineScope {
            launch { opened.session.events.consumeEach {} }
            opened.session.submit(Submission.UserTurn("hi", emptyList(), confirmThink = false))
            opened.close()
        }
        return opened.session.id
    }

    private suspend fun childrenOf(
        home: Path,
        parent: SessionId,
    ): List<SessionId> {
        val store = SqliteStore.open(home)
        return try {
            store.children(parent)
        } finally {
            store.close()
        }
    }

    @Test
    fun aForkStartsFromTheParentsHistoryAndNamesItsParent() =
        withHome { home ->
            val parent = parent(home)
            val fork = open(home, Origin.Fork(parent))
            val history = fork.session.history()
            fork.close()
            assertEquals(2, history.size, "$history")
            assertTrue("hi" in history.first().toString(), "$history")
            assertEquals(listOf(fork.session.id), childrenOf(home, parent))
        }

    @Test
    fun aHandoffCarriesTheObjectiveAndSaysWhenThereIsNoSummary() =
        withHome { home ->
            val parent = parent(home)
            val child = open(home, Origin.Handoff(parent, "ship it"))
            val history = child.session.history().toString()
            child.close()
            assertTrue("Objective: ship it" in history, history)
            assertTrue("(no summary: the summariser returned nothing)" in history, history)
            assertEquals(listOf(child.session.id), childrenOf(home, parent))
        }

    @Test
    fun aForkOfAnUnknownSessionIsNotFound() =
        withHome { home ->
            val e = assertFailsWith<StoreException> { open(home, Origin.Fork(SessionId.new())) }
            assertIs<StoreError.NotFound>(e.error)
        }
}
