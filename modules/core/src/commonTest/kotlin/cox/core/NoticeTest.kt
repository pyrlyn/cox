package cox.core

import cox.protocol.Event
import cox.protocol.Level
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** A notice the assembly raises about the session it built, such as a host with no sandbox. */
class NoticeTest {
    @Test
    fun aNoticeReachesTheStreamAndTheRollout() =
        runTest {
            val opened = open(scenario("text_only"))
            opened.session.notice(Level.SECURITY, "no sandbox backend on this host")

            val shown =
                opened.session.events
                    .until { it is Event.Notice }
                    .last()
            val recorded =
                opened.store
                    .rolloutRead(opened.session.id)
                    .events
                    .last()

            assertEquals(Event.Notice(Level.SECURITY, "no sandbox backend on this host"), shown)
            assertEquals(shown, recorded)
        }
}
