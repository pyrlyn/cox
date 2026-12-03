package cox.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.absoluteValue
import kotlin.math.roundToLong

// The four error types that cross module boundaries. CoreError rides inside Event.Error, so all of them must
// survive the rollout's JSON round trip: foreign errors are collapsed to a bare variant or a message string at
// the boundary that produced them.

/** Failures from a model provider. */
@Serializable
public sealed interface ProviderError {
    /** The provider rejected the request's credentials. */
    @Serializable
    @SerialName("auth")
    public data object Auth : ProviderError

    /** The provider is rate-limiting this key. */
    @Serializable
    @SerialName("rate_limited")
    public data class RateLimited(
        /** Seconds to wait before retrying, from the provider's `retry-after`, if given. */
        @SerialName("retry_after") public val retryAfter: Long? = null,
    ) : ProviderError

    /** The provider is temporarily overloaded. */
    @Serializable
    @SerialName("overloaded")
    public data object Overloaded : ProviderError

    /** The provider rejected the request shape itself (not auth). */
    @Serializable
    @SerialName("bad_request")
    public data class BadRequest(
        /** The provider's error message, verbatim. */
        public val message: String,
    ) : ProviderError

    /** The assembled request exceeds the model's context window. */
    @Serializable
    @SerialName("context_too_long")
    public data class ContextTooLong(
        /** The model's max context, in tokens. */
        public val max: Int,
        /** The estimated size of the request that was rejected. */
        public val got: Int,
    ) : ProviderError

    /** The model declined to continue; a content-policy outcome, not a failure. */
    @Serializable
    @SerialName("refusal")
    public data class Refusal(
        /** The provider's refusal text, if any. */
        public val detail: String,
    ) : ProviderError

    /** A transport-level failure: DNS, TLS, connection reset. */
    @Serializable
    @SerialName("network")
    public data object Network : ProviderError

    /** The request exceeded its configured timeout. */
    @Serializable
    @SerialName("timeout")
    public data object Timeout : ProviderError

    /** The stream was cancelled by an interrupt. */
    @Serializable
    @SerialName("cancelled")
    public data object Cancelled : ProviderError

    /** The response stream contained a line that could not be parsed. */
    @Serializable
    @SerialName("parse")
    public data class Parse(
        /** 1-based line number within the stream where parsing failed. */
        public val line: Long,
    ) : ProviderError

    /** The request used a capability the provider lacks. */
    @Serializable
    @SerialName("unsupported")
    public data class Unsupported(
        /** The capability name, matching a [Caps] field. */
        public val feature: String,
    ) : ProviderError

    /** The text shown to the user. */
    public fun describe(): String =
        when (this) {
            Auth -> "provider auth failed"
            is RateLimited -> "rate limited" + (retryAfter?.let { ", retry after ${it}s" } ?: "")
            Overloaded -> "provider overloaded"
            is BadRequest -> "bad request: $message"
            is ContextTooLong -> "context too long: $got tokens > $max max"
            is Refusal -> "refusal: $detail"
            Network -> "network error"
            Timeout -> "provider timed out"
            Cancelled -> "provider call cancelled"
            is Parse -> "parse error at line $line"
            is Unsupported -> "unsupported feature: $feature"
        }
}

/** Failures from a tool. */
@Serializable
public sealed interface ToolError {
    /** The permission engine denied the call before it ran. */
    @Serializable
    @SerialName("denied")
    public data class Denied(
        /** Shown to the model so it can try another approach. */
        public val why: String,
    ) : ToolError

    /** A path argument escaped every workspace root. */
    @Serializable
    @SerialName("confined")
    public data class Confined(
        /** The path the tool was given. */
        public val path: String,
        /** The workspace root it failed to stay under. */
        public val root: String,
    ) : ToolError

    /** The sandbox refused the operation. */
    @Serializable
    @SerialName("sandbox_denied")
    public data class SandboxDenied(
        /** The sandbox backend's denial detail. */
        public val detail: String,
    ) : ToolError

    /** The tool exceeded its allotted time. */
    @Serializable
    @SerialName("timeout")
    public data object Timeout : ToolError

    /** The target (file, path, id) does not exist. */
    @Serializable
    @SerialName("not_found")
    public data object NotFound : ToolError

    /** An edit's match was not unique. */
    @Serializable
    @SerialName("ambiguous")
    public data class Ambiguous(
        /** The matching line numbers or excerpts, for the model to disambiguate. */
        public val matches: List<String>,
    ) : ToolError

