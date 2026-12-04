package cox.pluginapi

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun parse(text: String): JsonElement = AbiJson.parseToJsonElement(text)

private fun <T> decode(
    serializer: KSerializer<T>,
    text: String,
): T = AbiJson.decodeFromString(serializer, text)

private fun <T> wire(
    serializer: KSerializer<T>,
    value: T,
): String = AbiJson.encodeToString(serializer, value)

private fun <T> roundTrip(
    serializer: KSerializer<T>,
    value: T,
) {
    val text = wire(serializer, value)
    assertEquals(value, decode(serializer, text), text)
}

private val empty = JsonObject(emptyMap())

class AbiTest {
    @Test
    fun commandOutHasNoSubmissionVariantAndEachKindIsTagged() {
        val all =
            listOf(
                CommandOut.Prompt("go"),
                CommandOut.Compact(null),
                CommandOut.Compact("tests"),
                CommandOut.TogglePanel,
                CommandOut.OpenOverlay,
                CommandOut.OpenInspector,
                CommandOut.Notice(NoticeLevel.Warn, "hi"),
                CommandOut.Nothing,
            )
        val kinds = mutableListOf<String>()
        for (out in all) {
            roundTrip(CommandOut.serializer(), out)
            kinds +=
                (
                    parse(
                        wire(CommandOut.serializer(), out),
                    ) as JsonObject
                ).getValue("kind").let { (it as JsonPrimitive).content }
        }
        assertEquals(
            listOf("prompt", "compact", "toggle_panel", "open_overlay", "open_inspector", "notice", "nothing"),
            kinds.distinct(),
        )
        // Submission variants a plugin must not reach.
        for (kind in listOf("user_turn", "submission", "set_permission_mode", "approve", "switch_model")) {
            val text = """{"kind":"$kind","mode":"bypass"}"""
            assertFailsWith<SerializationException>(kind) { decode(CommandOut.serializer(), text) }
        }
        // A plugin cannot raise a notice past `warn`.
        for (level in listOf("budget", "security")) {
            val text = """{"kind":"notice","level":"$level","text":"x"}"""
            assertFailsWith<SerializationException>(level) { decode(CommandOut.serializer(), text) }
        }
    }

