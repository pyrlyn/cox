package cox.protocol

import cox.pluginapi.Advice
import cox.pluginapi.Question
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonElement
import kotlin.time.Duration

// The seams of the core loop. The loop reaches a model, a tool, a database and a hook runner only through these,
// so every one of them can be a test double and the loop itself never opens a socket, a file or a process.

/** A model backend. */
public interface Provider {
    /** Which backend this is; the usage ledger records it. */
    public val id: ProviderId

    /** What the backend can do. */
    public val capabilities: Caps

    /** Whether [model] takes image content on this backend. */
    public fun acceptsImages(model: ModelId): Boolean = false

    /**
     * One call, as a cold flow of its events. Collecting it makes the call; cancelling the collector cancels the
     * call. A failure is a [ProviderException], or a [ProviderEvent.Error] as the last event. The usage of the
     * call arrives as a [ProviderEvent.Usage].
     */
    public fun stream(request: Request): Flow<ProviderEvent>

    /** The size of [request] in tokens: the backend's own count when it has one, an estimate otherwise. */
    public suspend fun countTokens(request: Request): Int
}

/** One tool the model may call. */
public interface Tool {
    /** The tool's advertised shape. */
    public val spec: ToolSpec

    /** What permission rules match on for this input: a path, a command line, a URL. */
    public fun subject(input: JsonElement): String

    /** The simple commands a shell subject splits into; `null` means the subject is one unit. */
    public fun segments(input: JsonElement): Segments? = null

    /** The risk of this call; a tool may rate one input higher than another. */
    public fun risk(input: JsonElement): Risk = spec.risk

    /**
     * The paths this call writes, so two calls on the same file never run at once. `null` means the tool cannot
     * say, and a call that is not read-only then runs alone.
     */
    public fun touches(input: JsonElement): List<String>? = null

    /**
     * Runs the call. Cancelling the caller is the interrupt: release what the call holds in `finally`. A failure
     * the model should read is a [ToolException] or an output with [ToolOutput.isError] set.
     */
    public suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput

    /** Releases what the tool keeps between calls. Called once, when the session ends. */
    public suspend fun shutdown() {}
}

/**
 * Where a tool call may reach. It is not part of the call's input and gives a tool nothing to pass a trust guard
 * with: a path still goes through confinement and a command through the sandbox.
 */
public data class Workspace(
    /** The session's working directory, which a relative path is read against. */
    public val cwd: String,
    /** The roots a path must stay under to be read. */
    public val roots: List<String>,
    /** The roots a call may change. An isolated worktree leaves the main checkout out of this set. */
    public val writableRoots: List<String> = roots,
    /** The sandbox settings a command runs under. */
    public val sandbox: SandboxPolicy = SandboxPolicy(),
)

/** What a running tool call may use. */
public class ToolCx(
    /** The session the call runs in. */
    public val session: SessionId,
    /** The call itself. */
    public val call: CallId,
    /** Where the call may read, write and run. */
    public val workspace: Workspace,
    /** Where a tool stores output it does not hand back. */
    public val archive: Archive,
    /** Streams one chunk of output to the surface while the call runs. */
    public val output: suspend (String) -> Unit,
    /** The way to the person the session talks to; `null` when nobody can be asked. */
    public val relay: Relay? = null,
)

/** How a running tool call reaches the person the session talks to. */
public fun interface Relay {
    /**
     * Raises [question] for [call] with the suggested [options] and waits for the reply; `null` means the person
     * dismissed it. Cancelling the caller withdraws the question.
     */
    public suspend fun ask(
        call: CallId,
        question: String,
        options: List<String>,
    ): String?
}

/**
 * Draws the repo map: the files of the workspace with the definitions each holds, the recently changed ones first. The
 * core asks for it at the moments [RepoMapReason] names and never looks at the tree itself.
 */
public fun interface RepoMapper {
    /**
     * The map of [workspace] in at most [budgetBytes] bytes of UTF-8 and one closing line, or an empty text when there
     * is nothing to show. A file is opened, shown and counted only when [admits] takes its path, which is relative to
     * the working directory. Never throws for a file or a tree it cannot read: that is left out.
     */
    public suspend fun map(
        workspace: Workspace,
        budgetBytes: Int,
        admits: (path: String) -> Boolean,
    ): String
}

/** The tool-output archive: full outputs live here, the model reads a pointer. */
public interface Archive {
    /** Stores one output and returns its id. */
    public suspend fun put(put: ArchivePut): ArchiveId

    /** Returns the bytes stored under [id]. */
    public suspend fun get(id: ArchiveId): ByteArray
}

/** The session database, as far as the loop writes to it. Every failure is a [StoreException]. */
public interface Store {
    /** Records a new session. */
    public suspend fun sessionCreate(row: SessionRow)

