package cox.core

import cox.protocol.ApprovalPolicy
import cox.protocol.CoreError
import cox.protocol.DecidedBy
import cox.protocol.PermissionMode
import cox.protocol.PermissionsConfig
import cox.protocol.Risk
import cox.protocol.SandboxMode
import cox.protocol.ToolCall
import cox.protocol.Why
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** One row per claim of the decision order, and the property that a deny rule never weakens a decision. */
class PermissionTableTest {
    private data class Row(
        val name: String,
        val allow: List<String> = emptyList(),
        val ask: List<String> = emptyList(),
        val deny: List<String> = emptyList(),
        val tool: String,
        val subject: String,
        val risk: Risk,
        val mode: PermissionMode = PermissionMode.DEFAULT,
        val policy: ApprovalPolicy = ApprovalPolicy.ON_REQUEST,
        val grants: List<Grant> = emptyList(),
        val want: Want,
    )

    private val rows =
        listOf(
            Row(
                "deny beats allow",
                allow = listOf("Bash"),
                deny = listOf("Bash(rm -rf /*)"),
                tool = "bash",
                subject = "rm -rf /*",
                risk = Risk.DESTRUCTIVE,
                want = Want.DENY,
            ),
            Row(
                "deny beats bypass",
                deny = listOf("Bash"),
                tool = "bash",
                subject = "ls",
                risk = Risk.EXEC,
                mode = PermissionMode.BYPASS,
                want = Want.DENY,
            ),
            Row(
                "bypass allows destructive",
                tool = "bash",
                subject = "rm -rf x",
                risk = Risk.DESTRUCTIVE,
                mode = PermissionMode.BYPASS,
                want = Want.ALLOW,
            ),
            Row(
                "plan denies writes without asking",
                tool = "edit",
                subject = "/repo/a.rs",
                risk = Risk.WRITE,
                mode = PermissionMode.PLAN,
                want = Want.DENY,
            ),
            Row(
                "plan denies exec even with an allow rule",
                allow = listOf("Bash"),
                tool = "bash",
                subject = "ls",
                risk = Risk.EXEC,
                mode = PermissionMode.PLAN,
                want = Want.DENY,
            ),
            Row(
                "plan allows read-only",
                tool = "read",
                subject = "/repo/a.rs",
                risk = Risk.READ_ONLY,
                mode = PermissionMode.PLAN,
                want = Want.ALLOW,
            ),
            Row(
                "prefix rule matches with arguments",
                allow = listOf("Bash(npm run test:*)"),
                tool = "bash",
                subject = "npm run test -- --watch",
                risk = Risk.EXEC,
                want = Want.ALLOW,
            ),
            Row(
                "prefix rule matches the bare prefix",
                allow = listOf("Bash(npm run test:*)"),
                tool = "bash",
                subject = "npm run test",
                risk = Risk.EXEC,
                want = Want.ALLOW,
            ),
            Row(
                "prefix rule needs a word boundary",
                allow = listOf("Bash(npm run test:*)"),
                tool = "bash",
                subject = "npm run tests",
                risk = Risk.EXEC,
                want = Want.ASK,
            ),
            Row(
                "exact rule is exact",
                allow = listOf("Bash(git status)"),
                tool = "bash",
                subject = "git status --short",
                risk = Risk.EXEC,
                want = Want.ASK,
            ),
            Row(
                "ask rule beats read-only risk",
                ask = listOf("Read"),
                tool = "read",
                subject = "/repo/a.rs",
                risk = Risk.READ_ONLY,
                want = Want.ASK,
            ),
            Row(
                "ask rule beats a session grant",
                ask = listOf("Bash"),
                tool = "bash",
                subject = "npm test",
                risk = Risk.EXEC,
                grants = listOf(Grant("bash", "")),
                want = Want.ASK,
            ),
            Row(
                "allow rule beats ask rule",
                allow = listOf("Bash"),
                ask = listOf("Bash"),
                tool = "bash",
                subject = "ls",
                risk = Risk.EXEC,
                want = Want.ALLOW,
            ),
            Row(
                "session grant allows a prefix",
                tool = "bash",
                subject = "npm test",
                risk = Risk.EXEC,
                grants = listOf(Grant("bash", "npm")),
                want = Want.ALLOW,
            ),
            Row(
                "session grant is per tool",
                tool = "edit",
                subject = "npm",
                risk = Risk.WRITE,
                grants = listOf(Grant("bash", "npm")),
                want = Want.ASK,
            ),
            Row(
                "session grant uses the Claude alias",
                tool = "web_fetch",
                subject = "https://a",
                risk = Risk.EXEC,
                grants = listOf(Grant("WebFetch", "https://a")),
                want = Want.ALLOW,
            ),
            Row(
                "read-only runs without asking",
                tool = "read",
                subject = "/repo/a.rs",
                risk = Risk.READ_ONLY,
                want = Want.ALLOW,
            ),
            Row(
                "write asks in default mode",
                tool = "edit",
                subject = "/repo/a.rs",
                risk = Risk.WRITE,
                want = Want.ASK,
            ),
            Row(
                "write runs in auto mode",
                tool = "edit",
                subject = "/repo/a.rs",
                risk = Risk.WRITE,
                mode = PermissionMode.AUTO,
                want = Want.ALLOW,
            ),
            Row(
                "exec asks in auto mode",
                tool = "bash",
                subject = "ls",
                risk = Risk.EXEC,
                mode = PermissionMode.AUTO,
                want = Want.ASK,
            ),
            Row(
                "destructive asks in auto mode",
                tool = "apply_patch",
                subject = "x",
                risk = Risk.DESTRUCTIVE,
                mode = PermissionMode.AUTO,
                want = Want.ASK,
            ),
            Row(
                "untrusted asks for writes even in auto",
                tool = "edit",
                subject = "/repo/a.rs",
                risk = Risk.WRITE,
                mode = PermissionMode.AUTO,
                policy = ApprovalPolicy.UNTRUSTED,
                want = Want.ASK,
            ),
            Row(
                "untrusted still runs read-only",
                tool = "read",
                subject = "/repo/a.rs",
                risk = Risk.READ_ONLY,
                policy = ApprovalPolicy.UNTRUSTED,
                want = Want.ALLOW,
            ),
            Row(
                "on-failure runs exec",
                tool = "bash",
                subject = "cargo test",
                risk = Risk.EXEC,
                policy = ApprovalPolicy.ON_FAILURE,
                want = Want.ALLOW,
            ),
            Row(
                "on-failure asks for an exec call the sandbox does not hold",
                tool = "web_fetch",
                subject = "https://example.com/a",
                risk = Risk.EXEC,
                policy = ApprovalPolicy.ON_FAILURE,
                want = Want.ASK,
            ),
            Row(
                "on-failure still asks for writes",
                tool = "edit",
                subject = "/repo/a.rs",
                risk = Risk.WRITE,
                policy = ApprovalPolicy.ON_FAILURE,
                want = Want.ASK,
            ),
            Row(
                "on-failure still asks for destructive",
                tool = "bash",
                subject = "rm -rf x",
                risk = Risk.DESTRUCTIVE,
                policy = ApprovalPolicy.ON_FAILURE,
                want = Want.ASK,
            ),
            Row(
                "never turns an ask into a deny",
                tool = "edit",
                subject = "/repo/a.rs",
                risk = Risk.WRITE,
                policy = ApprovalPolicy.NEVER,
                want = Want.DENY,
            ),
            Row(
                "never keeps read-only",
                tool = "read",
                subject = "/repo/a.rs",
                risk = Risk.READ_ONLY,
                policy = ApprovalPolicy.NEVER,
                want = Want.ALLOW,
            ),
            Row(
                "never keeps allow rules",
                allow = listOf("Bash"),
                tool = "bash",
                subject = "ls",
                risk = Risk.EXEC,
                policy = ApprovalPolicy.NEVER,
                want = Want.ALLOW,
            ),
            Row(
                "mcp wildcard allows the server",
                allow = listOf("mcp__gh__*"),
                tool = "mcp__gh__issues",
                subject = "",
                risk = Risk.EXEC,
                want = Want.ALLOW,
            ),
            Row(
                "mcp wildcard is per server",
                allow = listOf("mcp__gh__*"),
                tool = "mcp__slack__post",
                subject = "",
                risk = Risk.EXEC,
                want = Want.ASK,
            ),
            Row(
                "domain allows a subdomain",
                allow = listOf("WebFetch(domain:example.com)"),
                tool = "web_fetch",
                subject = "https://docs.example.com/a",
                risk = Risk.EXEC,
                want = Want.ALLOW,
            ),
            Row(
                "domain rejects a look-alike",
                allow = listOf("WebFetch(domain:example.com)"),
                tool = "web_fetch",
                subject = "https://example.com.evil/a",
                risk = Risk.EXEC,
                want = Want.ASK,
            ),
            Row(
                "path glob is relative to cwd",
                deny = listOf("Edit(src/**)"),
                tool = "edit",
                subject = "/repo/src/a.rs",
                risk = Risk.WRITE,
                mode = PermissionMode.AUTO,
                want = Want.DENY,
            ),
            Row(
                "path glob expands tilde",
                deny = listOf("Read(~/secrets/**)"),
                tool = "read",
                subject = "/home/u/secrets/k",
                risk = Risk.READ_ONLY,
                want = Want.DENY,
            ),
            Row(
                "MultiEdit is edit",
                deny = listOf("MultiEdit(src/**)"),
                tool = "edit",
                subject = "/repo/src/a.rs",
                risk = Risk.WRITE,
                mode = PermissionMode.AUTO,
                want = Want.DENY,
            ),
            Row(
                "rule tool names ignore case",
                allow = listOf("BASH"),
                tool = "bash",
                subject = "ls",
                risk = Risk.EXEC,
                want = Want.ALLOW,
            ),
        )

