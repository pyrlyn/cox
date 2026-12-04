package cox.tools

import cox.protocol.Concurrency
import cox.protocol.Risk
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolOutput
import cox.protocol.ToolSpec
import cox.protocol.denied
import cox.protocol.field
import cox.protocol.strField
import cox.protocol.stringOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

private const val NAME = "ask_user"
private const val QUESTION = "question"
private const val OPTIONS = "options"

private const val DESCRIPTION =
    "Ask the user one question and wait for the answer. " +
        "Use it only when you cannot proceed without a decision that is theirs to make; " +
        "do not use it to confirm work you can verify yourself. " +
        "Pass `question` and, when the choice is between a few concrete alternatives, `options`. " +
        "In a headless run this returns the `--answer` text or an error."

private fun inputSchema(): JsonObject =
    buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject(QUESTION) { put("type", "string") }
            putJsonObject(OPTIONS) {
                put("type", "array")
                putJsonObject("items") { put("type", "string") }
            }
        }
        putJsonArray("required") { add(QUESTION) }
    }

/** Where the answers to `ask_user` come from. */
public sealed interface Answers {
    /** A headless run: the text given up front, or `null`, and then every question fails. */
    public class Fixed(
        /** The one answer every question gets. */
        public val answer: String?,
    ) : Answers

    /** An interactive run: the session raises the question and waits for the surface's answer. */
    public data object Surface : Answers
}

/**
 * `ask_user`: the model asks the person a question and the turn waits for the answer. It is the one tool whose
 * input and output is a surface, so it reaches the person through [ToolCx.relay] and never through a terminal of
 * its own.
 */
public class AskUserTool(
    private val answers: Answers,
) : Tool {
    override val spec: ToolSpec =
        ToolSpec(
            name = NAME,
            description = DESCRIPTION,
            inputSchema = inputSchema(),
            deferred = true,
            risk = Risk.READ_ONLY,
            // One question at a time: two prompts side by side cannot both be answered well.
            concurrency = Concurrency.EXCLUSIVE,
        )

    override fun subject(input: JsonElement): String = input.stringOrNull(QUESTION).orEmpty()

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput {
        val question = input.strField(QUESTION)
        val options = (input.field(OPTIONS) as? JsonArray).orEmpty().mapNotNull(::stringOf)
        val answer =
            when (answers) {
                is Answers.Fixed -> answers.answer ?: throw denied(HEADLESS)
                Answers.Surface -> asked(cx, question, options)
            }
        return ToolOutput(text = answer, isError = false, structured = structured(question, options, answer))
    }

    private suspend fun asked(
        cx: ToolCx,
        question: String,
        options: List<String>,
    ): String {
        val relay = cx.relay ?: throw denied("no surface is listening for questions")
        return relay.ask(cx.call, question, options) ?: throw denied("the question was dismissed without an answer")
    }

    private fun stringOf(item: JsonElement): String? = (item as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun structured(
        question: String,
        options: List<String>,
        answer: String,
    ): JsonObject =
        buildJsonObject {
            put(QUESTION, question)
            putJsonArray(OPTIONS) { options.forEach { add(it) } }
            put("answer", answer)
        }

    private companion object {
        const val HEADLESS = "no one can answer: this run is headless; pass --answer or run interactively"
    }
}
