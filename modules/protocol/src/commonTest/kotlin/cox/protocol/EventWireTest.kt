package cox.protocol

import cox.pluginapi.Advice
import cox.pluginapi.Answer
import cox.pluginapi.DecidePoint
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun encodeEvent(event: Event): String = CoxJson.encodeToString(Event.serializer(), event)

private fun decodeEvent(json: String): Event = CoxJson.decodeFromString(Event.serializer(), json)

class EventWireTest {
    @Test
    fun everyEventVariantRoundTripsThroughJson() {
        for (event in allEvents()) {
            assertEquals(event, decodeEvent(encodeEvent(event)), "round trip of $event")
        }
    }

    @Test
    fun theSamplesCoverEveryEventVariant() {
        val declared =
            Event
                .serializer()
                .descriptor
                .getElementDescriptor(1)
                .elementNames
                .toSet()
        val covered = allEvents().map { Json.parseToJsonElement(encodeEvent(it)).jsonObject.getValue("type") }
        assertEquals(declared, covered.map { it.jsonPrimitive.content }.toSet())
    }

    @Test
    fun everyEventTagIsSnakeCase() {
        for (event in allEvents()) {
            val tag =
                Json
                    .parseToJsonElement(encodeEvent(event))
                    .jsonObject
                    .getValue("type")
                    .jsonPrimitive.content
            assertTrue(tag.all { it in 'a'..'z' || it == '_' }, "tag $tag is not snake_case")
        }
    }

    @Test
    fun theTypeTagComesFirstLikeSerde() {
        val json = encodeEvent(Event.GrantRevoked("bash", "git push"))
        assertEquals("""{"type":"grant_revoked","tool":"bash","subject":"git push"}""", json)
    }

    @Test
    fun turnStartedWithoutSeqDefaultsToZero() {
        val turn = TurnId.new()
        val json = """{"type":"turn_started","turn":"$turn","job":"main","tier":"code","model":"m"}"""
        val event = assertIs<Event.TurnStarted>(decodeEvent(json))
        assertEquals(0, event.seq)
    }

    @Test
    fun titleSetWithoutByUserReadsAsGenerated() {
        val event = decodeEvent("""{"type":"title_set","title":"Fix the ledger"}""")
        assertEquals(Event.TitleSet("Fix the ledger", byUser = false), event)
    }

    @Test
    fun compactedWithoutReasonReadsAsPostTurn() {
        val json =
            """{"type":"compacted","summary":"$FIXED_ULID","dropped":[],"before_tokens":2,"after_tokens":1}"""
        assertEquals(CompactReason.POST_TURN, assertIs<Event.Compacted>(decodeEvent(json)).reason)
    }

    @Test
    fun aSkippedPathWithoutAReasonStillLoads() {
        val json =
            """{"type":"rewound","to_turn":1,"code":true,"conversation":false,"restored":[],"skipped":["big.bin"]}"""
        val event = assertIs<Event.Rewound>(decodeEvent(json))
        assertEquals("big.bin", event.skipped[0].path)
        assertIs<SkipReason.Failed>(event.skipped[0].reason)
        val now = SkippedFile("a.rs", SkipReason.OutsideRoots)
        assertEquals(
            now,
            CoxJson.decodeFromString(SkippedFile.serializer(), CoxJson.encodeToString(SkippedFile.serializer(), now)),
        )
    }

    @Test
    fun skipReasonUsesTheKindKey() {
        val json = CoxJson.encodeToString(SkippedFile.serializer(), SkippedFile("a.rs", SkipReason.Failed("io")))
        assertEquals("""{"path":"a.rs","reason":{"kind":"failed","error":"io"}}""", json)
    }

    @Test
    fun aToolResultFromAnOldRolloutLoadsWithoutStructured() {
        val old =
            """{"ok":true,"visible":"[ ] 1: a","archive":null,"bytes":8,"duration_ms":0,"diff":null}"""
        val result = CoxJson.decodeFromString(ToolResult.serializer(), old)
        assertNull(result.structured)
        assertEquals(ToolResult(ok = true, visible = "[ ] 1: a", bytes = 8, durationMs = 0), result)
    }

