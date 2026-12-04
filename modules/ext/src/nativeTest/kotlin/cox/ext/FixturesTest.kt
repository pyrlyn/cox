package cox.ext

import cox.protocol.Tier
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The archive's block-YAML fixtures, read the way a session reads them: from files, through the native reader. */
class FixturesTest {
    @Test
    fun theSkillIndexListsNamesAndDescriptionsWithoutBodies() =
        scratch { root ->
            writeFixtures(root, "skills")
            val found = Skills.discover(listOf(root), KitHeaders)
            assertEquals(emptyList(), found.notices)
            assertEquals(listOf("greeting", "skill-creator"), found.items.map { it.name })
            val text = Skills.index(found.items)
            assertTrue(text.startsWith("# Skills\n"), text)
            assertTrue("- skill-creator: Create new skills" in text, text)
            assertTrue("- greeting: Greet the user in their language" in text, text)
            assertEquals(2, text.lines().count { it.startsWith("- ") })
            assertTrue("Say hello in the language" !in text, text)
        }

    @Test
    fun theVendoredSkillParsesItsFrontMatter() =
        scratch { root ->
            writeFixtures(root, "skills")
            val found = Skills.discover(listOf(root), KitHeaders).items
            val sample = found.single { it.name == "skill-creator" }
            assertTrue(sample.description.length > 40)
            assertTrue(sample.allowedTools.isEmpty())
            // The whole vendored body is there, not a summary.
            assertTrue(sample.body.length > ExtFixtures.files.getValue("skills/skill-creator/SKILL.md").length / 2)
            val own = found.single { it.name == "greeting" }
            assertEquals("MIT", own.license)
            assertEquals(listOf("read", "grep"), own.allowedTools)
            assertEquals(mapOf("author" to "cox", "version" to "1"), own.metadata)
            assertTrue(own.compatibility.orEmpty().startsWith("Needs nothing"))
            assertTrue(own.body.startsWith("# Greeting\n"), own.body)
        }

    @Test
    fun theCommandFixtureParsesFrontMatterAndPlainBodies() =
        scratch { root ->
            writeFixtures(root, "commands")
            val found = Commands.discover(listOf(root), KitHeaders)
            assertEquals(emptyList(), found.notices)
            assertEquals(listOf("plain", "review"), found.items.map { it.name })
            val review = found.items[1]
            assertEquals("Review a file against the style guide", review.description)
            assertEquals(listOf("read", "grep"), review.allowedTools)
            assertEquals("haiku", review.model)
            assertEquals("<path> [focus]", review.argumentHint)
            assertEquals("Just say hi to \$ARGUMENTS.", found.items[0].body)
        }

    @Test
    fun theAgentFixtureParsesAfterTheShippedPresets() =
        scratch { root ->
            writeFixtures(root, "agents")
            val found = Agents.discover(listOf(root), KitHeaders)
            assertEquals(emptyList(), found.notices)
            assertEquals(listOf("explore", "shell", "reviewer"), found.items.map { it.name })
            val def = found.items[2]
            assertEquals("Reviews diffs for correctness.", def.description)
            assertEquals(listOf("read", "grep", "glob"), def.tools)
            assertEquals(Tier.THINK, Agents.tierFor(def.model))
            assertTrue(def.body.startsWith("You are a careful reviewer."))
        }

    @Test
    fun thePresetsShipWithNoFilesAtAll() {
        val found = Agents.discover(emptyList(), KitHeaders)
        assertEquals(emptyList(), found.notices)
        assertEquals(listOf("explore", "shell"), found.items.map { it.name })
        val (explore, shell) = found.items
        assertEquals(listOf("read", "grep", "glob", "outline", "expand"), explore.tools)
        assertEquals("haiku", explore.model)
        assertTrue(explore.body.isNotEmpty())
        assertEquals(listOf("bash", "web_fetch"), shell.tools)
        assertEquals("haiku", shell.model)
    }

    @Test
    fun brokenAgentFilesAreSkippedAndThePresetsStay() =
        scratch { root ->
            write(Path(root, "a.md"), "---\nname: a\n---\nbody\n")
            write(Path(root, "b.md"), "no frontmatter\n")
            val found = Agents.discover(listOf(root), KitHeaders)
            assertEquals(listOf("explore", "shell"), found.items.map { it.name })
            assertEquals(2, found.notices.size, "${found.notices}")
        }
}
