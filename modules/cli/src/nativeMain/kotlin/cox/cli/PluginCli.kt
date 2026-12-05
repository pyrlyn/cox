package cox.cli

import cox.config.findGitRoot
import cox.pluginapi.PluginManifest
import cox.pluginhost.Fetched
import cox.pluginhost.InstallSource
import cox.pluginhost.SourceRefused
import cox.pluginhost.Staging
import cox.pluginhost.capabilityList
import cox.pluginhost.fetchSource
import cox.pluginhost.writeGrant
import cox.protocol.Config
import cox.protocol.GrantScope
import cox.protocol.PluginStore
import cox.protocol.StoreException
import cox.sanitize.sanitize
import cox.store.SqliteStore
import cox.store.plugins
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * What every `cox plugin` action runs against: the home, the working folder and its repository, the streams, and the
 * grant store. The files change only through `:plugin-host`'s lifecycle; this keeps the prompts and the output, as
 * the archive's `plugin_cmd.rs` did. Every manifest string printed is sanitized: a project plugin's `plugin.toml`
 * is repository content, as untrusted as a tool result.
 */
internal class PluginCli(
    val config: Config,
    val place: RunPlace,
) {
    val home: String = place.home.toString()
    private val console = place.host.console

    /** The repository root of the working folder, where project plugins live; null outside a repository. */
    fun gitRoot(): String? = findGitRoot(SystemFileSystem.resolve(place.cwd))?.toString()

    /** [path] resolved against the working folder and to its real path, so a recorded source reads from anywhere. */
    fun canonical(path: String): Path {
        val given = Path(path)
        return SystemFileSystem.resolve(if (given.isAbsolute) given else Path(place.cwd, path))
    }

    fun out(line: String) = console.out(line)

    /** Whether standard input is a terminal: headless never approves an update, whatever stdin says. */
    fun interactive(): Boolean = place.host.devices.terminal.keyboard.echoes

    /** Asks [question] on standard error and reads one line: `y`, `Y` or `yes` approve, anything else declines. */
    suspend fun confirm(question: String): Boolean {
        console.err("$question [y/N] ")
        return place.host.stdin()?.trim() in APPROVALS
    }

    /**
     * [source]'s package put in [staging] through the fetchers of this line: an archive downloaded and checked against
     * its pinned hash, a git source cloned. A refusal is worded for the user, with whatever the server or `git` said
     * sanitized.
     */
    suspend fun fetched(
        staging: Staging,
        source: InstallSource,
    ): Fetched =
        refusedAsError {
            val fetchers = place.host.devices.fetch
            fetchSource(staging, source, fetchers.commands, fetchers.archives)
        }

    /** Runs [block] with the grant store, closing it after. */
    suspend fun <T> withStore(block: suspend (PluginStore) -> T): T {
        val store = SqliteStore.open(place.home)
        return try {
            block(store.plugins())
        } finally {
            store.close()
        }
    }

    /** [withStore], or [block] with no store when it does not open: a listing still shows what discovery found. */
    suspend fun <T> withStoreOrNone(block: suspend (PluginStore?) -> T): T {
        val store =
            try {
                SqliteStore.open(place.home)
            } catch (_: StoreException) {
                return block(null)
            }
        return try {
            block(store.plugins())
        } finally {
            store.close()
        }
    }

    /**
     * The capability list in words, then the question unless [Decision.yes]; on approval the grant is written (it
     * replaces any row at the same id, scope and digest) and the answer is true. A decline writes nothing, so a later
     * `enable` sees a fresh approval request rather than a stale disabled grant.
     */
    suspend fun decide(
        lines: MutableList<String>,
        store: PluginStore,
        decision: Decision,
    ): Boolean {
        val manifest = decision.manifest
        val caps = capabilityList(manifest)
        lines += "${sanitize(manifest.name)} (${sanitize(manifest.version)})"
        if (manifest.description.isNotEmpty()) lines += "  ${sanitize(manifest.description)}"
        if (caps.isEmpty()) {
            lines += "  asks for no capabilities"
        } else {
            lines += "  asks to be able to:"
            caps.forEach { lines += "    - ${sanitize(it)}" }
        }
        val id = manifest.id
        // The lines so far are what the question is about, so they show before it.
        lines.forEach(::out)
        lines.clear()
        if (!decision.yes && !confirm("grant $id these capabilities?")) {
            lines += "plugin $id not enabled"
            return false
        }
        store.writeGrant(id, decision.scope, decision.digest, caps, decision.source)
        lines += "plugin $id enabled"
        return true
    }

    private companion object {
        val APPROVALS = setOf("y", "Y", "yes")
    }
}

/** One approval question: the manifest asked about, the grant key it would be stored under, and its source. */
internal class Decision(
    val manifest: PluginManifest,
    val scope: GrantScope,
    val digest: String,
    val source: JsonElement,
    val yes: Boolean,
)

/** [block], with a [SourceRefused] worded as the command's; it can quote a server or `git`, so it is sanitized. */
internal inline fun <T> refusedAsError(block: () -> T): T =
    try {
        block()
    } catch (refused: SourceRefused) {
        throw PluginCommandException(sanitize(refused.message.orEmpty()), refused)
    }

/** A grant read that fails counts as no grant, never a wider one. */
internal inline fun <T> storedOrNone(read: () -> T?): T? =
    try {
        read()
    } catch (_: StoreException) {
        null
    }

/** `{"kind": kind, "path": path, ...}`, the source a grant records. */
internal fun sourceOf(
    kind: String,
    path: String,
    vararg more: Pair<String, String>,
): JsonElement =
    JsonObject(
        mapOf("kind" to JsonPrimitive(kind), "path" to JsonPrimitive(path)) +
            more.associate { it.first to JsonPrimitive(it.second) },
    )
