package cox.core

import cox.protocol.ArchiveRef
import cox.protocol.CallId
import cox.protocol.CompactReason
import cox.protocol.Content
import cox.protocol.Event
import cox.protocol.HookEvent
import cox.protocol.HookOutcome
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.Job
import cox.protocol.Level
import cox.protocol.Message
import cox.protocol.ModelId
import cox.protocol.Request
import cox.protocol.Role
import cox.tokens.estimate
import kotlinx.coroutines.Deferred
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Compaction: one summary takes the place of every turn but the last `context.keep_turns`.
 *
 * It only appends. The rollout keeps every event, and the fold of [Event.Compacted] is what shortens the conversation,
 * so a resumed session has the one the live session had. Whatever goes wrong is a notice and the conversation stays:
 * a session that cannot be compacted still runs.
 */
internal class Compaction(
    private val live: Live,
    private val interrupt: Deferred<Unit>,
) {
    private val setup = live.setup
    private val context = setup.config.context

    /** Whether [request] is so close to the [window] of its model that the conversation should be compacted first. */
    suspend fun due(
        request: Request,
        window: Int?,
    ): Boolean {
        if (window == null || estimate(request).tokens < context.compactAt * window) return false
        // A failure would repeat with every call of the turn, so the next turn tries again.
        return live.dial { compactionFailedIn != turnSeq } && split() != null
    }

    /** Compacts the conversation and says whether it is shorter now. */
    suspend fun run(
        reason: CompactReason,
        focus: String? = null,
    ): Boolean {
        val told = payload(reason, focus)
        val blocked = HookSite(live).fire(HookEvent.PRE_COMPACT, told) as? HookOutcome.Block
        val split = split()
        val refusal =
            when {
                blocked != null -> "skipped by hook: ${blocked.reason}"
                split == null -> "has nothing to do: the last ${context.keepTurns} turn(s) are always kept"
                overBudget() -> "not run: the session budget is spent"
                else -> null
            }
        if (refusal != null || split == null) return gaveUp(refusal.orEmpty())
        return when (val summary = Summariser(live, interrupt).summarise(split.old, split.archives, focus)) {
            Summarised.Interrupted -> {
                false
            }

            is Summarised.Failed -> {
                gaveUp("failed, the conversation is kept: ${summary.why}")
            }

            is Summarised.Done -> {
                record(split, summary.text, reason)
                HookSite(live).fire(HookEvent.POST_COMPACT, told)
                true
            }
        }
    }

    private suspend fun gaveUp(why: String): Boolean {
        live.dial { compactionFailedIn = turnSeq }
        live.emit(Event.Notice(Level.WARN, "compaction $why"))
        return false
    }

    private suspend fun record(
        split: Split,
        summary: String,
        reason: CompactReason,
    ) {
        val item = ItemId.new()
        val text = "$HEAD${split.dropped.size} earlier turn(s)]\n\n$summary"
        val after = listOf(Message(Role.USER, listOf(Content.Text(text)))) + split.kept
        live.emit(Event.ItemStarted(item, ItemKind.Summary(text)))
        live.emit(Event.ItemDone(item))
        live.emit(Event.Compacted(item, split.dropped, tokens(split.old + split.kept), tokens(after), reason))
        // The results that a pointer would name are in the turns that went.
        live.dial { dedup.clear() }
        // The provider reads the prefix anew anyway, so this is when a newer map costs nothing extra.
        RepoMaps(live).afterCompaction(interrupt)
    }

    private class Split(
        val dropped: List<ItemId>,
        val old: List<Message>,
        val kept: List<Message>,
        val archives: Map<CallId, ArchiveRef>,
    )

    // The running turn is always kept: its prompt is what the model works on.
    private suspend fun split(): Split? =
        live.read {
            val turns = turnMarks.size - context.keepTurns.coerceAtLeast(1)
            if (turns <= 0) return@read null
            val cut = turnMarks[turns].index
            val dropped = turnPrompts.take(turns).filterNotNull()
            Split(dropped, messages.take(cut), messages.drop(cut), archives).takeIf { dropped.isNotEmpty() }
        }

    private suspend fun overBudget(): Boolean {
        val budget = setup.config.budget
        val spent = live.dial { spentUsd }
        return Budget.decide(spent, budget.sessionUsd, budget.warnAt, alreadyWarned = true) == Budget.Decision.STOP
    }

    // Claude Code's hook matchers know `auto` and `manual`.
    private fun payload(
        reason: CompactReason,
        focus: String?,
    ): JsonObject =
        buildJsonObject {
            put("trigger", if (reason == CompactReason.MANUAL) "manual" else "auto")
            put("focus", focus)
        }

    private fun tokens(messages: List<Message>): Int = estimate(bare(messages)).tokens

    private fun bare(messages: List<Message>): Request {
        val tier = setup.config.tiers[setup.tier]
        return Request(
            tier = setup.tier,
            job = Job.Main,
            model = ModelId(tier.model),
            system = emptyList(),
            tools = emptyList(),
            messages = messages,
            effort = tier.effort,
            maxTokens = 0,
            thinking = tier.thinking,
            cacheBreakpoints = emptyList(),
            stopSequences = emptyList(),
        )
    }

    companion object {
        private const val HEAD = "[Compacted summary of "

        /** `/compact`. A turn that runs, which [idle] rules out, compacts by itself when it has to. */
        suspend fun asked(
            live: Live,
            idle: Boolean,
            focus: String?,
        ) {
            if (!idle) {
                live.emit(Event.Notice(Level.WARN, "cannot compact while a turn is running"))
                return
            }
            val signal = live.interruptSignal()
            if (signal != null) Compaction(live, signal).run(CompactReason.MANUAL, focus)
        }
    }
}
