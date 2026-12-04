package cox.cli

import cox.app.Call
import cox.app.HostInfo
import cox.app.Line
import cox.app.Outcome
import cox.app.Reply
import cox.app.WIRE_VERSION
import cox.app.decode
import cox.app.encode
import cox.store.testkit.withHome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `cox app-server --stdio` end to end through the command line, as the archive's `app_server_stdio.rs` ran the built
 * binary: requests on stdin, responses on stdout, and the server ends cleanly when stdin does.
 */
class AppServerTest {
    /** Sends [calls], each ended with [eol] as a client writes it, and returns what came back. */
    private fun Scratch.exchange(
        calls: List<Call>,
        eol: String,
    ): Ran {
        val lines =
            calls.mapIndexed { at, call ->
                val request = Line.Request(WIRE_VERSION, (at + 1).toULong(), call)
                // stdin is read a line at a time, so the line arrives without its `\n` and keeps a `\r` before it.
                encode(request).removeSuffix("\n") + eol.removeSuffix("\n")
            }
        return cox(listOf(APP_SERVER, "--stdio"), stdin = lines)
    }

    private fun Ran.responses(): List<Line.Response> = out.map { assertIs<Line.Response>(decode(it)) }

    private fun Line.Response.hello(): HostInfo = assertIs<Reply.Hello>(assertIs<Outcome.Ok>(outcome).reply).info

    private fun roundTrip(eol: String) =
        withHome { root ->
            val calls = listOf(Call.Hello, Call.Sessions(WINDOWS_PROJECT, LIMIT))
            val ran = Scratch(root).exchange(calls, eol)
            assertEquals(EXIT_OK, ran.exit, "the server exits cleanly when stdin closes: ${ran.err}")
            assertFalse(ran.out.any { '\r' in it }, "a CR leaked into stdout")
            val responses = ran.responses()
            assertEquals(listOf(1uL, 2uL), responses.map { it.id })
            val info = responses[0].hello()
            assertEquals(WIRE_VERSION, info.wire)
            assertEquals(COX_VERSION, info.cox)
            assertTrue(info.os in setOf("macos", "linux", "windows"), info.os)
            // Windows has no backend: the client shows this and the session stays on `on-request`.
            if (info.os == "windows") assertNull(info.sandbox)
            assertEquals(Outcome.Ok(Reply.Sessions(emptyList())), responses[1].outcome)
        }

    @Test
    fun appServerStdioRoundTripsWithAnLfClient() = roundTrip("\n")

    @Test
    fun appServerStdioRoundTripsWithACrlfClient() = roundTrip("\r\n")

    @Test
    fun stdioIsRequired() =
        withHome { root ->
            val ran = Scratch(root).cox(APP_SERVER)
            assertEquals(EXIT_USAGE, ran.exit)
            assertTrue(ran.err.joinToString("\n").contains("--stdio"), "${ran.err}")
        }

    @Test
    fun aSessionDoesNotOpenYetAndSaysWhy() =
        withHome { root ->
            val ran = Scratch(root).exchange(listOf(Call.Open(root.toString(), null, "dark")), "\n")
            assertEquals(EXIT_OK, ran.exit)
            val refused = assertIs<Outcome.Err>(ran.responses().single().outcome)
            assertTrue("not ported" in refused.message, refused.message)
        }

    private companion object {
        /** A Windows project path as a client on Windows sends it; elsewhere a string that must come back unchanged. */
        const val WINDOWS_PROJECT = "C:\\srv\\app"
        const val LIMIT = 5L
    }
}
