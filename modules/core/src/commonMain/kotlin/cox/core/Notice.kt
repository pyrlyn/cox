package cox.core

import cox.protocol.Event
import cox.protocol.Level

/**
 * Tells the surface something about the session itself that no turn did: the assembly's own findings, such as a
 * host with no sandbox, recorded like every other event.
 */
public suspend fun Session.notice(
    level: Level,
    text: String,
) {
    live.emit(Event.Notice(level, text))
}
