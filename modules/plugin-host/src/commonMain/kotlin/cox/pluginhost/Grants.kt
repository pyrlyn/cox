package cox.pluginhost

import cox.glob.Utf8Order
import cox.pluginapi.ModelTier
import cox.pluginapi.PluginManifest
import cox.protocol.PluginGrant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// The grant check, the archive's `grant.rs`: whether a discovered plugin may load under the grant on file. Pure, so
// every surface (session open, `cox plugin list`, `cox doctor`) answers the same question the same way.

/** What a plugin may do at session open. */
public sealed interface GrantVerdict {
    /** The digest matches and every requested capability is granted. */
    public data object Granted : GrantVerdict

    /**
     * No grant for these bytes, or the manifest asks for more than was granted. [added] is what approval would newly
     * allow, [removed] what the grant allows and the manifest no longer asks for; both sorted.
     */
    public data class NeedsApproval(
        public val added: List<String>,
        public val removed: List<String>,
    ) : GrantVerdict

    /** The user turned the plugin off (`cox plugin disable`). */
    public data object Disabled : GrantVerdict
}

/** Where a plugin's directory was found. */
public enum class PluginSource(
    /** The word listings and the doctor print. */
    public val wireName: String,
) {
    /** `<cox home>/plugins/<id>/versions/<digest12>/`, following `current`, or a `cox plugin link` target. */
    USER("user"),

    /** `<git root>/.cox/plugins/<id>/`, read in place. */
    PROJECT("project"),
}

private const val MODEL_CHEAP = "model:cheap"
private const val MODEL_CODE = "model:code"
private const val LINK_KIND = "link"

/**
 * Checks [manifest] at [digest] against the grant on file. Asking for fewer capabilities never re-asks; changed bytes
 * always do, since the grant names the digest it was decided against, except for a `cox plugin link`ed plugin, whose
 * grant is stored under [LINK_DIGEST] so a rebuild never moves it off its row. A grant whose capabilities are not a
 * list of strings grants nothing: a corrupt row must never widen what loads.
 */
public fun checkGrant(
    manifest: PluginManifest,
    digest: String,
    stored: PluginGrant?,
): GrantVerdict {
    val requested = capabilityList(manifest)
    return when {
        stored == null -> {
            GrantVerdict.NeedsApproval(requested, emptyList())
        }

        !stored.enabled -> {
            GrantVerdict.Disabled
        }

        else -> {
            val granted = grantedLines(stored).sortedWith(Utf8Order).toSet()
            val added = requested.filter { !covered(it, granted) }
            val digestOk = stored.digest == digest || isLinked(stored)
            if (digestOk && added.isEmpty()) {
                GrantVerdict.Granted
            } else {
                GrantVerdict.NeedsApproval(added, granted.filter { it !in requested })
            }
        }
    }
}

private fun grantedLines(grant: PluginGrant): List<String> {
    val lines = grant.capabilities as? JsonArray ?: return emptyList()
    val strings = lines.map { (it as? JsonPrimitive)?.takeIf { line -> line.isString }?.content }
    return if (strings.any { it == null }) emptyList() else strings.filterNotNull().map(::readLine).distinct()
}

// `install` records `{"kind": "path", ...}`; `cox plugin link` records `{"kind": "link", ...}`.
private fun isLinked(grant: PluginGrant): Boolean =
    ((grant.source as? JsonObject)?.get("kind") as? JsonPrimitive)?.takeIf { it.isString }?.content == LINK_KIND

// The model tier is the one ordered capability: a `code` grant covers a request for `cheap`.
private fun covered(
    capability: String,
    granted: Set<String>,
): Boolean = capability in granted || (capability == MODEL_CHEAP && MODEL_CODE in granted)

// A stored `ui.keys` is the old spelling of `terminal.keys`, so a grant from before surfaces neither asks again nor
// shows as removed.
private fun readLine(line: String): String = if (line == "ui.keys") "terminal.keys" else line

/**
 * The manifest's requests as one sorted line each: the unit of approval and the JSON array a grant stores. Covers
 * `[capabilities]`, the sections that reach the network or run a program (`[[provider]]`, `[[mcp]]`,
 * `[[language_servers]]`, `[[debug_adapters]]`, `[[external_agents]]`, `[[cloud_agents]]`) and the `[[agents]]` and
 * `[[skills]]` it brings, so a diff names every one of them.
 */
public fun capabilityList(manifest: PluginManifest): List<String> {
    val out = mutableSetOf<String>()
    out += listedCapabilities(manifest)
    out += flagCapabilities(manifest)
    out += manifest.capabilities.ide.grantLines()
    when (manifest.capabilities.model) {
        ModelTier.Cheap -> out += MODEL_CHEAP
        ModelTier.Code -> out += MODEL_CODE
        null -> Unit
    }
    out += declaredSections(manifest)
    return out.sortedWith(Utf8Order)
}

private fun listedCapabilities(manifest: PluginManifest): List<String> {
    val caps = manifest.capabilities
    val lists =
        listOf(
            "events" to caps.events,
            "hooks" to caps.hooks,
            "tools" to caps.tools,
            "invoke" to caps.invoke,
            "net" to caps.net,
            "fs.read" to caps.fs.read,
            "fs.write" to caps.fs.write,
            "decide" to caps.decide,
            "ui.render" to caps.ui.render,
        )
    return lists.flatMap { (kind, items) -> items.map { "$kind:$it" } }
}

private fun flagCapabilities(manifest: PluginManifest): List<String> {
    val caps = manifest.capabilities
    val flags =
        listOf(
            "wasi" to manifest.wasi,
            "context" to caps.context,
            "kv" to caps.kv,
            "ui.status" to caps.ui.status,
            "ui.panel" to caps.ui.panel,
            "ui.overlay" to caps.ui.overlay,
            "ui.commands" to caps.ui.commands,
            "terminal.keys" to caps.terminalKeys(),
            "desktop.inspector" to caps.desktop.inspector,
            "desktop.toolbar" to caps.desktop.toolbar,
            "desktop.palette" to caps.desktop.palette,
            "desktop.notify" to caps.desktop.notify,
            "desktop.canvas" to caps.desktop.canvas,
        )
    return flags.filter { it.second }.map { it.first }
}

private fun argv(
    command: String,
    args: List<String>,
): String = (listOf(command) + args).joinToString(" ")

private fun declaredSections(manifest: PluginManifest): List<String> =
    manifest.provider.map { "provider:${it.name} ${it.baseUrl} key=${it.apiKeyEnv ?: "-"}" } +
        manifest.mcp.map { "mcp:${it.name} ${it.url ?: argv(it.command.orEmpty(), it.args)}" } +
        manifest.languageServers.map { "lsp:${it.name} ${argv(it.command, it.args)}" } +
        manifest.debugAdapters.map { "dap:${it.name} ${argv(it.command, it.args)}" } +
        manifest.externalAgents.map { "agent:${it.name} ${argv(it.command, it.args)} key=${it.keyEnv}" } +
        // The line names the fixed host, the key, the model and what leaves the machine, so approving it is informed
        // and any change asks again.
        manifest.cloudAgents.map {
            "cloud-agent:${it.name} ${it.backend.wireName} host=${it.backend.host} key=${it.keyEnv} " +
                "model=${it.model ?: "default"}; sends the prompt and the repository's GitHub URL; " +
                "the service clones the repository and pushes a branch on its servers, billed to your plan"
        } +
        // `subagent:`, so a definition file never reads as the process-spawning `agent:` line.
        manifest.agents.map { "subagent:${it.name} ${it.file}" } +
        manifest.skills.map { "skill:${it.name} ${it.dir}" }
