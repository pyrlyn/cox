package cox.core

import cox.protocol.CallId
import cox.protocol.Content
import cox.protocol.DecidedBy
import cox.protocol.Decision
import cox.protocol.Event
import cox.protocol.Hook
import cox.protocol.HookEvent
import cox.protocol.HookOutcome
import cox.protocol.ItemId
import cox.protocol.Level
import cox.protocol.PermissionMode
import cox.protocol.Role
import cox.protocol.Source
import cox.protocol.StopReason
import cox.protocol.Submission
import cox.protocol.TaskId
import cox.protocol.Tier
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolOutput
import cox.protocol.denied
import cox.protocol.formatUsd
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * One task handed from [parent] to a session of its own, run to its end.
 *
 * The subagent judges its own calls with the parent's rules, approval policy and sandbox, in a mode that is never
 * wider than the parent's. Nobody reads its event stream but this class: a question it has for the person is raised on
 * the parent's stream under the subagent's name, and everything else stays in its own rollout.
 */
internal class Subagent(
    private val parent: Live,
    private val preset: SubagentPreset,
    private val tools: List<Tool>,
) {
    private val task = TaskId.new()

    /** Runs [text] and answers what the subagent wrote last. Cancelling the caller stops the subagent first. */
    suspend fun run(
        text: String,
        budgetUsd: Double?,
        cx: ToolCx,
    ): ToolOutput {
        val share = Share.of(parent, budgetUsd)
        val name = "${preset.name}-${parent.dial { ++subagentSeq }}"
        val label = "${preset.name}: ${text.trim().lineSequence().first().take(LABEL_CHARS)}"
        var spent = Spent()
        try {
            announce(label)
            val narrowed = Narrowed(parent, preset)
            val tier = narrowed.tier()
            val child = Session.subagent(setup(share.usd, tier, narrowed.mode()), parent, preset.job, name)
            parent.emit(Event.TaskCreated(task, label, tier))
            val seen = Seen(child, name, cx)
            try {
                return drive(child, seen, text, confirmThink = tier == Tier.THINK, share.usd)
            } finally {
                spent = Spent(child.live.dial { spentUsd }, seen.costUsd)
                finished(label, spent.costUsd)
            }
        } finally {
            share.giveBack(spent.countedUsd)
        }
    }

    private suspend fun announce(label: String) {
        val outcome = HookSite(parent).fire(HookEvent.SUBAGENT_START, payload(label))
        if (outcome is HookOutcome.Block) throw denied("subagent blocked by hook: ${outcome.reason}")
    }

    private suspend fun finished(
        label: String,
        costUsd: Double,
    ) {
        withContext(NonCancellable) {
            parent.emit(Event.TaskCompleted(task, ItemId.new(), costUsd))
            HookSite(parent).fire(HookEvent.SUBAGENT_STOP, payload(label))
        }
    }

    private fun payload(label: String): JsonObject =
        buildJsonObject {
            put("task", task.value)
            put("label", label)
            put("preset", preset.name)
        }

    private fun setup(
        budgetUsd: Double,
        tier: Tier,
        mode: PermissionMode,
    ): SessionSetup {
        val setup = parent.setup
        val config = setup.config
        val instructions =
            listOf(
                setup.stable.instructions,
                preset.prompt,
            ).filter { it.isNotEmpty() }.joinToString("\n")
        // The indexes name what `skill` and `memory_get` read, which a subagent with its own tool list may not have.
        val stable = if (preset.tools.isEmpty()) setup.stable else Stable()
        return setup.copy(
            config =
                config.copy(
                    core = config.core.copy(maxTurns = minOf(MAX_TURNS, config.core.maxTurns)),
                    budget = config.budget.copy(sessionUsd = budgetUsd),
                    permissions = config.permissions.copy(mode = mode),
                ),
            tools = tools,
            // The parent's `agent` call is checkpointed as a whole, like a command, so a rewind undoes this work too.
            checkpointer = null,
            hunkReverter = null,
            tier = tier,
            stable = stable.copy(instructions = instructions),
            // A subagent is given one task to look into, not the repository.
            repoMapper = null,
            hook = setup.hook?.let(::ToolHooksOnly),
            id = null,
            tap = null,
            externalAgents = emptyList(),
        )
    }

    private suspend fun drive(
        child: Session,
        seen: Seen,
        text: String,
        confirmThink: Boolean,
        budgetUsd: Double,
    ): ToolOutput {
        coroutineScope {
            // Reads to the very end, also when the caller is cancelled: a session whose stream nobody reads cannot
            // finish its turn.
            launch(start = CoroutineStart.UNDISPATCHED) {
                withContext(NonCancellable) {
                    for (event in child.events) seen.take(event, this@coroutineScope)
                }
            }
            try {
                child.submit(Submission.UserTurn(text, emptyList(), confirmThink))
            } finally {
                child.end()
            }
        }
        return answer(child, seen, budgetUsd)
    }

    private suspend fun answer(
        child: Session,
        seen: Seen,
        budgetUsd: Double,
    ): ToolOutput {
        val text =
            child
                .history()
                .filter { it.role == Role.ASSISTANT }
                .map { message -> message.content.filterIsInstance<Content.Text>().joinToString("\n") { it.text } }
                .lastOrNull { it.isNotBlank() }
                .orEmpty()
        val (ok, problem) =
            when (val stop = seen.stop) {
                StopReason.EndTurn -> true to ""
                StopReason.MaxTurns -> true to "stopped at its limit of ${child.live.setup.config.core.maxTurns} calls"
                StopReason.Budget -> true to "stopped at its budget of \$${formatUsd(budgetUsd)}"
                StopReason.Error -> false to "failed: ${seen.error}"
                is StopReason.Refusal -> false to "was refused: ${stop.detail}"
                StopReason.Interrupted, null -> false to "was interrupted"
            }
        val output =
            when {
                !ok -> "the subagent $problem"
                text.isBlank() -> "the subagent ${problem.ifEmpty { "ended" }} without an answer"
                problem.isEmpty() -> text
                else -> "[the subagent $problem; this is the last it wrote, not a finished answer]\n$text"
            }
        return ToolOutput(output, isError = !ok || text.isBlank(), structured = structured(child, seen))
    }

    private fun structured(
        child: Session,
        seen: Seen,
    ): JsonObject =
        buildJsonObject {
            put("task", task.value)
            put("preset", preset.name)
            put("session", child.id.value)
            put("calls", seen.calls)
            put("cost_usd", seen.costUsd)
        }

    /** What the parent takes from the subagent's events. */
    private inner class Seen(
        private val child: Session,
        private val name: String,
        private val cx: ToolCx,
    ) {
        var stop: StopReason? = null
        var error = "unknown error"
        var costUsd = 0.0
        var calls = 0

        suspend fun take(
            event: Event,
            scope: CoroutineScope,
        ) {
            when (event) {
                is Event.TurnDone -> {
                    stop = event.stop
                }

                is Event.Error -> {
                    error = event.error.describe()
                }

                is Event.Usage -> {
                    costUsd += event.usage.costUsd
                    calls += 1
                }

                is Event.ToolCallRequested -> {
                    cx.output("$name: ${event.call.name} ${event.call.subject}\n")
                }

                is Event.ApprovalRequired -> {
                    scope.launch { relay(event) }
                }

                // No tool that asks the person is lent; should one ask all the same, it is told that nobody answered.
                is Event.QuestionAsked -> {
                    child.submit(Submission.Answer(event.callId, text = null))
                }

                is Event.Notice -> {
                    if (event.level == Level.WARN || event.level == Level.SECURITY) {
                        parent.emit(Event.Notice(event.level, "$name: ${event.text}"))
                    }
                }

                else -> {}
            }
        }

        // The prompt gets an id of its own on the parent's side, so no answer can reach a call it was not given for.
        // The parent's fold keeps no grant from it; the subagent's does, and that ends with the subagent.
        private suspend fun relay(asked: Event.ApprovalRequired) {
            val shown = asked.call.copy(id = CallId.new())
            val answer = CompletableDeferred<Decision>()
            parent.dial { waiting[shown.id] = answer }
            var decision: Decision = Decision.Deny(INTERRUPTED)
            try {
                parent.emit(Event.ApprovalRequired(shown, asked.why, Source(child.id, name, preset.name)))
                decision = answer.await()
            } finally {
                parent.dial { waiting.remove(shown.id) }
                parent.emit(Event.ApprovalDecided(shown.id, decision, DecidedBy.USER))
            }
            child.submit(Submission.Approve(asked.call.id, decision))
        }
    }

    private class Spent(
        // What counts against the parent's cap; a cheap call may not.
        val countedUsd: Double = 0.0,
        val costUsd: Double = 0.0,
    )

    private companion object {
        // Provider calls one task may take, when the session's own limit is not lower.
        const val MAX_TURNS = 30
        const val LABEL_CHARS = 60
        const val INTERRUPTED = "interrupted"
    }
}

