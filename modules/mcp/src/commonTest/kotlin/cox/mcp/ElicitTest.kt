package cox.mcp

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

private fun one(schema: String): Field = fields(json(schema)).single()

private fun value(text: String): Parsed = Parsed.Value(Json.parseToJsonElement(text))

/** Ported from the archive's `elicit.rs` unit tests. */
class ElicitTest {
    @Test
    fun fieldsKeepWireOrderAndMapEveryVariant() {
        val fields =
            fields(
                json(
                    """{"type":"object","properties":{
                    "name":{"type":"string","title":"Name","minLength":1},
                    "ratio":{"type":"number"},
                    "age":{"type":"integer","minimum":0,"maximum":150},
                    "ok":{"type":"boolean","default":true},
                    "size":{"type":"string","enum":["s","m"]},
                    "color":{"type":"string","oneOf":[{"const":"r","title":"Red"}]},
                    "tags":{"type":"array","items":{"type":"string","enum":["a","b"]}},
                    "pets":{"type":"array","items":{"anyOf":[{"const":"c","title":"Cat"}]}},
                    "old":{"type":"string","enum":["x"],"enumNames":["Ex"]}
                },"required":["name"]}""",
                ),
            )
        assertEquals(
            listOf("name", "ratio", "age", "ok", "size", "color", "tags", "pets", "old"),
            fields.map { it.key },
        )
        assertEquals("Name", fields[0].label)
        assertTrue(fields[0].required && !fields[1].required)
        assertEquals(false, (fields[1].kind as Kind.Number).integer)
        val age = fields[2].kind as Kind.Number
        assertTrue(age.integer && age.min != null)
        assertEquals(JsonPrimitive(true), fields[3].default)
        assertEquals(Kind.One(listOf(Option(JsonPrimitive("s"), "s"), Option(JsonPrimitive("m"), "m"))), fields[4].kind)
        assertEquals(Kind.One(listOf(Option(JsonPrimitive("r"), "Red"))), fields[5].kind)
        assertEquals(2, (fields[6].kind as Kind.Many).options.size)
        assertEquals("Cat", (fields[7].kind as Kind.Many).options[0].label)
        assertEquals(Kind.One(listOf(Option(JsonPrimitive("x"), "Ex"))), fields[8].kind)
    }

    @Test
    fun titledEnumAnswersItsConst() {
        val f =
            one(
                """{"type":"object","properties":{"color":{"type":"string",
                "oneOf":[{"const":"r","title":"Red"},{"const":"g","title":"Green"}]}}}""",
            )
        assertEquals(listOf("Red", "Green"), prompt("Pick", f).options)
        assertEquals(value("\"g\""), parse(f, "Green"))
        assertEquals(value("\"g\""), parse(f, "green"))
        assertIs<Parsed.Rejected>(parse(f, "Blue"))
    }

    @Test
    fun untitledAndLegacyEnumsAnswerTheirValues() {
        val untitled = one("""{"type":"object","properties":{"s":{"type":"string","enum":["a","b"]}}}""")
        assertEquals(value("\"b\""), parse(untitled, "b"))
        val legacy =
            one("""{"type":"object","properties":{"s":{"type":"string","enum":["x","y"],"enumNames":["Ex","Why"]}}}""")
        assertEquals(value("\"y\""), parse(legacy, "Why"))
    }

    @Test
    fun requiredEmptyAnswerIsRejected() {
        val f = one("""{"type":"object","properties":{"n":{"type":"string"}},"required":["n"]}""")
        assertEquals(Parsed.Rejected("n is required"), parse(f, "  "))
    }

    @Test
    fun integerOutOfRangeIsRejected() {
        val f = one("""{"type":"object","properties":{"age":{"type":"integer","minimum":0,"maximum":150}}}""")
        assertEquals(Parsed.Rejected("at most 150"), parse(f, "151"))
        assertEquals(Parsed.Rejected("at least 0"), parse(f, "-1"))
        assertIs<Parsed.Rejected>(parse(f, "1.5"))
        assertEquals(value("42"), parse(f, "42"))
    }

