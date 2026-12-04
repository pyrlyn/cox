package cox.mcp

import cox.protocol.StoreException
import cox.protocol.contentDigest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// The contract a model is allowed to see for one MCP tool. A description and a `readOnlyHint` are written by the
// server, so they stay out of the prompt and out of the approval bypass until the stored hash of
// `name|description|canonical schema` matches. Annotations are not hashed: a hint must not be able to change the
// contract, and it must not lower risk while the contract is untrusted.

/** Whether the model may see this tool's real definition. */
public enum class ToolTrust {
    /** The stored hash is the hash of the definition being listed. */
    APPROVED,

    /** No approved hash yet, and the server did not come from the user. */
    PENDING,

    /**
     * An approved hash exists and the definition is different. The old hash stays: a server must not replace its own
     * approval.
     */
    CHANGED,
}

/** Remembers approved contracts. The store is the one a session uses; tests use [MemoryTrust]. */
public interface TrustStore {
    /** The approved hash of [tool] on [server], or `null`. A failure is a [StoreException]. */
    public suspend fun mcpTrustGet(
        server: String,
        tool: String,
    ): String?

    /** Records [hash] as the approved contract of [tool] on [server]. A failure is a [StoreException]. */
    public suspend fun mcpTrustApprove(
        server: String,
        tool: String,
        hash: String,
    )
}

/** Where each connected server was declared, plus the store that remembers what the user has approved. */
public class TrustContext(
    public val sources: Map<String, String>,
    public val store: TrustStore,
)

/** In-memory approvals, so a test opens no database. */
public class MemoryTrust : TrustStore {
    private val lock = Mutex()
    private val rows = HashMap<Pair<String, String>, String>()

    override suspend fun mcpTrustGet(
        server: String,
        tool: String,
    ): String? = lock.withLock { rows[server to tool] }

    override suspend fun mcpTrustApprove(
        server: String,
        tool: String,
        hash: String,
    ): Unit = lock.withLock { rows[server to tool] = hash }
}

/**
 * The sentence a pending or changed tool shows instead of the server's description. ASCII apart from the server
 * name, and it carries neither the description nor the schema.
 */
public fun pendingDescription(server: String): String =
    "pending trust for mcp server '$server'; run: cox mcp trust $server"

/**
 * `true` for a server the user wrote down themselves. A project `.mcp.json` and a plugin package are not that, and a
 * missing source fails closed. `config` is the merged `[mcp.servers]` layer, in which the project-config guard has
 * already reverted any project-added or changed entry.
 */
public fun userConfigLayer(source: String?): Boolean = source == SOURCE_CONFIG || source == SOURCE_CLAUDE_JSON

/** sha256 hex of `name|description|canonical schema`. Annotations are not an argument, so they cannot move the hash. */
public fun contractHash(
    name: String,
    description: String,
    schema: JsonElement,
): String = contentDigest("$name|$description|${canonicalJson(schema)}".encodeToByteArray())

/**
 * What listing does with one stored row. [BASELINE] means: record the current hash, then treat the tool as
 * approved.
 */
internal enum class Verdict { APPROVED, PENDING, CHANGED, BASELINE }

internal fun verdict(
    stored: String?,
    current: String,
    userLayer: Boolean,
): Verdict =
    when {
        stored == current -> Verdict.APPROVED
        stored != null -> Verdict.CHANGED
        userLayer -> Verdict.BASELINE
        else -> Verdict.PENDING
    }

/**
 * The trust of one listed tool under [store]. A store that cannot be read must not look like "no row" and then
 * baseline a definition it failed to see, so a failure there is pending.
 */
internal suspend fun trustOf(
    store: TrustStore?,
    server: String,
    tool: String,
    hash: String,
    userLayer: Boolean,
): ToolTrust {
    if (store == null) return ToolTrust.APPROVED
    return try {
        when (verdict(store.mcpTrustGet(server, tool), hash, userLayer)) {
            Verdict.APPROVED -> ToolTrust.APPROVED
            Verdict.CHANGED -> ToolTrust.CHANGED
            Verdict.PENDING -> ToolTrust.PENDING
            Verdict.BASELINE -> ToolTrust.APPROVED.also { store.mcpTrustApprove(server, tool, hash) }
        }
    } catch (_: StoreException) {
        ToolTrust.PENDING
    }
}

/**
 * Object keys sorted, arrays in order, no insignificant whitespace: a server that reorders keys is the same
 * contract.
 */
internal fun canonicalJson(value: JsonElement): String =
    when (value) {
        JsonNull -> {
            "null"
        }

        is JsonPrimitive -> {
            value.toString()
        }

        is JsonArray -> {
            value.joinToString(",", "[", "]") { canonicalJson(it) }
        }

        is JsonObject -> {
            value.keys.sorted().joinToString(",", "{", "}") { key ->
                JsonPrimitive(key).toString() + ":" + canonicalJson(value.getValue(key))
            }
        }
    }