    @Test
    fun theDecisionTable() {
        for (row in rows) {
            val outcome =
                engine(
                    row.allow,
                    row.ask,
                    row.deny,
                ).decideIn(toolCall(row.tool, row.subject, row.risk), row.mode, row.policy, row.grants)
            assertEquals(row.want, want(outcome), "${row.name}: $outcome")
        }
    }

    @Test
    fun readingAnSshKeyIsDeniedByDefaultEvenInBypass() {
        val outcome =
            defaultEngine().decideIn(
                toolCall("read", "/home/u/.ssh/id_rsa", Risk.READ_ONLY),
                PermissionMode.BYPASS,
            )
        val deny = assertIs<Outcome.Deny>(outcome)
        assertEquals(DecidedBy.RULE, deny.by)
        assertTrue("Read(~/.ssh/**)" in deny.reason, deny.reason)
    }

    @Test
    fun outcomesNameTheirSource() {
        val e = engine(allow = listOf("Bash(ls:*)"), ask = listOf("Edit"))
        assertEquals(Outcome.Allow(DecidedBy.RULE), e.decideIn(toolCall("bash", "ls -la", Risk.EXEC)))
        assertEquals(
            Outcome.Ask(Why.RuleAsk("Edit")),
            e.decideIn(toolCall("edit", "x", Risk.WRITE), PermissionMode.AUTO),
        )
        assertEquals(
            Outcome.Allow(DecidedBy.SESSION),
            e.decideIn(toolCall("bash", "cat x", Risk.EXEC), grants = listOf(Grant("bash", "cat"))),
        )
        assertEquals(Outcome.Ask(Why.Risk(Risk.EXEC)), e.decideIn(toolCall("bash", "cat x", Risk.EXEC)))
        assertEquals(
            Outcome.Ask(Why.Policy(ApprovalPolicy.UNTRUSTED)),
            e.decideIn(toolCall("write", "x", Risk.WRITE), PermissionMode.AUTO, ApprovalPolicy.UNTRUSTED),
        )
    }

