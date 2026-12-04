package cox.config

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `cox config show` and `get`, from the archive's `cmd.rs` and its `config_*` cmd fixtures. */
class ConfigShowTest {
    private val loaded =
        loadConfig(
            ConfigSources(
                user = Json.parseToJsonElement("""{"tiers":{"code":{"model":"say \"hi\"\n"}}}""").jsonObject,
                environment = mapOf("COX_CORE_MAX_TURNS" to "7"),
            ),
        )

    @Test
    fun showListsEveryLeafSortedWithTomlValues() {
        val lines = loaded.showLines(withSources = false)
        assertEquals(lines.sortedBy { it.substringBefore(" = ") }, lines)
        assertTrue("core.max_turns = 7" in lines, "$lines")
        assertTrue("tiers.code.model = \"say \\\"hi\\\"\\n\"" in lines, "$lines")
        assertTrue(lines.any { it.startsWith("permissions.deny = [\"Read(~/.ssh/**)\", ") }, "$lines")
    }

    @Test
    fun showWithSourcesNamesTheLayerOfEachLine() {
        val lines = loaded.showLines(withSources = true)
        assertTrue("core.max_turns = 7  # env" in lines, "$lines")
        assertTrue(lines.any { it.startsWith("tiers.code.model = ") && it.endsWith("  # user") }, "$lines")
        assertTrue("core.parallel_tools = 4  # default" in lines, "$lines")
    }

    @Test
    fun getPrintsAStringBareAndAnythingElseAsToml() {
        assertEquals("say \"hi\"\n", loaded.valueOf("tiers.code.model"))
        assertEquals("7", loaded.valueOf("core.max_turns"))
        assertEquals("[]", loaded.valueOf("core.workspace_roots"))
        assertNull(loaded.valueOf("core.typo"))
    }
}