/** What [preset] asks for, cut to what [parent] has; the person is told when that is less. */
private class Narrowed(
    private val parent: Live,
    private val preset: SubagentPreset,
) {
    suspend fun mode(): PermissionMode {
        val own = parent.mode()
        val asked = preset.mode ?: own
        val mode = Permission.narrower(own, asked)
        if (asked != mode) tell("the ${asked.titleName()} mode, runs in ${mode.titleName()}")
        return mode
    }

    suspend fun tier(): Tier {
        val own = parent.dial { routed ?: overrides.mainTier } ?: parent.setup.tier
        val asked = preset.tier ?: own
        if (asked > own) tell("the ${asked.titleName()} tier, runs on ${own.titleName()}")
        return minOf(asked, own)
    }

    private suspend fun tell(what: String) {
        parent.emit(Event.Notice(Level.INFO, "`${preset.name}` asks for $what, as this session does"))
    }
}

/**
 * A subagent's place among those that run at once and its part of the budget, set aside while it runs, so several
 * started together can never be promised more than the session has left.
 */
private class Share private constructor(
    private val parent: Live,
    val usd: Double,
) {
    /** Frees the place and the part; what the subagent [spentUsd] is the parent's spending. */
    suspend fun giveBack(spentUsd: Double) {
        parent.dial {
            subagents -= 1
            lentUsd = if (subagents == 0) 0.0 else lentUsd - usd
            this.spentUsd += spentUsd
        }
    }

    companion object {
        // What a subagent may spend when the call does not say: a quarter of what is left.
        private const val DEFAULT_PART = 0.25

        suspend fun of(
            parent: Live,
            requestedUsd: Double?,
        ): Share {
            val most = parent.setup.config.core.maxConcurrentSubagents
            val cap = parent.setup.config.budget.sessionUsd
            val (usd, refusal) =
                parent.dial {
                    val left = (cap - spentUsd - lentUsd).coerceAtLeast(0.0)
                    val usd = requestedUsd?.coerceIn(0.0, left) ?: (left * DEFAULT_PART)
                    val refusal =
                        when {
                            subagents >= most -> "$subagents of at most $most subagents already run"

                            // Written so that a cap that is not a number refuses too.
                            !(usd > 0.0) -> "no budget left for a subagent"

                            else -> null
                        }
                    if (refusal == null) {
                        subagents += 1
                        lentUsd += usd
                    }
                    usd to refusal
                }
            if (refusal != null) throw denied(refusal)
            return Share(parent, usd)
        }
    }
}

/**
 * The parent's hooks in a subagent: those about tool calls, so what a hook forbids the parent it forbids here too. The
 * ones about a person's prompt and session stay silent; `SubagentStart` and `SubagentStop` stand for them.
 */
private class ToolHooksOnly(
    private val hook: Hook,
) : Hook {
    override fun interested(event: HookEvent): Boolean = event !in PERSONAL && hook.interested(event)

    override suspend fun run(
        event: HookEvent,
        payload: JsonElement,
    ): HookOutcome = if (event in PERSONAL) HookOutcome.Continue else hook.run(event, payload)

    private companion object {
        val PERSONAL =
            setOf(HookEvent.USER_PROMPT_SUBMIT, HookEvent.STOP, HookEvent.SESSION_START, HookEvent.SESSION_END)
    }
}
