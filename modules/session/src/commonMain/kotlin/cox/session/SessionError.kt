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

    /**
     * A section that was built in and now belongs to [plugin], which is not loaded: absent, not granted, or on a host
     * without plugins. The session's assembly moves such a tier to the default one first, so this is what is left.
     */
    public data class PluginNotLoaded(
        public val section: String,
        public val plugin: String,
    ) : SessionError {
        override val message: String
            get() = "provider `$section` is provided by plugin $plugin, not loaded; ${installPointer(plugin)}"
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
