package cox.core

import cox.protocol.ArchiveId
import cox.protocol.ArchiveRef
import cox.protocol.CallId
import cox.protocol.Content
import cox.protocol.Decision
import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.Job
import cox.protocol.Message
import cox.protocol.PermissionMode
import cox.protocol.Role
import cox.protocol.StopReason
import cox.protocol.ToolCall

/**
 * What a session knows, as a fold of its events.
 *
 * The live loop and resume both go through [apply]: the loop feeds every event it records, resume feeds the
 * rollout back. A resumed session therefore sends the request the live one would have sent, because there is one
 * way to turn events into messages and no second copy of the state to drift from it.
 */

public class History {
    private val log = ArrayList<Message>()

    // Tool results, and the images beside them, wait here until the batch is over: a provider wants every result of
    // one assistant message in a single user message.
    private val pending = ArrayList<Content>()

    // The calls the model asked for that have not reported back, in the order asked.
    private val unanswered = LinkedHashSet<CallId>()
    private val open = HashMap<ItemId, ItemKind>()
    private val calls = HashMap<CallId, ToolCall>()
    private val held = ArrayList<Grant>()
    private val refs = LinkedHashMap<CallId, ArchiveRef>()
    private val discovered = LinkedHashSet<String>()

    // Where each main turn starts in the log, for a rewind that cuts the conversation.
    private val marks = TurnMarks()

    /** The ordinal of the last turn that started. */
    public var turns: Int = 0
        private set

    /** The permission mode the session last recorded; `null` when it never changed from the configured one. */
    public var permissionMode: PermissionMode? = null
        private set

    /** The archive row of the repo map in the system prompt; `null` while there was none. */
    public var repoMap: ArchiveId? = null
        private set

    /** Where the messages of the current turn begin in [messages]. */
    public var turnStart: Int = 0
        private set

    /** The conversation the next request sends, results of a finished tool batch included. */
    public val messages: List<Message>
        get() = if (pending.isEmpty()) log.toList() else log + batch(pending)

    /** The session-wide grants in force, in the order they were given. */
    public val grants: List<Grant>
        get() = held.toList()

    /** Where each main turn still in the conversation starts, oldest first. */
    internal val turnMarks: List<TurnMark>
        get() = marks.all

    /** The item that holds the prompt of each turn in [turnMarks]; null for one that never got its prompt. */
    internal val turnPrompts: List<ItemId?>
        get() = marks.prompts

    /** Where the full output of every finished call was archived. */
    public val archives: Map<CallId, ArchiveRef>
        get() = refs.toMap()

    /**
     * The deferred tools the model found through `tool_search`, in the order it found them. They stay for the whole
     * session, a rewind of the conversation included: taking one out again would only re-cache the prefix.
     */
    public val foundTools: List<String>
        get() = discovered.toList()

    /** Takes [event] into account. */
    public fun apply(event: Event) {
        when (event) {
            is Event.TurnStarted -> {
                startTurn(event)
            }

            is Event.ItemStarted, is Event.TextDelta, is Event.ItemDone -> {
                item(event)
            }

            is Event.ToolCallRequested, is Event.ToolCallDone -> {
                call(event)
            }

            is Event.ApprovalRequired, is Event.ApprovalDecided, is Event.GrantRevoked -> {
                grant(event)
            }

            is Event.StateChanged -> {
                permissionMode = event.mode
            }

            is Event.RepoMapBuilt -> {
                repoMap = event.archive
            }

            is Event.ModelSwitched -> {
                log.forgetThinking()
            }

            is Event.TurnDone -> {
                settle()
                open.clear()
            }

            is Event.Checkpoint -> {
                marks.checkpoint(event.turn, event.files.size)
            }

            is Event.Rewound, is Event.Compacted -> {
                shorten(event)
            }

            else -> {}
        }
    }

    // The rollout keeps every line, so what shortens the conversation is the fold's to replay.
    private fun shorten(event: Event) {
        when (event) {
            // The user's cut: the conversation stops before the turn.
            is Event.Rewound -> {
                if (event.conversation) {
                    flush()
                    marks.cut(event.toTurn)?.let { log.subList(it, log.size).clear() }
                }
            }

            is Event.Compacted -> {
                marks.compact(event.dropped)?.let { cut ->
                    log.replaceWithLast(cut)
                    turnStart = (turnStart - cut + 1).coerceAtLeast(0)
                }
            }

            else -> {}
        }
    }

    private fun startTurn(event: Event.TurnStarted) {
        if (event.job != Job.Main) return
        // A session that died inside a batch never recorded the end of its turn; the next turn closes it.
        settle()
        turns = maxOf(turns, event.seq)
        turnStart = log.size
        marks.start(event.turn, event.seq, log.size)
    }