    /** The output exceeded the archive or visible cap. */
    @Serializable
    @SerialName("too_large")
    public data class TooLarge(
        /** The actual size in bytes. */
        public val bytes: Long,
        /** The configured cap in bytes. */
        public val cap: Long,
    ) : ToolError

    /** The target file is binary; the tool refuses to read or edit it as text. */
    @Serializable
    @SerialName("binary")
    public data object Binary : ToolError

    /**
     * Two workspace snapshots were taken over different root sets. Diffing them would pair unrelated trees,
     * so the change set is refused whole rather than reported partially.
     */
    @Serializable
    @SerialName("roots_mismatch")
    public data class RootsMismatch(
        /** The roots of the earlier snapshot. */
        public val before: List<String>,
        /** The roots of the later snapshot. */
        public val after: List<String>,
    ) : ToolError

    /** A filesystem I/O error occurred. */
    @Serializable
    @SerialName("io")
    public data object Io : ToolError

    /** The call was cancelled through the shared cancellation token. */
    @Serializable
    @SerialName("cancelled")
    public data object Cancelled : ToolError

    /** The text shown to the user. */
    public fun describe(): String =
        when (this) {
            is Denied -> "denied: $why"
            is Confined -> "path ${debugQuote(path)} escapes workspace root ${debugQuote(root)}"
            is SandboxDenied -> "sandbox denied: $detail"
            Timeout -> "tool timed out"
            NotFound -> "not found"
            is Ambiguous -> "ambiguous match: ${matches.size} candidates"
            is TooLarge -> "too large: $bytes bytes > $cap cap"
            Binary -> "binary file"
            is RootsMismatch -> "snapshot roots differ: before ${debugList(before)}, after ${debugList(after)}"
            Io -> "io error"
            Cancelled -> "cancelled"
        }
}

/** Failures from the turn loop. */
@Serializable
public sealed interface CoreError {
    /** The session or monthly budget cap was hit. */
    @Serializable
    @SerialName("budget")
    public data class Budget(
        /** Amount spent so far, in USD. */
        public val spent: Double,
        /** The configured cap, in USD. */
        public val cap: Double,
    ) : CoreError

    /** The turn was cancelled by an interrupt. */
    @Serializable
    @SerialName("interrupted")
    public data object Interrupted : CoreError

    /** The provider call failed. */
    @Serializable
    @SerialName("provider")
    public data class Provider(
        /** The underlying provider failure. */
        public val error: ProviderError,
    ) : CoreError

    /** A tool call failed. */
    @Serializable
    @SerialName("tool")
    public data class Tool(
        /** The call that failed. */
        public val call: CallId,
        /** The underlying tool failure. */
        public val error: ToolError,
    ) : CoreError

    /** Compaction failed to produce a summary. */
    @Serializable
    @SerialName("compaction")
    public data object Compaction : CoreError

    /** A config value was invalid or out of range. */
    @Serializable
    @SerialName("config")
    public data class Config(
        /** The dotted config key. */
        public val key: String,
        /** Why the value was rejected. */
        public val message: String,
    ) : CoreError

    /** The store failed; fatal to the session. */
    @Serializable
    @SerialName("store")
    public data class Store(
        /** The underlying store failure. */
        public val error: StoreError,
    ) : CoreError

    /** A hook failed in a way that was not fail-open; hooks usually just warn. */
    @Serializable
    @SerialName("hook")
    public data class Hook(
        /** The hook's configured id. */
        public val id: String,
        /** The hook's error text. */
        public val error: String,
    ) : CoreError

    /** A subagent action was refused by a named guard, such as the concurrency or message-flood cap. */
    @Serializable
    @SerialName("denied")
    public data class Denied(
        /** Human-readable reason. */
        public val why: String,
    ) : CoreError

    /**
     * An external agent process reported its own run as failed. Distinct from [Provider]: the external agent
     * stands in for a whole child session, so its failure is never classified or retried as a provider's.
     */
    @Serializable
    @SerialName("external_agent")
    public data class ExternalAgent(
        /** The external agent's name. */
        public val agent: String,
        /** The agent's own error text, already sanitized by the caller. */
        public val message: String,
    ) : CoreError

