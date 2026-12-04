package cox.acp

import cox.jsonrpc.obj
import cox.jsonrpc.text
import cox.protocol.ContextBreakdown
import cox.protocol.CoreError
import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.Level
import cox.protocol.StopReason
import cox.protocol.TurnId
import cox.sanitize.sanitize
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** What an agent reports that is not an event: its slash commands for completion, and its current mode. */
public data class AgentInfo(
    /** `/name` of each command the agent advertised, sanitized. */
    public val commands: List<String> = emptyList(),
    /** The agent's own mode id, sanitized. */
    public val mode: String? = null,
)

/**
 * Folds an external ACP agent's `session/update`s into cox events, so a session another agent drives streams through
 * the same fold, transcript and rollout as a cox session. Pure: the caller passes a millisecond timestamp with each
 * update, and nothing is read or written. Every string the agent wrote passes [sanitize] here, so no consumer sees
 * raw agent text. What it does not know is one `Notice(Info)`, never a failure: a newer agent must not break a turn
 * by adding a kind.
 */
public class UpdateFold(
    private val agent: String,
    private var turn: TurnId,
) {
    private val text = FoldText()
    private val calls = FoldCalls()
    private val plans = FoldPlan(agent)

    /**
     * While on, `user_message_chunk`s become user items: that is how `session/load` replays history. Off, they are
     * the agent echoing the prompt cox already recorded, and are dropped.
     */
    public var replaying: Boolean = false

    /** The commands and mode the agent reported so far. */
    public var info: AgentInfo = AgentInfo()
        private set

    /** Starts folding the next turn; the caller emits `TurnStarted` and the user item, which agents do not echo. */
    public fun startTurn(turn: TurnId) {
        this.turn = turn
        plans.reset()
    }

    /** The events the `update` object of one `session/update`, received at [atMs], stands for. */
    public fun update(
        update: JsonObject,
        atMs: Long,
    ): List<Event> {
        val kind = update.text(Updates.KIND)
        return kind?.let { known(it, update, atMs) } ?: listOf(unknownNotice(agent, kind ?: "(no kind)"))
    }

    /**
     * The prompt's end, with ACP's stop [reason]: open items close, calls the agent never finished close (failed
     * unless the turn ended normally), and `TurnDone` follows. A stop other than `end_turn` or `cancelled` is named in
     * a warning.
     */
    public fun stop(
        reason: String,
        atMs: Long,
    ): List<Event> {
        val (stop, why) =
            when (reason) {
                "end_turn" -> StopReason.EndTurn to null
                "cancelled" -> StopReason.Interrupted to null
                "max_tokens" -> StopReason.EndTurn to "its output token limit"
                "max_turn_requests" -> StopReason.MaxTurns to "its request limit"
                "refusal" -> StopReason.Refusal("") to "a refusal"
                else -> StopReason.EndTurn to "an unknown stop reason"
            }
        val warning = why?.let { Event.Notice(Level.WARN, "$agent stopped the turn: $it") }
        return text.close() + calls.finishAll(stop == StopReason.EndTurn, atMs) + listOfNotNull(warning) +
            Event.TurnDone(turn, stop)
    }

    /** A JSON-RPC error or the process exiting mid-turn; [message] (the error and stderr tail) is sanitized. */
    public fun failed(
        message: String,
        atMs: Long,
    ): List<Event> =
        text.close() + calls.finishAll(false, atMs) +
            Event.Error(CoreError.ExternalAgent(agent, sanitize(message)), fatal = false) +
            Event.TurnDone(turn, StopReason.Error)

    /** The events of an update of [kind]; `null` for a kind cox does not know or a malformed one. */
    private fun known(
        kind: String,
        update: JsonObject,
        atMs: Long,
    ): List<Event>? =
        when (kind) {
            Updates.AGENT_MESSAGE, Updates.AGENT_THOUGHT, Updates.USER_MESSAGE -> chunk(kind, update, atMs)
            Updates.TOOL_CALL -> toolCall(update, atMs)
            Updates.TOOL_CALL_UPDATE -> toolCallUpdate(update, atMs)
            Updates.PLAN -> (update["entries"] as? JsonArray)?.let { text.close() + plans.plan(it) }
            Updates.SESSION_INFO -> listOfNotNull(update.text("title")?.let { Event.TitleSet(firstLine(it)) })
            Updates.USAGE -> usage(update)?.let(::listOf)
            Updates.COMMANDS, Updates.MODE -> agentInfo(kind, update)
            Updates.CONFIG_OPTION -> emptyList()
            else -> null
        }

    private fun chunk(
        kind: String,
        update: JsonObject,
        atMs: Long,
    ): List<Event>? {
        val content = update.obj("content") ?: return null
        val said = content.takeIf { it.text("type") == "text" }?.text("text")
        return when (kind) {
            Updates.AGENT_MESSAGE -> said?.let { text.message(it) } ?: listOf(nonTextNotice(agent, "message"))
            Updates.AGENT_THOUGHT -> said?.let { text.thought(it, atMs) } ?: listOf(nonTextNotice(agent, "thought"))
            else -> if (replaying) text.close() + replayedUser(said) else emptyList()
        }
    }

    /** A call the agent announced; seen again, it only updates the call. */
    private fun toolCall(
        update: JsonObject,
        atMs: Long,
    ): List<Event>? {
        val key = update.text("toolCallId")
        val title = update.text("title")
        if (key == null || title == null) return null
        val kind = update.text("kind") ?: "other"
        val opened = if (calls.has(key)) emptyList() else calls.open(key, title, kind, update["rawInput"], atMs)
        val status = update.text("status") ?: ToolStatus.PENDING
        return text.close() + opened + calls.apply(key, update.list("content"), status, atMs)
    }

    /** An update for a call; one the agent never announced still becomes an item. */
    private fun toolCallUpdate(
        update: JsonObject,
        atMs: Long,
    ): List<Event>? {
        val key = update.text("toolCallId") ?: return null
        val title = update.text("title") ?: "tool call"
        val kind = update.text("kind")
        val opened = if (calls.has(key)) emptyList() else calls.open(key, title, kind, update["rawInput"], atMs)
        val content = (update["content"] as? JsonArray)?.toList()
        return text.close() + opened + calls.apply(key, content, update.text("status"), atMs)
    }

    /** `usage_update` feeds the context gauge only: no usage event and no cost, since the agent bills its own. */
    private fun usage(update: JsonObject): Event? {
        val used = (update["used"] as? JsonPrimitive)?.longOrNull ?: return null
        val size = (update["size"] as? JsonPrimitive)?.longOrNull
        val total = used.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
        val window = size?.takeIf { it in 0..Int.MAX_VALUE }?.toInt()
        return Event.ContextBreakdown(turn, ContextBreakdown(window, total, 0, 0, 0, total, 0))
    }

    /** The agent's slash commands and mode are kept for completion and the status line; they are not events. */
    private fun agentInfo(
        kind: String,
        update: JsonObject,
    ): List<Event>? {
        val next =
            if (kind == Updates.MODE) {
                update.text("currentModeId")?.let { info.copy(mode = sanitize(it)) }
            } else {
                val names = (update["availableCommands"] as? JsonArray)?.map { (it as? JsonObject)?.text("name") }
                names?.filterNotNull()?.takeIf { it.size == names.size }?.let { found ->
                    info.copy(commands = found.map { sanitize("/$it") })
                }
            }
        return next?.let {
            info = it
            emptyList()
        }
    }
}

private fun firstLine(title: String): String = sanitize(title.lines().first())

private fun replayedUser(said: String?): List<Event> {
    val item = ItemId.new()
    return said
        ?.let { listOf(Event.ItemStarted(item, ItemKind.UserMessage(sanitize(it), emptyList())), Event.ItemDone(item)) }
        .orEmpty()
}

private fun unknownNotice(
    agent: String,
    tag: String,
): Event = Event.Notice(Level.INFO, sanitize("$agent sent an update cox does not show: $tag"))

private fun nonTextNotice(
    agent: String,
    what: String,
): Event = Event.Notice(Level.INFO, "$agent sent a $what part cox does not show")
