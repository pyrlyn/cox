package cox.config

import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Reading the files: the TOML itself, the checkout a directory is in, and the range checks of the archive. */
class ConfigFilesTest {
    @Test
    fun anOutOfRangeStatusLineValueFailsWithItsKey() =
        scratch { root ->
            listOf(
                "timeout_ms = 99" to "tui.status_line.timeout_ms",
                "timeout_ms = 10001" to "tui.status_line.timeout_ms",
                "refresh_s = 3601" to "tui.status_line.refresh_s",
            ).forEachIndexed { index, (text, key) ->
                val failure =
                    assertFailsWith<ConfigException>(text) { root.load("[tui.status_line]\n$text\n", null, "$index") }
                assertEquals(key, failure.error.key, text)
                assertTrue("out of range" in failure.error.message, failure.error.message)
            }
            val bounds = root.load("[tui.status_line]\ntimeout_ms = 10000\nrefresh_s = 3600\n", null, "bounds")
            assertEquals("10000", bounds.value("tui.status_line.timeout_ms"))
            assertEquals("3600", bounds.value("tui.status_line.refresh_s"))
        }

    @Test
    fun aFileThatIsNotTomlNamesItself() =
        scratch { root ->
            val failure = assertFailsWith<ConfigException> { root.load("[core\n", null) }
            assertTrue("config.toml is not valid TOML" in failure.error.message, failure.error.message)
        }

    @Test
    fun theProjectFileIsTheOneOfTheCheckoutAboveTheDirectory() =
        scratch { root ->
            val checkout = Checkout(root, "nested")
            write(projectConfigPath(checkout.git), "[core]\nmax_turns = 7\n")
            val inner = Path(checkout.git, "src", "deep")
            SystemFileSystem.createDirectories(inner)
            assertEquals(7, loadConfigFiles(inner, checkout.home, emptyMap()).config.core.maxTurns)
            assertEquals(SystemFileSystem.resolve(checkout.git), findGitRoot(inner))
        }

    @Test
    fun outsideACheckoutThereIsNoProjectLayer() =
        scratch { root ->
            val home = Path(root, "home")
            val plain = Path(root, "plain")
            SystemFileSystem.createDirectories(plain)
            write(Path(plain, ".cox", "config.toml"), "[core]\nmax_turns = 7\n")
            // The scratch folder sits in the system's temporary directory, which is in no checkout.
            assertNull(findGitRoot(plain))
            assertEquals(200, loadConfigFiles(plain, home, emptyMap()).config.core.maxTurns)
        }
}
