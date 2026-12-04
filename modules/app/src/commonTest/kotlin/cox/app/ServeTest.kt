package cox.app

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The serving loop's tests in the archive's `server.rs`, and the lines it refuses. */
class ServeTest {
    /** Ported from `app_server_answers_hello`. */
    @Test
    fun appServerAnswersHello() =
        served(FakeApp()) {
            request(1u, Call.Hello)
            assertEquals(Reply.Hello(testHost), reply(1u))
        }

    /**
     * Ported from `app_server_reads_crlf_lines_and_writes_bare_newlines`: a Windows OpenSSH client ends a line with
     * `\r\n`; the server answers each as it would a bare `\n`, and never writes a `\r` itself.
     */
    @Test
    fun appServerReadsCrlfLinesAndWritesBareNewlines() =
        runTest {
            val client = Client()
            val crlf = encode(Line.Request(WIRE_VERSION, CRLF_ID, Call.Hello)).removeSuffix("\n") + "\r"
            client.toServer.send(crlf)
            client.toServer.send(crlf)
            client.toServer.close()
            serve(FakeApp(), ServeMode.CLIENT, Channel(), client.streams)
            val text = client.written.joinToString("")
            assertFalse('\r' in text, "a CR leaked into the output")
            assertEquals(2, client.written.size, "one answer per request: $text")
            for (line in client.written) {
                assertTrue(line.endsWith("\n"))
                val response = assertIs<Line.Response>(decode(line))
                assertEquals(CRLF_ID, response.id)
                assertIs<Reply.Hello>(assertIs<Outcome.Ok>(response.outcome).reply)
            }
        }

    @Test
    fun aLineThatIsNotARequestIsAnsweredWithIdZero() =
        served(FakeApp()) {
            for (text in listOf("not json", encode(replyLine(Reply.Closed)).trimEnd())) {
                toServer.send(text)
                val refused = assertIs<Line.Response>(next())
                assertEquals(0u, refused.id)
                assertIs<Outcome.Err>(refused.outcome)
            }
            toServer.send(encode(requestLine(Call.Hello)).replace("\"v\":1", "\"v\":2").trimEnd())
            assertEquals(Outcome.Err("protocol version 2, expected 1"), assertIs<Line.Response>(next()).outcome)
            // Blank lines are skipped, not answered.
            toServer.send("   ")
            request(1u, Call.Inbox)
            assertEquals(1u, assertIs<Line.Response>(next()).id)
        }

    @Test
    fun theWorkspaceCallsAreTheApps() =
        served(FakeApp()) {
            request(1u, Call.Projects(LIMIT))
            assertEquals(Reply.Projects(emptyList()), reply(1u))
            request(2u, Call.Sessions("C:\\srv\\app", LIMIT))
            assertEquals(Reply.Sessions(emptyList()), reply(2u))
            request(3u, Call.Search("retry", LIMIT))
            assertEquals(Reply.Search(emptyList()), reply(3u))
            request(4u, Call.Inbox)
            assertEquals(Reply.Inbox(FakeApp().inbox()), reply(4u))
        }

    @Test
    fun hostEventsReachTheClient() =
        runTest {
            val (host, events) = ServerHost.channel()
            val client = Client()
            val server = launch { serve(FakeApp(), ServeMode.CLIENT, events, client.streams) }
            host.openUrl("https://example.com/")
            val pushed = assertIs<Line.Notification>(client.next())
            assertEquals(ServerEvent.OpenUrl("https://example.com/"), pushed.event)
            client.toServer.close()
            server.join()
            assertNull(client.fromServer.tryReceive().getOrNull(), "nothing after the end")
        }

    private companion object {
        const val CRLF_ID: ULong = 7u
        const val LIMIT = 5L
    }
}
