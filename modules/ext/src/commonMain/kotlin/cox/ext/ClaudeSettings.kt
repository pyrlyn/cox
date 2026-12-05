package cox.ext

import cox.protocol.HookConfig
import cox.protocol.HookKind
import kotlinx.io.files.Path
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * What cox lifts from Claude Code's `settings.json` files: the permission rules and the hooks. Rules and hooks
 * accumulate in file order, so a later file cannot cancel an earlier deny. Everything else in a file is ignored.
 */
public class ClaudeSettings(
    public val allow: List<String> = emptyList(),
    public val ask: List<String> = emptyList(),
    public val deny: List<String> = emptyList(),
    public val hooks: Map<String, List<HookConfig>> = emptyMap(),
    /** The files that were read. */
    public val files: List<String> = emptyList(),
    /** A file skipped or a hook type left out, one line each. */
    public val notices: List<String> = emptyList(),
) {
    /** The settings as a config layer (`permissions.*` rule lists, `hooks.<Event>` arrays); `null` without a file. */
    public fun layer(): JsonObject? {
        if (files.isEmpty()) return null
        return buildJsonObject {
            put(
                "permissions",
                buildJsonObject {
                    put("allow", strings(allow))
                    put("ask", strings(ask))
                    put("deny", strings(deny))
                },
            )
            put("hooks", JsonObject(hooks.mapValues { (_, list) -> JsonArray(list.map(::entry)) }))
        }
    }

    private fun strings(list: List<String>) = JsonArray(list.map(::JsonPrimitive))

    private fun entry(hook: HookConfig): JsonObject =
        buildJsonObject {
            hook.matcher?.let { put("matcher", it) }
            put("command", hook.command)
            hook.timeoutS?.let { put("timeout_s", it) }
            put("kind", hook.kind.name.lowercase())
        }

    public companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** `~/.claude/settings.json`: the user's own layer. */
        public fun userPaths(claudeHome: Path): List<Path> = listOf(Path(claudeHome, "settings.json"))

        /** `.claude/settings.json`, then `.claude/settings.local.json`: a repository's, which counts as project. */
        public fun projectPaths(project: Path): List<Path> =
            listOf(Path(project, ".claude", "settings.json"), Path(project, ".claude", "settings.local.json"))

        /** Reads every file of [paths] that exists; a file that is not settings JSON is skipped with a notice. */
        public fun load(paths: List<Path>): ClaudeSettings {
            val read = paths.mapNotNull { path -> Disk.text(path)?.let { path to it } }
            val notices = mutableListOf<String>()
            val files = read.mapNotNull { (path, text) -> parse(path, text, notices)?.let { path to it } }
            val hooks = linkedMapOf<String, MutableList<HookConfig>>()
            for ((path, file) in files) {
                file.hooks.forEach { (event, matchers) ->
                    hooks.getOrPut(event) { mutableListOf() } += matchers.flatMap { hooksOf(path, it, notices) }
                }
            }
            return ClaudeSettings(
                allow = files.flatMap { it.second.permissions.allow },
                ask = files.flatMap { it.second.permissions.ask },
                deny = files.flatMap { it.second.permissions.deny },
                hooks = hooks,
                files = files.map { it.first.toString() },
                notices = notices,
            )
        }

        private fun parse(
            path: Path,
            text: String,
            notices: MutableList<String>,
        ): SettingsFile? =
            try {
                json.decodeFromString(SettingsFile.serializer(), text)
            } catch (e: SerializationException) {
                notices += "claude settings $path skipped: ${e.message.orEmpty().lineSequence().first()}"
                null
            } catch (e: IllegalArgumentException) {
                notices += "claude settings $path skipped: ${e.message.orEmpty().lineSequence().first()}"
                null
            }

        // `command`, `prompt` and `http` become a cox hook; any other type (Claude's `agent` among them) is named in a
        // notice, because the runner knows only these three.
        private fun hooksOf(
            path: Path,
            matcher: SettingsMatcher,
            notices: MutableList<String>,
        ): List<HookConfig> =
            matcher.hooks.mapNotNull { entry ->
                val kind =
                    when (entry.type) {
                        "command" -> HookKind.COMMAND to entry.command
                        "prompt" -> HookKind.PROMPT to entry.prompt.ifEmpty { entry.command }
                        "http" -> HookKind.HTTP to entry.url.ifEmpty { entry.command }
                        else -> null
                    }
                if (kind ==
                    null
                ) {
                    notices += "claude settings $path: hook type ${entry.type.ifEmpty { "(none)" }} skipped"
                }
                kind?.let { (k, command) -> HookConfig(matcher.matcher, command, entry.timeout, k) }
            }
    }
}

@Serializable
private class SettingsFile(
    val permissions: SettingsPermissions = SettingsPermissions(),
    val hooks: Map<String, List<SettingsMatcher>> = emptyMap(),
)

@Serializable
private class SettingsPermissions(
    val allow: List<String> = emptyList(),
    val ask: List<String> = emptyList(),
    val deny: List<String> = emptyList(),
)

@Serializable
private class SettingsMatcher(
    val matcher: String? = null,
    val hooks: List<SettingsHook> = emptyList(),
)

@Serializable
private class SettingsHook(
    val type: String = "",
    val command: String = "",
    // Claude keeps a prompt hook's text and an http hook's URL in their own keys.
    val prompt: String = "",
    val url: String = "",
    @SerialName("timeout")
    val timeout: Int? = null,
)
