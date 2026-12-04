package cox.tui

import cox.protocol.Content
import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.Message
import cox.protocol.PermissionMode
import cox.protocol.Role
import cox.protocol.SandboxMode
import cox.sanitize.DisplayWidth

/** Rebuilding cells from what a session stored, so a resumed session does not open blank. */
public object Replay {
    /**
     * A stored rollout's [events] through the same fold a live turn takes, into a scratch state nobody else sees, so
     * a replayed session draws through the one cell renderer.
     */
    public fun cells(
        events: List<Event>,
        columns: DisplayWidth,
    ): List<Cell> {
        val scratch = State(PermissionMode.DEFAULT, SandboxMode.WORKSPACE_WRITE, columns)
        events.forEach { update(scratch, Msg.Session(it)) }
        return scratch.transcript
    }

    /**
     * The conversation the session will send next ([Session.history]'s messages) as finished cells: the user's text,
     * the replies and the thoughts. Tool calls and results are not in it as cards; the history keeps no turn marks,
     * so the rewind timeline starts empty.
     */
    public fun seed(
        state: State,
        history: List<Message>,
    ) {
        for (message in history) {
            when (message.role) {
                Role.USER -> userText(message).takeIf { it.isNotEmpty() }?.let { state.transcript += Cell.User(it) }
                Role.ASSISTANT -> message.content.mapNotNullTo(state.transcript, ::assistantCell)
            }
        }
    }

    private fun userText(message: Message): String =
        message.content.filterIsInstance<Content.Text>().joinToString("") { it.text }

    private fun assistantCell(block: Content): Cell? =
        when (block) {
            is Content.Text -> Cell.Assistant(ItemId.new(), block.text, finished = true)
            is Content.Thinking -> Cell.Thinking(ItemId.new(), block.text, finished = true)
            else -> null
        }
}