    /**
     * An external agent declined the turn before it made any request. Shown like [ExternalAgent], but no ledger
     * row is written for it, since a row means a request was made.
     */
    @Serializable
    @SerialName("external_agent_refused")
    public data class ExternalAgentRefused(
        /** The external agent's name. */
        public val agent: String,
        /** Why the agent declined, already sanitized by the caller. */
        public val message: String,
    ) : CoreError

    /** The text shown to the user. */
    public fun describe(): String =
        when (this) {
            is Budget -> "budget exceeded: spent \$${formatUsd(spent)} of \$${formatUsd(cap)}"
            Interrupted -> "interrupted"
            is Provider -> "provider error: ${error.describe()}"
            is Tool -> "tool call $call failed: ${error.describe()}"
            Compaction -> "compaction failed"
            is Config -> "config error at $key: $message"
            is Store -> "store error: ${error.describe()}"
            is Hook -> "hook $id error: $error"
            is Denied -> "denied: $why"
            is ExternalAgent -> "external agent $agent failed: $message"
            is ExternalAgentRefused -> "external agent $agent failed: $message"
        }
}

/** Failures from the store. */
@Serializable
public sealed interface StoreError {
    /** The database could not be opened. */
    @Serializable
    @SerialName("open")
    public data object Open : StoreError

    /** A schema migration failed partway. */
    @Serializable
    @SerialName("migrate")
    public data class Migrate(
        /** The schema version migrated from. */
        public val from: Int,
        /** The schema version the migration was attempting to reach. */
        public val to: Int,
    ) : StoreError

    /** The store file exists but failed an integrity check. */
    @Serializable
    @SerialName("corrupt")
    public data class Corrupt(
        /** Path to the corrupt file. */
        public val path: String,
    ) : StoreError

    /** The requested row does not exist. */
    @Serializable
    @SerialName("not_found")
    public data object NotFound : StoreError

    /** A filesystem I/O error occurred. */
    @Serializable
    @SerialName("io")
    public data object Io : StoreError

    /** The underlying SQLite call failed. */
    @Serializable
    @SerialName("sqlite")
    public data object Sqlite : StoreError

    /** A plugin key-value write went over quota. */
    @Serializable
    @SerialName("quota_exceeded")
    public data object QuotaExceeded : StoreError

    /**
     * The database holds a migration this binary does not embed: a newer build wrote it, and this older one
     * must not read or write it.
     */
    @Serializable
    @SerialName("schema_newer")
    public data class SchemaNewer(
        /** The newest migration version in the database this binary does not know. */
        public val db: String,
        /** The newest migration version this binary embeds. */
        public val binary: String,
    ) : StoreError

    /** The text shown to the user. */
    public fun describe(): String =
        when (this) {
            Open -> {
                "could not open store"
            }

            is Migrate -> {
                "migration failed: $from -> $to"
            }

            is Corrupt -> {
                "corrupt store at ${debugQuote(path)}"
            }

            NotFound -> {
                "not found"
            }

            Io -> {
                "io error"
            }

            Sqlite -> {
                "sqlite error"
            }

            QuotaExceeded -> {
                "plugin kv quota exceeded"
            }

            is SchemaNewer -> {
                "cox.db was migrated by a newer cox (schema $db; this cox knows up to $binary): " +
                    "update this cox (e.g. `brew upgrade cox`, or the app's own update) or run the newer one"
            }
        }
}

private const val CENTS = 100.0
private const val CENTS_PER_UNIT = 100L
private const val CENT_DIGITS = 2

/**
 * A USD amount with two decimals, without the currency sign. Common Kotlin has no number formatting, so it is
 * built from cents.
 */
public fun formatUsd(amount: Double): String {
    if (!amount.isFinite()) return amount.toString()
    val cents = (amount * CENTS).roundToLong()
    val sign = if (cents < 0) "-" else ""
    val magnitude = cents.absoluteValue
    return "$sign${magnitude / CENTS_PER_UNIT}.${(magnitude % CENTS_PER_UNIT).toString().padStart(CENT_DIGITS, '0')}"
}

/**
 * [text] in double quotes with backslash, quote and control characters escaped: how a path or a name is shown
 * inside a message, so its end is never in doubt. The archive printed these the same way.
 */
public fun debugQuote(text: String): String =
    buildString {
        append('"')
        for (char in text) {
            when (char) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(char)
            }
        }
        append('"')
    }

private fun debugList(items: List<String>): String = items.joinToString(", ", "[", "]") { debugQuote(it) }
