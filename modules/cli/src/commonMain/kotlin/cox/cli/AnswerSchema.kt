package cox.cli

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The schema `cox run --json-schema` holds the final answer to (archive card T67.11). The answer is the whole of
 * the model's last message, read as JSON: an answer with prose around it does not match.
 */
internal class AnswerSchema private constructor(
    /** The file the schema came from, as the line named it. */
    val file: String,
    private val schema: SchemaCheck,
) {
    /** What is wrong with [answer], one line each; empty when it matches. */
    fun errors(answer: String): List<String> {
        val element =
            try {
                Json.parseToJsonElement(answer)
            } catch (_: SerializationException) {
                return listOf(NOT_JSON)
            }
        return schema.errors(element)
    }

    /**
     * Holds the answer of a cleanly ended run in [outcome] to the schema: on a mismatch [again] runs one more turn
     * with what was wrong, and whatever its answer still gets wrong fails the run. A run that already failed or was
     * denied is left as it is: there is no answer to judge.
     */
    suspend fun hold(
        outcome: Outcome,
        again: suspend (String) -> Unit,
    ) {
        if (outcome.exitCode() != EXIT_OK) return
        val first = errors(outcome.result)
        if (first.isNotEmpty()) {
            again(retry(first))
            if (outcome.exitCode() == EXIT_OK) outcome.schemaErrors = errors(outcome.result)
        }
    }

    /** The user turn that asks again, with what was wrong. */
    fun retry(errors: List<String>): String =
        "Your answer does not match the JSON schema in $file:\n" +
            errors.joinToString("") { "- $it\n" } +
            "Answer again with only JSON that matches the schema, and nothing around it."

    companion object {
        const val NOT_JSON: String = "the answer is not JSON"

        /**
         * The schema [text] of [file]. One that is no JSON, no schema, or uses a keyword the check does not read is
         * refused before any session opens: an unread keyword would let through an answer the schema forbids.
         */
        fun parse(
            file: String,
            text: String,
        ): AnswerSchema {
            val schema =
                try {
                    Json.parseToJsonElement(text)
                } catch (e: SerializationException) {
                    throw RunRefused("--json-schema $file: not JSON (${e.message})", e)
                }
            val refusal =
                when {
                    schema !is JsonObject && (schema as? JsonPrimitive)?.isString != false -> "not a JSON Schema"
                    else -> unread(schema) ?: badPattern(schema)
                }
            refusal?.let { throw RunRefused("--json-schema $file: $it") }
            return AnswerSchema(file, SchemaCheck(schema))
        }

        private fun unread(schema: JsonElement): String? =
            keywordsIn(schema).sorted().takeIf { it.isNotEmpty() }?.let { words ->
                "cox does not check ${words.joinToString(", ") { "`$it`" }}"
            }

        // A pattern is compiled at every check, so one that does not compile is refused here, once.
        private fun badPattern(schema: JsonElement): String? =
            patternsIn(schema).firstNotNullOfOrNull { pattern ->
                runCatching { Regex(pattern) }.exceptionOrNull()?.let { "the pattern `$pattern` does not compile" }
            }

        private fun patternsIn(schema: JsonElement): List<String> =
            when (schema) {
                is JsonObject -> {
                    val own = (schema["pattern"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    listOfNotNull(own) + schema.values.flatMap(::patternsIn)
                }

                is JsonArray -> {
                    schema.flatMap(::patternsIn)
                }

                else -> {
                    emptyList()
                }
            }
    }
}
