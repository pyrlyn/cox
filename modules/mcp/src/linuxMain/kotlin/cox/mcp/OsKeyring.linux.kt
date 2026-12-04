package cox.mcp

// The Secret Service needs libsecret over D-Bus, which no dependency of this build provides yet.
internal actual fun osKeyring(service: String): Keyring = DisabledKeyring("no keyring on Linux in this build yet")
