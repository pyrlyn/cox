package cox.core

import cox.protocol.Advisor
import cox.protocol.Archive
import cox.protocol.Checkpointer
import cox.protocol.Config
import cox.protocol.CoreError
import cox.protocol.CoreException
import cox.protocol.Event
import cox.protocol.EventTap
import cox.protocol.ExternalAgent
import cox.protocol.Hook
import cox.protocol.HookEvent
import cox.protocol.HunkReverter
import cox.protocol.Job
import cox.protocol.Level
import cox.protocol.Message
import cox.protocol.Provider
import cox.protocol.ProviderEvent
import cox.protocol.RepoMapper
import cox.protocol.Request
import cox.protocol.Rollout
import cox.protocol.SessionId
import cox.protocol.SessionRow
import cox.protocol.Store
import cox.protocol.StoreError
import cox.protocol.StoreException
import cox.protocol.Submission
import cox.protocol.Tier
import cox.protocol.Tool
import cox.protocol.ToolResult
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlin.time.Clock
import kotlin.time.TimeSource

/** What a session runs on. Every part can be a test double, so the loop itself never does I/O. */
public data class SessionSetup(
    public val config: Config,
    /** Answers every main turn. */
    public val provider: Provider,
    /** The tools the model may call. */
    public val tools: List<Tool>,
    public val store: Store,
    /** Keeps the full output of every tool call. */
    public val archive: Archive,
    /** The working directory, as the model is told and as relative paths are read. */
    public val cwd: String,
    /** The user's home directory, which `~/` in permission rules stands for; `null` leaves `~/` unexpanded. */
    public val home: String? = null,
    /**
     * Whether the tools of this session run an exec call under the configured sandbox. While nothing does, the
     * session is judged as one with full access: a policy that trusts the sandbox would otherwise let a command
     * run unconfined and unasked.
     */
    public val confines: Boolean = false,
    /** Reads and restores files for checkpoints and rewind; `null` means the session keeps no checkpoints. */
    public val checkpointer: Checkpointer? = null,
    /** Puts one review hunk back; `null` refuses a hunk revert. */
    public val hunkReverter: HunkReverter? = null,
    /** The tier main turns run on until a submission changes it. */
    public val tier: Tier = Tier.CODE,
    /** The instruction files, skills index and memory index the instructions block carries. */
    public val stable: Stable = Stable(),
    /** Draws the repo map when `context.repomap_budget_tokens` asks for one; `null` leaves the map out. */
    public val repoMapper: RepoMapper? = null,
    /**
     * The session's hooks: the user's shell hooks and plugin hooks as one chain; `null` runs none. The core asks it
     * at each trigger point and never starts a process itself.
     */
    public val hook: Hook? = null,
    /**
     * The id a new or child session takes; `null` draws one. The assembly picks it ahead when something built before
     * the session must already know it: a plugin's `cox_init` runs before its tools join the session's.
     */
    public val id: SessionId? = null,
    /** The decision-point advisors by plugin id; a point asks only the one `[plugins.decide]` names. */
    public val advisors: Map<String, Advisor> = emptyMap(),
    /** Offered every event once it is in the rollout: the plugins' event tap. */
    public val tap: EventTap? = null,
    /**
     * The provider sections plugins serve, by section name, for a plugin's own model calls. A main turn on one of
     * them gets it as [provider] instead.
     */
    public val pluginProviders: Map<String, Provider> = emptyMap(),
    /**
     * The external agents granted plugins declared, one driver each, in plugin id order: what a subagent dispatch
     * runs by name (K8). The core starts none of them itself.
     */
    public val externalAgents: List<ExternalAgent> = emptyList(),
    /** Measures how long a thought and a tool call took. */
    public val timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
    public val clock: Clock = Clock.System,
)

/**
 * One conversation with a model: submissions go in, events come out.
 *
 * [submit] with a user turn runs the turn and returns when it is over; while it runs, other coroutines submit
 * the interrupt and the approvals it waits for. Turns run one at a time. Everything the session does is told
 * through [events] and written to the rollout first, and its state is the fold of those events, so [resume]
 * brings back a session that sends the same request the live one would have.
 */
