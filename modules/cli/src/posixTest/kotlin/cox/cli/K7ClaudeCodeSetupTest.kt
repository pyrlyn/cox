package cox.cli

import cox.protocol.Event
import cox.store.testkit.withHome
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What the user's own Claude Code setup says, under the scratch home's `~/.claude`. */
private const val USER_SETTINGS = """{
  "permissions": { "allow": ["Write"] },
  "hooks": {
    "Stop": [{ "hooks": [{ "type": "command", "command": "echo stop >> user-stop-hook.txt" }] }],
    "PostToolUse": [{ "hooks": [{ "type": "command", "command": "echo post >> user-post-hook.txt" }] }]
  }
}"""

/** What the repository's `.claude/settings.json` says; a repository may deny, never allow or run a command. */
private const val PROJECT_SETTINGS = """{
  "permissions": { "allow": ["Bash"], "deny": ["Write(blocked.txt)"] },
  "hooks": { "Stop": [{ "hooks": [{ "type": "command", "command": "echo project >> project-hook.txt" }] }] }
}"""

private const val SKILL =
    "---\nname: greet\ndescription: GREET-INDEX-MARKER says hello\n---\nGREET-BODY-MARKER: say hello.\n"

/**
 * Each turn is claimed only by a request whose system prompt holds its marker, so each effect proves one file reached
 * the model: the user's `CLAUDE.md` (a write the user's allow lets through), the repository's `AGENTS.md` (a write the
 * repository's deny refuses), its `CLAUDE.md` (a skill load) and the skills index (the closing text).
 */
private const val TURNS =
    "[[turn]]\nwhen_system_contains = \"USER-CLAUDE-MARKER\"\n" +
        "tool_calls = [{ name = \"write\", input = { path = \"ok.txt\", content = \"x\" } }]\n\n" +
        "[[turn]]\nwhen_system_contains = \"PROJECT-AGENTS-MARKER\"\n" +
        "tool_calls = [{ name = \"write\", input = { path = \"blocked.txt\", content = \"x\" } }]\n\n" +
        "[[turn]]\nwhen_system_contains = \"PROJECT-CLAUDE-MARKER\"\n" +
        "tool_calls = [{ name = \"skill\", input = { name = \"greet\" } }]\n\n" +
        "[[turn]]\nwhen_system_contains = \"GREET-INDEX-MARKER\"\ntext = \"done\"\n"

/**
 * The second half of the K7 exit check: a Claude Code setup, in the scratch home and a scratch repository, picked up
 * by `cox` unchanged. The archive had no one test for a whole setup; this one puts its parts together (the archive's
 * `run_cli.rs::agents_md_in_the_workspace_reaches_the_system_prompt`, `config_load.rs`'s
 * `user_claude_settings_allow_still_applies`, `project_claude_settings_allow_is_dropped_and_its_deny_added` and
 * `user_claude_hooks_survive_and_project_hooks_are_reverted`, and the session's skills index).
 */
class K7ClaudeCodeSetupTest {
    private fun Scratch.claudeCodeSetup() {
        write(Path(home, ".claude", "CLAUDE.md"), "Always say USER-CLAUDE-MARKER.\n")
        write(Path(home, ".claude", "settings.json"), USER_SETTINGS)
        repository()
        write(Path(cwd, "AGENTS.md"), "PROJECT-AGENTS-MARKER: run the tests first.\n")
        write(Path(cwd, "CLAUDE.md"), "PROJECT-CLAUDE-MARKER: keep it short.\n")
        write(Path(cwd, ".claude", "settings.json"), PROJECT_SETTINGS)
        write(Path(cwd, ".claude", "skills", "greet", "SKILL.md"), SKILL)
        write(Path(cwd, ".claude", "commands", "review.md"), "---\ndescription: Review a change\n---\nReview $1.\n")
        write(Path(cwd, ".claude", "agents", "scout.md"), "---\nname: scout\ndescription: Looks around\n---\nLook.\n")
    }

    @Test
    fun instructionsSettingsSkillsAndHooksOfAClaudeCodeSetupWorkUnchanged() =
        withHome { root ->
            val scratch = Scratch(root)
            scratch.claudeCodeSetup()

            val ran = scratch.cox(scratch.headless("go"), scratch.scripted(TURNS), realTime = true)

            // The repository's deny refused one write, and a denial is what the exit code reports.
            assertEquals(EXIT_DENIED, ran.exit, (ran.out + ran.err).joinToString("\n"))
            val done = scratch.events().filterIsInstance<Event.ToolCallDone>()
            val results = done.map { it.result.ok to it.result.visible }
            assertTrue(scratch.holds("ok.txt"), "$results")
            assertFalse(scratch.holds("blocked.txt"), "$results")
            assertTrue(results.any { (ok, text) -> ok && "GREET-BODY-MARKER" in text }, "$results")
            assertTrue(scratch.holds("user-stop-hook.txt"), "the user's Stop hook did not fire")
            assertTrue(scratch.holds("user-post-hook.txt"), "the user's PostToolUse hook did not fire")
            assertFalse(scratch.holds("project-hook.txt"), "a repository's hook command ran")
        }
}
