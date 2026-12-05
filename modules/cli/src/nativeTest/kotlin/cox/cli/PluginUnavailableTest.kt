package cox.cli

import cox.store.testkit.withHome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

private const val UNAVAILABLE = "Error: plugins are not available on this platform yet"

/** What Windows prints until kwa builds there, seen on any platform by saying plugins do not run. */
class PluginUnavailableTest {
    @Test
    fun everyPluginCommandSaysPluginsAreNotAvailable() =
        withHome { root ->
            val scratch = Scratch(root)
            val lines =
                listOf(
                    listOf("list"),
                    listOf("list", "--json"),
                    listOf("install", "pkg", "--yes"),
                    listOf("install", "https://example.test/p.tar.gz", "--sha256", "abc", "--yes"),
                    listOf("install", "git+https://example.test/p.git", "--rev", "v1", "--path", "sub", "--yes"),
                    listOf("link", "pkg", "--yes"),
                    listOf("enable", "demo", "--yes"),
                    listOf("disable", "demo"),
                    listOf("update", "--all"),
                    listOf("remove", "demo", "--yes"),
                )
            for (line in lines) {
                val ran = scratch.cox(listOf("plugin") + line, devices = Devices(plugins = false))
                assertEquals(EXIT_FAILURE, ran.exit, line.toString())
                assertEquals(listOf(UNAVAILABLE), ran.err, line.toString())
                assertEquals(emptyList(), ran.out, line.toString())
            }
        }

    @Test
    fun theDoctorShowsOnePluginsRowSayingSo() =
        withHome { root ->
            val scratch = Scratch(root)

            val ran = scratch.cox(listOf("doctor", "--json"), devices = Devices(plugins = false))

            val row =
                Json
                    .parseToJsonElement(ran.out.joinToString("\n"))
                    .jsonArray
                    .map { it.jsonObject }
                    .single { it.getValue("check").jsonPrimitive.content == "plugins" }
            assertEquals("warn", row.getValue("status").jsonPrimitive.content)
            assertEquals("plugins are not available on this platform yet", row.getValue("detail").jsonPrimitive.content)
        }
}