    private fun item(event: Event) {
        when (event) {
            is Event.ItemStarted -> {
                flush()
                open[event.item] = event.kind
            }

            is Event.TextDelta -> {
                val kind = open[event.item]
                if (kind is ItemKind.AssistantMessage) open[event.item] = kind.copy(text = kind.text + event.text)
            }

            is Event.ItemDone -> {
                close(event.item)
            }

            else -> {}
        }
    }

    private fun close(item: ItemId) {
        when (val kind = open.remove(item)) {
            is ItemKind.UserMessage -> {
                val hooked = kind.context?.let { listOf(Content.Text(it)) }.orEmpty()
                log += Message(Role.USER, Context.attachedContent(kind.text, kind.attachments) + hooked)
                marks.prompt(item)
            }

            is ItemKind.Summary -> {
                log += Message(Role.USER, listOf(Content.Text(kind.text)))
            }

            is ItemKind.AssistantMessage -> {
                if (kind.text.isNotEmpty()) log += Message(Role.ASSISTANT, listOf(Content.Text(kind.text)))
            }

            // Thinking without a signature is for display only: a provider would refuse to take it back.
            is ItemKind.Thinking -> {
                if (kind.signature != null) appendToAssistant(Content.Thinking(kind.text, kind.signature))
            }

            else -> {}
        }
    }

    private fun call(event: Event) {
        when (event) {
            is Event.ToolCallRequested -> {
                calls[event.call.id] = event.call
                unanswered += event.call.id
                appendToAssistant(Content.ToolUse(event.call.id, event.call.name, event.call.input))
            }

            is Event.ToolCallDone -> {
                unanswered -= event.callId
                event.result.archive?.let { refs[event.callId] = it }
                if (calls[event.callId]?.name == FoundTools.SEARCH) discovered += FoundTools.of(event.result)
                pending += Content.ToolResult(event.callId, event.result.visible, isError = !event.result.ok)
                ToolImages.of(event.result)?.let { pending += Content.Image(it.mediaType.lowercase(), it.dataB64) }
            }

            else -> {}
        }
    }

    private fun grant(event: Event) {
        when (event) {
            // An edited call asks again under its new input; a grant given to that question is for the edit. A
            // subagent's call is only shown here: a grant given to it is the subagent's own, never this session's.
            is Event.ApprovalRequired -> {
                if (event.source?.preset == null) calls[event.call.id] = event.call
            }

            is Event.ApprovalDecided -> {
                if (event.decision == Decision.AllowForSession) {
                    calls[event.callId]?.let { held += Permission.grantsFor(it) }
                }
            }

            is Event.GrantRevoked -> {
                held.removeAll { it.tool == event.tool && it.subject == event.subject }
            }

            else -> {}
        }
    }

    // A wire refuses a `tool_use` that the next message does not answer. So a batch that was stopped keeps the
    // results it has, a stopped call's "cancelled" included, and a call that never reported back is answered here.
    // The fold does it, not the loop, so a resumed session sends what the live one would have.
    private fun settle() {
        unanswered.forEach { pending += Content.ToolResult(it, UNANSWERED, isError = true) }
        unanswered.clear()
        flush()
    }

    private fun appendToAssistant(content: Content) {
        val last = log.lastOrNull()
        if (last != null && last.role == Role.ASSISTANT) {
            log[log.lastIndex] = last.copy(content = last.content + content)
        } else {
            log += Message(Role.ASSISTANT, listOf(content))
        }
    }

    private fun flush() {
        if (pending.isEmpty()) return
        log += batch(pending)
        pending.clear()
    }

    public companion object {
        /** What the model reads for a call that never reported back. */
        public const val UNANSWERED: String = "interrupted before the tool returned"

        /** The fold of [events], as resume reads a rollout. */
        public fun of(events: List<Event>): History {
            val history = History()
            events.forEach(history::apply)
            return history
        }
    }
}

// A signature binds a thinking block to the model that wrote it.
private fun MutableList<Message>.forgetThinking() {
    val kept = Router.stripThinking(this)
    clear()
    addAll(kept)
}

// A summary is recorded after the turns it stands for and read before the ones that were kept.
private fun MutableList<Message>.replaceWithLast(until: Int) {
    val summary = removeAt(lastIndex)
    subList(0, until).clear()
    add(0, summary)
}

// A wire wants the results right after the calls they answer, so the images the tools returned follow them all.
private fun batch(pending: List<Content>): Message = Message(Role.USER, pending.sortedBy { it is Content.Image })
