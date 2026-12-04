package cox.config

import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import tomlaot.TomlValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private fun read(path: Path): String = readTextOrNull(path) ?: error("$path is missing")

/** `set` then load in a fresh home under [root]; the value `set` wrote is the one the effective config carries. */
private fun setThenLoad(
    root: Path,
    case: String,
    key: String,
    value: String,
): LoadedConfig {
    val home = Path(root, case, "home")
    val cwd = Path(root, case, "cwd")
    SystemFileSystem.createDirectories(cwd)
    setConfigValue(userConfigPath(home), key, value)
    return loadConfigFiles(cwd, home, emptyMap())
}

/** Ported from the archive's `cox-config` `cmd.rs` tests: `cox config set` on the user file. */
class ConfigSetTest {
    @Test
    fun setPreservesComments() =
        scratch { root ->
            val path = userConfigPath(root)
            write(path, "# my notes on this file\n[tiers.code]\n# pinned deliberately\nmodel = \"claude-sonnet-5\"\n")
            setConfigValue(path, "tiers.code.model", "claude-opus-5")
            val after = read(path)
            assertTrue("# my notes on this file" in after, after)
            assertTrue("# pinned deliberately" in after, after)
            assertTrue("model = \"claude-opus-5\"" in after, after)
            assertFalse("claude-sonnet-5" in after, after)
        }

    @Test
    fun setCreatesAMissingFileAndItsFolders() =
        scratch { root ->
            val path = userConfigPath(Path(root, "nested-home"))
            setConfigValue(path, "budget.session_usd", "10")
            assertTrue("session_usd = 10" in read(path), read(path))
        }

    @Test
    fun setRefusesAnOutOfRangeValueAndLeavesTheFileUntouched() =
        scratch { root ->
            val path = userConfigPath(root)
            val before = "# mine\n[desktop.appearance]\ndepth = 0.5\n"
            write(path, before)
            val failure =
                assertFailsWith<ConfigException> { setConfigValue(path, "desktop.appearance.depth", "1.5") }
            assertEquals("desktop.appearance.depth", failure.error.key)
            assertTrue("out of range" in failure.error.message, failure.error.message)
            assertEquals(before, read(path))
        }

    @Test
    fun setRefusesAFileThatIsNotToml() =
        scratch { root ->
            val path = userConfigPath(root)
            write(path, "[tiers\n")
            assertFailsWith<ConfigException> { setConfigValue(path, "tiers.code.model", "x") }
            assertEquals("[tiers\n", read(path))
        }

    @Test
    fun aValueIsTomlWhenItParsesAndABareStringOtherwise() {
        assertEquals(TomlValue.Str("sonnet"), parseValue("sonnet"))
        assertEquals(TomlValue.Str("5"), parseValue("\"5\""))
        assertEquals(TomlValue.Int(5), parseValue("5"))
        assertEquals(TomlValue.Bool(false), parseValue("false"))
        assertEquals(TomlValue.Raw("7.5"), parseValue("7.5"))
        assertEquals(TomlValue.Raw("[\"a/b\"]"), parseValue("[\"a/b\"]"))
        assertEquals(TomlValue.Str("a = 1\nb = 2"), parseValue("a = 1\nb = 2"))
    }

    @Test
    fun desktopAndSessionKeysRoundTrip() =
        scratch { root ->
            val cases =
                listOf(
                    "desktop.appearance.material" to "glossy",
                    "desktop.context.cache_hit" to "session",
                    "desktop.review.send" to "now",
                    "desktop.menu_bar" to "false",
                    "session.auto_title" to "false",
                    "desktop.appearance.dark_highlight" to "subtle",
                    "desktop.appearance.dark_highlight_scope" to "all",
                    "desktop.appearance.specular" to "0.5",
                    "desktop.appearance.specular" to "0",
                    "desktop.appearance.specular" to "1",
                    "desktop.appearance.blur" to "60",
                    "desktop.transcript.text_size" to "24",
                )
            cases.forEachIndexed { index, (key, value) ->
                val loaded = setThenLoad(root, "ok$index", key, value)
                assertEquals(value, loaded.value(key), key)
                assertEquals(Layer.USER, loaded.sourceOf(key), key)
            }
            val untouched = setThenLoad(root, "theme", "tui.theme", "auto")
            assertEquals("0.42", untouched.value("desktop.appearance.opacity"))
            assertEquals("true", untouched.value("session.auto_title"))
        }

    @Test
    fun unknownVariantsAndOutOfRangeValuesAreRefused() =
        scratch { root ->
            val variants =
                listOf(
                    "desktop.context.cache_hit" to "call",
                    "desktop.review.send" to "later",
                    "desktop.menu_bar" to "sometimes",
                    "session.auto_title" to "sometimes",
                    "desktop.appearance.dark_highlight" to "bright",
                    "desktop.appearance.dark_highlight_scope" to "e2",
                )
            val ranges =
                listOf(
                    "desktop.appearance.opacity" to "1.5",
                    "desktop.appearance.depth" to "-0.1",
                    "desktop.appearance.specular" to "1.5",
                    "desktop.appearance.blur" to "61",
                    "desktop.transcript.text_size" to "9.5",
                    "desktop.transcript.line_height" to "2.6",
                )
            (variants + ranges).forEachIndexed { index, (key, value) ->
                val failure =
                    assertFailsWith<ConfigException>("$key = $value") { setThenLoad(root, "no$index", key, value) }
                assertEquals(key, failure.error.key, "$key = $value")
                if (index >= variants.size) assertTrue("out of range" in failure.error.message, failure.error.message)
                assertFalse(SystemFileSystem.exists(userConfigPath(Path(root, "no$index", "home"))), key)
            }
        }
}