    /** The archive's rollout line: `Answer` is tagged `kind`, as on the plugin wire, whatever the event's own tag. */
    @Test
    fun anAdvisedEventIsWrittenAsTheArchiveWroteIt() {
        val line =
            """{"type":"advised","point":"route","plugin":"jev",""" +
                """"advice":{"answer":{"kind":"choice","order":[0]},"confidence":0.9,"note":null},"applied":true}"""
        val event = Event.Advised(DecidePoint.Route, "jev", Advice(Answer.Choice(listOf(0u)), 0.9), applied = true)

        assertEquals(line, encodeEvent(event))
        assertEquals(event, decodeEvent(line))
    }

    @Test
    fun anUnknownKeyIsIgnoredLikeSerde() {
        val event = decodeEvent("""{"type":"notice","level":"info","text":"x","extra":1}""")
        assertEquals(Event.Notice(Level.INFO, "x"), event)
    }
}

class EventOmissionTest {
    private fun obj(event: Event): JsonObject = Json.parseToJsonElement(encodeEvent(event)).jsonObject

    @Test
    fun noneWithSkipSerializingIsAbsent() {
        val call = Event.ToolCallRequested(allEvents().filterIsInstance<Event.ToolCallRequested>().single().call)
        assertFalse("segments" in obj(call).getValue("call").jsonObject)
        val question = obj(Event.QuestionAsked(CallId.new(), "q"))
        assertFalse("options" in question)
        assertFalse("source" in question)
    }

    @Test
    fun segmentsKeepOpaqueOnlyWhenTrue() {
        val plain = CoxJson.encodeToString(Segments.serializer(), Segments(listOf("ls")))
        assertEquals("""{"commands":["ls"]}""", plain)
        val opaque = CoxJson.encodeToString(Segments.serializer(), Segments(listOf("ls"), opaque = true))
        assertEquals("""{"commands":["ls"],"opaque":true}""", opaque)
    }

    @Test
    fun aNonDefaultOptionsListIsWritten() {
        val question = obj(Event.QuestionAsked(CallId.new(), "q", listOf("a")))
        assertEquals("a", question.getValue("options").toString().trim('[', ']', '"'))
    }

    @Test
    fun taskCompletedOmitsAbsentExitCodeAndArchive() {
        val json = encodeEvent(Event.TaskCompleted(TaskId.new(), ItemId.new(), 0.5))
        assertFalse("exit_code" in json)
        assertFalse("archive" in json)
        assertTrue("\"cost_usd\":0.5" in json)
    }

    @Test
    fun noneWithoutSkipSerializingIsNull() {
        assertEquals(
            JsonPrimitive(null as String?),
            obj(Event.StateChanged(PermissionMode.PLAN, null)).getValue("effort"),
        )
        val result = CoxJson.encodeToString(ToolResult.serializer(), ToolResult(true, "v", bytes = 1, durationMs = 2))
        assertEquals(
            """{"ok":true,"visible":"v","archive":null,"bytes":1,"duration_ms":2,"diff":null}""",
            result,
        )
    }

    @Test
    fun enumValuesUseTheirSerdeSpelling() {
        val compacted = obj(allEvents().filterIsInstance<Event.Compacted>().single())
        assertEquals("pre-call", compacted.getValue("reason").jsonPrimitive.contentOrNull)
        val policy = CoxJson.encodeToString(Why.serializer(), Why.Policy(ApprovalPolicy.ON_REQUEST))
        assertEquals("""{"type":"policy","policy":"on-request"}""", policy)
        val element: JsonElement = Json.parseToJsonElement(policy)
        assertEquals(
            "policy",
            element.jsonObject
                .getValue("type")
                .jsonPrimitive.content,
        )
    }
}
