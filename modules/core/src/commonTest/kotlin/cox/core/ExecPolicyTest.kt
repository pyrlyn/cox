package cox.core

import cox.protocol.ApprovalPolicy
import cox.protocol.DecidedBy
import cox.protocol.PermissionMode
import cox.protocol.Risk
import cox.protocol.SandboxMode
import cox.protocol.Why
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The approval policy by sandbox mode table for exec calls, and the engine following it. */
class ExecPolicyTest {
    @Test
    fun onFailureIsConfinedOnlyWhileASandboxExists() {
        assertEquals(ExecPath.CONFINED, ExecPath.of(ApprovalPolicy.ON_FAILURE, SandboxMode.WORKSPACE_WRITE))
        assertEquals(ExecPath.ASK, ExecPath.of(ApprovalPolicy.ON_FAILURE, SandboxMode.DANGER_FULL_ACCESS))
        assertEquals(ExecPath.DENY, ExecPath.of(ApprovalPolicy.NEVER, SandboxMode.WORKSPACE_WRITE))
        assertEquals(ExecPath.ASK, ExecPath.of(ApprovalPolicy.UNTRUSTED, SandboxMode.READ_ONLY))
    }

    @Test
    fun everyCellOfTheMatrix() {
        val rows =
            listOf(
                Triple(ApprovalPolicy.UNTRUSTED, SandboxMode.READ_ONLY, ExecPath.ASK),
                Triple(ApprovalPolicy.UNTRUSTED, SandboxMode.WORKSPACE_WRITE, ExecPath.ASK),
                Triple(ApprovalPolicy.UNTRUSTED, SandboxMode.DANGER_FULL_ACCESS, ExecPath.ASK),
                Triple(ApprovalPolicy.ON_REQUEST, SandboxMode.READ_ONLY, ExecPath.ASK),
                Triple(ApprovalPolicy.ON_REQUEST, SandboxMode.WORKSPACE_WRITE, ExecPath.ASK),
                Triple(ApprovalPolicy.ON_REQUEST, SandboxMode.DANGER_FULL_ACCESS, ExecPath.ASK),
                Triple(ApprovalPolicy.ON_FAILURE, SandboxMode.READ_ONLY, ExecPath.CONFINED),
                Triple(ApprovalPolicy.ON_FAILURE, SandboxMode.WORKSPACE_WRITE, ExecPath.CONFINED),
                Triple(ApprovalPolicy.ON_FAILURE, SandboxMode.DANGER_FULL_ACCESS, ExecPath.ASK),
                Triple(ApprovalPolicy.NEVER, SandboxMode.READ_ONLY, ExecPath.DENY),
                Triple(ApprovalPolicy.NEVER, SandboxMode.WORKSPACE_WRITE, ExecPath.DENY),
                Triple(ApprovalPolicy.NEVER, SandboxMode.DANGER_FULL_ACCESS, ExecPath.DENY),
            )
        for ((policy, sandbox, path) in rows) assertEquals(path, ExecPath.of(policy, sandbox), "$policy $sandbox")
    }

    @Test
    fun theEngineFollowsTheMatrix() {
        val engine = defaultEngine(home = null)
        val exec = toolCall("bash", "make build", Risk.EXEC)

        fun decide(
            policy: ApprovalPolicy,
            sandbox: SandboxMode,
        ): Outcome = engine.decide(exec, PermissionMode.DEFAULT, policy, sandbox, emptyList())

        assertEquals(
            Outcome.Allow(DecidedBy.POLICY),
            decide(ApprovalPolicy.ON_FAILURE, SandboxMode.WORKSPACE_WRITE),
        )
        assertEquals(
            Outcome.Ask(Why.Risk(Risk.EXEC)),
            decide(ApprovalPolicy.ON_FAILURE, SandboxMode.DANGER_FULL_ACCESS),
        )
        assertIs<Outcome.Deny>(decide(ApprovalPolicy.NEVER, SandboxMode.WORKSPACE_WRITE))
    }

    @Test
    fun theFullAccessBannerNamesTheMode() {
        assertTrue("danger-full-access" in ExecPath.DANGER_FULL_ACCESS)
    }
}