    @Test
    fun numberAcceptsAFraction() {
        val f = one("""{"type":"object","properties":{"r":{"type":"number","maximum":1}}}""")
        assertEquals(value("0.5"), parse(f, "0.5"))
        assertIs<Parsed.Rejected>(parse(f, "1.5"))
    }

    @Test
    fun boolTakesYesAndNo() {
        val f = one("""{"type":"object","properties":{"ok":{"type":"boolean"}}}""")
        assertEquals(listOf("yes", "no"), prompt("Sure", f).options)
        assertEquals(value("true"), parse(f, "yes"))
        assertEquals(value("false"), parse(f, "No"))
        assertIs<Parsed.Rejected>(parse(f, "maybe"))
    }

    @Test
    fun optionalEmptyAnswerIsOmitted() {
        val f = one("""{"type":"object","properties":{"note":{"type":"string"}}}""")
        assertEquals(Parsed.Value(null), parse(f, ""))
        assertTrue("optional" in prompt("Say", f).text)
    }

    @Test
    fun defaultIsUsedOnEnter() {
        val f =
            one(
                """{"type":"object","properties":{"c":{"type":"string",
                "oneOf":[{"const":"r","title":"Red"}],"default":"r"}},"required":["c"]}""",
            )
        assertEquals(value("\"r\""), parse(f, ""))
        assertTrue("(default: Red, Enter keeps it)" in prompt("Pick", f).text)
    }

    @Test
    fun manySelectSplitsOnCommas() {
        val f =
            one(
                """{"type":"object","properties":{"t":{"type":"array","maxItems":2,
                "items":{"anyOf":[{"const":"a","title":"A"},{"const":"b","title":"B"},{"const":"c","title":"C"}]}}}}""",
            )
        assertEquals(value("""["a","b"]"""), parse(f, "A, b ,A"))
        assertEquals(Parsed.Rejected("pick at most 2"), parse(f, "A,B,C"))
        val untitled =
            one("""{"type":"object","properties":{"t":{"type":"array","items":{"type":"string","enum":["x","y"]}}}}""")
        assertEquals(value("""["y","x"]"""), parse(untitled, "y,x"))
    }

    @Test
    fun stringFormatsAndLengthsAreChecked() {
        fun field(format: String) = one("""{"type":"object","properties":{"s":{"type":"string","format":"$format"}}}""")
        val email = field("email")
        assertIs<Parsed.Value>(parse(email, "a@example.com"))
        assertIs<Parsed.Rejected>(parse(email, "a@b"))
        val uri = field("uri")
        assertIs<Parsed.Value>(parse(uri, "https://example.com"))
        assertIs<Parsed.Rejected>(parse(uri, "example.com"))
        val date = field("date")
        assertIs<Parsed.Value>(parse(date, "2026-09-28"))
        assertIs<Parsed.Rejected>(parse(date, "2026-13-01"))
        val dateTime = field("date-time")
        assertIs<Parsed.Value>(parse(dateTime, "2026-09-28T14:30:00Z"))
        assertIs<Parsed.Value>(parse(dateTime, "2026-09-28T14:30:00.5+02:00"))
        assertIs<Parsed.Rejected>(parse(dateTime, "2026-09-28 14:30"))
        val short = one("""{"type":"object","properties":{"s":{"type":"string","maxLength":3}}}""")
        assertEquals(Parsed.Rejected("at most 3 characters"), parse(short, "abcd"))
    }

    @Test
    fun reviewOffersSendEditDecline() {
        val answers = json("""{"name":"Ada","tags":["a","b"]}""")
        val asked = review("Sign up", answers)
        assertEquals("Sign up — send name, tags?", asked.text)
        assertFalse("Ada" in asked.text)
        assertEquals(listOf("send", "edit", "decline"), asked.options)
    }

