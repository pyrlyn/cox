package cox.tools.shell

import cox.protocol.ToolException
import cox.protocol.denied
import cox.protocol.stringOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal const val COMMAND = "command"
internal const val SHELL = "shell"
internal const val TIMEOUT_S = "timeout_s"
internal const val BACKGROUND = "background"

internal const val DEFAULT_TIMEOUT_S = 120L

/**
 * The shells a command line may be written for. The enum is the allowlist: a name the model invents is refused
 * before anything is resolved, so nothing the model says can pick the program that gets started.
 */
internal enum class ShellName(
    val id: String,
) {
    SH("sh"),
    BASH("bash"),
    ZSH("zsh"),
    FISH("fish"),
    DASH("dash"),
    KSH("ksh"),
    TCSH("tcsh"),
    NU("nu"),
    PWSH("pwsh"),
}

/** One `bash` call as the model asked for it, checked. */
internal class BashInput(
    val command: String,
    val shell: ShellName,
    val timeout: Duration,
    val background: Boolean,
)

/** [input] as a `bash` call, or a `Denied` failure that says which member is wrong. */
internal fun parseBashInput(input: JsonElement): BashInput {
    val members = input as? JsonObject ?: throw invalid("expected an object")
    val command = members.stringOrNull(COMMAND) ?: throw invalid("missing or non-string `$COMMAND`")
    return BashInput(command, shellOf(members), timeoutOf(members), backgroundOf(members))
}

private fun invalid(why: String): ToolException = denied("invalid bash input: $why")

// A model often writes `null` for a member it does not use, so null is the same as leaving it out.
private fun JsonObject.optional(name: String): JsonElement? = this[name]?.takeUnless { it is JsonNull }

private fun shellOf(members: JsonObject): ShellName {
    val given = members.optional(SHELL) ?: return ShellName.SH
    val name = (given as? JsonPrimitive)?.takeIf { it.isString }?.content
    return ShellName.entries.firstOrNull { it.id == name }
        ?: throw invalid("`$SHELL` must be one of ${ShellName.entries.joinToString(", ") { it.id }}")
}

private fun timeoutOf(members: JsonObject): Duration {
    val given = members.optional(TIMEOUT_S) ?: return DEFAULT_TIMEOUT_S.seconds
    val seconds =
        (given as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it >= 0 }
            ?: throw invalid("`$TIMEOUT_S` must be a whole number of seconds")
    return if (seconds == 0L) DEFAULT_TIMEOUT_S.seconds else seconds.seconds
}

private fun backgroundOf(members: JsonObject): Boolean {
    val given = members.optional(BACKGROUND) ?: return false
    return (given as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
        ?: throw invalid("`$BACKGROUND` must be true or false")
}
