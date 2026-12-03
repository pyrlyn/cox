package cox.protocol

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** A file, image or other blob attached to a user turn. */
@Serializable
public data class Attachment(
    /** Display name, usually the original filename. */
    public val name: String,
    /** MIME type, such as `image/png`. */
    @SerialName("media_type") public val mediaType: String,
    /** Base64-encoded bytes. */
    @SerialName("data_b64") public val dataB64: String,
)

/** A unified diff for one file, produced by an edit-shaped tool. */
@Serializable
public data class Diff(
    /** The file the diff applies to. */
    public val path: String,
    /** Unified diff text in `---`/`+++`/`@@` form. */
    public val unified: String,
)

/** A pointer to a full tool output stored in the archive. */
@Serializable
public data class ArchiveRef(
    /** The archive row's id. */
    public val id: ArchiveId,
    /** Size of the archived payload, in bytes. */
    public val bytes: Long,
)

/** A request from the model to run a tool. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
public data class ToolCall(
    /** Correlates the request through to completion. */
    public val id: CallId,
    /** The tool's registered name, or `mcp__<server>__<tool>`. */
    public val name: String,
    /** The model-supplied arguments, validated against the tool's input schema. */
    public val input: JsonElement,
    /** The call's risk classification, used by the permission engine. */
    public val risk: Risk,
    /** What permission rules match on: the confined path, command line, URL, or MCP name. */
    public val subject: String,
    /** The simple commands a shell subject splits into; `null` means the subject is one unit. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) public val segments: Segments? = null,
)

/**
 * A compound command line as the permission engine judges it: a deny or ask rule matching any command denies or
 * asks, while an allow rule or a session grant must cover every command. Plain strings, so the engine stays
 * pure and the shell tool owns the parser.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
public data class Segments(
    /** Every simple command in source order, including those nested in a subshell, substitution or loop body. */
    public val commands: List<String>,
    /**
     * The split cannot vouch for the whole line (a substitution, `eval`, `sh -c`, a variable assignment, an
     * output redirect to a path, or a parse error), so no prefix rule or grant may allow it; deny and ask rules
     * still match [commands].
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER) public val opaque: Boolean = false,
)

/** The outcome of a finished tool call, as it appears in history. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
public data class ToolResult(
    /** Whether the call succeeded. */
    public val ok: Boolean,
    /** What the model sees: possibly truncated, with a pointer trailer. */
    public val visible: String,
    /** Where the untruncated output lives, if it was archived. */
    public val archive: ArchiveRef? = null,
    /** Size of the full, pre-truncation output, in bytes. */
    public val bytes: Long,
    /** Wall-clock time the call took. */
    @SerialName("duration_ms") public val durationMs: Long,
    /** A unified diff, for edit-shaped tools. */
    public val diff: Diff? = null,
    /** The tool's machine-readable payload, so a surface reads data instead of re-parsing [visible]. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) public val structured: JsonElement? = null,
)

/** A tool's raw result, before the core archives and truncates it. */
@Serializable
public data class ToolOutput(
    /** The full, untruncated output. */
    public val text: String,
    /** Whether the call failed. */
    @SerialName("is_error") public val isError: Boolean,
    /** A unified diff, for edit-shaped tools. */
    public val diff: Diff? = null,
    /** Machine-readable payload alongside [text], for surfaces that want structure. */
    public val structured: JsonElement? = null,
)

/** A tool's advertised shape. */
@Serializable
public data class ToolSpec(
    /** The tool's registered name. */
    public val name: String,
    /** Shown to the model. */
    public val description: String,
    /** JSON Schema for the tool's input. */
    @SerialName("input_schema") public val inputSchema: JsonElement,
    /** True for tools found only through tool search, absent from the prompt until discovered. */
    public val deferred: Boolean,
    /** Default risk classification for calls to this tool. */
    public val risk: Risk,
    /** Whether calls to this tool may run in parallel with others. */
    public val concurrency: Concurrency,
)

/** An approval decision, for both the submission that answers a prompt and the event that records it. */
@Serializable
public sealed interface Decision {
    /** Run the call once. */
    @Serializable
    @SerialName("allow")
    public data object Allow : Decision

    /** Run this call and grant future calls with the same tool and subject prefix, for this session. */
    @Serializable
    @SerialName("allow_for_session")
    public data object AllowForSession : Decision

    /** Refuse the call. */
    @Serializable
    @SerialName("deny")
    public data class Deny(
        /** Shown to the model as the tool result. */
        public val reason: String,
    ) : Decision

    /** Run the call, but with edited input, such as a corrected path. */
    @Serializable
    @SerialName("edit")
    public data class Edit(
        /** The replacement input. */
        public val input: JsonElement,
    ) : Decision
}

/** Why an approval was requested. */
@Serializable
public sealed interface Why {
    /** An ask rule matched. */
    @Serializable
    @SerialName("rule_ask")
    public data class RuleAsk(
        /** The rule string that matched, such as `Bash(git commit:*)`. */
        public val rule: String,
    ) : Why

    /** No rule matched; the call's risk classification requires asking. */
    @Serializable
    @SerialName("risk")
    public data class Risk(
        /** The call's risk. */
        public val risk: cox.protocol.Risk,
    ) : Why

    /** The sandbox denied the call and the policy is on-failure. */
    @Serializable
    @SerialName("sandbox_denied")
    public data class SandboxDenied(
        /** The sandbox backend's denial detail. */
        public val detail: String,
    ) : Why

    /** The active approval policy forces asking regardless of risk. */
    @Serializable
    @SerialName("policy")
    public data class Policy(
        /** The policy in effect. */
        public val policy: ApprovalPolicy,
    ) : Why
}

/**
 * The session an approval comes from. A subagent's is relayed to its parent's surface, so the prompt names the
 * agent that is asking.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
public data class Source(
    /** The session whose call waits. */
    public val session: SessionId,
    /** The subagent's name, such as `explore-2`; `null` for the session the user is talking to. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) public val agent: String? = null,
    /** The subagent's preset, such as `explore` or `shell`. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) public val preset: String? = null,
)

/** A hook runner's verdict for one hook invocation. */
@Serializable
public sealed interface HookOutcome {
    /** Proceed unchanged. */
    @Serializable
    @SerialName("continue")
    public data object Continue : HookOutcome

    /** Stop the action the hook gated. */
    @Serializable
    @SerialName("block")
    public data class Block(
        /** Shown to the user and model as the reason. */
        public val reason: String,
    ) : HookOutcome

    /** Proceed with different input, such as a rewritten prompt or tool input. */
    @Serializable
    @SerialName("modify")
    public data class Modify(
        /** The replacement input. */
        public val input: JsonElement,
    ) : HookOutcome

    /** The hook itself failed to run; the caller fails open. */
    @Serializable
    @SerialName("failed")
    public data class Failed(
        /** What went wrong: timeout, non-zero exit, bad JSON. */
        public val error: String,
    ) : HookOutcome
}

/**
 * A parsed slash command the surface could not resolve to a built-in submission, forwarded to the extension
 * layer for execution.
 */
@Serializable
public data class SlashCommand(
    /** The command name, without the leading `/`. */
    public val name: String,
    /** Everything after the command name, already tokenized. */
    public val args: List<String>,
)
