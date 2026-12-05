package cox.ext

import cox.protocol.Concurrency
import cox.protocol.Risk
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.protocol.ToolOutput
import cox.protocol.ToolSpec
import cox.protocol.stringOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * The deferred `skill` tool: `{"name": "<skill>"}` returns that skill's body. The structured payload carries the
 * skill's `allowed-tools`, the narrowing the engine applies while it is active, and its folder.
 */
public class SkillTool(
    private val skills: List<Skill>,
) : Tool {
    override val spec: ToolSpec =
        ToolSpec(
            name = NAME,
            description =
                "Load a skill's full instructions by name. The names and one-line descriptions are listed under " +
                    "`# Skills` in the system prompt.",
            inputSchema =
                buildJsonObject {
                    put("type", "object")
                    putJsonObject("properties") {
                        putJsonObject("name") {
                            put("type", "string")
                            put("description", "Skill name from the index.")
                        }
                    }
                    putJsonArray("required") { add("name") }
                },
            deferred = true,
            risk = Risk.READ_ONLY,
            concurrency = Concurrency.PARALLEL,
        )

    override fun subject(input: JsonElement): String = input.stringOrNull("name").orEmpty()

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput {
        val name = input.stringOrNull("name").orEmpty()
        val skill = skills.firstOrNull { it.name == name } ?: throw ToolException(ToolError.NotFound)
        // A skill may refer to files beside its `SKILL.md`; the model can read them only if it knows the folder.
        return ToolOutput(
            text = "# Skill: ${skill.name}\n\nBase directory: ${skill.dir}\n\n${skill.body}",
            isError = false,
            structured =
                buildJsonObject {
                    put("name", skill.name)
                    put("dir", skill.dir)
                    putJsonArray("allowed_tools") { skill.allowedTools.forEach { add(it) } }
                },
        )
    }

    public companion object {
        /** The tool's name. */
        public const val NAME: String = "skill"
    }
}
