package `in`.bynq.bondhu.ops

import `in`.bynq.bondhu.yantra.YantraException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SocialDecisionTest {
    @Test
    fun conflict_409_refreshesTheListCleanly() {
        val o = SocialDecision.failure(YantraException(YantraException.Kind.CONFLICT, "Request 132 is not pending", 409))
        assertTrue(o.refresh)
        assertTrue(o.message.contains("Request 132 is not pending"))
        assertTrue(o.message.contains("refreshed"))
    }

    @Test
    fun lostConnection_afterTheApprove_refreshesBecauseItMayHaveGoneThrough() {
        val o = SocialDecision.failure(YantraException(YantraException.Kind.UNREACHABLE, "Cannot reach the Tailscale address"))
        assertTrue(o.refresh)
        assertTrue(o.message.contains("may still have gone through"))
    }

    @Test
    fun authProblems_doNotPretendToRefresh() {
        assertFalse(SocialDecision.failure(YantraException(YantraException.Kind.AUTH, "Token rejected (401)", 401)).refresh)
        assertFalse(SocialDecision.failure(YantraException(YantraException.Kind.NOT_CONFIGURED, "Set the server URL")).refresh)
    }

    @Test
    fun successMessages() {
        assertEquals("Rejected.", SocialDecision.successMessage("reject", "rejected"))
        assertEquals("Approved: scheduled.", SocialDecision.successMessage("approve", "scheduled"))
        assertEquals("Approved: posting now.", SocialDecision.successMessage("approve", "running"))
        assertEquals("Approved.", SocialDecision.successMessage("approve", ""))
    }
}
