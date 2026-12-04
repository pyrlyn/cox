package cox.core

import cox.protocol.ApprovalPolicy
import cox.protocol.DecidedBy
import cox.protocol.PermissionMode
import cox.protocol.Risk
import cox.protocol.ToolCall
import cox.protocol.Why
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The engine's own paths: saved allow rules, read path denies, the cloud agent, the mode helpers. */
class PermissionEngineTest {
    private val alice = "/home/alice"

    // A split line saves one prefix rule per command, never a bare `Bash`, and each reads back as the prefix the
    // user approved.
    @Test
    fun allowForSessionSavesOnePrefixRulePerCommand() {
        val call = bashCall("git status && git status && npm test", listOf("git status", "git status", "npm test"))
        assertEquals(listOf("Bash(git status:*)", "Bash(npm test:*)"), engine().persistableAllowRules(call))
    }

    @Test
    fun allowForSessionSavesNothingForOpaqueDeniedOrUnsplitLines() {
        val engine = engine(deny = listOf("Bash(rm -rf /*)", "Read(~/.ssh/**)"), home = alice)
        val opaque = bashCall("Get-Content \$x | iex", opaque = true)
        assertEquals(emptyList(), engine.persistableAllowRules(opaque))
        val unsplit = bashCall("git status").copy(segments = null)
        assertEquals(emptyList(), engine.persistableAllowRules(unsplit))
        val denied = bashCall("git status && rm -rf /*", listOf("git status", "rm -rf /*"))
        assertEquals(emptyList(), engine.persistableAllowRules(denied))
        val readDenied = bashCall("cat ~/.ssh/id_rsa")
        assertEquals(emptyList(), engine.persistableAllowRules(readDenied))
    }

    @Test
    fun allowForSessionSavesNothingForOtherTools() {
        for (name in listOf("edit", "write", "web_fetch", CloudAgent.NAME)) {
            val call = bashCall("acme/widgets").copy(name = name)
            assertEquals(emptyList(), engine().persistableAllowRules(call), name)
        }
        val project = bashCall("cargo test").copy(name = "project")
        assertEquals(listOf("Bash(cargo test:*)"), engine().persistableAllowRules(project))
    }

    @Test
    fun allowForSessionSavesNothingForACommandThatWouldNotReadBack() {
        for (command in listOf(" padded", "two\u0007bells", "")) {
            assertEquals(emptyList(), engine().persistableAllowRules(bashCall(command)), command)
        }
    }

    @Test
    fun aReadOnlyBashCommandCannotReadADeniedPath() {
        val lines =
            listOf(
                "cat ~/.ssh/id_ed25519",
                "head -n 1 /home/alice/.ssh/config",
                "grep alice '~/.ssh/known_hosts'",
                "echo hi && cat ~/.ssh/id_ed25519",
                "tail -f ~/.aws/credentials",
            )
        for (line in lines) assertIs<Outcome.Deny>(defaultEngine(alice).decideIn(bashCall(line)), line)
    }

    @Test
    fun aReadOnlyBashCommandElsewhereIsUntouched() {
        for (line in listOf("cat README.md", "ls -la /repo", "grep foo src/main.rs")) {
            assertIs<Outcome.Allow>(defaultEngine(alice).decideIn(bashCall(line)), line)
        }
    }

    // A relative token names a file under the session's working directory, so `cat id_rsa` inside `~/.ssh`
    // reads the key.
    @Test
    fun aReadDenyMatchesARelativeTokenInsideTheDeniedDirectory() {
        val rows =
            listOf(
                "/home/alice/.ssh" to "cat id_rsa",
                "/home/alice/.ssh" to "cat ./id_rsa",
                "/home/alice/.ssh" to "echo hi && head -n 1 config",
                "/home/alice" to "cat .ssh/id_rsa",
                "/home/alice/project" to "cat ../.ssh/id_rsa",
                "/home/alice/project" to "cat ./x/../../.ssh/id_rsa",
            )
        for ((cwd, line) in rows) {
            assertIs<Outcome.Deny>(defaultEngine(alice, cwd).decideIn(bashCall(line)), "$line in $cwd")
        }
    }

    @Test
    fun aReadDenyAllowsARelativeTokenOutsideTheDeniedTree() {
        val rows =
            listOf(
                "/repo" to "cat README.md",
                "/repo" to "grep foo src/main.rs",
                "/home/alice/project" to "cat ../notes.txt",
                "/home/alice/project" to "cat ../project/a.rs",
                "/repo" to "cat ../../repo/../repo/a.rs",
            )
        for ((cwd, line) in rows) {
            assertIs<Outcome.Allow>(defaultEngine(alice, cwd).decideIn(bashCall(line)), "$line in $cwd")
        }
    }

    // A substitution or `eval` cannot smuggle the path past the deny: the whole subject is read as well.
    @Test
    fun anOpaqueLineNamingADeniedPathIsDenied() {
        val line = "eval \"cat ~/.ssh/id_ed25519\""
        assertIs<Outcome.Deny>(defaultEngine(alice).decideIn(bashCall(line, opaque = true)))
    }

    private fun cloudCall(repo: String): ToolCall {
        val input =
            buildJsonObject {
                put("remote", "https://github.com/acme/widgets.git")
                put("ref", "main")
            }
        return toolCall(CloudAgent.NAME, repo, Risk.EXEC, input = input)
    }

