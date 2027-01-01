package cox.core

import cox.protocol.CallId
import cox.protocol.Concurrency
import cox.protocol.Content
import cox.protocol.Event
import cox.protocol.Images
import cox.protocol.Level
import cox.protocol.ModelId
import cox.protocol.Provider
import cox.protocol.ProviderEvent
import cox.protocol.Risk
import cox.protocol.Role
import cox.protocol.StopReason
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolOutput
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** An image a tool returns reaches the model beside the tool's result, or says why it does not. */
class ToolImageTest {
    /** Answers with an image of the type `input.media_type`, whatever the bytes are. */
    private object Shot : Tool {
        override val spec = stubSpec("shot", "a picture", Risk.READ_ONLY, Concurrency.PARALLEL)

        override fun subject(input: JsonElement): String =
            ((input as JsonObject).getValue("media_type") as JsonPrimitive).content

        override suspend fun call(
            input: JsonElement,
            cx: ToolCx,
        ): ToolOutput = ToolOutput("a picture", isError = false, structured = Images.toStructured(subject(input), PNG))
    }

    private class Seeing(
        staged: Staged,
        private val images: Boolean,
    ) : Provider by staged {
        override fun acceptsImages(model: ModelId): Boolean = images
    }

    private val tools = listOf(Echo, Shot)

    private suspend fun FlowCollector<ProviderEvent>.ask(vararg calls: Pair<String, JsonObject>) {
        emit(ProviderEvent.MessageStart(ModelId(CODE_MODEL)))
        for ((tool, input) in calls) {
            val id = CallId.new()
            emit(ProviderEvent.ToolUseStart(id, tool))
            emit(ProviderEvent.ToolUseInputDelta(input.toString()))
            emit(ProviderEvent.ToolUseEnd)
        }
        emit(ProviderEvent.Stop(StopReason.EndTurn))
        emit(usage())
    }

    private fun shot(mediaType: String = "image/png") = "shot" to buildJsonObject { put("media_type", mediaType) }

    private fun echo(text: String) = "echo" to buildJsonObject { put("text", text) }

    private fun warnings(events: List<Event>): List<String> =
        events.filterIsInstance<Event.Notice>().filter { it.level == Level.WARN }.map { it.text }

    @Test
    fun anImageFollowsTheResultsOfItsBatchAndTheRolloutRebuildsIt() =
        runTest {
            val staged = Staged({ ask(shot(), echo("b")) }, { say("seen") })
            val opened = open(Seeing(staged, images = true), tools = tools)

            val events = runTurn(opened, "look")

            val sent = staged.requests.last().messages
            val batch = sent.single { message -> message.content.any { it is Content.ToolResult } }
            assertEquals(Role.USER, batch.role)
            assertEquals(
                listOf("a picture", "b", Content.Image("image/png", Base64.encode(PNG))),
                batch.content.map { if (it is Content.ToolResult) it.content else it },
            )
            assertEquals(emptyList(), warnings(events))
            assertEquals(opened.session.history(), History.of(events).messages)
        }

    @Test
    fun aRefusedImageLeavesALineInTheResult() =
        runTest {
            val staged = Staged({ ask(shot("image/jpeg")) }, { say("no picture") })
            val opened = open(Seeing(staged, images = true), tools = tools)

            val events = runTurn(opened, "look")

            val error = assertNotNull(Images.validate(attachment("image/jpeg")))
            assertEquals(listOf(true to "a picture\n[image dropped: ${error.describe()}]"), toolResults(events))
            assertNull(images(opened.session.history()).firstOrNull())
            assertEquals(opened.session.history(), History.of(events).messages)
        }

    @Test
    fun aModelWithoutImagesGetsOneNoticePerTurn() =
        runTest {
            val staged = Staged({ ask(shot(), shot()) }, { ask(shot()) }, { say("blind") }, { say("again") })
            val opened = open(Seeing(staged, images = false), tools = tools)

            val events = runTurn(opened, "look")

            assertEquals(
                listOf("3 tool image(s) not sent: $CODE_MODEL does not take images on this provider"),
                warnings(events),
            )
            assertEquals(List(3) { true to "a picture" }, toolResults(events))
            assertNull(images(staged.requests.last().messages).firstOrNull())
            assertEquals(opened.session.history(), History.of(events).messages)
            assertEquals(emptyList(), warnings(runTurn(opened, "and now")))
        }

    @Test
    fun aPluginReadsTheImageTheModelCannotHave() =
        runTest {
            val opened = open(Seeing(Staged(), images = false), tools = tools)

            val result = opened.session.plugins.invokeTool("p", "shot", shot().second)

            assertNotNull(ToolImages.of(result))
            assertNull(images(opened.session.history()).firstOrNull())
        }

    private fun attachment(mediaType: String) = cox.protocol.Attachment("", mediaType, Base64.encode(PNG))

    private fun images(messages: List<cox.protocol.Message>): List<Content.Image> =
        messages.flatMap { it.content }.filterIsInstance<Content.Image>()

    private companion object {
        val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    }
}
