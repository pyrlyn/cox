package cox.app

import cox.protocol.ArchiveId
import cox.protocol.SessionId
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The wire's tests in the archive's `wire.rs`. */
class WireTest {
    private val id = SessionId.new()

    private fun everyRequest(): List<Line> =
        listOf(
            Call.Hello,
            Call.Projects(LIMIT),
            Call.Sessions("/work/cox", LIMIT),
            Call.Search("retry", LIMIT),
            Call.Open("/work/cox", id, "base16-ocean.dark"),
            Call.Send(id, JsonPrimitive("interrupt")),
            Call.Snapshot(id),
            Call.Expand(id, ArchiveId.new()),
            Call.Complete(id, "/co", COMPLETIONS),
            Call.Changes(id),
            Call.Plan(id),
            Call.PluginAction(id, "plugin:clock:snooze"),
            Call.Canvases(id),
            Call.ShowCanvas(id, "weft", WIDTH, HEIGHT),
            Call.HideCanvas(id, "weft"),
            Call.CanvasSelect(id, "weft", "home", "screen#home/hero"),
            Call.Close(id),
            Call.Attach(id),
            Call.End(id),
            Call.Inbox,
        ).map(::requestLine)

    private fun everyAnswer(): List<Line> =
        listOf(
            Reply.Hello(testHost),
            Reply.Hello(HostInfo(WIRE_VERSION, "0.1.2", "windows", "x86_64", null)),
            Reply.Projects(listOf(Project("/work/cox", "cox", 2, COST, "2026-10-17T00:00:00Z"))),
            Reply.Sessions(emptyList()),
            Reply.Search(emptyList()),
            Reply.Opened(id, emptyList(), listOf("line one\nline two")),
            Reply.Sent(null),
            Reply.Sent(id),
            Reply.Snapshot(emptyList()),
            Reply.Expand("out\n"),
            Reply.Complete(listOf(JsonObject(mapOf("insert" to JsonPrimitive("/compact"))))),
            Reply.Changes(JsonObject(emptyMap())),
            Reply.Plan(emptyList()),
            Reply.Acted(true),
            Reply.Canvases(emptyList()),
            Reply.Shown,
            Reply.CanvasAttach(JsonObject(mapOf("name" to JsonPrimitive("hero")))),
            Reply.CanvasAttach(null),
            Reply.Closed,
            Reply.Inbox(emptyList()),
        ).map(::replyLine) + Line.Response(WIRE_VERSION, REQUEST_ID + 1u, Outcome.Err("session is not open here"))

    private fun everyEvent(): List<Line> =
        listOf(
            ServerEvent.Patches(id, listOf(JsonObject(mapOf("reset" to JsonArray(emptyList()))))),
            ServerEvent.Ended(id),
            ServerEvent.Inbox(JsonObject(emptyMap()), BADGE),
            ServerEvent.Badge(BADGE),
            ServerEvent.OpenUrl("https://example.com/login"),
            ServerEvent.PluginNotice(JsonObject(mapOf("title" to JsonPrimitive("Break")))),
            ServerEvent.PluginCanvas(id, JsonObject(mapOf("html" to JsonPrimitive("<p>\"two\"\nlines</p>")))),
        ).map(::eventLine)

    @Test
    fun wireRoundTripsEveryMessage() {
        for (line in everyRequest() + everyAnswer() + everyEvent()) {
            val text = encode(line)
            assertEquals(1, text.count { it == '\n' }, "one line: $text")
            assertTrue(text.endsWith("\n"))
            assertEquals(line, decode(text))
        }
    }

    @Test
    fun wireRefusesAnotherVersion() {
        val text = encode(requestLine(Call.Projects(1))).replace("\"v\":1", "\"v\":2")
        val refused = assertFailsWith<WireException> { decode(text) }
        assertEquals("protocol version 2, expected 1", refused.message)
    }

    @Test
    fun aLineThatIsNotProtocolIsRefused() {
        for (text in listOf("not json", "{}", """{"type":"request","v":1,"id":1,"call":{"method":"fly"}}""")) {
            val refused = assertFailsWith<WireException>(text) { decode(text) }
            assertTrue(refused.message.orEmpty().startsWith("not a protocol line: "), refused.message)
        }
    }

    /** Every tag a line can carry: no message may be named after a secret. */
    @Test
    fun wireHasNoSecretMessage() {
        assertTrue("projects" in wireTags, "$wireTags")
        for (tag in wireTags.map(String::lowercase)) {
            for (word in listOf("secret", "keyring", "password", "api_key", "credential", "token")) {
                assertFalse(word in tag, "a `$tag` message would carry a secret")
            }
        }
    }

    private companion object {
        const val LIMIT = 20L
        const val COMPLETIONS: UInt = 8u
        const val WIDTH: UInt = 800u
        const val HEIGHT: UInt = 600u
        const val BADGE: UInt = 2u
        const val COST = 0.5
    }
}
