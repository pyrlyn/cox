package cox.ext

import kotlinx.io.files.Path

/** One parsed `SKILL.md`. */
public data class Skill(
    public val name: String,
    public val description: String,
    public val license: String? = null,
    /** Tools the skill may use while active; empty means no restriction. */
    public val allowedTools: List<String> = emptyList(),
    public val metadata: Map<String, String> = emptyMap(),
    public val compatibility: String? = null,
    /** The `SKILL.md` path, for listings and error messages. */
    public val path: String,
    /** The folder the `SKILL.md` sits in: a skill may name files beside it. */
    public val dir: String,
    /** The Markdown after the front matter, returned when the skill is loaded. */
    public val body: String,
)

/**
 * Agent Skills: `SKILL.md` discovery and the index line the model sees up front. The body stays out of the prompt
 * until [SkillTool] hands it out, which is the point of the format, so discovery and loading are separate steps.
 */
public object Skills {
    /** The file every skill folder holds. */
    public const val FILE: String = "SKILL.md"

    private const val MAX_NAME = 64

    /** The folders to scan, in precedence order (later wins): the cox home, Claude's home, then the project. */
    public fun dirs(
        coxHome: Path?,
        claudeHome: Path?,
        project: Path?,
    ): List<Path> =
        listOfNotNull(
            coxHome?.let { Path(it, "skills") },
            claudeHome?.let { Path(it, "skills") },
            project?.let { Path(it, ".cox", "skills") },
            project?.let { Path(it, ".claude", "skills") },
        )

    /** Every `<dir>/<skill>/SKILL.md`; a malformed skill is skipped with a notice, a missing folder is empty. */
    public fun discover(
        dirs: List<Path>,
        headers: HeaderReader,
    ): Found<Skill> =
        discoverIn(
            kind = "skill",
            dirs = dirs,
            paths = { dir ->
                Disk
                    .list(dir)
                    .filter(Disk::isDirectory)
                    .map { Path(it, FILE) }
                    .filter(Disk::isFile)
            },
            name = Skill::name,
        ) { parseFile(it, headers) }

    /**
     * One `SKILL.md`, parsed and checked as [discover] does: a granted plugin's skill folders live outside the skill
     * dirs.
     */
    public fun parseFile(
        path: Path,
        headers: HeaderReader,
    ): Skill {
        val (header, body) = FrontMatter.parse(readOrThrow(path), headers)
        val name = header.string("name") ?: throw ExtException("missing `name`")
        val dir = path.parent
        checkName(name, dir?.name.orEmpty())
        val description =
            header.string("description")?.takeIf { it.isNotBlank() } ?: throw ExtException("missing `description`")
        return Skill(
            name = name,
            description = description.trim(),
            license = header.string("license"),
            allowedTools = header.names("allowed-tools"),
            metadata = header.texts("metadata").orEmpty(),
            compatibility = header.string("compatibility"),
            path = path.toString(),
            dir = dir?.toString().orEmpty(),
            body = body.trim(),
        )
    }

    /**
     * Adds one plugin's skills to [local]: a name already loaded (a user or project skill, or an earlier plugin's)
     * keeps its place and the plugin's is skipped with a notice, so installing a plugin never silently replaces a
     * skill the user wrote.
     */
    public fun merge(
        local: Found<Skill>,
        plugin: List<Skill>,
        pluginId: String,
    ): Found<Skill> {
        val items = local.items.toMutableList()
        val notices = local.notices.toMutableList()
        for (skill in plugin) {
            if (items.any { it.name == skill.name }) {
                notices += "plugin $pluginId: skill ${skill.name} skipped; a skill with that name is already loaded"
            } else {
                items += skill
            }
        }
        return Found(items, notices)
    }

    /**
     * The index the instructions block carries: one line per skill, no bodies. Empty without skills, so the prefix
     * of a user without any does not change.
     */
    public fun index(skills: List<Skill>): String =
        if (skills.isEmpty()) {
            ""
        } else {
            "# Skills\nCall the `skill` tool with a name to load its instructions.\n" +
                skills.joinToString("") { "- ${it.name}: ${it.description}\n" }
        }

    // The spec's rule: lowercase letters, digits and hyphens, at most 64 characters, and the folder's own name.
    private fun checkName(
        name: String,
        folder: String,
    ) {
        val problem =
            when {
                name.isEmpty() || name.length > MAX_NAME -> "name must be 1–64 characters"

                !name.all {
                    it in 'a'..'z' || it in '0'..'9' || it == '-'
                } -> "name `$name` must be lowercase letters, digits and hyphens"

                folder != name -> "name `$name` does not match its directory `$folder`"

                else -> null
            }
        if (problem != null) throw ExtException(problem)
    }
}
