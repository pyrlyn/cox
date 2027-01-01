package cox.cli

import cox.protocol.ArchivePut
import cox.protocol.CallId
import cox.protocol.SessionId
import cox.store.testkit.sessionRow
import cox.store.testkit.withHome
import cox.store.testkit.withStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `cox expand` as the command line reads it; what it prints is in `ExpandTest`. */
class ExpandCommandTest {
    @Test
    fun anArchivedOutputIsReadFromTheHomeOfTheLine() =
        withHome { root ->
            val scratch = Scratch(root)
            val output = "one\ntwo\nthree\n".encodeToByteArray()
            val id =
                withStore(scratch.home) { store ->
                    val session = SessionId.new()
                    store.sessionCreate(sessionRow(session))
                    store.put(ArchivePut(session, CallId.new(), "bash", "make", output))
                }
            val lines = scratch.cox("expand", id.value, "--lines", "2-3")
            assertEquals(EXIT_OK, lines.exit, "${lines.err}")
            assertEquals(listOf("2\ttwo\n3\tthree"), lines.out)
            assertEquals(EXIT_OK, scratch.cox("expand", id.value).exit)
        }

    @Test
    fun anIdIsRequired() =
        withHome { root ->
            val ran = Scratch(root).cox("expand")
            assertEquals(EXIT_USAGE, ran.exit)
            assertTrue(ran.err.joinToString("\n").contains("<ID>"), "${ran.err}")
        }
}
