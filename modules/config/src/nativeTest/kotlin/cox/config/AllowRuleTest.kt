package cox.config

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val WRITERS = 8

private fun read(path: Path): String = readTextOrNull(path) ?: error("$path is missing")

/** Ported from the archive's `cox-config` `cmd.rs` tests: the rule an approval prompt saves for good. */
class AllowRuleTest {
    @Test
    fun theFirstRuleCreatesTheFileWithOneRulePerLine() =
        scratch { root ->
            val path = Path(root, "nested", "config.toml")
            assertTrue(appendAllowRule(path, "Bash(git status:*)"))
            val written = read(path)
            assertEquals("[permissions]\nallow = [\n    \"Bash(git status:*)\",\n]\n", written)
            checkUserLayer(parseToml(written, "written"))
        }

    @Test
    fun aDuplicateIsSkippedAndCommentsAndAnInlineArrayStay() =
        scratch { root ->
            val path = userConfigPath(root)
            write(path, "# mine\n[permissions]\n# keep\nallow = [\"Read(src/**)\"]\n")
            assertTrue(appendAllowRule(path, "Bash(cargo test:*)"))
            val once = read(path)
            assertFalse(appendAllowRule(path, "Bash(cargo test:*)"))
            assertEquals(once, read(path))
            assertTrue("# mine" in once && "# keep" in once, once)
            assertEquals(1, once.split("Bash(cargo test:*)").size - 1)
            assertTrue("allow = [\"Read(src/**)\", \"Bash(cargo test:*)\"]" in once, once)
        }

    @Test
    fun aMultiLineArrayGetsTheRuleOnItsOwnLine() =
        scratch { root ->
            val path = userConfigPath(root)
            write(path, "[permissions]\nallow = [\n    \"Read\", # reads are fine\n]\n")
            assertTrue(appendAllowRule(path, "Bash(ls:*)"))
            assertEquals(
                "[permissions]\nallow = [\n    \"Read\", # reads are fine\n    \"Bash(ls:*)\",\n]\n",
                read(path),
            )
        }

    @Test
    fun aNonArrayIsRefusedAndTheFileLeftAsItWas() =
        scratch { root ->
            val path = userConfigPath(root)
            val before = "[permissions]\nallow = \"Bash\"\n"
            write(path, before)
            val failure = assertFailsWith<ConfigException> { appendAllowRule(path, "Bash(ls:*)") }
            assertEquals("permissions.allow", failure.error.key)
            assertEquals(before, read(path))
        }

    @Test
    fun manyWritersAtOnceLoseNoRule() =
        scratch { root ->
            val path = userConfigPath(root)
            runBlocking {
                (0 until WRITERS)
                    .map { n -> async(Dispatchers.Default) { appendAllowRule(path, "Bash(tool$n:*)") } }
                    .awaitAll()
            }
            val written = read(path)
            repeat(WRITERS) { n -> assertEquals(1, written.split("Bash(tool$n:*)").size - 1, written) }
        }
}
