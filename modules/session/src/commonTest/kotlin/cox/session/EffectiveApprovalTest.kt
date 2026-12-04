package cox.session

import cox.protocol.ApprovalPolicy
import cox.sandbox.Backend
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EffectiveApprovalTest {
    @Test
    fun onFailureWithoutABackendIsForcedToOnRequestWithANotice() {
        val effective = effectiveApproval(null, ApprovalPolicy.ON_FAILURE)
        assertEquals(ApprovalPolicy.ON_REQUEST, effective.policy)
        assertEquals(
            "no sandbox backend on this host: commands run unconfined; approval `on-failure` is forced to " +
                "`on-request` (D7)",
            effective.notice,
        )
    }

    @Test
    fun aStricterPolicyWithoutABackendStaysButStillWarns() {
        for (policy in listOf(ApprovalPolicy.ON_REQUEST, ApprovalPolicy.UNTRUSTED, ApprovalPolicy.NEVER)) {
            val effective = effectiveApproval(null, policy)
            assertEquals(policy, effective.policy)
            assertTrue(effective.notice.orEmpty().endsWith("unconfined (D7)"), "$policy")
        }
    }

    @Test
    fun aHostWithABackendKeepsThePolicyAndSaysNothing() {
        val effective = effectiveApproval(Backend.SEATBELT, ApprovalPolicy.ON_FAILURE)
        assertEquals(ApprovalPolicy.ON_FAILURE, effective.policy)
        assertNull(effective.notice)
    }
}
