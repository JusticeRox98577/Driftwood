package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The reopen after Driftwood's own update: a new process that has read no gear yet. */
class UpdatedReceiverTest {
    private fun may(answered: Boolean, gearRead: Boolean, reversing: Boolean, waitedMs: Long, carHere: Boolean = true) =
        UpdatedReceiver.mayReopen(carHere, answered, gearRead, reversing, waitedMs)

    @Test fun neverInReverse() {
        for (carHere in listOf(true, false)) for (answered in listOf(true, false)) for (gear in listOf(true, false)) for (ms in listOf(0L, 10_000L, 3_600_000L))
            assertFalse(may(answered, gear, reversing = true, waitedMs = ms, carHere = carHere))
    }

    @Test fun notBeforeTheGearIsKnown() {
        assertFalse("just started", may(answered = false, gearRead = false, reversing = false, waitedMs = 0))
        assertFalse(may(answered = false, gearRead = false, reversing = false, waitedMs = 9_500))
        assertTrue("the gear is there: at once", may(answered = true, gearRead = true, reversing = false, waitedMs = 500))
    }

    @Test fun aCarWithoutAGearIsReopenedAllTheSame() {
        assertFalse(may(answered = true, gearRead = false, reversing = false, waitedMs = 500))
        assertTrue("P often never comes, R does", may(answered = true, gearRead = false, reversing = false, waitedMs = UpdatedReceiver.GEAR_WAIT_MS))
        assertTrue("no car data at all", may(answered = false, gearRead = false, reversing = false, waitedMs = UpdatedReceiver.CAR_WAIT_MS))
        assertTrue("an AI box has no camera of ours to cover", may(answered = false, gearRead = false, reversing = false, waitedMs = 0, carHere = false))
    }

    /** Every look asks for CoastPlay and the gear again, and nothing else in the receiver opens a screen. */
    @Test fun theReceiverAsksEachTime() {
        val src = java.io.File("src/main/java/org/oceanlive/nova/icc/UpdatedReceiver.kt").readText()
        val look = src.substringAfter("override fun run() {").substringBefore("\n            }\n")
        val order = listOf("CoastPlaySwap.novaMayTakeFront(BackButtonService.lastFront(c))", "!mayReopen(HeadUnit.available(), v != null, Driving.gearRead(v), Driving.reversing(v)",
            "main.postDelayed(this, LOOK_MS); return", "NovaLaunch.auto(").map { look.indexOf(it) }
        assertTrue("$order", order.first() >= 0); assertEquals(order.sorted(), order)
        assertTrue("the Demo car's P isn't the gear", "takeIf { !Demo.gearIsSample }" in look)
        assertEquals(1, Regex("""NovaLaunch\.auto\(""").findAll(src).count())
        assertFalse("startActivity" in src)
    }

    /** The setup tour's restart opens Driftwood the same way, in a process that knows no gear: Reverse is waited out before it. */
    @Test fun theToursRestartWaitsForTheEndOfReverse() {
        val restart = java.io.File("src/main/java/org/oceanlive/nova/icc/Grants.kt").readText().substringAfter("private fun restart(").substringBefore("\n    }\n")
        assertTrue(restart.indexOf("while (org.oceanlive.nova.car.Driving.reversing(") in 0 until restart.indexOf("killProcess"))
    }
}
