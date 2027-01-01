package cox.provider.anthropic

import cox.protocol.Concurrency
import cox.protocol.Content
import cox.protocol.Message
import cox.protocol.Request
import cox.protocol.Risk
import cox.protocol.Role
import cox.protocol.ToolSpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What keeps a prompt-cache hit a hit, ported from the archive's PR #490: a cache entry is found by the bytes of the
 * body up to a mark, in the order tools, system, messages. So the tests compare text, not trees.
 */
class CachePrefixTest {
    private fun body(
        request: Request,
        ttl: CacheTtl = CacheTtl.FIVE_MINUTES,
    ): JsonObject = AnthropicRequest.body(request, AnthropicRequest.Config(ttl = ttl))

    /** Every `cache_control` value of [value], as it is written, in document order. */
    private fun marks(value: JsonElement): List<String> =
        when (value) {
            is JsonObject -> listOfNotNull(value["cache_control"]?.toString()) + value.values.flatMap(::marks)
            is JsonArray -> value.flatMap(::marks)
            else -> emptyList()
        }

    private fun JsonObject.bytes(vararg path: Any): String = assertNotNull(at(*path)).toString()

    @Test
    fun everyMarkCarriesTheConfiguredTtlAfterItsType() {
        val request =
            base("claude-sonnet-5").copy(
                messages = listOf(userText("one"), userText("two")),
                cacheBreakpoints = listOf(1, 3, 4),
            )
        for (ttl in CacheTtl.entries) {
            val mark = """{"type":"ephemeral","ttl":"${ttl.wire}"}"""
            assertEquals(List(3) { mark }, marks(body(request, ttl)))
        }
    }

    @Test
    fun marksLandOnACachedSystemBlockAndTheLastBlockOfAMessageOnly() {
        val message = Message(Role.USER, listOf(Content.Text("a"), Content.Text("b")))
        val body = body(base("claude-sonnet-5").copy(messages = listOf(message), cacheBreakpoints = listOf(1, 3)))

        assertEquals(2, marks(body).size)
        assertNotNull(body.at("system", 1, "cache_control"))
        assertNotNull(body.at("messages", 0, "content", 1, "cache_control"))
        // Neither the top level nor a tool definition is ever marked.
        assertNull(body["cache_control"])
        assertEquals(emptyList(), marks(assertNotNull(body["tools"])))
    }

    @Test
    fun noBreakpointsMeanNoMark() {
        val request = base("claude-sonnet-5").copy(messages = listOf(userText("hi")), cacheBreakpoints = emptyList())
        assertEquals(emptyList(), marks(body(request)))
    }

    @Test
    fun aLaterTurnKeepsTheBytesOfTheCachedPrefix() {
        val first =
            base("claude-sonnet-5").copy(messages = listOf(userText("first")), cacheBreakpoints = listOf(1, 3))
        val later =
            first.copy(
                messages =
                    first.messages + Message(Role.ASSISTANT, listOf(Content.Text("ok"))) + userText("second"),
                cacheBreakpoints = listOf(1, 4, 5),
            )
        val (one, two) = body(first) to body(later)

        for (path in listOf(arrayOf<Any>("model"), arrayOf("tools"), arrayOf("system"))) {
            assertEquals(one.bytes(*path), two.bytes(*path))
        }
        // The mark has moved on, and the message it stood on is otherwise the same.
        assertEquals(one.bytes("messages", 0, "content", 0, "text"), two.bytes("messages", 0, "content", 0, "text"))
        assertEquals(one.toString(), body(first).toString(), "the same request gives the same bytes")
    }

    @Test
    fun aChangedPromptOrToolSetChangesThePrefix() {
        val request = base("claude-sonnet-5").copy(messages = listOf(userText("hi")))
        val original = body(request)

        val prompt = body(request.withSystem(1, "You are cox, v2."))
        assertNotEquals(original.bytes("system", 1), prompt.bytes("system", 1))
        assertEquals(original.bytes("tools"), prompt.bytes("tools"))

        val write =
            ToolSpec(
                name = "write",
                description = "Write a file",
                inputSchema = buildJsonObject { put("type", "object") },
                deferred = false,
                risk = Risk.WRITE,
                concurrency = Concurrency.PARALLEL,
            )
        val tools = body(request.copy(tools = request.tools + write))
        assertNotEquals(original.bytes("tools"), tools.bytes("tools"))
    }

    @Test
    fun theVolatileBlockStandsBehindTheLastSystemMark() {
        val request = base("claude-sonnet-5").copy(messages = listOf(userText("hi")), cacheBreakpoints = listOf(1, 3))
        val today = body(request)
        val tomorrow = body(request.withSystem(2, "date: 2026-09-03"))

        // Everything up to the mark on system[1], as the provider reads it, is the same text on both days.
        fun prefix(body: JsonObject) = body.bytes("tools") + body.bytes("system", 0) + body.bytes("system", 1)
        assertTrue("cache_control" in today.bytes("system", 1))
        assertEquals(prefix(today), prefix(tomorrow))
        assertNotEquals(today.bytes("system", 2), tomorrow.bytes("system", 2))
    }

    private fun Request.withSystem(
        index: Int,
        text: String,
    ): Request = copy(system = system.mapIndexed { at, block -> if (at == index) block.copy(text = text) else block })
}
