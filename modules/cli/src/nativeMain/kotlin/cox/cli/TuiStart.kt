package cox.cli

import cox.protocol.SessionId
import cox.session.Origin

/**
 * What the terminal UI opens: a first turn, and the session to resume, or the parent a child starts from (`/fork`,
 * `/handoff`), or neither for a new one.
 */
internal class TuiStart(
    val prompt: String?,
    val resume: SessionId?,
    val origin: Origin.Child? = null,
)
