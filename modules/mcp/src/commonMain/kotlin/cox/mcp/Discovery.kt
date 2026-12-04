package cox.mcp

import cox.jsonrpc.text
import cox.protocol.McpServerConfig
import kotlinx.io.IOException
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// Where MCP servers are declared: `[mcp.servers]` in config, the project's `.mcp.json`, Claude Code's
// `~/.claude.json` (read-only), plus granted plugins' entries. Config wins over `.mcp.json` over `~/.claude.json` over
// a plugin; `${VAR}` and `${VAR:-default}` expand from the environment, except in a plugin's entries.

/** The source name of a server from cox's own `[mcp.servers]`. */
public const val SOURCE_CONFIG: String = "config"

/** The source name of a server from the project's `.mcp.json`. */
public const val SOURCE_MCP_JSON: String = ".mcp.json"

/** The source name of a server from Claude Code's `~/.claude.json`. */
public const val SOURCE_CLAUDE_JSON: String = "~/.claude.json"

private const val PLUGIN_SOURCE = "plugin:"
private const val CLAUDE_JSON = ".claude.json"
private const val VAR_START = "\${"

/** The servers found, where each came from (`config`, `.mcp.json`, `~/.claude.json` or `plugin:<id>`), and notices. */
public data class Discovered(
    public val servers: Map<String, McpServerConfig> = emptyMap(),
    public val sources: Map<String, String> = emptyMap(),
    public val notices: List<String> = emptyList(),
)

/** Merges the three sources, lowest precedence first; [env] reads one environment variable for `${VAR}`. */
public fun discover(
    config: Map<String, McpServerConfig>,
    project: Path?,
    home: Path?,
    env: (String) -> String?,
): Discovered {
    val servers = LinkedHashMap<String, McpServerConfig>()
    val sources = LinkedHashMap<String, String>()
    val notices = mutableListOf<String>()

    fun add(
        entries: Map<String, McpServerConfig>,
        source: String,
    ) = entries.forEach { (name, cfg) ->
        servers[name] = cfg
        sources[name] = source
    }
    if (home != null) {
        val file = readJson(Path(home, CLAUDE_JSON), notices)
        // Claude keeps user-scope servers at the top and project-scope ones under `projects.<abs path>`.
        val projectScope = project?.let { ((file?.get("projects") as? JsonObject)?.get(it.toString()) as? JsonObject) }
        add(serversIn(file?.get("mcpServers")) + serversIn(projectScope?.get("mcpServers")), SOURCE_CLAUDE_JSON)
    }
    if (project != null) add(serversIn(readJson(projectFile(project), notices)?.get("mcpServers")), SOURCE_MCP_JSON)
    add(config, SOURCE_CONFIG)
    return Discovered(servers.mapValues { (_, cfg) -> expanded(cfg, env) }, sources, notices)
}

/**
 * A granted plugin's servers join as the lowest-precedence source, named `<id>-<name>`: a server of that name from
 * any other source wins, and the plugin's is dropped with a notice. Call it after [discover]. Nothing is expanded:
 * the user approved the argv as shown, and expansion would hand the user's environment, keys included, to the
 * plugin's process. The caller has already wrapped a stdio command in the sandbox.
 */
public fun Discovered.withPlugin(
    id: String,
    plugin: List<Pair<String, McpServerConfig>>,
): Discovered {
    val servers = LinkedHashMap(servers)
    val sources = LinkedHashMap(sources)
    val notices = notices.toMutableList()
    for ((short, cfg) in plugin) {
        val name = "$id-$short"
        val shadow = sources[name]
        if (shadow != null) {
            notices += "mcp: plugin $id's server $name is shadowed by $shadow"
        } else {
            sources[name] = PLUGIN_SOURCE + id
            servers[name] = cfg
        }
    }
    return Discovered(servers, sources, notices)
}

/** The `.mcp.json` path cox reads for [project]. */
public fun projectFile(project: Path): Path = Path(project, SOURCE_MCP_JSON)

/** A missing file is nothing; a broken one is a notice, and the rest of discovery goes on. */
private fun readJson(
    path: Path,
    notices: MutableList<String>,
): JsonObject? {
    val text = readText(path) ?: return null
    return try {
        Json.parseToJsonElement(text) as? JsonObject
    } catch (e: SerializationException) {
        notices += "mcp: $path skipped: ${e.message}"
        null
    }
}

private fun readText(path: Path): String? =
    try {
        if (SystemFileSystem.exists(path)) SystemFileSystem.source(path).buffered().use { it.readString() } else null
    } catch (_: IOException) {
        null
    }

/**
 * `{ name: { command, args, env, url, ... } }`; keys cox does not model (`type`, `headers`, `disabled`) are
 * ignored.
 */
private fun serversIn(map: JsonElement?): Map<String, McpServerConfig> =
    (map as? JsonObject)
        .orEmpty()
        .mapNotNull { (name, value) ->
            (value as? JsonObject)?.let { name to serverOf(it) }
        }.toMap()

private fun serverOf(entry: JsonObject): McpServerConfig =
    McpServerConfig(
        command = entry.text("command"),
        args =
            (entry["args"] as? JsonArray).orEmpty().mapNotNull {
                (it as? JsonPrimitive)
                    ?.takeIf { p ->
                        p.isString
                    }?.content
            },
        url = entry.text("url"),
        env =
            (entry["env"] as? JsonObject)
                .orEmpty()
                .mapNotNull { (key, value) ->
                    (value as? JsonPrimitive)?.takeIf { it.isString }?.let { key to it.content }
                }.toMap(),
        // `.mcp.json` and `~/.claude.json` carry no opt-out: cox's own `[mcp.servers.<name>]` sets `sandbox = false`,
        // and it fully shadows a same-named entry from here.
        sandbox = true,
    )

private fun expanded(
    cfg: McpServerConfig,
    env: (String) -> String?,
): McpServerConfig =
    cfg.copy(
        command = cfg.command?.let { expand(it, env) },
        url = cfg.url?.let { expand(it, env) },
        args = cfg.args.map { expand(it, env) },
        env = cfg.env.mapValues { (_, value) -> expand(value, env) },
    )

/** `${VAR}` and `${VAR:-default}`; an unset variable without a default expands to nothing, as a shell would. */
public fun expand(
    text: String,
    lookup: (String) -> String?,
): String =
    buildString {
        var rest = text
        while (true) {
            val start = rest.indexOf(VAR_START)
            val end = if (start < 0) -1 else rest.indexOf('}', start + VAR_START.length)
            if (end < 0) break
            append(rest, 0, start)
            val body = rest.substring(start + VAR_START.length, end)
            val name = body.substringBefore(":-")
            val default = if (":-" in body) body.substringAfter(":-") else ""
            append(lookup(name) ?: default)
            rest = rest.substring(end + 1)
        }
        append(rest)
    }
