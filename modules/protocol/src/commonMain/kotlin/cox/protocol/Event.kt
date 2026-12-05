package cox.protocol

import cox.pluginapi.Advice
import cox.pluginapi.DecidePoint
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Everything a consumer (TUI, stream output, ACP, the rollout file) can observe from a session. Every surface
 * consumes the same stream; nothing is emitted after the turn-done event for that turn.
 */
@Serializable
public sealed interface Event {
    /** A new session began. */
    @Serializable
    @SerialName("session_started")
    public data class SessionStarted(
        /** The session's id. */
        public val session: SessionId,
        /** Hash of the effective config, for checks that a resumed request is identical. */
        @SerialName("config_digest") public val configDigest: String,
        /** The working directory the session started in. */
        public val cwd: String,
    ) : Event

    /** A new turn began. */
    @Serializable
    @SerialName("turn_started")
    public data class TurnStarted(
        /** The turn's id. */
        public val turn: TurnId,
        /** The turn's ordinal in this session, from 1; rewind names turns by it. Absent in old rollouts. */
        public val seq: Int = 0,
        /** Which job this turn is, usually the main one. */
        public val job: Job,
        /** The tier routed to. */
        public val tier: Tier,
        /** The specific model used. */
        public val model: ModelId,
    ) : Event

    /** A new transcript item began accumulating. */
    @Serializable
    @SerialName("item_started")
    public data class ItemStarted(
        /** The item's id. */
        public val item: ItemId,
        /** What kind of item this is; its text may still be filling in. */
        public val kind: ItemKind,
    ) : Event

    /** Streamed text for an assistant message item. */
    @Serializable
    @SerialName("text_delta")
    public data class TextDelta(
        /** The item this delta belongs to. */
        public val item: ItemId,
        /** The next chunk of text. */
        public val text: String,
    ) : Event

    /** Streamed text for a thinking item. */
    @Serializable
    @SerialName("thinking_delta")
    public data class ThinkingDelta(
        /** The item this delta belongs to. */
        public val item: ItemId,
        /** The next chunk of thinking text. */
        public val text: String,
    ) : Event

    /**
     * A streamed thinking item stopped growing: how long the model thought, from its first to its last
     * reasoning delta. Kept in the rollout, so a replay shows the duration the live run measured.
     */
    @Serializable
    @SerialName("thinking_done")
    public data class ThinkingDone(
        /** The thinking item that ended. */
        public val item: ItemId,
        /** Milliseconds from the first to the last delta. */
        @SerialName("duration_ms") public val durationMs: Long,
    ) : Event

    /** The model requested a tool call. */
    @Serializable
    @SerialName("tool_call_requested")
    public data class ToolCallRequested(
        /** The requested call. */
        public val call: ToolCall,
    ) : Event

    /** A tool call needs a decision before it can run. */
    @OptIn(ExperimentalSerializationApi::class)
    @Serializable
    @SerialName("approval_required")
    public data class ApprovalRequired(
        /** The call awaiting a decision. */
        public val call: ToolCall,
        /** Why it needs one. */
        public val why: Why,
        /** Who is asking; `null` only on rollout lines written before the field existed. */
        @EncodeDefault(EncodeDefault.Mode.NEVER) public val source: Source? = null,
    ) : Event

    /** The `ask_user` tool waits for the person; an answer with the same call id resumes it. */
    @OptIn(ExperimentalSerializationApi::class)
    @Serializable
    @SerialName("question_asked")
    public data class QuestionAsked(
        /** The `ask_user` call asking. */
        @SerialName("call_id") public val callId: CallId,
        /** The question text. */
        public val question: String,
        /** Suggested answers, possibly empty. */
        @EncodeDefault(EncodeDefault.Mode.NEVER) public val options: List<String> = emptyList(),
        /** The subagent asking; `null` for the session the person talks to. */
        @EncodeDefault(EncodeDefault.Mode.NEVER) public val source: Source? = null,
    ) : Event

    /** A pending approval was decided. */
    @Serializable
    @SerialName("approval_decided")
    public data class ApprovalDecided(
        /** The call that was decided. */
        @SerialName("call_id") public val callId: CallId,
        /** The decision. */
        public val decision: Decision,
        /** Who or what decided it. */
        public val by: DecidedBy,
    ) : Event