    @Test
    fun urlPromptShowsTheNormalizedUrlAndItsHost() {
        val asked = urlPrompt("Link your account", "HTTPS://Example.COM/a?x=1", windows = false)
        assertEquals("https://example.com/a?x=1", asked.target)
        assertEquals("Link your account · open https://example.com/a?x=1 · host: example.com", asked.question.text)
        assertEquals(listOf("open", "decline"), asked.question.options)
        val plain = urlPrompt("m", "http://example.com/", windows = false).question.text
        assertTrue(plain.endsWith(" · warning: not https"), plain)
    }

    @Test
    fun punycodeHostIsFlagged() {
        val puny = urlPrompt("m", "https://xn--pple-43d.com/", windows = false).question.text
        assertTrue("warning: punycode host" in puny, puny)
        // A Cyrillic "а" normalizes to punycode, so a homograph shows as one.
        val cyrillic = urlPrompt("m", "https://аpple.com/", windows = false)
        assertTrue(cyrillic.target.startsWith("https://xn--"), cyrillic.target)
        assertEquals("https://xn--pple-43d.com/", cyrillic.target)
        assertTrue("warning: punycode host" in cyrillic.question.text, cyrillic.question.text)
        val ascii = urlPrompt("m", "https://apple.com/", windows = false).question.text
        assertFalse("warning" in ascii, ascii)
    }

    @Test
    fun nonWebUrlsAreDeclined() {
        for (url in listOf(
            "file:///etc/passwd",
            "javascript:alert(1)",
            "data:text/html,hi",
            "ssh://example.com",
            "not a url",
        )) {
            assertFailsWith<DeclinedUrl>(url) { urlPrompt("m", url, windows = false) }
        }
    }

    @Test
    fun urlElicitationOpensOnlyAfterConsent() =
        runTest {
            for ((answer, action, want) in listOf(
                Triple("open", ElicitAction.ACCEPT, listOf("https://example.com/")),
                Triple("decline", ElicitAction.DECLINE, emptyList()),
            )) {
                val opened = mutableListOf<String>()
                val person =
                    Asker { ask ->
                        // Nothing is opened while the question is on screen.
                        assertTrue(opened.isEmpty())
                        assertTrue("https://example.com/" in ask.question, ask.question)
                        answer
                    }
                val result = runUrl(person, "s", "Link", "https://example.com", recorder(opened))
                assertEquals(action, result.action)
                assertEquals(want, opened)
            }
        }

    @Test
    fun fileSchemeIsDeclinedUnasked() =
        runTest {
            val opened = mutableListOf<String>()
            val person = Person(emptyList(), server = "s")
            val result = runUrl(person, "s", "Look", "file:///etc/passwd", recorder(opened))
            assertEquals(ElicitAction.DECLINE, result.action)
            assertTrue(person.seen.isEmpty())
            assertTrue(opened.isEmpty())
        }

    @Test
    fun dismissedUrlQuestionCancelsAndOpensNothing() =
        runTest {
            val opened = mutableListOf<String>()
            val result =
                runUrl(Person(listOf(null), server = "s"), "s", "Link", "https://example.com", recorder(opened))
            assertEquals(ElicitAction.CANCEL, result.action)
            assertTrue(opened.isEmpty())
        }

    @Test
    fun anElicitResultIsWrittenAsTheSpecSpellsIt() {
        assertEquals(json("""{"action":"decline"}"""), ElicitResult(ElicitAction.DECLINE).toJson())
        assertEquals(
            json("""{"action":"accept","content":{"a":1}}"""),
            ElicitResult(ElicitAction.ACCEPT, json("""{"a":1}""")).toJson(),
        )
        assertEquals(EMPTY, JsonObject(emptyMap()))
    }

    /** An opener that records instead of launching a browser. */
    private fun recorder(opened: MutableList<String>): Opener =
        Opener { url ->
            opened += url
            true
        }

    @Test
    fun bracketedNonIpv6HostsAndMalformedPortsAreDeclined() {
        for (url in listOf(
            "https://[аpple.com]/login",
            "https://[example.com]/",
            "https://[::1]8080/",
            "https://example.com:+80/",
        )) {
            assertFailsWith<DeclinedUrl>(url) { urlPrompt("m", url, windows = false) }
        }
    }
}
