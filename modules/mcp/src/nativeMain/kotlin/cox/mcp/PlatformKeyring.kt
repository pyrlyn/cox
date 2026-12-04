package cox.mcp

import cox.provider.Credentials

/**
 * The keyring of this OS under the service `cox`, or a [DisabledKeyring] when [environment] sets `COX_KEYRING=off`.
 * Only the binary calls this; a test hands in its own [Keyring].
 */
public fun platformKeyring(environment: Map<String, String>): Keyring =
    if (environment[Credentials.KEYRING_ENV] == "off") {
        DisabledKeyring("keyring disabled by ${Credentials.KEYRING_ENV}")
    } else {
        osKeyring(Credentials.KEYRING_SERVICE)
    }

/** The OS keyring; a host without one in this build gets a [DisabledKeyring] that says so. */
internal expect fun osKeyring(service: String): Keyring