    @Test
    fun aBadRuleIsAConfigErrorNotASkippedGuard() {
        val error =
            assertFailsWith<PermissionConfigException> {
                Permission.compile(PermissionsConfig(deny = listOf("Bash(")), null, RULE_CWD)
            }
        assertEquals(CoreError.Config("permissions.deny", "\"Bash(\": missing closing ')'"), error.error)
        // Every list is checked, and the key names the list.
        val ask = assertFailsWith<PermissionConfigException> { engine(ask = listOf("(x)")) }
        assertEquals("permissions.ask", ask.error.key)
        val allow = assertFailsWith<PermissionConfigException> { engine(allow = listOf("Read([)")) }
        assertEquals("permissions.allow", allow.error.key)
    }

    // The archive checked this with a property test over random rows; the input space is small enough to walk.
    @Test
    fun addingADenyRuleNeverWeakensADecision() {
        val denyRules = listOf("Bash", "Edit", "bash(npm:*)", "mcp__gh__*", "Read(src/**)")
        val tools = listOf("bash", "edit", "read", "mcp__gh__x")
        val subjects = listOf("ls", "npm test", "/repo/src/a.rs", "")
        val calls =
            tools.flatMap { tool ->
                subjects.flatMap { subject -> ALL_RISKS.map { toolCall(tool, subject, it) } }
            }
        for (allow in listOf(emptyList(), listOf("Bash", "Edit"))) {
            val base = engine(allow = allow)
            val denied = denyRules.map { engine(allow = allow, deny = listOf(it)) }
            for (call in calls) {
                for (grants in listOf(emptyList(), listOf(Grant(call.name, "")))) {
                    assertNeverWeaker(base, denied, call, grants)
                }
            }
        }
    }

    private fun assertNeverWeaker(
        base: Permission,
        denied: List<Permission>,
        call: ToolCall,
        grants: List<Grant>,
    ) {
        for (mode in ALL_MODES) {
            for (policy in ALL_POLICIES) {
                for (sandbox in SandboxMode.entries) {
                    val before = want(base.decide(call, mode, policy, sandbox, grants))
                    val weaker =
                        denied.map { want(it.decide(call, mode, policy, sandbox, grants)) }.filter {
                            it >
                                before
                        }
                    assertEquals(
                        emptyList(),
                        weaker,
                        "${call.name} ${call.subject} ${call.risk} $mode $policy $sandbox",
                    )
                }
            }
        }
    }

    @Test
    fun aDomainRuleJudgesAnyToolThatNamesAUrl() {
        val engine = engine(deny = listOf("browser_open(domain:evil.test)"), home = null)
        assertIs<Outcome.Deny>(
            engine.decideIn(toolCall("browser_open", "https://example.com", Risk.WRITE), PermissionMode.PLAN),
        )
        assertIs<Outcome.Ask>(engine.decideIn(toolCall("browser_open", "https://example.com", Risk.WRITE)))
        assertIs<Outcome.Allow>(
            engine.decideIn(toolCall("browser_open", "http://localhost:3000", Risk.READ_ONLY), PermissionMode.PLAN),
        )
        assertIs<Outcome.Deny>(
            engine.decideIn(toolCall("browser_open", "https://www.evil.test/", Risk.WRITE), PermissionMode.BYPASS),
        )
    }
}
