package cox.session

import cox.protocol.SessionId

/** Why a session could not be built. Anything an extension breaks is a warning instead; these stop the session. */
public sealed interface SessionError {
    /** The text a surface prints, the archive's wording. */
    public val message: String

    /** `tiers.code` names a provider section nobody defined. */
    public data class UnknownProvider(
        public val name: String,
    ) : SessionError {
        override val message: String get() = "unknown provider `$name` in tiers.code"
    }

    /** An OpenAI-shaped section asks for an API shape cox does not speak. */
    public data class UnknownApi(
        public val api: String,
        public val owner: String,
    ) : SessionError {
        override val message: String
            get() = "unknown api `$api` for provider `$owner` (want \"chat\" or \"responses\")"
    }

    /** A provider section whose client is not part of this build yet. */
    public data class NotBuilt(
        public val name: String,
    ) : SessionError {
        override val message: String get() = "provider `$name` is not available in this build yet"
    }

    /** Another process drives session [id]: one writer per rollout. */
    public data class Busy(
        public val id: SessionId,
        public val holder: String,
    ) : SessionError {
        override val message: String
            get() =
                "session ${id.value} is open in $holder; one process drives a session. " +
                    "Follow it read-only or fork it into a new session (taking it over is not available yet)"
    }
}

/** A [SessionError], thrown. */
public class SessionException(
    public val error: SessionError,
    cause: Throwable? = null,
) : Exception(error.message, cause)
