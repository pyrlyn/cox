package cox.cli

import cox.protocol.SessionId

/** What one `cox` line asked the terminal UI for: a first turn, and the session to resume or `null` for a new one. */
internal class TuiStart(
    val prompt: String?,
    val resume: SessionId?,
)
