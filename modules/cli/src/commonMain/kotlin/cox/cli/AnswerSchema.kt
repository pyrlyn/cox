package cox.cli

import io.github.optimumcode.json.schema.JsonSchema
import io.github.optimumcode.json.schema.ValidationError
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * The schema `cox run --json-schema` holds the final answer to (archive card T67.11). The answer is the whole of
 * the model's last message, read as JSON: an answer with prose around it does not match.
 */
internal class AnswerSchema private constructor(
    /** The file the schema came from, as the line named it. */
    val file: String,
    private val schema: JsonSchema,
) {
    /** What is wrong with [answer], one line each; empty when it matches. */
    fun errors(answer: String): List<String> {
        val element =
            try {
                Json.parseToJsonElement(answer)
            } catch (_: SerializationException) {
                return listOf(NOT_JSON)
            }
        val errors = mutableListOf<ValidationError>()
        schema.validate(element, errors::add)
        return errors.map { "${it.objectPath.toString().ifEmpty { "/" }}: ${it.message}" }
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

        /** The schema [text] of [file]; one that is no JSON Schema is refused before any session opens. */
        fun parse(
            file: String,
            text: String,
        ): AnswerSchema =
            try {
                AnswerSchema(file, JsonSchema.fromDefinition(text))
            } catch (e: IllegalArgumentException) {
                throw RunRefused("--json-schema $file: ${e.message}", e)
            }
    }
}
