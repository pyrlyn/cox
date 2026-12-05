package cox.ext

import cox.protocol.ArchiveId
import cox.protocol.ArchivePut
import cox.protocol.CallId
import cox.protocol.SessionId
import cox.protocol.ToolCx
import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.protocol.Workspace
import kotlinx.io.files.Path
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SkillsTest {
    private fun skill(
        root: Path,
        folder: String,
        text: String,
    ) = write(Path(root, folder, Skills.FILE), text)

    private fun cx() =
        ToolCx(
            session = SessionId.new(),
            call = CallId.new(),
            workspace = Workspace(".", listOf(".")),
            archive =
                object : cox.protocol.Archive {
                    override suspend fun put(put: ArchivePut): ArchiveId = ArchiveId.new()

                    override suspend fun get(id: ArchiveId): ByteArray = ByteArray(0)
                },
            output = {},
        )

    // A plain file beside the skill folders is no skill and no error: Linux answers a stat below a file with ENOTDIR,
    // which once broke the whole scan there.
    @Test
    fun aFileBesideTheSkillFoldersIsNotASkill() =
        scratch { root ->
            write(Path(root, "README.md"), "# My skills\n")
            skill(root, "greet", "---\n{\"name\": \"greet\", \"description\": \"Say hi\"}\n---\nHi.\n")
            val found = Skills.discover(listOf(root), JsonHeaders)
            assertEquals(emptyList(), found.notices)
            assertEquals(listOf("greet"), found.items.map { it.name })
        }

    @Test
    fun malformedOrMisnamedSkillsAreSkippedWithANotice() =
        scratch { root ->
            skill(root, "no-front", "# Just markdown\n")
            skill(root, "bad-yaml", "---\n{\"name\": [\n---\nbody\n")
            skill(root, "mismatch", "---\n{\"name\": \"other\", \"description\": \"d\"}\n---\nbody\n")
            skill(root, "no-desc", "---\n{\"name\": \"no-desc\"}\n---\nbody\n")
            skill(root, "Upper", "---\n{\"name\": \"Upper\", \"description\": \"d\"}\n---\nbody\n")
            skill(root, "good", "---\n{\"name\": \"good\", \"description\": \"fine\"}\n---\nbody\n")
            val found = Skills.discover(listOf(root), JsonHeaders)
            assertEquals(listOf("good"), found.items.map { it.name })
            assertEquals(5, found.notices.size, "${found.notices}")
            assertTrue(found.notices.all { it.startsWith("skill ") && "skipped: " in it }, "${found.notices}")
        }

    @Test
    fun laterDirectoriesOverrideEarlierSameNames() =
        scratch { root ->
            val home = Path(root, "home")
            val project = Path(root, "project")
            for ((base, description) in listOf(home to "from home", project to "from project")) {
                skill(
                    Path(base, ".claude", "skills"),
                    "dup",
                    "---\n{\"name\": \"dup\", \"description\": \"$description\"}\n---\nbody\n",
                )
            }
            val dirs = Skills.dirs(null, Path(home, ".claude"), project)
            assertEquals(3, dirs.size)
            val found = Skills.discover(dirs, JsonHeaders)
            assertEquals(listOf("from project"), found.items.map { it.description })
        }

    @Test
    fun parseFileAppliesTheNameRule() =
        scratch { root ->
            skill(root, "other", "---\n{\"name\": \"greeting\", \"description\": \"x\"}\n---\nbody\n")
            val error =
                assertFailsWith<ExtException> { Skills.parseFile(Path(root, "other", Skills.FILE), JsonHeaders) }
            assertTrue("does not match its directory" in error.message.orEmpty(), error.message)
        }

    @Test
    fun aPluginSkillLosesToALocalOneWithANotice() {
        val local = Skill(name = "greeting", description = "mine", path = "g", dir = "", body = "local")
        val theirs = local.copy(description = "theirs", body = "plugin")
        val creator = local.copy(name = "skill-creator")
        val merged = Skills.merge(Found(listOf(local)), listOf(theirs, creator), "kit")
        assertEquals(listOf("local", "local"), merged.items.map { it.body })
        assertEquals(listOf("greeting", "skill-creator"), merged.items.map { it.name })
        assertEquals(
            listOf("plugin kit: skill greeting skipped; a skill with that name is already loaded"),
            merged.notices,
        )
    }

    @Test
    fun theIndexListsNamesAndDescriptionsWithoutBodies() {
        val skills =
            listOf(
                Skill(name = "greeting", description = "Greet the user.", path = "", dir = "", body = "Say hello."),
                Skill(name = "lint", description = "Run the linter.", path = "", dir = "", body = "Run it."),
            )
        assertEquals(
            "# Skills\nCall the `skill` tool with a name to load its instructions.\n" +
                "- greeting: Greet the user.\n- lint: Run the linter.\n",
            Skills.index(skills),
        )
        assertEquals("", Skills.index(emptyList()))
    }

    @Test
    fun theToolReturnsTheBodyTheFolderAndTheAllowedTools() =
        scratch { root ->
            skill(
                root,
                "greeting",
                "---\n{\"name\": \"greeting\", \"description\": \"d\", \"allowed-tools\": [\"read\", \"grep\"]}\n" +
                    "---\n\n# Greeting\n\nSay hello.\n",
            )
            val tool = SkillTool(Skills.discover(listOf(root), JsonHeaders).items)
            assertTrue(tool.spec.deferred)
            val out = tool.call(buildJsonObject { put("name", "greeting") }, cx())
            val dir = Path(root, "greeting").toString()
            assertEquals("# Skill: greeting\n\nBase directory: $dir\n\n# Greeting\n\nSay hello.", out.text)
            val structured = out.structured!!.jsonObject
            assertEquals(JsonArray(listOf(JsonPrimitive("read"), JsonPrimitive("grep"))), structured["allowed_tools"])
            assertEquals(JsonPrimitive(dir), structured["dir"])
            val missing = assertFailsWith<ToolException> { tool.call(buildJsonObject { put("name", "nope") }, cx()) }
            assertEquals(ToolError.NotFound, missing.error)
        }
}