    @Test
    fun theWireBytesAreTheArchives() {
        assertEquals("""{"kind":"compact","focus":null}""", wire(CommandOut.serializer(), CommandOut.Compact()))
        assertEquals(
            """{"kind":"notice","level":"warn","text":"hi"}""",
            wire(CommandOut.serializer(), CommandOut.Notice(NoticeLevel.Warn, "hi")),
        )
        assertEquals("""{"kind":"toggle_panel"}""", wire(CommandOut.serializer(), CommandOut.TogglePanel))
        assertEquals(""""desktop.inspector"""", wire(Slot.serializer(), Slot.DesktopInspector))
        assertEquals(""""status.left"""", wire(Slot.serializer(), Slot.StatusLeft))
        assertEquals("""{"kind":"noul","p_yes":0.5}""", wire(Answer.serializer(), Answer.Noul(0.5)))
        assertEquals(
            """{"kind":"too_large","limit":18446744073709551615}""",
            wire(AbiError.serializer(), AbiError.TooLarge(ULong.MAX_VALUE)),
        )
        assertEquals(
            """{"command":"go","title":"Go","symbol":"play"}""",
            wire(ActionDecl.serializer(), ActionDecl("go", "Go", "play")),
        )
        // Every optional field is written, as `null` when absent: a guest in any language sees one shape.
        assertEquals(
            """{"answer":{"kind":"score","value":1.0},"confidence":null,"note":null}""",
            wire(Advice.serializer(), Advice(Answer.Score(1.0))),
        )
        assertEquals(
            """{"redraw":false,"notices":[]}""",
            wire(Effects.serializer(), Effects()),
        )
    }

    @Test
    fun unknownFieldsAreIgnoredBothWays() {
        // Host to guest: a newer host adds fields an older guest ignores.
        val init =
            decode(
                InitIn.serializer(),
                """{"api":1,"plugin_id":"jev","config":{},"granted":{"kv":true},""" +
                    """"session":{"id":"s1","cwd":"/w","surface":"tui"},"added_in_1_1":true}""",
            )
        assertEquals("/w", init.session.cwd)
        val question = decode(Question.serializer(), """{"point":"risk","state":"rm -rf","budget_ms":200}""")
        assertTrue(question.options.isEmpty())

        // Guest to host: a newer guest adds fields an older host ignores, and may omit everything optional.
        val out = decode(InitOut.serializer(), """{"commands":[{"name":"glance","icon":"*"}],"widgets_v2":[]}""")
        assertEquals("glance", out.commands[0].name)
        assertTrue(decode(Effects.serializer(), """{"redraw":true,"sound":"ding"}""").redraw)
        val advice =
            decode(
                Advice.serializer(),
                """{"answer":{"kind":"noul","p_yes":0.9,"probabilities":[0.1,0.9]},"latency_ms":12}""",
            )
        assertEquals(Answer.Noul(0.9), advice.answer)
        assertEquals(
            CommandOut.Prompt("go"),
            decode(CommandOut.serializer(), """{"kind":"prompt","text":"go","extra":1}"""),
        )
        assertEquals(AbiError.Budget, decode(AbiError.serializer(), """{"kind":"budget","remaining_usd":0}"""))

        // The surface parts follow the same rule.
        val desktop =
            decode(
                InitIn.serializer(),
                """{"api":1,"plugin_id":"jev","config":{},"granted":{},"session":{"id":"s1","cwd":"/w"},""" +
                    """"surface":"desktop","added":1}""",
            )
        assertEquals(Surface.Desktop, desktop.surface)
        val parts =
            decode(
                InitOut.serializer(),
                """{"desktop":{"inspector":{"title":"Glance","symbol":"eye","badge":3},""" +
                    """"toolbar":[{"command":"go","title":"Go","symbol":"play","hint":"x"}],"sidebar":[]}}""",
            )
        assertEquals("Glance", parts.desktop.inspector?.title)
        assertEquals("go", parts.desktop.toolbar[0].command)
        val notice =
            decode(
                DesktopNotice.serializer(),
                """{"level":"warn","title":"t","sound":"ding",""" +
                    """"actions":[{"label":"Open","command":"go","style":"primary"}]}""",
            )
        assertEquals(1, notice.actions.size)
        assertTrue(notice.body.isEmpty())
        assertEquals(
            AbiError.NotOnThisSurface(Surface.Acp),
            decode(AbiError.serializer(), """{"kind":"not_on_this_surface","surface":"acp","x":1}"""),
        )
    }

    @Test
    fun aMissingRequiredFieldIsRefused() {
        assertFailsWith<SerializationException> {
            decode(InitIn.serializer(), """{"api":1,"plugin_id":"j","granted":{},"session":{"id":"s","cwd":"/"}}""")
        }
        assertFailsWith<SerializationException> { decode(ToolCallIn.serializer(), """{"name":"t"}""") }
        assertFailsWith<SerializationException> {
            decode(
                RenderIn.serializer(),
                """{"slot":"panel","width":-1,"height":2}""",
            )
        }
        assertFailsWith<SerializationException> {
            decode(RenderIn.serializer(), """{"slot":"panel","width":70000,"height":2}""")
        }
    }

    @Test
    fun modelCallKeepsTheTierWireAndAddsOwnProvider() {
        val tier = """{"tier":"cheap","request":{}}"""
        val call = decode(ModelCall.serializer(), tier)
        assertEquals(CallTarget.Tier(ModelTier.Cheap), call.target)
        assertEquals(tier, wire(ModelCall.serializer(), call))
        val own =
            decode(ModelCall.serializer(), """{"own_provider":{"name":"typesafe","model":"jev-1"},"request":{}}""")
        roundTrip(ModelCall.serializer(), own)
        assertEquals(CallTarget.Own(OwnProvider("typesafe", "jev-1")), own.target)
        assertFailsWith<SerializationException> { decode(ModelCall.serializer(), """{"request":{}}""") }
        assertFailsWith<SerializationException> { decode(ModelCall.serializer(), """{"tier":"think","request":{}}""") }
        assertFailsWith<SerializationException> { decode(ModelCall.serializer(), """{"tier":"cheap"}""") }
    }

    @Test
    fun decideOutReadsAnOlderGuestsBareAdvice() {
        assertEquals(DecideOut.Reply(null), decode(DecideOut.serializer(), "null"))
        val advice = decode(DecideOut.serializer(), """{"answer":{"kind":"noul","p_yes":0.5}}""")
        assertIs<DecideOut.Reply>(advice)
        assertEquals(Answer.Noul(0.5), advice.advice?.answer)
        val call = decode(DecideOut.serializer(), """{"call":{"own_provider":{"name":"p","model":"m"},"request":{}}}""")
        assertIs<DecideOut.Call>(call)
        roundTrip(DecideOut.serializer(), call)
        roundTrip(DecideOut.serializer(), advice)
        assertEquals("null", wire(DecideOut.serializer(), DecideOut.Reply(null)))
        assertFailsWith<SerializationException> { decode(DecideOut.serializer(), """{"nonsense":1}""") }
        roundTrip(
            DecideResume.serializer(),
            DecideResume(
                Question(DecidePoint.Risk, empty),
                listOf(buildJsonObject { put("type", "text_delta") }),
            ),
        )
    }

    @Test
    fun aQuestionFitsOneFlatAnswerPerItem() {
        fun item(text: String) = QuestionItem(JsonPrimitive(text))

        fun score(value: Double): Answer = Answer.Score(value)

        fun items(vararg answers: Answer): Answer = Answer.Items(answers.toList())
        val batch = Question(DecidePoint.Risk, empty, items = listOf(item("a"), item("b")))
        assertTrue(batch.fits(items(score(1.0), score(2.0))))
        assertTrue(!batch.fits(items(score(1.0))))
        assertTrue(!batch.fits(score(1.0)))
        assertTrue(!batch.fits(items(score(1.0), items(score(2.0)))))
        val single = batch.copy(items = emptyList())
        assertTrue(single.fits(score(1.0)))
        assertTrue(!single.fits(items()))
        // A question from a host older than `items` reads as a single one.
        assertTrue(decode(Question.serializer(), """{"point":"risk","state":{}}""").items.isEmpty())
    }

    @Test
    fun initInWithoutASurfaceReadsAsNone() {
        val init =
            decode(
                InitIn.serializer(),
                """{"api":1,"plugin_id":"jev","config":{},"granted":{},"session":{"id":"s1","cwd":"/w"}}""",
            )
        assertNull(init.surface)
    }

    @Test
    fun surfaceRoundTripsAndUsesLowercaseNames() {
        for ((surface, name) in listOf(
            Surface.Terminal to "terminal",
            Surface.Desktop to "desktop",
            Surface.Headless to "headless",
            Surface.Acp to "acp",
        )) {
            roundTrip(Surface.serializer(), surface)
            assertEquals("\"$name\"", wire(Surface.serializer(), surface))
            assertEquals(name, surface.wireName)
        }
        assertFailsWith<SerializationException> { decode(Surface.serializer(), "\"tui\"") }
    }

    @Test
    fun desktopPayloadsRoundTrip() {
        val action = ActionDecl("go", "Go", "play.fill")
        roundTrip(
            InitOut.serializer(),
            InitOut(
                desktop =
                    DesktopOut(
                        inspector = TabDecl("Glance", "eye"),
                        toolbar = listOf(action),
                        palette = listOf(action),
                        canvas = CanvasDecl("Weft", "rectangle.on.rectangle", "data-weft-path"),
                    ),
            ),
        )
        roundTrip(CanvasIn.serializer(), CanvasIn(900u, 700u))
        roundTrip(CanvasOut.serializer(), CanvasOut(listOf(Frame("home", "home", 390u, "x".repeat(10)))))
        roundTrip(CanvasSelect.serializer(), CanvasSelect("home", "screen#home/button#save"))
        roundTrip(CanvasAttach.serializer(), CanvasAttach("home: button#save", "<button id=\"save\">"))
        roundTrip(
            DesktopNotice.serializer(),
            DesktopNotice(NoticeLevel.Info, "Done", "all green", listOf(NoticeAction("Open", "go"))),
        )
        roundTrip(AbiError.serializer(), AbiError.NotOnThisSurface(Surface.Terminal))
        roundTrip(RenderIn.serializer(), RenderIn(Slot.DesktopInspector, 40u, 12u))
    }

    @Test
    fun everyAbiErrorReadsAsTheArchiveSaid() {
        assertEquals("not available on the terminal surface", AbiError.NotOnThisSurface(Surface.Terminal).display)
        assertEquals("not allowed in this context", AbiError.NotInThisContext.display)
        assertEquals("capability kv is not granted", AbiError.NotGranted("kv").display)
        assertEquals("denied: no", AbiError.Denied("no").display)
        assertEquals("budget exhausted", AbiError.Budget.display)
        assertEquals("over the limit of 9 bytes", AbiError.TooLarge(9u).display)
        assertEquals("timed out", AbiError.Timeout.display)
        assertEquals("transient failure: 529", AbiError.Transient("529").display)
        assertEquals("boom", AbiError.Failed("boom").display)
    }

    @Test
    fun providerCallLeavesAnAbsentBaseUrlOutOfTheJson() {
        val request = buildJsonObject { put("model", "m") }
        val older = ProviderCall(request, "jev-1")
        assertEquals("""{"request":{"model":"m"},"model":"jev-1"}""", wire(ProviderCall.serializer(), older))
        roundTrip(ProviderCall.serializer(), older)
        val bound = older.copy(baseUrl = "https://api.example.com")
        assertEquals(
            """{"request":{"model":"m"},"model":"jev-1","base_url":"https://api.example.com"}""",
            wire(ProviderCall.serializer(), bound),
        )
        roundTrip(ProviderCall.serializer(), bound)
        // An explicit null from some other writer reads as absent too.
        assertNull(decode(ProviderCall.serializer(), """{"request":{},"model":"m","base_url":null}""").baseUrl)
    }

    @Test
    fun httpHeadersAreWrittenInKeyOrderAndDefaultWhenAbsent() {
        val req = HttpReq("POST", "https://api.github.com/x", mapOf("b" to "2", "a" to "1"), "{}")
        assertEquals(
            """{"method":"POST","url":"https://api.github.com/x","headers":{"a":"1","b":"2"},"body":"{}"}""",
            wire(HttpReq.serializer(), req),
        )
        val resp = decode(HttpResp.serializer(), """{"status":200}""")
        assertEquals(HttpResp(200u, emptyMap(), ""), resp)
        assertEquals("""{"status":200,"headers":{},"body":""}""", wire(HttpResp.serializer(), resp))
        assertNull(decode(HttpReq.serializer(), """{"method":"GET","url":"u"}""").body)
    }

    @Test
    fun theOpaqueProtocolValuesCarryAnyJson() {
        val batch = EventBatch(7u, 2u, listOf(buildJsonObject { put("type", "usage") }, JsonNull))
        assertEquals(
            """{"first_seq":7,"dropped":2,"events":[{"type":"usage"},null]}""",
            wire(EventBatch.serializer(), batch),
        )
        roundTrip(EventBatch.serializer(), batch)
        val item = decode(RenderItemIn.serializer(), """{"target":"tool:x","result":null,"width":80}""")
        assertNull(item.call)
        assertEquals(JsonNull, item.result)
        roundTrip(HookCall.serializer(), HookCall(JsonPrimitive("PreToolUse"), empty))
        roundTrip(CommandIn.serializer(), CommandIn("go"))
    }
}
