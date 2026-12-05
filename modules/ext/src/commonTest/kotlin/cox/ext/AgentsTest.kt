package cox.ext

import cox.protocol.PermissionMode
import cox.protocol.Tier
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AgentsTest {
    private fun agent(
        root: Path,
        name: String,
        json: String,
    ) = write(Path(root, "$name.md"), "---\n$json\n---\nbody\n")

    private fun mine(found: Found<AgentDef>) = found.items.filterNot { it.path.startsWith("<embedded>") }

    @Test
    fun modelAliasesMapToTiers() {
        assertEquals(Tier.CHEAP, Agents.tierFor("haiku"))
        assertEquals(Tier.CODE, Agents.tierFor("sonnet"))
        assertEquals(Tier.THINK, Agents.tierFor("opus"))
        assertEquals(Tier.THINK, Agents.tierFor("think"))
        assertEquals(Tier.CHEAP, Agents.tierFor("claude-haiku-4-5"))
        assertEquals(Tier.CODE, Agents.tierFor("gpt-5"))
        assertEquals(null, Agents.tierFor("inherit"))
        assertEquals(null, Agents.tierFor(null))
    }

    @Test
    fun theDisabledFieldIsRead() =
        scratch { root ->
            agent(root, "blocked", """{"name": "blocked", "description": "not for the model", "disabled": true}""")
            agent(root, "scout", """{"name": "scout", "description": "looks around"}""")
            val found = Agents.discover(listOf(root), JsonHeaders)
            assertEquals(listOf(true, false), mine(found).map { it.disabled })
        }

    @Test
    fun permissionModesAreClaudeCodesNames() =
        scratch { root ->
            val modes = listOf("default", "plan", "acceptEdits", "auto", "bypassPermissions")
            modes.forEachIndexed { i, mode ->
                agent(root, "a$i", """{"name": "a$i", "description": "d", "permissionMode": "$mode"}""")
            }
            agent(root, "b", """{"name": "b", "description": "d"}""")
            val found = mine(Agents.discover(listOf(root), JsonHeaders))
            assertEquals(
                listOf(
                    PermissionMode.DEFAULT,
                    PermissionMode.PLAN,
                    PermissionMode.AUTO,
                    PermissionMode.AUTO,
                    PermissionMode.BYPASS,
                    null,
                ),
                found.map { it.permissionMode },
            )
        }

    @Test
    fun anUnknownPermissionModeIsANoticeAndTheDefinitionStillLoads() =
        scratch { root ->
            agent(root, "odd", """{"name": "odd", "description": "d", "permissionMode": "yolo"}""")
            val found = Agents.discover(listOf(root), JsonHeaders)
            val odd = mine(found).single()
            assertEquals(null, odd.permissionMode)
            val caveats = found.notices.filterNot { it.startsWith("embedded agent") }
            assertEquals(1, caveats.size, "$caveats")
            assertTrue("\"yolo\"" in caveats[0], caveats[0])
        }

    @Test
    fun aPluginDefinitionLosesToALocalOne() {
        fun def(
            name: String,
            body: String,
        ) = AgentDef(name = name, description = "d", path = "<test>/$name.md", body = body)
        val merged =
            Agents.merge(
                Found(listOf(def("reviewer", "local"))),
                listOf(def("reviewer", "plugin"), def("tester", "plugin")),
                "review-kit",
            )
        assertEquals(listOf("reviewer" to "local", "tester" to "plugin"), merged.items.map { it.name to it.body })
        assertEquals(1, merged.notices.size)
        assertTrue("review-kit" in merged.notices[0] && "reviewer" in merged.notices[0], "${merged.notices}")
    }

    @Test
    fun missingFieldsAreSkippedWithANotice() =
        scratch { root ->
            agent(root, "a", """{"name": "a"}""")
            write(Path(root, "b.md"), "no frontmatter\n")
            val found = Agents.discover(listOf(root), JsonHeaders)
            assertEquals(emptyList(), mine(found))
            assertEquals(2, found.notices.count { it.startsWith("agent ") }, "${found.notices}")
        }
}
