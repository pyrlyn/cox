package cox.ext

import cox.protocol.PermissionMode
import cox.protocol.Tier
import kotlinx.io.files.Path

/** One subagent definition: what the `agent` tool may hand a child, narrowed, never widened. */
public data class AgentDef(
    /** The `preset` name an `agent` call names. */
    public val name: String,
    /** What the subagent is for, shown to the user and the model. */
    public val description: String,
    /** The tools the child may use; empty means every tool the parent has. */
    public val tools: List<String> = emptyList(),
    /** `model:` as written: a tier name, a Claude alias, a model id, or `inherit` (see [Agents.tierFor]). */
    public val model: String? = null,
    /** Where the definition lives, for listings and error messages. */
    public val path: String,
    /** The child's system prompt. */
    public val body: String,
    /** `disabled: true`: listed, but hidden from the model and refused by name. */
    public val disabled: Boolean = false,
    /** Claude Code's `permissionMode`: the mode the child asks for, which can only narrow the parent's. */
    public val permissionMode: PermissionMode? = null,
)

/** Subagent definitions from `agents/<name>.md` files, after the two presets the binary ships. */
public object Agents {
    private const val EMBEDDED = "<embedded>"

    /** `~/.cox/agents`, `~/.claude/agents`, `.cox/agents`, `.claude/agents`; later wins. */
    public fun dirs(
        coxHome: Path?,
        claudeHome: Path?,
        project: Path?,
    ): List<Path> =
        listOfNotNull(
            coxHome?.let { Path(it, "agents") },
            claudeHome?.let { Path(it, "agents") },
            project?.let { Path(it, ".cox", "agents") },
            project?.let { Path(it, ".claude", "agents") },
        )

    /**
     * The `explore` and `shell` presets, then every `*.md` of each folder. A file of the same name as a preset
     * replaces it, so a user can change either. A definition that loads with a caveat (an unknown `permissionMode`)
     * adds a notice and still loads.
     */
    public fun discover(
        dirs: List<Path>,
        headers: HeaderReader,
    ): Found<AgentDef> {
        val caveats = mutableListOf<String>()
        val presets = mutableListOf<AgentDef>()
        val skipped = mutableListOf<String>()
        for ((file, text) in AgentPresetData.files) {
            val name = file.removeSuffix(".md")
            try {
                presets += parse("$EMBEDDED/$file", text, headers, caveats)
            } catch (e: ExtException) {
                skipped += "embedded agent $name skipped: ${e.message}"
            }
        }
        val found =
            discoverIn(kind = "agent", dirs = dirs, paths = Disk::markdown, name = AgentDef::name) {
                parseFile(it, headers, caveats)
            }
        // A file named like a preset replaces it, and goes where a later file of a taken name would: last.
        val kept = presets.filter { preset -> found.items.none { it.name == preset.name } }
        return Found(kept + found.items, skipped + caveats + found.notices)
    }

    /** Whether [def] is one of the presets the binary ships, not a file that replaced it. */
    public fun isPreset(def: AgentDef): Boolean = def.path.startsWith("$EMBEDDED/")

    /** One definition file, read as [discover] reads one: a granted plugin's agent files live outside the dirs. */
    public fun parseFile(
        path: Path,
        headers: HeaderReader,
        caveats: MutableList<String>,
    ): AgentDef = parse(path.toString(), readOrThrow(path), headers, caveats)

    /**
     * Adds one plugin's definitions to [local]: a name already there (a file, a preset or an earlier plugin's) keeps
     * its place and the plugin's is skipped with a notice.
     */
    public fun merge(
        local: Found<AgentDef>,
        plugin: List<AgentDef>,
        pluginId: String,
    ): Found<AgentDef> {
        val items = local.items.toMutableList()
        val notices = local.notices.toMutableList()
        for (def in plugin) {
            if (items.any { it.name == def.name }) {
                notices +=
                    "plugin $pluginId: agent ${def.name} skipped; a definition with that name is already loaded"
            } else {
                items += def
            }
        }
        return Found(items, notices)
    }

    /**
     * The tier a `model:` value picks: a tier name, Claude's aliases (`haiku` cheap, `sonnet` code, `opus` think), a
     * model id by its family; `inherit` or nothing keeps the parent's tier (`null`).
     */
    public fun tierFor(model: String?): Tier? {
        val m = model?.trim()?.lowercase()
        return when {
            m == null || m.isEmpty() || m == "inherit" -> null
            m == "cheap" || "haiku" in m -> Tier.CHEAP
            m == "think" || "opus" in m || "fable" in m -> Tier.THINK
            else -> Tier.CODE
        }
    }

    /** Claude Code's `permissionMode` values and cox's own `auto`; `acceptEdits` is cox's `auto`. */
    public fun modeOf(raw: String): PermissionMode? =
        when (raw.trim()) {
            "default" -> PermissionMode.DEFAULT
            "plan" -> PermissionMode.PLAN
            "acceptEdits", "auto" -> PermissionMode.AUTO
            "bypassPermissions" -> PermissionMode.BYPASS
            else -> null
        }

    private fun parse(
        path: String,
        text: String,
        headers: HeaderReader,
        caveats: MutableList<String>,
    ): AgentDef {
        val (header, body) = FrontMatter.parse(text, headers)
        val name = header.string("name") ?: throw ExtException("missing `name`")
        val description = header.string("description") ?: throw ExtException("missing `description`")
        val mode =
            header.string("permissionMode")?.let { raw ->
                modeOf(raw).also {
                    if (it == null) {
                        caveats += "agent $path: unknown permissionMode \"$raw\" ignored; the parent's mode applies"
                    }
                }
            }
        return AgentDef(
            name = name,
            description = description.trim(),
            tools = header.names("tools"),
            model = header.string("model"),
            path = path,
            body = body.trim(),
            disabled = header.bool("disabled") ?: false,
            permissionMode = mode,
        )
    }
}
