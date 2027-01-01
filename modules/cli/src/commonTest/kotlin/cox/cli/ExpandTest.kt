package cox.cli

import cox.protocol.ArchiveId
import cox.protocol.ArchivePut
import cox.protocol.CallId
import cox.protocol.SessionId
import cox.sanitize.REDACTED
import cox.store.testkit.sessionRow
import cox.store.testkit.withHome
import cox.store.testkit.withStore
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals

/** `cox expand` against a real store in a scratch home; the command line itself is in `ExpandCommandTest`. */
class ExpandTest {
    private class Printed(
        val exit: Int,
        val raw: String,
        val err: List<String>,
    )

    private suspend fun archived(
        home: Path,
        bytes: ByteArray,
    ): ArchiveId =
        withStore(home) { store ->
            val session = SessionId.new()
            store.sessionCreate(sessionRow(session))
            store.put(ArchivePut(session, CallId.new(), "bash", "make", bytes))
        }

    private suspend fun expand(
        home: Path,
        id: String,
        lines: String? = null,
    ): Printed {
        val console = RecordingConsole()
        val exit = runExpand(id, lines, console) { home }
        return Printed(exit, console.raw.toString(), console.err)
    }

    /** Nothing is added at the end, as in the archive: a file ends the way the output did. */
    @Test
    fun theWholeOutputIsPrintedAsItWasStored() =
        withHome { home ->
            val small = archived(home, "one\n\ttwo".encodeToByteArray())
            assertEquals("one\n\ttwo", expand(home, small.value).raw)

            // Past the size a row holds, the store keeps the output in a file.
            val long = (1..LONG_OUTPUT_LINES).joinToString("") { "line $it of a long output\n" }
            val printed = expand(home, archived(home, long.encodeToByteArray()).value)
            assertEquals(EXIT_OK, printed.exit, "${printed.err}")
            assertEquals(long, printed.raw)
        }

    @Test
    fun linesPicksANumberedRange() =
        withHome { home ->
            val id = archived(home, "a\r\nb\r\nc\r\nd\r\n".encodeToByteArray()).value
            assertEquals("2\tb\n3\tc\n", expand(home, id, "2-3").raw)
            assertEquals("4\td\n", expand(home, id, "4-9").raw)
        }

    @Test
    fun anIdIsReadInEitherCase() =
        withHome { home ->
            val id = archived(home, "found\n".encodeToByteArray()).value
            assertEquals("found\n", expand(home, id.lowercase()).raw)
        }

    @Test
    fun theTextCannotDriveTheTerminalAndKeepsNoSecret() =
        withHome { home ->
            val key = "-----BEGIN PRIVATE KEY-----\nMIIBsecret\n-----END PRIVATE KEY-----"
            val text = "\u001b]52;c;cGF5bG9hZA==\u0007\u001b[31mred\u001b[0m\n$key\nend\n"
            val id = archived(home, text.encodeToByteArray())
            assertEquals("red\n$REDACTED\nend\n", expand(home, id.value).raw)
            assertEquals("2\t$REDACTED\n", expand(home, id.value, "2-2").raw)
        }

    @Test
    fun bytesThatAreNoTextAreReplacedNotRefused() =
        withHome { home ->
            val id = archived(home, byteArrayOf('a'.code.toByte(), -1, 'b'.code.toByte()))
            assertEquals("a\uFFFDb", expand(home, id.value).raw)
        }

    @Test
    fun badInputSaysWhatIsWrongAndPrintsNothing() =
        withHome { home ->
            val id = archived(home, "text\n".encodeToByteArray()).value
            val unknown = ArchiveId.new().value
            val cases =
                mapOf(
                    Pair("nope", null) to "invalid archive id 'nope'",
                    Pair(unknown, null) to "no archived output $unknown",
                    Pair(id, "3-1") to "bad --lines '3-1', expected START-END",
                    Pair(id, "7") to "bad --lines '7', expected START-END",
                )
            for ((input, message) in cases) {
                val printed = expand(home, input.first, input.second)
                assertEquals(EXIT_FAILURE, printed.exit, message)
                assertEquals(listOf("Error: $message"), printed.err)
                assertEquals("", printed.raw)
            }
        }

    private companion object {
        /** Enough lines to pass the 16 KiB a row holds. */
        const val LONG_OUTPUT_LINES = 1000
    }
}