    /** A session-wide grant was revoked. */
    @Serializable
    @SerialName("grant_revoked")
    public data class GrantRevoked(
        /** The grant's tool. */
        public val tool: String,
        /** The grant's subject prefix. */
        public val subject: String,
    ) : Event

    /** Streamed stdout and stderr from a running tool, already sanitised for display. */
    @Serializable
    @SerialName("tool_call_output")
    public data class ToolCallOutput(
        /** The call producing output. */
        @SerialName("call_id") public val callId: CallId,
        /** The next chunk of output. */
        public val delta: String,
    ) : Event

    /** A tool call finished. */
    @Serializable
    @SerialName("tool_call_done")
    public data class ToolCallDone(
        /** The call that finished. */
        @SerialName("call_id") public val callId: CallId,
        /** Its result. */
        public val result: ToolResult,
    ) : Event

    /** A transcript item finished accumulating. */
    @Serializable
    @SerialName("item_done")
    public data class ItemDone(
        /** The item that finished. */
        public val item: ItemId,
    ) : Event

    /** A provider call's usage and cost was recorded. */
    @Serializable
    @SerialName("usage")
    public data class Usage(
        /** The turn this usage belongs to. */
        public val turn: TurnId,
        /** The recorded usage. */
        public val usage: cox.protocol.Usage,
    ) : Event

    /** A request was assembled and is about to be sent: the window and how the request fills it. */
    @Serializable
    @SerialName("context_breakdown")
    public data class ContextBreakdown(
        /** The turn the request belongs to. */
        public val turn: TurnId,
        /** The window and the split. */
        public val breakdown: cox.protocol.ContextBreakdown,
    ) : Event

    /** Compaction ran and replaced older items with a summary. */
    @Serializable
    @SerialName("compacted")
    public data class Compacted(
        /** The new summary item's id. */
        public val summary: ItemId,
        /** Items now skipped when building requests; the rollout keeps them. */
        public val dropped: List<ItemId>,
        /** Context tokens before compaction. */
        @SerialName("before_tokens") public val beforeTokens: Int,
        /** Context tokens after compaction. */
        @SerialName("after_tokens") public val afterTokens: Int,
        /** What triggered it; rollouts written before the field existed read as post-turn. */
        public val reason: CompactReason = CompactReason.POST_TURN,
    ) : Event

    /**
     * The repo map now in the third system block. Its text is archived before this is emitted; resume reads the
     * last one back instead of rebuilding, so the replayed request carries the same bytes.
     */
    @Serializable
    @SerialName("repo_map_built")
    public data class RepoMapBuilt(
        /** The archived map text. */
        public val archive: ArchiveId,
        /** Its size in bytes. */
        public val bytes: Long,
        /** What built it. */
        public val reason: RepoMapReason,
    ) : Event

    /**
     * Pre-images of the files a tool call changed are archived and retrievable. Emitted after the checkpoint
     * rows exist, so a surface that sees it can already rewind; never emitted for a call that changed nothing.
     */
    @Serializable
    @SerialName("checkpoint")
    public data class Checkpoint(
        /** The turn the call ran in. */
        public val turn: TurnId,
        /** The call, or `null` for a rewind's own writes. */
        public val call: CallId? = null,
        /** Every path recorded, in path order. */
        public val files: List<CheckpointFile>,
    ) : Event

    /**
     * A rewind finished. With [conversation], resume and the context builder stop reading history at the turn;
     * the rollout keeps every earlier line.
     */
    @Serializable
    @SerialName("rewound")
    public data class Rewound(
        /** The turn the session went back to. */
        @SerialName("to_turn") public val toTurn: Int,
        /** Files were restored. */
        public val code: Boolean,
        /** The conversation was cut. */
        public val conversation: Boolean,
        /** Paths written back or removed. */
        public val restored: List<String>,
        /** Paths left as they are, each with why. */
        public val skipped: List<SkippedFile>,
    ) : Event

    /** A background task (a subagent or a detached shell) was created. */
    @Serializable
    @SerialName("task_created")
    public data class TaskCreated(
        /** The task's id. */
        public val task: TaskId,
        /** A short human-readable label. */
        public val label: String,
        /** The tier it runs on. */
        public val tier: Tier,
    ) : Event

