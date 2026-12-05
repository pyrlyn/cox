package cox.protocol

/**
 * A program that stands in for a whole child session: an external agent CLI a granted plugin declares, or a hosted
 * cloud agent. The host implements it, spawning the process under the session's sandbox or calling the backend, and
 * `:core` only feeds it turns, so the core never starts a process or opens a socket itself.
 */
public interface ExternalAgent {
    /** The dispatch name (`cursor`), also the usage row's model unless [ledgerModel] says otherwise. */
    public val name: String

    /** Whether a dispatch always runs it as a background task: a hosted run may last hours. */
    public val backgroundOnly: Boolean get() = false

    /** The model the ledger row names: a hosted backend runs the model the entry requested, not one called [name]. */
    public val ledgerModel: String get() = name

    /**
     * Runs one turn for [prompt], handing the agent's work to [emit] as cox events; a `TurnDone` it emits ends the
     * turn. Returns the tokens the agent reported, `null` when it reported none (never estimated). A failure is a
     * [CoreException] carrying [CoreError.ExternalAgent], or [CoreError.ExternalAgentRefused] when no request was
     * made; cancelling the caller stops the agent and everything it started.
     */
    public suspend fun turn(
        turn: TurnId,
        prompt: String,
        emit: suspend (Event) -> Unit,
    ): Usage?

    /** [turn] with the task it runs for: a driver that records its work against the task overrides it. */
    public suspend fun taskTurn(
        context: TaskTurn,
        turn: TurnId,
        prompt: String,
        emit: suspend (Event) -> Unit,
    ): Usage? = turn(turn, prompt, emit)
}

/** What a turn of an [ExternalAgent] runs for: the background task, if any, and the child's permission mode. */
public data class TaskTurn(
    /** The task; `null` outside one. */
    public val task: TaskId?,
    /** The permission mode the child runs under. */
    public val mode: PermissionMode,
)
