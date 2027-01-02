package cox.core

import cox.protocol.Concurrency
import cox.protocol.Job
import cox.protocol.PermissionMode
import cox.protocol.Risk
import cox.protocol.Tier
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolOutput
import cox.protocol.ToolSpec
import cox.protocol.debugQuote
import cox.protocol.denied
import cox.protocol.field
import cox.protocol.strField
import cox.protocol.stringOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * One kind of subagent, as the `agent` tool starts it by [name]. Everything here narrows what the parent session has;
 * nothing can widen it.
 */
public data class SubagentPreset(
    public val name: String,
    /** What it is for, told to the model. */
    public val description: String,
    /** Its part of the system prompt, after the instruction files it shares with the parent. */
    public val prompt: String,
    /** The tools it may use of those the parent has, by cox's or Claude Code's name; empty means all of them. */
    public val tools: List<String> = emptyList(),
    /** The tier it asks for; `null` takes the parent's, and a deeper one than the parent's is not given. */
    public val tier: Tier? = null,
    /** The permission mode it asks for; `null` takes the parent's, and a wider one than the parent's is not given. */
    public val mode: PermissionMode? = null,
    /** What its provider calls are recorded as in the usage ledger. */
    public val job: Job = Job.Agent,
)

/**
 * `agent`: hands a task to a subagent, a session of its own with its own context, and returns only its answer. The
 * archive's `subagent.rs`, its foreground half. It lives in the core because a subagent is the loop, not I/O.
 *
 * A subagent has no `agent` tool, so one never starts another.
 */
public class AgentTool private constructor(
    private val presets: List<SubagentPreset>,
    // The session the calls come from; the tool batch fills it in.
    private val parent: Live?,
) : Tool {
    public constructor(presets: List<SubagentPreset>) : this(presets, parent = null)

    internal fun of(live: Live): AgentTool = AgentTool(presets, live)

    override val spec: ToolSpec =
        ToolSpec(
            name = NAME,
            description = DESCRIPTION + presets.joinToString("") { "\n- `${it.name}`: ${oneLine(it.description)}" },
            inputSchema = inputSchema(presets),
            deferred = true,
            risk = Risk.EXEC,
            concurrency = Concurrency.PARALLEL,
        )

    /** The preset's name, so a rule such as `Agent(explore)` speaks of one kind. */
    override fun subject(input: JsonElement): String = nameIn(input)

    /** The riskiest thing the subagent's tools can do; each of its calls is judged on its own as well. */
    override fun risk(input: JsonElement): Risk {
        val preset = presets.find { it.name == nameIn(input) }
        if (parent == null || preset == null) return Risk.EXEC
        return lent(parent.setup.tools, preset).maxOfOrNull { it.spec.risk } ?: Risk.READ_ONLY
    }

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput {
        val task = input.strField(TASK)
        val preset = presets.find { it.name == nameIn(input) }
        val tools = lent(parent?.setup?.tools.orEmpty(), preset)
        val refusal =
            when {
                task.isBlank() -> "empty \"$TASK\""
                preset == null -> unknown(nameIn(input))
                tools.isEmpty() -> "none of the tools of `${preset.name}` is available in this session"
                else -> null
            }
        if (refusal != null || preset == null || parent == null) throw denied(refusal ?: "no session to start from")
        return Subagent(parent, preset, tools).run(task, budgetIn(input), cx)
    }

    private fun unknown(name: String): String =
        "unknown agent preset ${debugQuote(name)}; available: ${presets.joinToString(", ") { it.name }}"

    private fun nameIn(input: JsonElement): String = input.stringOrNull(PRESET) ?: DEFAULT_PRESET

    private fun budgetIn(input: JsonElement): Double? =
        (input.field(BUDGET) as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it.isFinite() }

    public companion object {
        /** The tool's name. */
        public const val NAME: String = "agent"

        private const val TASK = "task"
        private const val PRESET = "preset"
        private const val BUDGET = "budget_usd"
        private const val DEFAULT_PRESET = "explore"

        // A subagent has no person to ask: a question of its own would wait for nobody.
        private const val ASK_USER = "ask_user"

        private const val DESCRIPTION =
            "Delegate a self-contained task to a subagent with its own context, tools and budget, and get back only " +
                "its answer. It does not see this conversation: put everything it needs to know in `task`. Several " +
                "calls in one turn may run side by side. Presets:"

        private fun oneLine(text: String): String = text.lineSequence().first().trim()

        private fun inputSchema(presets: List<SubagentPreset>) =
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject(TASK) { put("type", "string") }
                    putJsonObject(PRESET) {
                        put("type", "string")
                        putJsonArray("enum") { presets.forEach { add(it.name) } }
                    }
                    putJsonObject(BUDGET) {
                        put("type", "number")
                        put("description", "The most it may spend; never more than this session has left.")
                    }
                }
                putJsonArray("required") { add(TASK) }
            }

        /**
         * What [preset] gets of the parent's [tools]. Only the parent's own tools are ever in it: a name it does not
         * have adds nothing. A tool the preset names is offered from the start, since a subagent with a list of its own
         * may have no `tool_search` to find it with.
         */
        private fun lent(
            tools: List<Tool>,
            preset: SubagentPreset?,
        ): List<Tool> {
            val named = preset?.tools.orEmpty().map(Permission::canonicalTool)
            return tools
                .filter { it.spec.name != NAME && it.spec.name != ASK_USER }
                .filter { named.isEmpty() || it.spec.name in named }
                .map { Lent(it, findable = named.isEmpty()) }
        }
    }
}

/** A tool of the parent in a subagent's hands. The parent still needs it when the subagent's session ends. */
private class Lent(
    tool: Tool,
    findable: Boolean,
) : Tool by tool {
    override val spec: ToolSpec = tool.spec.let { it.copy(deferred = findable && it.deferred) }

    override suspend fun shutdown() = Unit
}
