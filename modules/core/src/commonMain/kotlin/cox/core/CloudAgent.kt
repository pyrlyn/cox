package cox.core

import cox.protocol.ApprovalPolicy
import cox.protocol.DecidedBy
import cox.protocol.PermissionMode
import cox.protocol.ToolCall
import cox.protocol.Why
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A cloud agent, `CloudAgent(<owner>/<repo>)`, reads and edits the repository's code on someone else's machine.
 * That is not a risk class `bypass` or `auto` may waive, so it has a decision path of its own.
 */
public object CloudAgent {
    /** The canonical tool name of the cloud agent. */
    public const val NAME: String = "cloud_agent"

    private const val OWNER_MAX = 39
    private const val REPO_MAX = 100
    private const val UNKNOWN = "unknown"
    private const val NOT_A_REPO = "a cloud agent needs a GitHub <owner>/<repo> subject"
    private const val PLAN_STAYS_HERE = "plan mode: code does not leave this machine"

    // Direction marks and embeddings: text from a repository's git config could reorder what the user reads.
    private const val BIDI = "‎‏‪‫‬‭‮⁦⁧⁨⁩"

    /**
     * Whether [text] is a GitHub `owner/repo` pair, the only shape a cloud agent subject may take. Strict on
     * purpose, so a subject cannot carry whitespace, more path segments or control characters into a rule match
     * or an approval line.
     */
    public fun isGithubRepo(text: String): Boolean {
        val owner = text.substringBefore('/', missingDelimiterValue = "")
        val repo = text.substringAfter('/', missingDelimiterValue = "")
        val ownerOk = owner.length in 1..OWNER_MAX && owner.all { isAsciiAlphanumeric(it) || it == '-' }
        val repoOk =
            repo.length in 1..REPO_MAX &&
                repo != "." &&
                repo != ".." &&
                repo.all { isAsciiAlphanumeric(it) || it in "-_." }
        return ownerOk && repoOk
    }

    /**
     * The approval text for a cloud agent call: the repository, the remote and the starting ref (the call's
     * `remote` and `ref` input fields), and that the code leaves this machine. Control and direction characters
     * are dropped, because the remote and the ref come from a repository's git config and refs.
     */
    public fun approvalText(call: ToolCall): String =
        "Run a cloud agent on ${clean(call.subject)}?\n" +
            "Remote: ${field(call, "remote")}\n" +
            "Starting ref: ${field(call, "ref")}\n" +
            "The code of this repository is read and edited off this machine."

    /**
     * Every mode asks, `bypass` and `auto` included; `plan` refuses. Only an exact allow rule lifts the question.
     * Session grants do not count: the user approved a command there, not a repository.
     */
    internal fun decide(
        allow: List<Rule>,
        call: ToolCall,
        mode: PermissionMode,
        policy: ApprovalPolicy,
    ): Outcome =
        when {
            // The subject is matched against rules and printed in the approval, so only a clean pair gets that far.
            !isGithubRepo(call.subject) -> Outcome.Deny(NOT_A_REPO, DecidedBy.POLICY)

            mode == PermissionMode.PLAN -> Outcome.Deny(PLAN_STAYS_HERE, DecidedBy.POLICY)

            allow.any { it.isExact && it.matches(call.name, call.subject) } -> Outcome.Allow(DecidedBy.RULE)

            else -> Permission.verdict(Why.RuleAsk("CloudAgent(${call.subject})"), policy)
        }

    private fun field(
        call: ToolCall,
        key: String,
    ): String {
        val value = ((call.input as? JsonObject)?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
        return value?.let(::clean)?.takeIf { it.isNotEmpty() } ?: UNKNOWN
    }

    private fun clean(text: String): String = text.filterNot { it.isISOControl() || it in BIDI }

    private fun isAsciiAlphanumeric(char: Char): Boolean = char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9'
}
