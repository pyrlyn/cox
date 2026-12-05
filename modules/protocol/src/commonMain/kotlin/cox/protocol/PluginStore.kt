package cox.protocol

import kotlinx.serialization.json.JsonElement

/**
 * Where a plugin grant applies: the whole user install, or one repository. A project plugin's grant is also keyed on
 * the repository root, so a repository never silently gains what the user granted elsewhere.
 */
public sealed interface GrantScope {
    /** `<cox home>/plugins/<id>`: applies in every repository. */
    public data object User : GrantScope

    /** `<git root>/.cox/plugins/<id>`: applies only in the repository at [root]. */
    public data class Project(
        /** The repository root, as discovery found it. */
        public val root: String,
    ) : GrantScope
}

/**
 * One `plugin_grants` row: the capabilities approved for a plugin id at one package digest, in one scope. [capabilities]
 * and [source] are opaque here; the plugin host shapes them and the store returns them unchanged.
 */
public data class PluginGrant(
    /** The plugin's manifest id. */
    public val pluginId: String,
    /** Where the grant applies. */
    public val scope: GrantScope,
    /** The package digest the grant was decided against; changed bytes are another row, never an update of this one. */
    public val digest: String,
    /** The approved capability lines, as a JSON array of strings. */
    public val capabilities: JsonElement,
    /** Whether the plugin may load under this grant. */
    public val enabled: Boolean,
    /** Where the package came from, as `install` recorded it (`{"kind": "path", ...}`). */
    public val source: JsonElement,
    /** When the user decided, RFC 3339. */
    public val decidedAt: String,
)

/** The largest kv value a plugin may store; a larger write is [StoreError.QuotaExceeded]. */
public const val KV_VALUE_LIMIT: Int = 64 * 1024

/** The most kv bytes one plugin may hold across its keys. */
public const val KV_PLUGIN_LIMIT: Int = 1024 * 1024

/**
 * Plugin grants and the plugins' key-value state. Apart from [Store] so persisting plugin state does not grow the
 * interface every other surface implements. Every failure is a [StoreException].
 */
public interface PluginStore {
    /** The grant on file for exactly this plugin id, scope and digest, or `null`. */
    public suspend fun grantGet(
        pluginId: String,
        scope: GrantScope,
        digest: String,
    ): PluginGrant?

    /** Inserts the grant, replacing one at the same id, scope and digest. */
    public suspend fun grantPut(grant: PluginGrant)

    /** Flips `enabled` on an existing grant; [StoreError.NotFound] when there is none at that key. */
    public suspend fun grantSetEnabled(
        pluginId: String,
        scope: GrantScope,
        digest: String,
        enabled: Boolean,
    )

    /** Deletes every grant of [pluginId], in every scope and at every digest. */
    public suspend fun grantsDelete(pluginId: String)

    /** One kv value, or `null`. */
    public suspend fun kvGet(
        pluginId: String,
        key: String,
    ): ByteArray?

    /** Writes one kv value; [StoreError.QuotaExceeded] over [KV_VALUE_LIMIT] or [KV_PLUGIN_LIMIT]. */
    public suspend fun kvPut(
        pluginId: String,
        key: String,
        value: ByteArray,
    )

    /** Deletes one kv value; an absent key is not an error. */
    public suspend fun kvDelete(
        pluginId: String,
        key: String,
    )

    /** Deletes every kv value of [pluginId]. */
    public suspend fun kvDeleteAll(pluginId: String)
}
