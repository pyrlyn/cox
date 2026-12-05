package cox.ext

import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RulesAndStylesTest {
    @Test
    fun aRuleMatchesOnlyItsGlobs() =
        scratch { root ->
            write(
                Path(root, ".cox", "rules", "rust.md"),
                "---\n{\"paths\": [\"src/**/*.rs\"]}\n---\nUse rustfmt.\n\u001b[31mred\n",
            )
            write(Path(root, ".claude", "rules", "docs.md"), "---\n{\"paths\": [\"docs/**/*.md\"]}\n---\nDocs style.\n")
            write(Path(root, ".cox", "rules", "broken.md"), "---\n{\"paths\": [\n")
            write(Path(root, ".cox", "rules", "note.txt"), "not a rule")
            val loaded = Rules.load(listOf(root), JsonHeaders)
            assertTrue(loaded.notices.any { "broken.md" in it }, "${loaded.notices}")
            assertEquals(2, loaded.items.size, "${loaded.notices}")
            val rust = Rules.matching(listOf("src/foo/lib.rs", "README.md"), loaded.items)
            assertEquals(listOf(".cox/rules/rust.md"), rust.map { it.source })
            assertTrue("Use rustfmt." in rust[0].body)
            assertTrue(rust[0].body.startsWith("<project_rule "))
            assertTrue('\u001b' !in rust[0].body, "escapes are stripped")
            assertTrue(Rules.matching(listOf("README.md"), loaded.items).isEmpty())
            assertEquals(1, Rules.matching(listOf("docs/guide.md"), loaded.items).size)
            assertEquals(1, Rules.matching(listOf("$root/src/foo/main.rs"), loaded.items).size)
            assertEquals(2, Rules.matching(listOf("src/foo/lib.rs", "docs/guide.md"), loaded.items).size)
        }

    @Test
    fun aProjectCoxStyleReplacesClaudesAndTheHomes() =
        scratch { root ->
            val home = Path(root, "home")
            val project = Path(root, "project")
            write(
                Path(home, "output-styles", "terse.md"),
                "---\n{\"name\": \"terse\", \"description\": \"from home\"}\n---\nHome body.\n",
            )
            write(
                Path(project, ".claude", "output-styles", "terse.md"),
                "---\n{\"description\": \"from claude\"}\n---\nClaude body.\n",
            )
            write(Path(project, ".cox", "output-styles", "terse.md"), "Project body.\n")
            write(
                Path(project, ".cox", "output-styles", "Explanatory.md"),
                "---\n{\"name\": \"Explanatory\", \"description\": \"says why\"}\n---\nExplain.\n",
            )
            val found = Styles.discover(Styles.dirs(home, project), JsonHeaders)
            assertEquals(emptyList(), found.notices)
            val terse = found.items.single { it.name == "terse" }
            assertEquals("Project body." to "", terse.body to terse.description)
            val explanatory = found.items.single { it.name == "Explanatory" }
            assertEquals("Explain." to "says why", explanatory.body to explanatory.description)
        }

    @Test
    fun aBrokenStyleHeaderIsSkippedWithANotice() =
        scratch { root ->
            write(Path(root, "output-styles", "bad.md"), "---\n{\"name\": [\n---\nBody.\n")
            write(Path(root, "output-styles", "ok.md"), "Keep this.\n")
            val found = Styles.discover(Styles.dirs(root, null), JsonHeaders)
            assertEquals(listOf("ok"), found.items.map { it.name })
            assertEquals(1, found.notices.size)
            assertTrue("bad.md" in found.notices[0], found.notices[0])
        }
}