    /** Appends one event to the session's rollout and returns its sequence number, from 1. */
    public suspend fun rolloutAppend(
        session: SessionId,
        event: Event,
    ): Long

    /** Every event of the session's rollout, in order. */
    public suspend fun rolloutRead(session: SessionId): RolloutRead

    /** Records one provider call in the usage ledger. */
    public suspend fun usageInsert(row: UsageRow)

    /**
     * Indexes one model-visible text of turn [turn] for session search. The rollout stays the record, so the loop
     * ignores a failure here: a broken index degrades search, never a turn.
     */
    public suspend fun rolloutIndex(
        session: SessionId,
        turn: Int,
        text: String,
    )

    /** Records one checkpoint row; written before the [Event.Checkpoint] that announces it, never after. */
    public suspend fun checkpointInsert(row: CheckpointRow)

    /** Every checkpoint row of [session], in the order written. */
    public suspend fun checkpointList(session: SessionId): List<CheckpointRow>
}

/** A hook runner: user-configured programs that may watch or veto what the loop does. */
public interface Hook {
    /** Whether any hook listens for [event]; lets the loop skip building a payload nobody reads. */
    public fun interested(event: HookEvent): Boolean

    /** Runs the hooks for [event]. A hook that fails to run comes back as [HookOutcome.Failed], never thrown. */
    public suspend fun run(
        event: HookEvent,
        payload: JsonElement,
    ): HookOutcome
}

/** The row of one session. */
public data class SessionRow(
    /** The session's id. */
    public val id: SessionId,
    /** RFC 3339 creation time. */
    public val createdAt: String,
    /** The working directory the session started in. */
    public val cwd: String,
    /** The project slug memory and config are looked up by. */
    public val projectSlug: String,
    /** The session's title, once it has one. */
    public val title: String? = null,
    /** The session this one was forked or handed off from, or the parent of a subagent. */
    public val parentId: SessionId? = null,
    /** Where the session's JSONL rollout lives. */
    public val rolloutPath: String,
    /** The subagent's name when the session is one, such as `explore-1`; `null` for a session the user talks to. */
    public val subagent: String? = null,
)

/** The ledger row of one provider call. A cost that is not a row here does not exist. */
public data class UsageRow(
    /** The session the call belongs to. */
    public val session: SessionId,
    /** The call's number within the session, from 1. */
    public val turn: Int,
    /** The job the call served. */
    public val job: Job,
    /** The tier it was routed to. */
    public val tier: Tier,
    /** The backend that served it. */
    public val provider: ProviderId,
    /** The model that served it. */
    public val model: ModelId,
    /** The effort the router settled on, after clamping to what the model supports. */
    public val effort: Effort?,
    /** Tokens, cost and latency. */
    public val usage: Usage,
)

/** One output on its way into the archive: the full bytes, before the model sees a shortened form. */
public class ArchivePut(
    /** The session the call ran in. */
    public val session: SessionId,
    /** The call the output belongs to. */
    public val call: CallId,
    /** The tool's name. */
    public val tool: String,
    /** The call's subject, if any. */
    public val subject: String?,
    /** The full output. */
    public val bytes: ByteArray,
)

/** A provider failure in flight. */
public class ProviderException(
    public val error: ProviderError,
    cause: Throwable? = null,
) : Exception(error.describe(), cause)

/** A session failure in flight, for a caller outside the loop: a plugin's tool or model call. */
public class CoreException(
    public val error: CoreError,
    cause: Throwable? = null,
) : Exception(error.describe(), cause)

/**
 * One source of decision-point advice: the plugin `[plugins.decide]` names for a point. The core asks, applies the
 * point's one-way rule itself and keeps the decision; an advisor only answers.
 */
public interface Advisor {
    /** The plugin id `[plugins.decide]` names it by. */
    public val id: String

    /**
     * Advice for [question] within [budget], or silence (`null`): a point not granted, a failure, a late or
     * ill-fitting answer. Never throws; the core falls back to its static pick on silence.
     */
    public suspend fun advise(
        question: Question,
        budget: Duration,
    ): Advice?
}

/**
 * Where a session offers each event it records, with its rollout sequence number, once it is in the rollout (the
 * archive's `EventTap`). Called while the session's event log is locked, so it must queue and return, never wait
 * and never emit.
 */
public fun interface EventTap {
    public fun offer(
        seq: Long,
        event: Event,
    )
}

/** A tool failure in flight. */
public class ToolException(
    public val error: ToolError,
) : Exception(error.describe())

/** A store failure in flight. */
public class StoreException(
    public val error: StoreError,
    cause: Throwable? = null,
) : Exception(error.describe(), cause)
