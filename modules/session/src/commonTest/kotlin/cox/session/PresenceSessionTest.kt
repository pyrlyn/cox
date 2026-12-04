package cox.session

import cox.protocol.Config
import cox.protocol.Event
import cox.protocol.PresenceStatus
import cox.protocol.SessionId
import cox.protocol.Submission
import cox.provider.Credentials
import cox.provider.testkit.FakeTransport
import cox.provider.testkit.Scenario
import cox.provider.testkit.Scripted
import cox.sandbox.testkit.FakeHost
import cox.store.testkit.withHome
import kotlinx.coroutines.channels.toList
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock

private const val WORK = "/work/sub"
private const val MAIN = "/work"
private const val HELLO = """{"turn":[{"text":"hello from scripted"}]}"""

/** Every session the assembly opens keeps a presence record, sees its siblings and reads their rollouts. */
class PresenceSessionTest {
    private val files = FakePresenceFiles()

    private suspend fun open(
        home: Path,
        places: Places = Places(WORK, home, project = MAIN),
    ): Opened {
        val machine =
            Machine(
                FakeTransport(),
                null,
                FakeHost.MAC,
                null,
                null,
                HomeParts(presence = PresenceParts(TEST_PID, { files })),
            )
        val spec = SessionSpec(Config(), places, standIns = StandIns(provider = Scripted(Scenario.parse(HELLO))))
        return coroutineScope { openSession(spec, machine, Credentials({ null }, { null }), this) }
    }

    @Test
    fun anOpenSessionShowsUpRunsItsTurnAndLeavesOnClose() =
        withHome { home ->
            val opened = open(home)
            val me = opened.session.id
            assertEquals(PresenceStatus.IDLE to MAIN, assertNotNull(files.record(me)).let { it.status to it.project })
            coroutineScope {
                launch { opened.session.events.toList() }
                opened.session.submit(Submission.UserTurn("hi", emptyList(), confirmThink = false))
                val after = assertNotNull(files.record(me))
                assertEquals(PresenceStatus.IDLE to 1, after.status to after.turn)
                opened.close()
            }
            assertNull(files.record(me))
        }

    @Test
    fun theSiblingsAreListedAndTheirRolloutsRead() =
        withHome { home ->
            val sibling = open(home)
            coroutineScope {
                launch { sibling.session.events.toList() }
                sibling.session.submit(Submission.UserTurn("hi", emptyList(), confirmThink = false))
                sibling.close()
            }
            val id = sibling.session.id
            // The sibling closed, so its record is put back as though its process were still running.
            files.put(peerRecord(id, MAIN, Clock.System.now().epochSeconds))
            val opened = open(home)
            assertEquals(listOf(id), opened.siblings().map { it.session })
            assertTrue(opened.rolloutOf(id).any { it is Event.TurnDone })
            assertEquals(emptyList(), opened.rolloutOf(SessionId.new()))
            opened.close()
        }

    @Test
    fun withoutAMainCheckoutTheProjectIsTheGitRootThenTheFolder() =
        withHome { home ->
            val inRepo = open(home, Places(WORK, home, projectRoot = MAIN))
            assertEquals(MAIN, files.record(inRepo.session.id)?.project)
            inRepo.close()
            val plain = open(home, Places(WORK, home))
            assertEquals(WORK, files.record(plain.session.id)?.project)
            plain.close()
        }
}
