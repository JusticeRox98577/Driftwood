package org.oceanlive.nova.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The microphone and the echo line in a call, and that both are as before afterwards. */
class CallCareTest {
    private class Car(var gone: Boolean, var mic: Boolean?) : CallCare.Env {
        val wrote = ArrayList<String>()
        override fun fiskerGone() = gone
        override fun muted() = mic
        override fun mute(on: Boolean) { wrote += "mute $on"; mic = on }
        override fun echo(on: Boolean) { wrote += "echo $on" }
        override var kept: CallCare.Kept? = null
    }

    @Test fun hiddenLauncher() {
        val c = Car(true, true); val k = CallCare(c)
        k.tick(active = false, any = true); assertTrue("only once it runs", c.wrote.isEmpty())
        k.tick(true, true); assertEquals(listOf("echo true", "mute false"), c.wrote); k.tick(true, true); assertEquals(2, c.wrote.size)
        c.mic = true; k.tick(true, true); assertEquals("mute false", c.wrote.last())
        // the driver's own mute stays
        k.mute(true); repeat(5) { k.tick(true, true) }; assertEquals(true, c.mic); assertTrue(k.driverMuted); k.mute(false); assertEquals(false, c.mic)
        k.tick(false, false); assertEquals("as before the call", true, c.mic); assertEquals(listOf("echo false", "mute true"), c.wrote.takeLast(2)); assertNull(c.kept); k.tick(false, false); val n = c.wrote.size; k.tick(false, false); assertEquals(n, c.wrote.size)
    }

    /** Fisker's own app sees to it, or may: nothing but the driver's tap. */
    @Test fun shownOrUnknown() {
        val c = Car(false, true); val k = CallCare(c)
        repeat(5) { k.tick(true, true) }; assertTrue(c.wrote.isEmpty()); k.mute(false); assertEquals(listOf("mute false"), c.wrote); k.tick(true, true); k.tick(false, false); assertEquals(1, c.wrote.size); assertNull(c.kept)
    }

    /** The driver's own mute ends with the call, whatever is known of Fisker's app; also after a crash. */
    @Test fun theDriversMuteEndsWithTheCall() {
        for (gone in listOf(true, false)) for (crash in listOf(true, false)) {
            val c = Car(gone, false); var k = CallCare(c); k.tick(true, true); k.mute(true); assertEquals(true, c.mic)
            if (crash) { k = CallCare(c); k.tick(true, true); assertTrue(k.driverMuted); assertEquals(true, c.mic) }
            k.tick(false, false); assertEquals("$gone $crash", false, c.mic); assertNull(c.kept)
            CallCare(c).apply { tick(true, true); mute(true) }; CallCare(c).recover(); assertEquals("over while Driftwood was away", false, c.mic); assertNull(c.kept)
        }
        // somebody else opened it meanwhile, and closed it: theirs stays
        val c = Car(false, false); CallCare(c).apply { tick(true, true); mute(true); c.mic = false; c.wrote.clear(); tick(false, false) }; assertTrue(c.wrote.isEmpty())
        // Fisker's app had muted it in the call, the driver opened it: it isn't muted again afterwards
        c.mic = true; CallCare(c).apply { tick(true, true); mute(false); tick(false, false) }; assertEquals(false, c.mic)
        c.mic = true; CallCare(c).apply { tick(true, true); mute(false); mute(true); tick(false, false) }; assertEquals(false, c.mic)
    }

    @Test fun afterACrash() {
        val c = Car(true, true); CallCare(c).tick(true, true)
        // in the call still: nothing is lost, nothing is said twice
        val again = CallCare(c); c.wrote.clear(); again.tick(true, true); assertTrue(c.wrote.isEmpty()); again.tick(false, false); assertEquals(listOf("echo false", "mute true"), c.wrote)
        // over meanwhile: put back once
        CallCare(c).tick(true, true); c.wrote.clear(); val late = CallCare(c); late.recover(); assertEquals(listOf("echo false", "mute true"), c.wrote); late.recover(); assertEquals(2, c.wrote.size)
        // the driver had muted it: a restart doesn't open the microphone
        c.mic = false; CallCare(c).apply { tick(true, true); mute(true) }; CallCare(c).tick(true, true); assertEquals(true, c.mic)
    }
}
