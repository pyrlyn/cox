package cox.app

import cox.protocol.CoxJson
import cox.protocol.SessionId
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The exact text serde wrote, which the archive's clients and the supervisor's own reader parse. */
class WireShapesTest {
    private val id = SessionId.new()

    /** Each kind of variant: unit, struct and newtype, with the tag and content keys of its enum. */
    @Test
    fun linesAreSerdesText() {
        val shapes =
            listOf(
                requestLine(Call.Hello) to """{"type":"request","v":1,"id":7,"call":{"method":"hello"}}""",
                requestLine(Call.Open("/w", null, "dark")) to
                    """{"type":"request","v":1,"id":7,"call":{"method":"open","params":""" +
                    """{"cwd":"/w","resume":null,"theme":"dark"}}}""",
                requestLine(Call.ShowCanvas(id, "weft", WIDTH, HEIGHT)) to
                    """{"type":"request","v":1,"id":7,"call":{"method":"show_canvas","params":""" +
                    """{"session":"$id","plugin":"weft","width_pt":800,"height_pt":600}}}""",
                Line.Response(WIRE_VERSION, 1u, Outcome.Ok(Reply.Opened(id, emptyList(), emptyList()))) to
                    """{"type":"response","v":1,"id":1,"outcome":{"status":"ok","value":{"kind":"opened","value":""" +
                    """{"session":"$id","blocks":[],"warnings":[]}}}}""",
                replyLine(Reply.Closed) to
                    """{"type":"response","v":1,"id":7,"outcome":{"status":"ok","value":{"kind":"closed"}}}""",
                replyLine(Reply.Hello(testHost)) to
                    """{"type":"response","v":1,"id":7,"outcome":{"status":"ok","value":{"kind":"hello","value":""" +
                    """{"wire":1,"cox":"0.1.2","os":"linux","arch":"aarch64","sandbox":"bwrap"}}}}""",
                Line.Response(WIRE_VERSION, REQUEST_ID, Outcome.Err("locked")) to
                    """{"type":"response","v":1,"id":7,"outcome":{"status":"err","value":"locked"}}""",
                eventLine(ServerEvent.Badge(BADGE)) to
                    """{"type":"notification","v":1,"event":{"event":"badge","data":{"badge":2}}}""",
            )
        for ((line, text) in shapes) assertEquals(text + "\n", encode(line))
    }

    @Test
    fun workspaceRowsAreSerdesText() {
        val project = Project("/work/cox", "cox", 2, COST, "2026-10-17T00:00:00Z")
        assertEquals(
            """{"type":"response","v":1,"id":7,"outcome":{"status":"ok","value":{"kind":"projects","value":""" +
                """[{"root":"/work/cox","name":"cox","sessions":2,"cost_usd":0.5,""" +
                """"updated_at":"2026-10-17T00:00:00Z"}]}}}""",
            encode(replyLine(Reply.Projects(listOf(project)))).trimEnd(),
        )
        // serde fills a missing `Option` with `None`, so an older server's line without `agent` still reads.
        val entry =
            """{"info":{"id":"x","title":null,"cwd":"/w","created_at":"a","updated_at":"b",""" +
                """"turns":0,"cost_usd":0.0}}"""
        val read = CoxJson.decodeFromString(SessionEntry.serializer(), entry)
        assertNull(read.agent)
        val written = CoxJson.encodeToJsonElement(SessionEntry.serializer(), read) as JsonObject
        assertEquals(JsonNull, written["held_by"])
    }

    private companion object {
        const val WIDTH: UInt = 800u
        const val HEIGHT: UInt = 600u
        const val BADGE: UInt = 2u
        const val COST = 0.5
    }
}
