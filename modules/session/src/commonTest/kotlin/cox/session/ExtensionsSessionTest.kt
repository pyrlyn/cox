package cox.session

import cox.core.AgentTool
import cox.ext.AgentDef
import cox.ext.ExtException
import cox.ext.HeaderReader
import cox.ext.SkillTool
import cox.protocol.Config
import cox.protocol.CoxJson
import cox.protocol.Event
import cox.protocol.Jobs
import cox.protocol.Submission
import cox.protocol.Tier
import cox.provider.Credentials
import cox.provider.testkit.FakeTransport
import cox.provider.testkit.Scenario
import cox.provider.testkit.Scripted
import cox.sandbox.testkit.FakeHost
import cox.store.children
import cox.store.latestSessionFor
import cox.store.testkit.withHome
import cox.store.testkit.withStore
import kotlinx.coroutines.channels.toList
import kotlinx.coroutines.coroutineScope
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.writeString
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Flow YAML is JSON, so a test header needs no YAML parser; the native one, which also reads the block YAML of the
// shipped agent presets, is tested in `:ext`.
private val JSON_HEADERS =
    HeaderReader {
        try {
            CoxJson.parseToJsonElement(it.ifBlank { "{}" }).jsonObject
        } catch (e: SerializationException) {
            throw ExtException("frontmatter: ${e.message?.lineSequence()?.first()}", e)
        }
    }

private const val HELLO = """{"turn":[{"text":"hello"}]}"""

private const val SCOUT =
    """{"turn":[{"tool_calls":[{"name":"agent","input":{"preset":"scout","task":"where is it?"}}]},""" +
        """{"job":"agent","text":"in a.kt:3"},{"job":"main","text":"done"}]}"""

class ExtensionsSessionTest {
    private fun write(
        path: Path,
        text: String,
    ) {
        path.parent?.let { SystemFileSystem.createDirectories(it) }
        SystemFileSystem.sink(path).buffered().use { it.writeString(text) }
    }

    private fun machine(headers: HeaderReader?) =
        Machine(
            FakeTransport(),
            parser = null,
            host = FakeHost.MAC,
            files = null,
            shell = null,
            home = HomeParts(headers = headers),
        )

    private suspend fun open(
        places: Places,
        headers: HeaderReader?,
        scenario: String = HELLO,
    ): Opened =
        coroutineScope {
            val spec = SessionSpec(Config(), places, standIns = StandIns(provider = Scripted(Scenario.parse(scenario))))
            openSession(spec, machine(headers), Credentials({ null }, { null }), this)
        }

    private fun places(home: Path): Places {
        SystemFileSystem.createDirectories(home)
        val root = SystemFileSystem.resolve(home)
        val project = Path(root, "project")
        write(Path(project, "AGENTS.md"), "Be terse.\n")
        write(
            Path(project, ".cox", "skills", "greet", "SKILL.md"),
            "---\n{\"name\": \"greet\", \"description\": \"Say hi\"}\n---\nHi.\n",
        )
        write(Path(project, ".cox", "skills", "broken", "SKILL.md"), "no header\n")
        write(
            Path(project, ".claude", "commands", "review.md"),
            "---\n{\"description\": \"Review it\"}\n---\nReview \$ARGUMENTS.\n",
        )
        write(Path(root, "user", ".claude", "CLAUDE.md"), "From the user's Claude home.\n")
        return Places(
            project.toString(),
            Path(root, "cox"),
            Path(root, "user").toString(),
            projectRoot = project.toString(),
        )
    }

    @Test
    fun theOpenedSessionCarriesWhatItsExtensionFilesSay() =
        withHome { home ->
            val opened = open(places(home), JSON_HEADERS)
            opened.close()
            val extensions = opened.extensions
            assertEquals(listOf("greet"), extensions.skills.map { it.name })
            assertEquals(listOf("review"), extensions.commands.map { it.name })
            val block = extensions.stable.instructions
            assertTrue(block.indexOf("From the user's Claude home.") < block.indexOf("## AGENTS.md\nBe terse."), block)
            assertEquals(
                "# Skills\nCall the `skill` tool with a name to load its instructions.\n- greet: Say hi\n",
                extensions.stable.skillsIndex,
            )
            // The broken skill is a warning and skipped; the session opened anyway.
            assertEquals(1, opened.warnings.count { "broken" in it }, "${opened.warnings}")
        }

    @Test
    fun aMachineWithoutAHeaderReaderReadsNoExtensionFiles() =
        withHome { home ->
            val opened = open(places(home), headers = null)
            opened.close()
            assertTrue(opened.extensions.skills.isEmpty() && opened.extensions.commands.isEmpty())
            assertEquals("", opened.extensions.stable.instructions)
            assertEquals(emptyList(), opened.warnings)
        }

    @Test
    fun theAgentToolOffersEveryDefinitionThatIsNotDisabled() {
        assertTrue(agentTools(Extensions(), Jobs()).isEmpty())
        val reviewer = AgentDef("reviewer", "Reviews", model = "haiku", path = "p", body = "b")
        val off = reviewer.copy(name = "off", disabled = true)
        assertTrue(agentTools(Extensions(agents = listOf(off)), Jobs()).isEmpty())
        val spec = agentTools(Extensions(agents = listOf(reviewer, off)), Jobs()).single().spec
        assertEquals(AgentTool.NAME, spec.name)
        assertTrue("`reviewer`: Reviews" in spec.description && "`off`" !in spec.description, spec.description)
    }

    /** From the definition file to the answer, over the real store. */
    @Test
    fun aDefinitionFileRunsAsASubagent() =
        withHome { home ->
            val places = places(home)
            write(
                Path(places.cwd, ".claude", "agents", "scout.md"),
                "---\n{\"name\": \"scout\", \"description\": \"Looks\", \"tools\": \"expand\", " +
                    "\"model\": \"haiku\"}\n---\nYou are a scout.\n",
            )
            val opened = open(places, JSON_HEADERS, SCOUT)
            opened.session.submit(Submission.UserTurn("find it", emptyList(), confirmThink = false))
            opened.close()

            val events = opened.session.events.toList()
            assertEquals(listOf("in a.kt:3"), events.filterIsInstance<Event.ToolCallDone>().map { it.result.visible })
            withStore(places.home) { store ->
                // The subagent's session is the newer one, and not what the person continues.
                assertEquals(opened.session.id, store.latestSessionFor(places.cwd))
                val child = store.children(opened.session.id).single()
                val started = store.rolloutRead(child).events.filterIsInstance<Event.TurnStarted>()
                assertEquals(listOf(Tier.CHEAP), started.map { it.tier })
            }
        }

    @Test
    fun theSkillToolJoinsOnlyWhenThereIsASkill() {
        assertTrue(skillTools(Extensions()).isEmpty())
        val opened =
            Extensions(skills = listOf(cox.ext.Skill("a", "b", null, emptyList(), emptyMap(), null, "p", "d", "body")))
        assertEquals(listOf(SkillTool.NAME), skillTools(opened).map { it.spec.name })
    }
}
