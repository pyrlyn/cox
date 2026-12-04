package cox.serve

import cox.protocol.SessionId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The worker's tests in the archive's `worker.rs`. */
class WorkerTest {
    private val s1 = SessionId("01J00000000000000000000001")

    @Test
    fun openAndEndLinesMatchTheWire() {
        val open = Json.parseToJsonElement(openLine("/w", s1, "dark")).jsonObject
        assertEquals("request", open.getValue("type").jsonPrimitive.content)
        val call = open.getValue("call").jsonObject
        assertEquals("open", call.getValue("method").jsonPrimitive.content)
        assertEquals(
            s1.value,
            call
                .getValue("params")
                .jsonObject
                .getValue("resume")
                .jsonPrimitive.content,
        )
        val end = Json.parseToJsonElement(endLine(s1)).jsonObject
        val expected =
            JsonObject(
                mapOf(
                    "method" to JsonPrimitive("end"),
                    "params" to JsonObject(mapOf("session" to JsonPrimitive(s1.value))),
                ),
            )
        assertEquals(expected, end.getValue("call"))
    }

    @Test
    fun onlyTheReplyToTheSupervisorCounts() {
        val ok =
            """{"type":"response","v":1,"id":1,"outcome":{"status":"ok","value":{"kind":"opened",""" +
                """"value":{"session":"$s1","blocks":[],"warnings":[]}}}}"""
        assertEquals(Opened.Session(s1), opened(ok))
        val err = """{"type":"response","v":1,"id":1,"outcome":{"status":"err","value":"locked"}}"""
        assertEquals(Opened.Refused("locked"), opened(err))
        assertNull(opened(ok.replace("\"id\":1", "\"id\":7")))
        assertNull(opened("not json"))
    }
}
