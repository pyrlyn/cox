package cox.session

import cox.core.AgentTool
import cox.core.Stable
import cox.core.SubagentPreset
import cox.ext.AgentDef
import cox.ext.Agents
import cox.ext.Commands
import cox.ext.FileCommand
import cox.ext.HeaderReader
import cox.ext.InstructionRoots
import cox.ext.Instructions
import cox.ext.Skill
import cox.ext.SkillTool
import cox.ext.Skills
import cox.memory.MemoryHome
import cox.memory.promptIndex
import cox.protocol.CommandRow
import cox.protocol.Config
import cox.protocol.Job
import cox.protocol.Jobs
import kotlinx.io.files.Path

/**
 * The extension files a session read when it opened: the skills the `skill` tool hands out, the slash commands the
 * palette lists, the agent definitions, and the instruction text the model is told. They are read once, so the
 * instructions block stays byte for byte the same for every call of the session.
 */
public class Extensions(
    public val skills: List<Skill> = emptyList(),
    public val commands: List<FileCommand> = emptyList(),
    public val agents: List<AgentDef> = emptyList(),
    /** The instruction files, the skills index and the memory index that join the instructions block. */
    public val stable: Stable = Stable(),
    /** A file skipped or dropped, one line each; the session runs without it. */
    public val notices: List<String> = emptyList(),
) {
    /** The [commands] as palette rows; a command without a description is helped by the file it comes from. */
    public fun commandRows(): List<CommandRow> =
        commands.map { CommandRow(it.name, it.usage, it.description ?: it.path) }
}

/**
 * Reads the instruction files of [places] and the skills, commands and agents of the cox home, Claude's home and the
 * project. A machine without a front-matter reader reads none of them, so a test machine never sees the real homes.
 * The memory index comes from [memory] either way: that is a folder of the cox home the session opened its store in.
 */
internal fun readExtensions(
    places: Places,
    config: Config,
    headers: HeaderReader?,
    memory: MemoryHome,
): Extensions {
    val memoryIndex = if (config.memory.enabled) promptIndex(memory.dir, config.context.memoryBudgetTokens) else ""
    if (headers == null) return Extensions(stable = Stable(memoryIndex = memoryIndex))
    val coxHome = places.home
    val claudeHome = places.userHome?.let { Path(it, CLAUDE_DIR) }
    // A worktree session reads the main checkout's extensions, as the archive did, so every tree of one repository
    // offers the same skills and commands.
    val project = Path(places.project ?: places.projectRoot ?: places.cwd)
    val skills = Skills.discover(Skills.dirs(coxHome, claudeHome, project), headers)
    val commands = Commands.discover(Commands.dirs(coxHome, claudeHome, project), headers)
    val agents = Agents.discover(Agents.dirs(coxHome, claudeHome, project), headers)
    val roots = InstructionRoots(coxHome, claudeHome, places.projectRoot?.let(::Path), Path(places.cwd))
    val instructions = Instructions.load(roots, config.context.instructionBudgetTokens)
    return Extensions(
        skills = skills.items,
        commands = commands.items,
        agents = agents.items,
        stable = Stable(instructions.block, Skills.index(skills.items), memoryIndex),
        notices = instructions.notices + skills.notices + commands.notices + agents.notices,
    )
}

/** The deferred `skill` tool, when there is a skill for it to hand out. */
internal fun skillTools(extensions: Extensions): List<SkillTool> =
    if (extensions.skills.isEmpty()) emptyList() else listOf(SkillTool(extensions.skills))

/** The deferred `agent` tool over the definitions that are not disabled, when there is one. */
internal fun agentTools(
    extensions: Extensions,
    jobs: Jobs,
): List<AgentTool> {
    val presets = extensions.agents.filterNot { it.disabled }.map { subagentPreset(it, jobs) }
    return if (presets.isEmpty()) emptyList() else listOf(AgentTool(presets))
}

// A shipped preset runs where the `[jobs]` table sends its job; a file names its own model.
private fun subagentPreset(
    def: AgentDef,
    jobs: Jobs,
): SubagentPreset {
    val shipped = Agents.isPreset(def)
    val job =
        when (def.name.takeIf { shipped }) {
            EXPLORE -> Job.Explore
            SHELL -> Job.Shell
            else -> Job.Agent
        }
    return SubagentPreset(
        name = def.name,
        description = def.description,
        prompt = def.body,
        tools = def.tools,
        tier = if (shipped) jobs.tierFor(job) else Agents.tierFor(def.model),
        mode = def.permissionMode,
        job = job,
    )
}

private const val EXPLORE = "explore"
private const val SHELL = "shell"
private const val CLAUDE_DIR = ".claude"
