package cox.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A submission into the core state machine: everything a surface can ask the core to do. */
@Serializable
public sealed interface Submission {
    /** Start, or continue, a turn with user text. */
    @Serializable
    @SerialName("user_turn")
    public data class UserTurn(
        /** The submitted text. */
        public val text: String,
        /** Attached files and images. */
        public val attachments: List<Attachment>,
        /**
         * `true` runs this one turn on the think tier and confirms its gate; the next turn without it goes
         * back to the session's tier.
         */
        @SerialName("confirm_think") public val confirmThink: Boolean,
    ) : Submission

    /** Answer a pending approval request. */
    @Serializable
    @SerialName("approve")
    public data class Approve(
        /** The call being decided. */
        @SerialName("call_id") public val callId: CallId,
        /** The decision. */
        public val decision: Decision,
    ) : Submission

    /** The person's reply to a question the model asked. */
    @Serializable
    @SerialName("answer")
    public data class Answer(
        /** The `ask_user` call being answered. */
        @SerialName("call_id") public val callId: CallId,
        /** The answer; `null` dismisses the question unanswered. */
        public val text: String? = null,
    ) : Submission

    /** Cancel the running turn; tools get the shared cancellation token. */
    @Serializable
    @SerialName("interrupt")
    public data object Interrupt : Submission

    /** Compact the session now, optionally focused on something specific. */
    @Serializable
    @SerialName("compact")
    public data class Compact(
        /** What the summary should emphasise, if given. */
        public val focus: String? = null,
    ) : Submission

    /** Change the tier's model for the rest of the session. */
    @Serializable
    @SerialName("switch_model")
    public data class SwitchModel(
        /** Which tier to change. */
        public val tier: Tier,
        /** The model to switch to; `null` restores the tier's configured default. */
        public val model: ModelId? = null,
    ) : Submission

    /**
     * The effort every main-turn call runs at for the rest of the session, clamped to what the routed model
     * supports; `null` restores the tier default.
     */
    @Serializable
    @SerialName("set_effort")
    public data class SetEffort(
        /** The level, or `null` for the tier default. */
        public val effort: Effort? = null,
    ) : Submission

    /** Change the active permission mode. */
    @Serializable
    @SerialName("set_permission_mode")
    public data class SetPermissionMode(
        /** The new mode. */
        public val mode: PermissionMode,
    ) : Submission

    /**
     * Revoke a session-wide grant: the next call it covered goes back through the rules and asks. The core
     * answers with a grant-revoked event, which resume replays, so the grant stays gone.
     */
    @Serializable
    @SerialName("revoke_grant")
    public data class RevokeGrant(
        /** The grant's tool. */
        public val tool: String,
        /** The grant's subject prefix. */
        public val subject: String,
    ) : Submission

    /** A slash command the surface parsed but did not resolve itself. */
    @Serializable
    @SerialName("command")
    public data class Command(
        /** The parsed command. */
        public val command: SlashCommand,
    ) : Submission

    /** A hook runner's result for a hook the core is waiting on. */
    @Serializable
    @SerialName("hook_result")
    public data class HookResult(
        /** The hook invocation's id. */
        @SerialName("hook_id") public val hookId: String,
        /** The outcome. */
        public val outcome: HookOutcome,
    ) : Submission

    /** Restore the workspace, the conversation or both to the start of a turn. */
    @Serializable
    @SerialName("rewind")
    public data class Rewind(
        /** The turn to go back to; that turn and later ones are undone. */
        @SerialName("to_turn") public val toTurn: Int,
        /** Write every pre-image since that turn back into the workspace. */
        public val code: Boolean,
        /** Drop the conversation from that turn on; append-only, so a marker rather than an edit. */
        public val conversation: Boolean,
    ) : Submission

    /** Put back the files the last rewind restored, when nothing has happened since. One step. */
    @Serializable
    @SerialName("redo")
    public data object Redo : Submission

    /**
     * Revert one file: write back its pre-image from before the turn first touched it, checkpointing its
     * current bytes first so the revert can itself be undone. Nothing else changes.
     */
    @Serializable
    @SerialName("revert_file")
    public data class RevertFile(
        /** Relative to the session's cwd or absolute; confined to the workspace roots like a tool's path. */
        public val path: String,
        /** The turn to go back before. */
        @SerialName("to_turn") public val toTurn: Int,
    ) : Submission

    /**
     * Put one review hunk back: the hunk of the file's net diff, from its first pre-image since the turn to its
     * bytes on disk, written back to the pre-image's lines alone. The current bytes are checkpointed first; a
     * file whose digest is no longer [nowDigest] is left as it is, with a notice.
     */
    @Serializable
    @SerialName("revert_hunk")
    public data class RevertHunk(
        /** Relative to the session's cwd or absolute; confined to the workspace roots like a tool's path. */
        public val path: String,
        /** The turn whose pre-image the diff starts from. */
        @SerialName("to_turn") public val toTurn: Int,
        /** The hunk's index in the review diff, from 0. */
        public val hunk: Int,
        /** Digest of the bytes the review diffed. */
        @SerialName("now_digest") public val nowDigest: String,
    ) : Submission

    /** Detach a running shell or agent call into a background task; the model gets a pointer result. */
    @Serializable
    @SerialName("background")
    public data class Background(
        /** The running call to detach. */
        @SerialName("call_id") public val callId: CallId,
    ) : Submission

    /**
     * A composer `!` line: the shell runs under the same hooks, permission engine and sandbox as a model call.
     * Only [share] lets the output into history; otherwise the next request is byte-identical to the one before.
     */
    @Serializable
    @SerialName("user_shell")
    public data class UserShell(
        /** The command line, without the `!` or `!!`. */
        public val command: String,
        /** `!!`: append the output to history for the model. */
        public val share: Boolean,
    ) : Submission

    /**
     * A composer `@name task` line: runs subagent `name` through the agent tool on the model's own path (hooks,
     * permission engine, budget, agent slots). The line and the answer join history at its tail.
     */
    @Serializable
    @SerialName("user_agent")
    public data class UserAgent(
        /** A preset, agent definition or external agent name. */
        public val name: String,
        /** What the subagent is asked to do. */
        public val task: String,
    ) : Submission

    /** Wind down the session cleanly. */
    @Serializable
    @SerialName("shutdown")
    public data object Shutdown : Submission

    /**
     * Rename the session. The core answers with a title event marked as set by the user, which a generated
     * title never replaces.
     */
    @Serializable
    @SerialName("rename")
    public data class Rename(
        /** The new title; the core keeps its first line, sanitized. */
        public val title: String,
    ) : Submission

    /**
     * A follow-up for a background task. Only ever submitted to the parent session: a `null` [from] is the
     * parent or user, a task id a sibling relayed through the parent. [hop] is set only by the parent and never
     * trusted from a tool call.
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
    ) : Submission
}
