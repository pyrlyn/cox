package cox.core

import cox.protocol.Event
import cox.protocol.SessionId
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class SessionIdTest {
    @Test
    fun aSessionTakesTheIdItsAssemblyPickedAhead() =
        runTest {
            val picked = SessionId.new()
            val opened = open(Staged()) { copy(id = picked) }

            assertEquals(picked, opened.session.id)
            val started =
                opened.store
                    .rolloutRead(picked)
                    .events
                    .first()
            assertEquals(picked, (started as Event.SessionStarted).session)
        }
}
