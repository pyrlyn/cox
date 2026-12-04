package cox.mcp

// The Credential Manager comes with Windows parity (#126).
internal actual fun osKeyring(service: String): Keyring = DisabledKeyring("no keyring on Windows in this build yet")
