package cox.tui

import cox.protocol.CallId
import cox.protocol.Event
import cox.protocol.Risk
import cox.protocol.ToolCall
import cox.protocol.Why
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// The archive's approval and question scenes (tests/it/approval.rs, tests/it/question.rs), shared by the key tests
// here and the frame tests that draw them.

/** `git push --force` asked by the rule `Bash(git push:*)`. */
fun bashApproval(command: String = "git push --force"): ToolCall =
    ToolCall(CallId.new(), "bash", buildJsonObject { put("command", command) }, Risk.EXEC, command)

fun State.askApproval(
    call: ToolCall = bashApproval(),
    why: Why = Why.RuleAsk("Bash(git push:*)"),
): CallId = call.id.also { update(this, Msg.Session(Event.ApprovalRequired(call, why))) }

/** An `edit` of `src/lib.rs` waiting for approval, with the snippet it replaces and its replacement. */
fun editApproval(
    old: String = "fn keep() {}\nfn old() -> u8 { 1 }",
    new: String = "fn keep() {}\nfn new() -> u8 { 2 }",
): ToolCall {
    val input =
        buildJsonObject {
            put("path", "src/lib.rs")
            put("old", old)
            put("new", new)
        }
    return ToolCall(CallId.new(), "edit", input, Risk.WRITE, "src/lib.rs")
}

/** `which environment?` with two options. */
fun State.askQuestion(
    options: List<String> = listOf("staging", "production"),
    agent: String? = null,
): CallId {
    val id = CallId.new()
    val source = agent?.let { cox.protocol.Source(cox.protocol.SessionId.new(), it) }
    update(this, Msg.Session(Event.QuestionAsked(id, "which environment?", options, source)))
    return id
}
