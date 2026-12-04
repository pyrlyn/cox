package cox.acp

import cox.protocol.CoxJson
import cox.protocol.Event
import cox.protocol.Level
import cox.protocol.Risk
import cox.protocol.StopReason
import cox.protocol.TurnId
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val FIXTURE = "acp_updates.jsonl"
private const val SNAPSHOT = "cox_acp__client_events__tests__acp_updates_fold_into_events_snapshot.snap"
private const val STEP_MS = 100L
private const val END_MS = 10_000L
private const val EDIT_MS = 250L
private const val CANCEL_MS = 40L
private const val INSTA_HEADER_RULES = 2

// The keys whose string values are fresh ids each run; the snapshot names them by order of first sight.
private val ID_KEYS = setOf("item", "id", "call_id", "turn")

/** The recorded turn, one update every [STEP_MS], ended normally. */
private fun foldFixture(): List<Event> {
    val fold = UpdateFold("Claude Agent", TurnId.new())
    val lines =
        AcpFixtures.files
            .getValue(FIXTURE)
            .lines()
            .filter { it.isNotBlank() }
    val events =
        lines.flatMapIndexed {
            i,
            line,
            ->
            fold.update(CoxJson.parseToJsonElement(line).jsonObject, STEP_MS * i)
        }
    return events + fold.stop("end_turn", END_MS)
}

/** Events as stable text, one compact JSON object per line. */
private fun render(events: List<Event>): String {
    val ids = HashMap<String, Int>()
    return events.joinToString(
        "",
    ) { relabel(CoxJson.encodeToJsonElement(Event.serializer(), it), ids).toString() + "\n" }
}

private fun relabel(
    value: JsonElement,
    ids: MutableMap<String, Int>,
): JsonElement =
    when (value) {
        is JsonObject -> {
            JsonObject(
                value.mapValues { (key, child) ->
                    if (key in ID_KEYS && child is JsonPrimitive && child.isString) {
                        JsonPrimitive("#${ids.getOrPut(child.content) { ids.size + 1 }}")
                    } else {
                        relabel(child, ids)
                    }
                },
            )
        }

        is JsonArray -> {
            JsonArray(value.map { relabel(it, ids) })
        }

        else -> {
            value
        }
    }

/** The snapshot's body: what follows insta's front matter. */
private fun snapshotBody(): String {
    val lines = AcpSnapshots.files.getValue(SNAPSHOT).lines()
    val rules = lines.withIndex().filter { it.value == "---" }.map { it.index }
    return lines.drop(rules[INSTA_HEADER_RULES - 1] + 1).joinToString("\n").trim()
}

class UpdateFoldTest {
    /** The fixture turn (thought, message, calls with output and a diff, a plan, a title, usage, commands). */
    @Test
    fun acpUpdatesFoldIntoEventsSnapshot() {
        assertEquals(snapshotBody(), render(foldFixture()).trim())
    }

    /** A kind the schema does not know, and a non-text part, are each one `Notice(Info)`; the fold goes on. */
    @Test
    fun acpUnknownUpdateIsANotice() {
        val fold = UpdateFold("Codex", TurnId.new())
        val unknown =
            fold.update(
                buildJsonObject {
                    put(Updates.KIND, "brand_new_kind")
                    put("x", 1)
                },
                0,
            )
        val notice = assertIs<Event.Notice>(unknown.single())
        assertEquals(Level.INFO, notice.level)
        assertTrue("Codex" in notice.text && "brand_new_kind" in notice.text, notice.text)
        val image = fold.update(chunk(textOrImage = null), 0)
        assertEquals(Level.INFO, assertIs<Event.Notice>(image.single()).level)
        val text = fold.update(chunk("still here"), 0)
        assertEquals(listOf(Event.ItemStarted::class, Event.TextDelta::class), text.map { it::class })
    }

    /** A `tool_call_update` carrying a diff finishes the call with it as a unified diff. */
    @Test
    fun acpToolCallUpdateCarriesItsDiff() {
        val fold = UpdateFold("Gemini CLI", TurnId.new())
        val start = call("t1", "Edit src/lib.rs", "edit")
        val done =
            buildJsonObject {
                put(Updates.KIND, Updates.TOOL_CALL_UPDATE)
                put("toolCallId", "t1")
                put("status", ToolStatus.COMPLETED)
                putJsonArray("content") {
                    add(
                        buildJsonObject {
                            put("type", "diff")
                            put("path", "/w/src/lib.rs")
                            put("oldText", "fn a() {}\n")
                            put("newText", "fn a() {}\nfn b() {}\n")
                        },
                    )
                }
            }
        val events = fold.update(start, 0) + fold.update(done, EDIT_MS)
        val result = assertNotNull(events.filterIsInstance<Event.ToolCallDone>().firstOrNull()).result
        assertTrue(result.ok)
        assertEquals(EDIT_MS, result.durationMs)
        val diff = assertNotNull(result.diff)
        assertEquals("/w/src/lib.rs", diff.path)
        assertTrue("+fn b() {}" in diff.unified, diff.unified)
        assertIs<Event.ItemDone>(events.last())
        val requested = events.filterIsInstance<Event.ToolCallRequested>().single().call
        assertEquals("Edit src/lib.rs" to Risk.WRITE, requested.name to requested.risk)
    }

    /** Escape sequences the agent writes never reach an event. */
    @Test
    fun acpUpdateTextIsSanitized() {
        val fold = UpdateFold("Cursor", TurnId.new())
        val delta = assertIs<Event.TextDelta>(fold.update(chunk("hi\u001b[2J there"), 0).last())
        assertFalse('\u001b' in delta.text, delta.text)
    }

    /** A cancelled prompt ends as `Interrupted`, and a call still running closes as failed, so nothing spins on. */
    @Test
    fun acpCancelClosesOpenCalls() {
        val fold = UpdateFold("Codex", TurnId.new())
        val events = fold.update(call("t9", "cargo test", "execute"), 0) + fold.stop("cancelled", CANCEL_MS)
        assertTrue(events.filterIsInstance<Event.ToolCallDone>().any { !it.result.ok })
        assertEquals(StopReason.Interrupted, assertIs<Event.TurnDone>(events.last()).stop)
    }
}

/** An `agent_message_chunk` of [textOrImage], or of an image when it is `null`. */
private fun chunk(textOrImage: String?): JsonObject =
    buildJsonObject {
        put(Updates.KIND, Updates.AGENT_MESSAGE)
        putJsonObject("content") {
            if (textOrImage != null) {
                put("type", "text")
                put("text", textOrImage)
            } else {
                put("type", "image")
                put("data", "AA==")
                put("mimeType", "image/png")
            }
        }
    }

private fun call(
    id: String,
    title: String,
    kind: String,
): JsonObject =
    buildJsonObject {
        put(Updates.KIND, Updates.TOOL_CALL)
        put("toolCallId", id)
        put("title", title)
        put("kind", kind)
        put("status", ToolStatus.IN_PROGRESS)
    }
