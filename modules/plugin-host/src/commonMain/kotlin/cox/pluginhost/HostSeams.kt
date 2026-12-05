package cox.pluginhost

import cox.protocol.CoreError
import cox.protocol.KV_PLUGIN_LIMIT
import cox.protocol.KV_VALUE_LIMIT
import cox.protocol.ProviderEvent
import cox.protocol.Request
import cox.protocol.Tier
import cox.protocol.ToolResult
import kotlinx.serialization.json.JsonElement

/** A session seam refused or failed with [error]; the host function answers the plugin with its `AbiError`. */
public class CoreFailure(
    public val error: CoreError,
    cause: Throwable? = null,
) : Exception(error.describe(), cause)

/**
 * The per-plugin key-value store behind `cox_kv_get`, `cox_kv_put` and `cox_kv_delete`: the kv half of the
 * archive's `PluginStore`, with the same names, so the store `:store` keeps (K7g) can stand behind it as it is.
 *
 * The store enforces the quotas, not the host: a value over [VALUE_LIMIT] bytes, or a plugin whose keys would hold
 * more than [PLUGIN_LIMIT] bytes together (the key being written not counted twice), is a
 * [cox.protocol.StoreException] with [cox.protocol.StoreError.QuotaExceeded]. Any other failure is a
 * [cox.protocol.StoreException] too. Called on the plugin's worker, so it may block.
 */
public interface PluginKv {
    /** The bytes stored under [key] for [pluginId], or null. */
    public fun kvGet(
        pluginId: String,
        key: String,
    ): ByteArray?

    /** Stores [value] under [key] for [pluginId], within the quotas. */
    public fun kvPut(
        pluginId: String,
        key: String,
        value: ByteArray,
    )

    /** Removes [key] for [pluginId]; an absent key is not an error. */
    public fun kvDelete(
        pluginId: String,
        key: String,
    )

    // The store's own limits, so the reply the host words and the quota the store enforces cannot drift apart.
    public companion object {
        /** The most bytes one value may hold. */
        public const val VALUE_LIMIT: Int = KV_VALUE_LIMIT

        /** The most bytes one plugin's values may hold together. */
        public const val PLUGIN_LIMIT: Int = KV_PLUGIN_LIMIT
    }
}

/**
 * `cox_invoke_tool`'s way into the session: one tool call run as a model's call runs (`PreToolUse`, the permission
 * engine, the sandbox, the archive), its approval naming the plugin. The adapters (K7d) wire the session's tool
 * path behind it.
 */
public interface ToolInvoker {
    /**
     * Runs tool [name] with [input] for plugin [pluginId]. A denial, a hook's block or an unknown tool is a result
     * with `ok = false`, as the model would see it; [CoreFailure] means the session itself failed.
     */
    public suspend fun invoke(
        pluginId: String,
        name: String,
        input: JsonElement,
    ): ToolResult
}

/**
 * `cox_model_call`'s way to a model: the router, the budget gate and the usage ledger, with the job attributed to
 * the plugin. The adapters (K7d) wire the session's provider behind it.
 */
public interface ModelCaller {
    /**
     * Runs [request] at [tier], already clamped to the grant and never `think`, for plugin [pluginId]. A budget
     * refusal is [CoreFailure] with [CoreError.Budget].
     */
    public suspend fun call(
        pluginId: String,
        tier: Tier,
        request: Request,
    ): List<ProviderEvent>

    /**
     * Runs [request] on [section], one of plugin [pluginId]'s own provider sections, for [model]: a decision's
     * call-out, gated and ledgered like a cheap-tier call. A section no plugin serves is [CoreFailure] with
     * [CoreError.Denied].
     */
    public suspend fun callOwn(
        pluginId: String,
        section: String,
        model: String,
        request: Request,
    ): List<ProviderEvent>
}

/**
 * The running `cox_tool_call`'s end of its tool context: where `cox_output` lines go and what `cox_cancelled`
 * reads.
 */
public class ToolSlot(
    /** Takes one progress line. */
    public val output: (String) -> Unit,
    /** Whether the call was cancelled. */
    public val cancelled: () -> Boolean,
)
