package org.oceanlive.nova.nav.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.nav.NavApi
import org.oceanlive.nova.route.GatewayParse
import java.io.IOException

class PhoneTripRetryTest {
    private fun gateway(status: Int, code: String?) = NavApi.navError(GatewayParse.Failure(status, code, null, null, null))

    @Test fun triedAgainWithoutAConnectionOrWithABusyGateway() {
        assertTrue(PhoneTripRetry.canHelp(java.net.UnknownHostException("hardware.example")))
        assertTrue(PhoneTripRetry.canHelp(java.net.SocketTimeoutException("deadline")))
        assertTrue(PhoneTripRetry.canHelp(IOException("reset")))
        assertTrue(PhoneTripRetry.canHelp(gateway(503, "busy")))
        assertTrue(PhoneTripRetry.canHelp(gateway(504, "timeout")))
        assertTrue(PhoneTripRetry.canHelp(gateway(429, "rate_limited")))
    }

    @Test fun notWhenTheAnswerStaysTheSame() {
        assertFalse(PhoneTripRetry.canHelp(gateway(422, "no_route")))
        assertFalse(PhoneTripRetry.canHelp(gateway(400, "route_rejected")))
        assertFalse(PhoneTripRetry.canHelp(gateway(403, "not_enabled")))
        assertFalse(PhoneTripRetry.canHelp(gateway(401, "signin_required")))
    }

    @Test fun waitsGrowThenItGivesUp() {
        val waits = generateSequence(0) { it + 1 }.map { PhoneTripRetry.waitMs(it) }.takeWhile { it != null }.map { it!! }.toList()
        assertEquals(10_000L, waits.first())
        assertEquals(waits, waits.sorted())
        assertEquals(10 * 60_000L, waits.sum())
        assertNull(PhoneTripRetry.waitMs(waits.size))
    }
}
