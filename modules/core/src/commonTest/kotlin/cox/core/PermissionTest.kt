package cox.core

import cox.protocol.ApprovalPolicy
import cox.protocol.CallId
import cox.protocol.DecidedBy
import cox.protocol.PermissionMode
import cox.protocol.PermissionsConfig
import cox.protocol.Risk
import cox.protocol.SandboxMode
import cox.protocol.Segments
import cox.protocol.ToolCall
import cox.protocol.Why
import kotlinx.serialization.json.JsonNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The permission decision, and the grouping of a batch by the paths its calls touch. */
class PermissionTest {
    private fun call(
        risk: Risk,
        name: String = "touch",
        subject: String = "a",
        segments: Segments? = null,
    ): ToolCall = ToolCall(CallId.new(), name, JsonNull, risk, subject, segments)

    private fun decide(
        call: ToolCall,
        mode: PermissionMode = PermissionMode.DEFAULT,
        policy: ApprovalPolicy = ApprovalPolicy.ON_REQUEST,
        grants: List<Grant> = emptyList(),
    ): Outcome =
        Permission
            .compile(PermissionsConfig(), "/home/u", "/repo")
            .decide(call, mode, policy, SandboxMode.WORKSPACE_WRITE, grants)

    @Test
    fun theRiskAloneDecidesInTheDefaultMode() {
        assertEquals(Outcome.Allow(DecidedBy.POLICY), decide(call(Risk.READ_ONLY)))
        for (risk in listOf(Risk.WRITE, Risk.EXEC, Risk.DESTRUCTIVE)) {
            assertEquals(Outcome.Ask(Why.Risk(risk)), decide(call(risk)), "$risk")
        }
    }

    @Test
    fun autoLetsWritesThroughAndStillAsksForTheRest() {
        assertEquals(Outcome.Allow(DecidedBy.POLICY), decide(call(Risk.WRITE), PermissionMode.AUTO))
        assertEquals(Outcome.Ask(Why.Risk(Risk.EXEC)), decide(call(Risk.EXEC), PermissionMode.AUTO))
        assertEquals(Outcome.Ask(Why.Risk(Risk.DESTRUCTIVE)), decide(call(Risk.DESTRUCTIVE), PermissionMode.AUTO))
    }

    @Test
    fun planRunsOnlyReadsAndBypassRunsEverything() {
        assertEquals(Outcome.Allow(DecidedBy.POLICY), decide(call(Risk.READ_ONLY), PermissionMode.PLAN))
        val denied = decide(call(Risk.WRITE), PermissionMode.PLAN, grants = listOf(Grant("touch", "a")))
        assertEquals(
            Outcome.Deny("plan mode: only read-only tools run; describe the change instead", DecidedBy.POLICY),
            denied,
        )
        assertEquals(Outcome.Allow(DecidedBy.POLICY), decide(call(Risk.DESTRUCTIVE), PermissionMode.BYPASS))
    }

    @Test
    fun theApprovalPolicyWidensAndNarrowsTheQuestions() {
        val policy = Why.Policy(ApprovalPolicy.UNTRUSTED)
        assertEquals(Outcome.Ask(policy), decide(call(Risk.WRITE), PermissionMode.AUTO, ApprovalPolicy.UNTRUSTED))
        assertEquals(Outcome.Allow(DecidedBy.POLICY), decide(call(Risk.READ_ONLY), policy = ApprovalPolicy.UNTRUSTED))
        // A policy that never asks turns every question into a refusal, and says which question it was.
        assertEquals(
            Outcome.Deny("Exec calls require approval and the approval policy is `never`", DecidedBy.POLICY),
            decide(call(Risk.EXEC), policy = ApprovalPolicy.NEVER),
        )
        assertEquals(Outcome.Allow(DecidedBy.POLICY), decide(call(Risk.READ_ONLY), policy = ApprovalPolicy.NEVER))
    }

    @Test
    fun aGrantCoversItsSubjectAtAWordBoundary() {
        val grants = listOf(Grant("shell", "npm run test"))

        fun covered(subject: String): Boolean = Permission.granted(call(Risk.EXEC, "shell", subject), grants)

        assertEquals(
            Outcome.Allow(DecidedBy.SESSION),
            decide(call(Risk.EXEC, "shell", "npm run test"), grants = grants),
        )
        assertTrue(covered("npm run test -- --watch"))
        assertFalse(covered("npm run tests"))
        assertFalse(covered("npm run"))
        assertFalse(Permission.granted(call(Risk.EXEC, "bash", "npm run test"), grants), "another tool")
        // An empty grant is not a prefix of every subject.
        assertFalse(Permission.granted(call(Risk.WRITE, subject = "a"), listOf(Grant("touch", ""))))
        assertTrue(Permission.granted(call(Risk.WRITE, subject = ""), listOf(Grant("touch", ""))))
    }

