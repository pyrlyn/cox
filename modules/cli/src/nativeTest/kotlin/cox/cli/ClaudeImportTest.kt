package cox.cli

import cox.config.loadConfigFiles
import cox.protocol.HookConfig
import cox.store.testkit.withHome
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.writeString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ClaudeImportTest {
    private fun write(
        path: Path,
        text: String,
    ) {
        path.parent?.let { SystemFileSystem.createDirectories(it) }
        SystemFileSystem.sink(path).buffered().use { it.writeString(text) }
    }

    @Test
    fun theUsersClaudeSettingsJoinTheConfigAndABrokenFileIsAWarning() =
        withHome { root ->
            val home = Path(root, "user")
            val project = Path(root, "project")
            SystemFileSystem.createDirectories(project)
            write(
                Path(home, ".claude", "settings.json"),
                """{"hooks": {"PreToolUse": [{"matcher": "Bash", """ +
                    """"hooks": [{"type": "command", "command": "audit"}]}]},""" +
                    """ "permissions": {"deny": ["Bash(rm -rf *)"]}}""",
            )
            write(Path(project, ".claude", "settings.local.json"), "{ not json")
            val warnings = mutableListOf<String>()
            val claude = claudeImport(mapOf("HOME" to home.toString())) { warnings += it }
            val environment = mapOf("HOME" to home.toString())
            val loaded = loadConfigFiles(project, Path(root, "cox"), environment, claude = claude)
            assertEquals(listOf(HookConfig("Bash", "audit")), loaded.config.hooks.events["PreToolUse"])
            assertTrue("Bash(rm -rf *)" in loaded.config.permissions.deny, "${loaded.config.permissions.deny}")
            assertTrue(warnings.single().contains("settings.local.json skipped"), "$warnings")
        }

    @Test
    fun withoutAHomeOnlyTheRepositoryIsRead() =
        withHome { root ->
            val project = Path(root, "project")
            write(Path(project, ".claude", "settings.json"), """{"permissions": {"ask": ["Read(./x)"]}}""")
            val layers = claudeImport(emptyMap()) { }(project)!!
            assertEquals(null, layers.user)
            assertTrue(layers.project.toString().contains("Read(./x)"), "${layers.project}")
        }
}