    /** A background task finished. */
    @OptIn(ExperimentalSerializationApi::class)
    @Serializable
    @SerialName("task_completed")
    public data class TaskCompleted(
        /** The task that finished. */
        public val task: TaskId,
        /** The item holding its result. */
        @SerialName("result_item") public val resultItem: ItemId,
        /** What it cost, in USD. */
        @SerialName("cost_usd") @Serializable(with = SerdeDouble::class) public val costUsd: Double,
        /** A shell task's exit code; absent for subagents. */
        @SerialName("exit_code") @EncodeDefault(EncodeDefault.Mode.NEVER) public val exitCode: Int? = null,
        /** Where a shell task's full output was archived. */
        @EncodeDefault(EncodeDefault.Mode.NEVER) public val archive: ArchiveId? = null,
    ) : Event

    /** A tier's model changed mid-session. */
    @Serializable
    @SerialName("model_switched")
    public data class ModelSwitched(
        /** Which tier changed. */
        public val tier: Tier,
        /** The previous model. */
        public val from: ModelId,
        /** The new model. */
        public val to: ModelId,
    ) : Event

    /**
     * The session's permission mode or effort override changed. Carries both, as they now stand, so a surface
     * sets its state from the event instead of echoing its own request. Also recorded when a top-level session
     * opens, so resume and a woken subagent rebuild the mode the session last ran under.
     */
    @Serializable
    @SerialName("state_changed")
    public data class StateChanged(
        /** The permission mode now in force. */
        public val mode: PermissionMode,
        /** The effort override; `null` means each tier's default. */
        public val effort: Effort? = null,
    ) : Event

    /**
     * The session's mode changed, or a top-level session opened under a non-default one. Carries the permission
     * mode the preset left in force, so a surface needs no second event.
     */
    @Serializable
    @SerialName("mode_changed")
    public data class ModeChanged(
        /** The mode now in force. */
        public val mode: Mode,
        /** The permission mode now in force, after the preset narrowed it. */
        @SerialName("permission_mode") public val permissionMode: PermissionMode,
    ) : Event

    /** The session got a title, for the sessions list and a window or tab title. */
    @Serializable
    @SerialName("title_set")
    public data class TitleSet(
        /** The title, one line. */
        public val title: String,
        /** Set by a rename: the store keeps it over any later generated title. Absent in old rollouts. */
        @SerialName("by_user") public val byUser: Boolean = false,
    ) : Event

    /** A decision point asked the plugin `[plugins.decide]` names, and what the core did with its answer. */
    @Serializable
    @SerialName("advised")
    public data class Advised(
        /** Which point asked. */
        public val point: DecidePoint,
        /** The plugin that answered. */
        public val plugin: String,
        /** Its answer as given, with any note the point does not keep left out. */
        public val advice: Advice,
        /** Whether the core followed it; `false` means the static pick stood. */
        public val applied: Boolean,
    ) : Event

    /** An informational or warning message, not part of the model-visible transcript. */
    @Serializable
    @SerialName("notice")
    public data class Notice(
        /** Severity. */
        public val level: Level,
        /** The message. */
        public val text: String,
    ) : Event

    /** A turn finished. */
    @Serializable
    @SerialName("turn_done")
    public data class TurnDone(
        /** The turn that finished. */
        public val turn: TurnId,
        /** Why it stopped. */
        public val stop: StopReason,
    ) : Event

    /** An error occurred. */
    @Serializable
    @SerialName("error")
    public data class Error(
        /** What went wrong. */
        public val error: CoreError,
        /** Whether the whole session must end or just the turn. */
        public val fatal: Boolean,
    ) : Event

    /**
     * A follow-up for a background task was delivered or relayed; same fields as the submission of the same
     * name. Renders as one transcript line labelled like a relayed approval.
     */
    @Serializable
    @SerialName("task_message")
    public data class TaskMessage(
        /** The task the message is addressed to. */
        public val task: TaskId,
        /** Who it is from; `null` for the parent or user, a task id for a sibling. */
        public val from: TaskId? = null,
        /** How many relays this message has been through; the loop guard. */
        public val hop: Int,
        /** The message text. */
        public val text: String,
    ) : Event
}