    @Test
    fun aGrantHoldsUnderEveryNameOfItsTool() {
        assertEquals("bash", Permission.canonicalTool(" Project "))
        assertEquals("edit", Permission.canonicalTool("MultiEdit"))
        assertEquals("web_fetch", Permission.canonicalTool("WebFetch"))
        assertEquals("read", Permission.canonicalTool("Read"))
        assertTrue(Permission.granted(call(Risk.EXEC, "project", "ls"), listOf(Grant("Bash", "ls"))))
        assertTrue(Permission.granted(call(Risk.EXEC, "mcp__git__log", "x"), listOf(Grant("mcp__git__*", "x"))))
    }

    @Test
    fun onlyAsciiLettersAreFoldedInAToolName() {
        // The Kelvin sign lower-cases to `k` under Unicode rules: an MCP server must not reach an allow rule for
        // `mcp__kube__*` by naming itself with it.
        assertEquals("mcp__Kube__x", Permission.canonicalTool("mcp__Kube__x"))
        assertFalse(Permission.granted(call(Risk.EXEC, "mcp__Kube__x", "x"), listOf(Grant("mcp__kube__*", "x"))))
    }

    @Test
    fun aWordBoundaryIsAnyUnicodeWhiteSpace() {
        // NEL and the other White_Space characters end a word as they do for the archive's grants and rules.
        assertTrue(Permission.granted(call(Risk.EXEC, "bash", "npm test\u0085x"), listOf(Grant("bash", "npm test"))))
    }

    @Test
    fun aSplitCommandLineIsCoveredCommandByCommand() {
        val line = "git status && npm test"
        val split = call(Risk.EXEC, "bash", line, Segments(listOf("git status", "npm test")))
        val opaque = call(Risk.EXEC, "bash", line, Segments(listOf("git status", "npm test"), opaque = true))
        val each = listOf(Grant("bash", "git status"), Grant("bash", "npm test"))

        assertEquals(each, Permission.grantsFor(split))
        assertTrue(Permission.granted(split, each))
        assertFalse(Permission.granted(split, each.take(1)), "one command is not covered")
        // A line the split cannot vouch for is covered only as a whole, and granted only as a whole.
        assertFalse(Permission.granted(opaque, each))
        assertEquals(listOf(Grant("bash", line)), Permission.grantsFor(opaque))
        assertTrue(Permission.granted(opaque, listOf(Grant("bash", line))))
        assertEquals(listOf(Grant("touch", "a")), Permission.grantsFor(call(Risk.WRITE)))
    }

    @Test
    fun theModeCycleNeverEntersBypassAndTheNarrowerModeWins() {
        assertEquals(PermissionMode.PLAN, Permission.nextMode(PermissionMode.DEFAULT))
        assertEquals(PermissionMode.AUTO, Permission.nextMode(PermissionMode.PLAN))
        assertEquals(PermissionMode.DEFAULT, Permission.nextMode(PermissionMode.AUTO))
        assertEquals(PermissionMode.DEFAULT, Permission.nextMode(PermissionMode.BYPASS))
        assertEquals(PermissionMode.PLAN, Permission.narrower(PermissionMode.AUTO, PermissionMode.PLAN))
        assertEquals(PermissionMode.DEFAULT, Permission.narrower(PermissionMode.DEFAULT, PermissionMode.BYPASS))
    }

    @Test
    fun everyReasonReadsAsOneLine() {
        assertEquals("rule Bash(rm:*) requires approval", Permission.whyText(Why.RuleAsk("Bash(rm:*)")))
        assertEquals("ReadOnly calls require approval", Permission.whyText(Why.Risk(Risk.READ_ONLY)))
        assertEquals("the sandbox denied it: no network", Permission.whyText(Why.SandboxDenied("no network")))
        assertEquals(
            "approval policy OnRequest requires approval",
            Permission.whyText(Why.Policy(ApprovalPolicy.ON_REQUEST)),
        )
    }

    @Test
    fun aPathIsFoldedByNameAgainstTheWorkingDirectory() {
        for (path in listOf("x.txt", "./x.txt", "d/../x.txt", "/repo/x.txt", "d//../x.txt")) {
            assertEquals("/repo/x.txt", Schedule.lexicalPath("/repo", path), path)
        }
        assertEquals("/x.txt", Schedule.lexicalPath("/repo", "../../../x.txt"))
        assertEquals("/C:/work/x.txt", Schedule.lexicalPath("/repo", "C:\\work\\.\\x.txt"))
    }

    @Test
    fun callsThatShareAPathFormOneGroupInTheOrderTheModelAsked() {
        val items =
            listOf(
                listOf("/a") to "first",
                listOf("/b") to "second",
                listOf("/c") to "third",
                listOf("/a", "/c") to "fourth",
                emptyList<String>() to "fifth",
                emptyList<String>() to "sixth",
            )

        val groups = Schedule.groupByPath(items)

        // The fourth call links the first and the third; calls that touch nothing never share a group.
        assertEquals(
            listOf(listOf("first", "third", "fourth"), listOf("second"), listOf("fifth"), listOf("sixth")),
            groups,
        )
    }
}
