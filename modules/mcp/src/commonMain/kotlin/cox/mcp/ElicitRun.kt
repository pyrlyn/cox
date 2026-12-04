package cox.mcp

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** One question for the person, from [server]'s elicitation. */
public data class Ask(
    public val server: String,
    public val question: String,
    public val options: List<String>,
)

/** How a surface with a person present answers an [Ask]; `null` means it was dismissed (Esc) or nobody listens. */
public fun interface Asker {
    public suspend fun ask(ask: Ask): String?
}

/** How a URL the person agreed to is opened; `false` when nothing could be started. */
public fun interface Opener {
    public suspend fun open(url: String): Boolean
}

/** The three answers an elicitation can get. */
public enum class ElicitAction(
    public val wire: String,
) {
    ACCEPT("accept"),
    DECLINE("decline"),
    CANCEL("cancel"),
}

/** What the client sends back for `elicitation/create`. */
public data class ElicitResult(
    public val action: ElicitAction,
    public val content: JsonObject? = null,
) {
    public fun toJson(): JsonObject =
        buildJsonObject {
            put("action", JsonPrimitive(action.wire))
            content?.let { put("content", it) }
        }
}

/** How often a bad answer or an unknown choice is asked again, and how many `edit` rounds a form gets. */
private const val TRIES = 3

private val CANCELLED = ElicitResult(ElicitAction.CANCEL)
private val DECLINED = ElicitResult(ElicitAction.DECLINE)

/**
 * A form elicitation, asked field by field and then reviewed: `send` accepts with the answers, `decline` declines,
 * `edit` asks again with the answers as defaults, a dismissed question cancels. A schema cox cannot map is declined
 * without asking.
 */
public suspend fun runForm(
    asker: Asker,
    server: String,
    message: String,
    schema: JsonObject,
): ElicitResult {
    val asked =
        try {
            fields(schema)
        } catch (_: SchemaException) {
            null
        }
    return if (asked == null) DECLINED else FormRun(asker, server, message, asked).run()
}

private class FormRun(
    val asker: Asker,
    val server: String,
    val message: String,
    val asked: List<Field>,
) {
    suspend fun run(): ElicitResult {
        var last = JsonObject(emptyMap())
        var result: ElicitResult? = null
        var rounds = 0
        while (result == null && rounds++ < TRIES) {
            when (val round = answers(last)) {
                is Round.Ended -> {
                    result = round.result
                }

                is Round.Answers -> {
                    val choice = choose(asker, server, review(message, round.content))
                    result = outcome(choice, round.content)
                    last = round.content
                }
            }
        }
        return result ?: CANCELLED
    }

    /** Every field's answer, or the result that ended the questioning. */
    private suspend fun answers(last: JsonObject): Round {
        val content = LinkedHashMap<String, JsonElement>()
        for (field in asked) {
            val step = askField(asker, Ask(server, message, emptyList()), field, last[field.key])
            if (step !is Step.Answered) return Round.Ended(if (step == Step.Cancelled) CANCELLED else DECLINED)
            step.value?.let { content[field.key] = it }
        }
        return Round.Answers(JsonObject(content))
    }

    /** The review's verdict; `null` for `edit`, which asks the form again. */
    private fun outcome(
        choice: String?,
        content: JsonObject,
    ): ElicitResult? =
        when (choice) {
            SEND -> ElicitResult(ElicitAction.ACCEPT, content)
            DECLINE -> DECLINED
            EDIT -> null
            else -> CANCELLED
        }
}

private sealed interface Round {
    data class Answers(
        val content: JsonObject,
    ) : Round

    data class Ended(
        val result: ElicitResult,
    ) : Round
}

private sealed interface Step {
    data class Answered(
        val value: JsonElement?,
    ) : Step

    data object Cancelled : Step

    data object GaveUp : Step
}

/**
 * One field, asked until its answer parses. [context] carries the server and the form's message. [last] is the
 * person's own answer from before an `edit`: Enter keeps it, and the question does not repeat it.
 */
private suspend fun askField(
    asker: Asker,
    context: Ask,
    field: Field,
    last: JsonElement?,
): Step {
    val base =
        if (last == null) {
            prompt(context.question, field)
        } else {
            prompt(context.question, field.copy(default = null, required = true)).let {
                it.copy(text = "${it.text} (Enter keeps your last answer)")
            }
        }
    var question = base
    var step: Step? = null
    var tries = 0
    while (step == null && tries++ < TRIES) {
        val text = asker.ask(Ask(context.server, question.text, question.options))
        val parsed =
            when {
                text == null -> null
                last != null && text.isBlank() -> Parsed.Value(last)
                else -> parse(field, text)
            }
        step =
            when (parsed) {
                null -> {
                    Step.Cancelled
                }

                is Parsed.Value -> {
                    Step.Answered(parsed.value)
                }

                is Parsed.Rejected -> {
                    null.also {
                        question =
                            base.copy(text = "${base.text} — not accepted: ${parsed.why}")
                    }
                }
            }
    }
    return step ?: Step.GaveUp
}

/**
 * The answer to a choice among [Question.options], lower case; an unknown one is asked again, a dismissed one is
 * `null`.
 */
private suspend fun choose(
    asker: Asker,
    server: String,
    choice: Question,
): String? {
    var picked: String? = null
    var tries = 0
    while (picked == null && tries++ < TRIES) {
        val text = asker.ask(Ask(server, choice.text, choice.options)) ?: break
        picked = text.trim().lowercase().takeIf { it in choice.options }
    }
    return picked
}

/**
 * A URL elicitation: the URL, its host and any warning are shown, and [opener] runs only on an explicit `open`
 * (accept); `decline` declines, a dismissed question cancels. Nothing is fetched before that answer.
 */
public suspend fun runUrl(
    asker: Asker,
    server: String,
    message: String,
    url: String,
    opener: Opener,
): ElicitResult {
    val asked =
        try {
            urlPrompt(message, url)
        } catch (_: DeclinedUrl) {
            null
        } ?: return DECLINED
    val answer = choose(asker, server, asked.question)
    // The URL was on screen, so a missing browser still leaves the person able to open it by hand.
    if (answer == OPEN) opener.open(asked.target)
    return when (answer) {
        OPEN -> ElicitResult(ElicitAction.ACCEPT)
        DECLINE -> DECLINED
        else -> CANCELLED
    }
}
