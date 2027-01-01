package cox.telemetry

import cox.protocol.CoreError
import cox.protocol.ProviderError
import cox.protocol.StopReason

// Every value an error, a stop or a model id gives a span goes through here. Their own texts carry what a provider, a
// tool or a hook said, so a span takes a word from this file and never the text.

/** What a stop is called on a span. */
internal fun stopLabel(stop: StopReason): String =
    when (stop) {
        StopReason.EndTurn -> "end_turn"
        StopReason.MaxTurns -> "max_turns"
        StopReason.Interrupted -> "interrupted"
        StopReason.Budget -> "budget"
        is StopReason.Refusal -> "refusal"
        StopReason.Error -> "error"
    }

/** The `error.type` of a failure. */
internal fun errorLabel(error: CoreError): String =
    when (error) {
        is CoreError.Provider -> providerLabel(error.error)
        is CoreError.Budget -> "budget"
        CoreError.Interrupted -> "interrupted"
        is CoreError.Tool -> TOOL_ERROR
        CoreError.Compaction -> "compaction"
        is CoreError.Config -> "config"
        is CoreError.Store -> "store"
        is CoreError.Hook -> "hook"
        is CoreError.Denied -> "denied"
        is CoreError.ExternalAgent -> "external_agent"
        is CoreError.ExternalAgentRefused -> "external_agent_refused"
    }

private fun providerLabel(error: ProviderError): String =
    when (error) {
        ProviderError.Auth -> "auth"
        is ProviderError.RateLimited -> "rate_limited"
        ProviderError.Overloaded -> "overloaded"
        is ProviderError.BadRequest -> "bad_request"
        is ProviderError.ContextTooLong -> "context_too_long"
        is ProviderError.Refusal -> "refusal"
        ProviderError.Network -> "network"
        ProviderError.Timeout -> "timeout"
        ProviderError.Cancelled -> "cancelled"
        is ProviderError.Parse -> "parse"
        is ProviderError.Unsupported -> "unsupported"
    }

/** The `error.type` of a tool call whose result is an error. */
internal const val TOOL_ERROR = "tool_error"

/** A model id as a span shows it. Some local servers take a file path for one; only the file's name leaves then. */
internal fun modelLabel(id: String): String =
    if (LOOKS_LIKE_A_PATH.containsMatchIn(id)) id.trimEnd('/', '\\').split('/', '\\').last() else id

// `vendor/model` is an ordinary id, so a slash alone does not make a path.
private val LOOKS_LIKE_A_PATH = Regex("""^[/~.]|\\|^[A-Za-z]:/|://""")
