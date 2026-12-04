package cox.provider.sidecar.jvm

import cox.provider.sidecar.SidecarWire
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Koog, fed the streams the native wires are tested on, must give the events the archive recorded for them. */
class CassetteTest {
    private fun same(
        wire: SidecarWire,
        cassette: String,
        snapshot: String,
        model: String,
    ) = runTest {
        val recorded = record(wire, request(model), complete(fixture(cassette)))
        assertEquals(comparable(snapshot(snapshot)), comparable(recorded.events))
    }

    @Test
    fun anthropicText() =
        same(SidecarWire.ANTHROPIC, "anthropic/text_only.sse", ANTHROPIC + "text_only.snap", "claude-sonnet-5")

    @Test
    fun anthropicOneToolCall() =
        same(SidecarWire.ANTHROPIC, "anthropic/one_tool_call.sse", ANTHROPIC + "one_tool_call.snap", "claude-sonnet-5")

    @Test
    fun anthropicParallelToolCalls() =
        same(
            SidecarWire.ANTHROPIC,
            "anthropic/parallel_tool_calls.sse",
            ANTHROPIC + "parallel_tool_calls.snap",
            "claude-sonnet-5",
        )

    @Test
    fun anthropicMaxTokens() =
        same(SidecarWire.ANTHROPIC, "anthropic/max_tokens.sse", ANTHROPIC + "max_tokens.snap", "claude-sonnet-5")

    @Test
    fun anthropicRefusal() =
        same(SidecarWire.ANTHROPIC, "anthropic/refusal.sse", ANTHROPIC + "refusal.snap", "claude-sonnet-5")

    @Test
    fun chatText() = same(SidecarWire.CHAT, "openai-chat/text_only.sse", CHAT + "text_only.snap", "gpt-5")

    @Test
    fun chatToolCalls() =
        same(
            SidecarWire.CHAT,
            "openai-chat/parallel_tool_calls.sse",
            CHAT + "parallel_tool_calls.snap",
            "gpt-5",
        )

    @Test
    fun responsesText() =
        same(SidecarWire.RESPONSES, "openai-responses/text_only.sse", RESPONSES + "text_only.snap", "gpt-5")

    @Test
    fun responsesToolCalls() =
        same(
            SidecarWire.RESPONSES,
            "openai-responses/parallel_tool_calls.sse",
            RESPONSES + "parallel_tool_calls.snap",
            "gpt-5",
        )

    private companion object {
        const val ANTHROPIC = "anthropic-snapshots/cox_provider_anthropic__stream__tests__anthropic_stream_"
        const val CHAT = "openai-snapshots/cox_provider_openai__chat__tests__chat_stream_"
        const val RESPONSES = "openai-snapshots/cox_provider_openai__responses__tests__responses_stream_"
    }
}
