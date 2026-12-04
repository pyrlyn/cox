package cox.mcp

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * The platform keyring as cox reaches it, under the service `cox`. It is handed in where the process is wired up, so
 * a test never opens the real keychain. Every failure is a [CredentialException].
 */
public interface Keyring {
    /** The secret of [account], or `null` when there is none. */
    public suspend fun get(account: String): String?

    public suspend fun set(
        account: String,
        value: String,
    )

    /** Removes [account]; a missing entry is not an error. */
    public suspend fun delete(account: String)
}

/** Credentials in the keyring: entry `mcp/<server>`, the value [StoredCredentials] as JSON. */
public class KeyringSecrets(
    private val keyring: Keyring,
) : Secrets {
    override fun store(server: String): CredentialStore = KeyringStore(keyring, "mcp/$server")
}

private class KeyringStore(
    private val keyring: Keyring,
    private val account: String,
) : CredentialStore {
    override suspend fun load(): StoredCredentials? =
        keyring.get(account)?.let { text ->
            try {
                JSON.decodeFromString(StoredCredentials.serializer(), text)
            } catch (e: SerializationException) {
                throw CredentialException("keyring entry unreadable: ${e.message}", e)
            } catch (e: IllegalArgumentException) {
                throw CredentialException("keyring entry unreadable: ${e.message}", e)
            }
        }

    override suspend fun save(credentials: StoredCredentials) {
        keyring.set(account, JSON.encodeToString(StoredCredentials.serializer(), credentials))
    }

    override suspend fun clear() {
        keyring.delete(account)
    }

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