    private fun decideCloud(
        engine: Permission,
        repo: String,
        mode: PermissionMode,
    ): Outcome = engine.decideIn(cloudCall(repo), mode)

    private fun isCloudAsk(outcome: Outcome): Boolean =
        outcome is Outcome.Ask && (outcome.why as? Why.RuleAsk)?.rule?.startsWith("CloudAgent(") == true

    @Test
    fun aCloudAgentAsksInAutoAndBypass() {
        val engine = engine()
        for (mode in listOf(PermissionMode.DEFAULT, PermissionMode.AUTO, PermissionMode.BYPASS)) {
            assertTrue(isCloudAsk(decideCloud(engine, "acme/widgets", mode)), "$mode")
        }
        // A session grant approved a command, not a repository.
        val grants = listOf(Grant(CloudAgent.NAME, "acme/widgets"))
        assertTrue(isCloudAsk(engine.decideIn(cloudCall("acme/widgets"), PermissionMode.AUTO, grants = grants)))
        // Nobody can answer under `never`, as for every other question.
        val never = engine.decideIn(cloudCall("acme/widgets"), PermissionMode.BYPASS, ApprovalPolicy.NEVER)
        assertIs<Outcome.Deny>(never)
    }

    @Test
    fun aCloudAgentIsDeniedInPlanMode() {
        val engine = engine(allow = listOf("CloudAgent(acme/widgets)"))
        assertIs<Outcome.Deny>(decideCloud(engine, "acme/widgets", PermissionMode.PLAN))
        // The subject must be a clean `owner/repo` in every mode.
        for (bad in listOf("acme", "acme/widgets extra", "acme/../x", "")) {
            assertIs<Outcome.Deny>(decideCloud(engine, bad, PermissionMode.BYPASS), bad)
        }
    }

    @Test
    fun aCloudAgentAllowRuleMatchesOneRepository() {
        val engine = engine(allow = listOf("CloudAgent(acme/widgets)"))
        for (mode in listOf(PermissionMode.DEFAULT, PermissionMode.AUTO, PermissionMode.BYPASS)) {
            assertEquals(Outcome.Allow(DecidedBy.RULE), decideCloud(engine, "acme/widgets", mode), "$mode")
            assertTrue(isCloudAsk(decideCloud(engine, "acme/other", mode)), "$mode")
        }
        // GitHub names ignore case; the allow follows.
        assertIs<Outcome.Allow>(decideCloud(engine, "ACME/Widgets", PermissionMode.AUTO))
        // A bare `CloudAgent` allow would approve every repository: ignored.
        assertTrue(isCloudAsk(decideCloud(engine(allow = listOf("CloudAgent")), "acme/widgets", PermissionMode.AUTO)))
        // A deny rule still beats the allow, whatever the mode or case.
        val denied = engine(allow = listOf("CloudAgent(acme/widgets)"), deny = listOf("CloudAgent(Acme/Widgets)"))
        assertIs<Outcome.Deny>(decideCloud(denied, "acme/widgets", PermissionMode.BYPASS))
    }

    @Test
    fun theCloudAgentApprovalNamesRepositoryRefAndThatCodeLeaves() {
        val text = CloudAgent.approvalText(cloudCall("acme/widgets"))
        assertTrue("acme/widgets" in text, text)
        assertTrue("https://github.com/acme/widgets.git" in text, text)
        assertTrue("Starting ref: main" in text, text)
        assertTrue("off this machine" in text, text)
        // The remote and the ref are the repository's to write: no escape sequences or direction marks.
        val hostileInput =
            buildJsonObject {
                put("remote", "https://github.com/a/b\u001b[2J")
                put("ref", "main‮")
            }
        val hostile = CloudAgent.approvalText(cloudCall("acme/widgets").copy(input = hostileInput))
        assertFalse('\u001b' in hostile || '‮' in hostile, hostile)
        val bare = cloudCall("acme/widgets").copy(input = JsonNull)
        assertTrue("Starting ref: unknown" in CloudAgent.approvalText(bare))
    }

    @Test
    fun narrowerNeverReturnsTheWiderMode() {
        for (a in ALL_MODES) {
            for (b in ALL_MODES) {
                val n = Permission.narrower(a, b)
                assertTrue(n == a || n == b, "$a and $b gave a third mode $n")
                assertEquals(minOf(a.breadth(), b.breadth()), n.breadth(), "$a and $b gave $n")
            }
        }
        assertEquals(PermissionMode.PLAN, Permission.narrower(PermissionMode.BYPASS, PermissionMode.PLAN))
        assertEquals(PermissionMode.DEFAULT, Permission.narrower(PermissionMode.AUTO, PermissionMode.DEFAULT))
    }

    @Test
    fun narrowerIsCommutative() {
        for (a in ALL_MODES) {
            for (b in ALL_MODES) assertEquals(Permission.narrower(a, b), Permission.narrower(b, a), "$a, $b")
        }
    }

    @Test
    fun theCycleKeyGoesDefaultPlanAutoAndLeavesBypass() {
        val from = listOf(PermissionMode.DEFAULT, PermissionMode.PLAN, PermissionMode.AUTO, PermissionMode.BYPASS)
        assertEquals(
            listOf(PermissionMode.PLAN, PermissionMode.AUTO, PermissionMode.DEFAULT, PermissionMode.DEFAULT),
            from.map(Permission::nextMode),
        )
    }
}
