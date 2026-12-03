package cox.core

import cox.protocol.ApprovalPolicy
import cox.protocol.CallId
import cox.protocol.PermissionMode
import cox.protocol.PermissionsConfig
import cox.protocol.Risk
import cox.protocol.SandboxMode
import cox.protocol.Segments
import cox.protocol.ToolCall
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

internal const val RULE_HOME = "/home/u"
internal const val RULE_CWD = "/repo"

internal val ALL_MODES = listOf(PermissionMode.PLAN, PermissionMode.DEFAULT, PermissionMode.AUTO, PermissionMode.BYPASS)

internal val ALL_POLICIES =
    listOf(ApprovalPolicy.UNTRUSTED, ApprovalPolicy.ON_REQUEST, ApprovalPolicy.ON_FAILURE, ApprovalPolicy.NEVER)

internal val ALL_RISKS = listOf(Risk.READ_ONLY, Risk.WRITE, Risk.EXEC, Risk.DESTRUCTIVE)

/** An engine over the given rule lists only: no default denies unless the test passes them. */
internal fun engine(
    allow: List<String> = emptyList(),
    ask: List<String> = emptyList(),
    deny: List<String> = emptyList(),
    home: String? = RULE_HOME,
    cwd: String = RULE_CWD,
): Permission = Permission.compile(PermissionsConfig(allow = allow, ask = ask, deny = deny), home, cwd)

/** The engine of the default configuration, with its denies. */
internal fun defaultEngine(
    home: String? = RULE_HOME,
    cwd: String = RULE_CWD,
): Permission = Permission.compile(PermissionsConfig(), home, cwd)

internal fun toolCall(
    name: String,
    subject: String,
    risk: Risk,
    segments: Segments? = null,
    input: JsonElement = JsonObject(emptyMap()),
): ToolCall = ToolCall(CallId.new(), name, input, risk, subject, segments)

/** A shell call split into [commands], as the shell tool's parser would hand it over. */
internal fun bashCall(
    line: String,
    commands: List<String> = listOf(line),
    opaque: Boolean = false,
    risk: Risk = Risk.READ_ONLY,
): ToolCall = toolCall("bash", line, risk, Segments(commands, opaque))

internal fun Permission.decideIn(
    call: ToolCall,
    mode: PermissionMode = PermissionMode.DEFAULT,
    policy: ApprovalPolicy = ApprovalPolicy.ON_REQUEST,
    grants: List<Grant> = emptyList(),
): Outcome = decide(call, mode, policy, SandboxMode.WORKSPACE_WRITE, grants)

/** The kind of an outcome, ordered from the strictest: adding a deny rule may only move a decision down. */
internal enum class Want { DENY, ASK, ALLOW }

internal fun want(outcome: Outcome): Want =
    when (outcome) {
        is Outcome.Allow -> Want.ALLOW
        is Outcome.Deny -> Want.DENY
        is Outcome.Ask -> Want.ASK
    }
