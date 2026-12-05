package cox.ext

import cox.protocol.HookConfig
import cox.protocol.HookKind
import kotlinx.io.files.Path
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The archive's claude_settings tests: lift only what cox understands, in Claude's order, never fail on a file. */
class ClaudeSettingsTest {
    private val pretool = "PreToolUse"

    @Test
    fun rulesAndHooksAccumulateAcrossFiles() =
        scratch { root ->
            writeFixtures(root, "claude")
            val s =
                ClaudeSettings.load(
                    listOf(Path(root, "settings.json"), Path(root, "missing.json"), Path(root, "settings.local.json")),
                )
            assertEquals(emptyList(), s.notices)
            assertEquals(2, s.files.size)
            assertEquals(listOf("Bash(npm run test:*)", "Read(~/.zshrc)", "Bash(git status)"), s.allow)
            assertEquals(listOf("Bash(rm -rf *)", "Read(./.env)"), s.deny)
            assertTrue(s.ask.isEmpty())
            assertEquals(
                listOf(
                    HookConfig("Bash", "rtk hook", 10, HookKind.COMMAND),
                    HookConfig("Bash", "is this safe?", null, HookKind.PROMPT),
                ),
                s.hooks.getValue(pretool),
            )
            assertNull(s.hooks.getValue("Stop")[0].matcher)
            val layer = s.layer()!!
            val permissions = layer["permissions"] as JsonObject
            assertEquals(JsonPrimitive("Bash(rm -rf *)"), (permissions["deny"] as JsonArray)[0])
            val first = ((layer["hooks"] as JsonObject)[pretool] as JsonArray)[0] as JsonObject
            assertEquals(JsonPrimitive("rtk hook"), first["command"])
            assertEquals(JsonPrimitive(10), first["timeout_s"])
            assertNull(layer["env"])
        }

    @Test
    fun aBrokenFileIsANoticeNotAnError() =
        scratch { root ->
            val bad = Path(root, "settings.json")
            write(bad, "{ not json")
            val s = ClaudeSettings.load(listOf(bad))
            assertNull(s.layer())
            assertTrue(s.notices.single().contains("settings.json skipped"), "${s.notices}")
        }

    @Test
    fun pathsFollowClaudesPrecedence() {
        assertEquals(listOf(Path("/h/.claude", "settings.json")), ClaudeSettings.userPaths(Path("/h/.claude")))
        assertEquals(
            listOf(Path("/repo", ".claude", "settings.json"), Path("/repo", ".claude", "settings.local.json")),
            ClaudeSettings.projectPaths(Path("/repo")),
        )
    }

    @Test
    fun promptAndHttpHooksAreKeptAndOtherTypesAreNamed() =
        scratch { root ->
            val path = Path(root, "settings.json")
            write(
                path,
                """{"hooks": {"PreToolUse": [{"matcher": "Bash", "hooks": [
                    {"type": "prompt", "prompt": "is this safe?"},
                    {"type": "http", "url": "https://hooks.example/pre", "timeout": 5},
                    {"type": "agent", "prompt": "review it"},
                    {"timeout": 1, "command": "echo dropped"}]}]}}""",
            )
            val s = ClaudeSettings.load(listOf(path))
            assertEquals(
                listOf(
                    HookConfig("Bash", "is this safe?", null, HookKind.PROMPT),
                    HookConfig("Bash", "https://hooks.example/pre", 5, HookKind.HTTP),
                ),
                s.hooks.getValue(pretool),
            )
            assertEquals(2, s.notices.size, "${s.notices}")
            assertTrue(s.notices.any { "hook type agent skipped" in it }, "${s.notices}")
            assertTrue(s.notices.any { "hook type (none) skipped" in it }, "${s.notices}")
        }
}
