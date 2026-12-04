package cox.tui

import cox.protocol.CallId
import cox.protocol.Event
import cox.protocol.PermissionMode
import cox.protocol.Risk
import cox.protocol.SandboxMode
import cox.protocol.StopReason
import cox.protocol.ToolCall
import cox.protocol.TurnId
import kotlinx.serialization.json.JsonNull

internal fun fresh(): State = State(PermissionMode.DEFAULT, SandboxMode.WORKSPACE_WRITE, TEST_COLUMNS)

internal fun press(
    state: State,
    key: Key,
): List<Cmd> = update(state, Msg.Press(key))

internal fun press(
    state: State,
    named: KeyCode.Named,
    vararg modifiers: Modifier,
): List<Cmd> = press(state, Key.of(named, *modifiers))

internal fun type(
    state: State,
    text: String,
) {
    text.forEach { press(state, Key.char(it.toString())) }
}

/**
 * Types [text] and sends it with a plain `Enter`, the way a user queues or sends a message. A leading `/` opens the
 * command palette, which `Esc` closes while keeping the `/`, so a command types through as the archive's tests typed
 * it.
 */
internal fun typeLine(
    state: State,
    text: String,
): List<Cmd> {
    text.firstOrNull()?.let { first ->
        press(state, Key.char(first.toString()))
        if (first == '/') press(state, KeyCode.Named.Esc)
    }
    type(state, text.drop(1))
    return press(state, KeyCode.Named.Enter)
}

/** [line] after the picker its leading [sigil] opens was closed with `Esc`, which keeps the sigil; then `Enter`. */
internal fun typeAfterSigil(
    state: State,
    sigil: Char,
    line: String,
): List<Cmd> {
    press(state, Key.char(sigil.toString()))
    press(state, KeyCode.Named.Esc)
    type(state, line.removePrefix(sigil.toString()))
    return press(state, KeyCode.Named.Enter)
}

internal fun typeCommand(
    state: State,
    line: String,
): List<Cmd> = typeLine(state, line)

internal fun session(
    state: State,
    event: Event,
): List<Cmd> = update(state, Msg.Session(event))

internal fun turnDone(stop: StopReason = StopReason.EndTurn): Event = Event.TurnDone(TurnId.new(), stop)

internal fun bashCall(subject: String = "cargo test"): ToolCall =
    ToolCall(CallId.new(), "bash", JsonNull, Risk.EXEC, subject)
