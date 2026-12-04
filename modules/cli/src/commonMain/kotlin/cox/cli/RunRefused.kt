package cox.cli

import cox.protocol.CoxJson
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonPrimitive

/** `cox run` refuses its own input: [message] is printed as the error, and the exit code is 1. */
internal class RunRefused(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * The prompt `--prompt-stdin` reads: the first stdin line, a JSON string, so a prompt of many lines still takes one
 * line and the rest of stdin stays the approvals channel.
 */
internal fun promptLine(line: String?): String {
    val value =
        try {
            CoxJson.parseToJsonElement(line.orEmpty().trimEnd()) as? JsonPrimitive
        } catch (_: SerializationException) {
            null
        }
    return value?.takeIf { it.isString }?.content
        ?: throw RunRefused("--prompt-stdin: the first stdin line must be a JSON string")
}
