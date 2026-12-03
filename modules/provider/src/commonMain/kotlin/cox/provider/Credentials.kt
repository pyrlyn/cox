package cox.provider

import cox.protocol.ProviderError
import cox.protocol.ProviderException

/**
 * Where a section's key comes from. The environment and the keyring are both handed in, so a test never reads
 * the real environment or opens the real keychain, and the platform lookups live where the process is wired up.
 */
public class Credentials(
    /** Reads one environment variable. */
    private val environment: (String) -> String?,
    /** Reads the keyring entry `cox/<section>`; `null` when there is none or the keyring is switched off. */
    private val keyring: (String) -> String?,
) {
    /**
     * The key of [section]: the variable [envVar] when it is set and not blank, else the keyring entry. No key at
     * all is [ProviderError.Auth]; a section that works without one asks [find] instead.
     */
    public fun resolve(
        envVar: String,
        section: String,
    ): String = find(envVar, section) ?: throw ProviderException(ProviderError.Auth)

    /** The key of [section], or `null` when neither source has one. */
    public fun find(
        envVar: String,
        section: String,
    ): String? {
        val fromEnvironment = if (envVar.isEmpty()) null else environment(envVar)
        return fromEnvironment?.takeIf { it.isNotBlank() } ?: keyring(section)
    }

    public companion object {
        /** The keyring service every entry lives under. */
        public const val KEYRING_SERVICE: String = "cox"

        /** Set to `off` to keep cox away from the platform keyring. */
        public const val KEYRING_ENV: String = "COX_KEYRING"

        /** No environment and no keyring: every section is keyless. */
        public val NONE: Credentials = Credentials({ null }, { null })

        /** `Authorization: Bearer <key>`. A key that cannot be a header value is a credential problem. */
        public fun bearer(key: String): Header = Header("authorization", "Bearer ${checked(key)}", sensitive = true)

        /** `x-api-key: <key>`, with the same rule as [bearer]. */
        public fun apiKey(key: String): Header = Header("x-api-key", checked(key), sensitive = true)

        /** [value] when it can be sent as a header value; [ProviderError.Auth] otherwise. */
        public fun checked(value: String): String {
            if (value.isEmpty() || value.any { it !in VISIBLE_ASCII }) throw ProviderException(ProviderError.Auth)
            return value
        }

        private val VISIBLE_ASCII = ' '..'~'
    }
}
