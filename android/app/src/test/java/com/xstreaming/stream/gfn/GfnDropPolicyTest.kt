package com.xstreaming.stream.gfn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GfnDropPolicyTest {
    private val log404 = "Signaling error @ 66-22-144-47.cloudmatchbeta.nvidiagrid.net: Expected HTTP 101 response but was '404 Not Found'"

    @Test
    fun httpCodeIsReadFromAFailedUpgradeMessage() {
        assertEquals(404, GfnDropPolicy.httpCodeOf(log404))
        assertEquals(503, GfnDropPolicy.httpCodeOf("Signaling error @ h: Expected HTTP 101 response but was '503 Service Unavailable'"))
        assertNull(GfnDropPolicy.httpCodeOf("Signaling error @ h: timeout"))
        assertNull(GfnDropPolicy.httpCodeOf("peer connection failed"))
        assertNull(GfnDropPolicy.httpCodeOf(null))
    }

    @Test
    fun onlyNotFoundAndGoneSayTheSessionIsGone() {
        assertTrue(GfnDropPolicy.signalingSaysGone(log404))
        assertTrue(GfnDropPolicy.signalingSaysGone("Expected HTTP 101 response but was '410 Gone'"))
        assertFalse(GfnDropPolicy.signalingSaysGone("Expected HTTP 101 response but was '503 Service Unavailable'"))
        assertFalse(GfnDropPolicy.signalingSaysGone("Expected HTTP 101 response but was '401 Unauthorized'"))
        assertFalse(GfnDropPolicy.signalingSaysGone("peer connection failed"))
        assertFalse(GfnDropPolicy.signalingSaysGone(null))
    }

    @Test
    fun livenessFromTheSessionLookup() {
        assertEquals(GfnLiveness.GONE, GfnDropPolicy.liveness(404, null))
        assertEquals(GfnLiveness.GONE, GfnDropPolicy.liveness(410, null))
        assertEquals(GfnLiveness.LIVE, GfnDropPolicy.liveness(200, 2))
        assertEquals(GfnLiveness.LIVE, GfnDropPolicy.liveness(200, 3))
        assertEquals(GfnLiveness.LIVE, GfnDropPolicy.liveness(200, 1))
        // End states and cleanup: nothing a stream can run in.
        assertEquals(GfnLiveness.GONE, GfnDropPolicy.liveness(200, 4))
        assertEquals(GfnLiveness.GONE, GfnDropPolicy.liveness(200, 6))
        // Not decided: no answer, a server error, an unreadable body.
        assertEquals(GfnLiveness.UNKNOWN, GfnDropPolicy.liveness(null, null))
        assertEquals(GfnLiveness.UNKNOWN, GfnDropPolicy.liveness(500, null))
        assertEquals(GfnLiveness.UNKNOWN, GfnDropPolicy.liveness(503, 3))
        assertEquals(GfnLiveness.UNKNOWN, GfnDropPolicy.liveness(200, null))
    }

    @Test
    fun aTakenOverSessionEndsAtOnceWhateverTheLookupSays() {
        for (liveness in GfnLiveness.values()) {
            assertEquals(GfnDropAction.END_TAKEN_OVER, GfnDropPolicy.afterDrop(GfnOwnership.TAKEN_OVER, liveness))
        }
    }

    @Test
    fun aGoneSessionEndsAtOnce() {
        assertEquals(GfnDropAction.END_SESSION_GONE, GfnDropPolicy.afterDrop(GfnOwnership.OURS, GfnLiveness.GONE))
        assertEquals(GfnDropAction.END_SESSION_GONE, GfnDropPolicy.afterDrop(GfnOwnership.UNKNOWN, GfnLiveness.GONE))
    }

    @Test
    fun everythingElseWaitsForATransientDropToHeal() {
        assertEquals(GfnDropAction.WAIT, GfnDropPolicy.afterDrop(GfnOwnership.OURS, GfnLiveness.LIVE))
        assertEquals(GfnDropAction.WAIT, GfnDropPolicy.afterDrop(GfnOwnership.OURS, GfnLiveness.UNKNOWN))
        assertEquals(GfnDropAction.WAIT, GfnDropPolicy.afterDrop(GfnOwnership.UNKNOWN, GfnLiveness.LIVE))
        assertEquals(GfnDropAction.WAIT, GfnDropPolicy.afterDrop(GfnOwnership.UNKNOWN, GfnLiveness.UNKNOWN))
    }
}