public class Session private constructor(
    internal val live: Live,
) {
    private val turns = Mutex()

    /** A plugin's ways back into this session: `cox_invoke_tool`, `cox_model_call` and a decision's call-out. */
    public val plugins: PluginCalls = PluginCalls(live) { !turns.isLocked }

    /** The session's id. */
    public val id: SessionId get() = live.id

    /** The external agents this session may dispatch to by name, as [SessionSetup.externalAgents] gave them. */
    public val externalAgents: List<ExternalAgent> get() = live.setup.externalAgents

    /**
     * The events of the session, in order. The stream is bounded: a turn waits when nobody reads it, so read it
     * while a turn runs.
     */
    public val events: ReceiveChannel<Event> get() = live.events

    /** Takes [submission]. A user turn returns when the turn is done. */
    public suspend fun submit(submission: Submission) {
        when (submission) {
            is Submission.UserTurn -> {
                runTurn(submission)
            }

            Submission.Interrupt -> {
                interrupt()
            }

            is Submission.Approve -> {
                approve(submission)
            }

            is Submission.Answer -> {
                Questions(live).answer(submission)
            }

            is Submission.SetEffort -> {
                live.dial { overrides = overrides.copy(effort = submission.effort) }
                live.emit(Event.StateChanged(live.mode(), submission.effort))
            }

            is Submission.SetPermissionMode -> {
                live.emit(Event.StateChanged(submission.mode, live.dial { overrides.effort }))
            }

            is Submission.RevokeGrant -> {
                revoke(submission)
            }

            is Submission.SwitchModel -> {
                switchModel(submission)
            }

            is Submission.Rewind, Submission.Redo, is Submission.RevertFile, is Submission.RevertHunk -> {
                rewrite { idle -> Rewinder(live, idle).handle(submission) }
            }

            is Submission.Compact -> {
                rewrite { idle -> Compaction.asked(live, idle, submission.focus) }
            }

            is Submission.Command -> {
                rewrite { idle -> live.command(submission, idle) }
            }

            Submission.Shutdown -> {}

            else -> {
                live.unsupported(submission)
            }
        }
    }

    /** Stops the turn that is running: the provider stream, a pending approval and the running tools. */
    public suspend fun interrupt() {
        live.dial { interrupt }.complete(Unit)
    }

    /**
     * Ends the session for good: interrupts the running turn, waits for it, shuts the tools down and closes
     * [events]. Calling it again does nothing.
     */
    public suspend fun end() {
        val already = live.dial { ended.also { ended = true } }
        if (already) return
        withContext(NonCancellable) {
            interrupt()
            // The running turn, if there is one, ends on the interrupt; no other can start any more.
            turns.withLock { }
            HookSite(live).fire(HookEvent.SESSION_END)
            live.setup.tools.forEach { it.shutdown() }
            live.close()
        }
    }

    /** The conversation the next request will send. */
    public suspend fun history(): List<Message> = live.read { messages }

    /** The session-wide grants in force. */
    public suspend fun grants(): List<Grant> = live.read { grants }

    private suspend fun runTurn(input: Submission.UserTurn) {
        turns.withLock {
            val signal = live.interruptSignal()
            if (signal != null) {
                HookSite(live).sessionStart()
                RepoMaps(live).start(signal)
                Turn(live, signal).run(input)
            }
        }
    }

    // Files and history must not move under a running turn; holding the turn lock also keeps one from starting.
    private suspend fun rewrite(work: suspend (idle: Boolean) -> Unit) {
        val idle = turns.tryLock()
        try {
            work(idle)
        } catch (e: StoreException) {
            live.emit(Event.Error(CoreError.Store(e.error), fatal = false))
        } finally {
            if (idle) turns.unlock()
        }
    }

    private suspend fun approve(answer: Submission.Approve) {
        val waiter = live.dial { waiting.remove(answer.callId) }
        if (waiter == null) {
            live.emit(Event.Notice(Level.WARN, "no approval pending for call ${answer.callId}"))
        } else {
            waiter.complete(answer.decision)
        }
    }

    private suspend fun revoke(grant: Submission.RevokeGrant) {
        val held = live.read { grants.any { it.tool == grant.tool && it.subject == grant.subject } }
        live.emit(
            if (held) {
                Event.GrantRevoked(grant.tool, grant.subject)
            } else {
                Event.Notice(Level.WARN, "no session grant ${grant.tool} ${grant.subject}")
            },
        )
    }

    // Main turns move to the tier, on the given model or on the tier's own. The switch is checked before it is
    // made: a tier that cannot be routed leaves the session where it was.
    private suspend fun switchModel(switch: Submission.SwitchModel) {
        val before = live.dial { overrides }
        val model = switch.model
        val models = if (model != null) before.models + (switch.tier to model) else before.models - switch.tier
        val after = before.copy(mainTier = switch.tier, models = models)
        val from = live.routeWith(before, confirmThink = true)
        val to = live.routeWith(after, confirmThink = true)
        if (from is Routed.To && to is Routed.To) {
            live.dial { overrides = after }
            live.emit(Event.ModelSwitched(switch.tier, from.route.model, to.route.model))
        } else {
            val refused = listOf(from, to).filterIsInstance<Routed.Refused>().first().error
            live.emit(Event.Error(CoreError.Config(TIERS_KEY, refused.notice()), fatal = false))
        }
    }

    public companion object {
        private const val TIERS_KEY = "tiers"
        private const val TRUNCATED = "last rollout line was truncated and dropped"
        private const val PATH_SEPARATOR = '/'
        private const val STARTUP = "startup"
        private const val RESUME = "resume"

        /**
         * A new session: its row in the store, then its first event. A permission rule that does not parse
         * throws [PermissionConfigException] before anything is stored.
         */
        public suspend fun open(setup: SessionSetup): Session {
            val permission = permission(setup)
            val id = setup.id ?: SessionId.new()
            setup.store.sessionCreate(row(setup, id, parent = null))
            val session = Session(Live(id, setup, History(), permission))
            session.live.dial { startup = STARTUP }
            session.live.emit(started(setup, id))
            session.live.emit(Event.StateChanged(setup.config.permissions.mode), Reach.ROLLOUT)
            return session
        }

        /**
         * A session that starts from [seed], the events [Lineage] made out of [parent]. They open the rollout
         * of the child after its own first event, and are not sent to [events]: they are the past, not news.
         */
        public suspend fun child(
            setup: SessionSetup,
            parent: SessionId,
            seed: List<Event>,
        ): Session {
            val permission = permission(setup)
            val id = setup.id ?: SessionId.new()
            setup.store.sessionCreate(row(setup, id, parent))
            (listOf(started(setup, id)) + seed).forEach { setup.store.rolloutAppend(id, it) }
            return reopened(Live(id, setup, History.of(seed), permission), truncated = false)
        }

        /**
         * The session of subagent [name], started by [parent] for one task. Its mode can only be narrower than the
         * parent's, now and while it runs, and it starts with none of the parent's grants.
         */
        internal suspend fun subagent(
            setup: SessionSetup,
            parent: Live,
            job: Job,
            name: String,
        ): Session {
            val permission = permission(setup)
            val id = SessionId.new()
            setup.store.sessionCreate(row(setup, id, parent.id).copy(subagent = name))
            val live = Live(id, setup, History(), permission, job, ceiling = parent::mode)
            val models = parent.dial { overrides.models }
            live.dial { overrides = Overrides(models = models) }
            live.emit(started(setup, id), Reach.ROLLOUT)
            live.emit(Event.StateChanged(live.mode()), Reach.ROLLOUT)
            return Session(live)
        }

        // Compiled once per session, before the session leaves a trace, so a broken rule stops it at the start
        // and never surfaces at the first tool call.
        private fun permission(setup: SessionSetup): Permission =
            Permission.compile(setup.config.permissions, setup.home, setup.cwd)

        private fun row(
            setup: SessionSetup,
            id: SessionId,
            parent: SessionId?,
        ): SessionRow =
            SessionRow(
                id = id,
                createdAt = Rollout.timestamp(setup.clock.now().toEpochMilliseconds()),
                cwd = setup.cwd,
                projectSlug = setup.cwd.trimEnd(PATH_SEPARATOR).substringAfterLast(PATH_SEPARATOR),
                parentId = parent,
                rolloutPath = "",
            )

        /**
         * Session [id] as its rollout left it. A last line cut short by a crash is dropped, and the session says
         * so; anything else unreadable is an error of the store.
         */
        public suspend fun resume(
            setup: SessionSetup,
            id: SessionId,
        ): Session {
            val permission = permission(setup)
            val rollout = setup.store.rolloutRead(id)
            if (rollout.events.isEmpty()) throw StoreException(StoreError.NotFound)
            val live = Live(id, setup, History.of(rollout.events), permission)
            live.dial { startup = RESUME }
            return reopened(live, rollout.truncated)
        }

        // The mode a session opens in is recorded every time it opens, so a later resume never falls back to a
        // wider mode than the one the session last ran under. A rollout from before that record opens in the
        // configured mode.
        private suspend fun reopened(
            live: Live,
            truncated: Boolean,
        ): Session {
            val seq = maxOf(live.read { turns }, lastCheckpointTurn(live))
            live.dial { turnSeq = seq }
            val mode = live.mode()
            val session = Session(live)
            session.live.emit(Event.StateChanged(mode), Reach.ROLLOUT)
            session.live.emit(started(live.setup, live.id), Reach.STREAM)
            if (truncated) session.live.emit(Event.Notice(Level.WARN, TRUNCATED), Reach.STREAM)
            return session
        }

        // A rewind numbers the pre-images it writes with a turn no event records; only its rows remember it.
        private suspend fun lastCheckpointTurn(live: Live): Int =
            try {
                live.setup.store
                    .checkpointList(live.id)
                    .maxOfOrNull { it.turn } ?: 0
            } catch (_: StoreException) {
                0
            }

        private fun started(
            setup: SessionSetup,
            id: SessionId,
        ): Event = Event.SessionStarted(id, configDigest = "", cwd = setup.cwd)
    }
}

// The commands that are the session's own; a client answers the others before they come here.
private suspend fun Live.command(
    submission: Submission.Command,
    idle: Boolean,
) {
    val command = submission.command
    if (command.name == RepoMaps.COMMAND) RepoMaps(this).command(command.args, idle) else unsupported(submission)
}

private suspend fun Live.unsupported(submission: Submission) {
    emit(Event.Notice(Level.WARN, "${submission::class.simpleName} is not supported yet"))
}
