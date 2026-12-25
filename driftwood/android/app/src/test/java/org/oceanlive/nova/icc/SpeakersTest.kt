package org.oceanlive.nova.icc

import android.content.Context
import android.os.SystemClock
import app.cash.paparazzi.Paparazzi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.ui.KeptSettings
import org.oceanlive.nova.ui.QuickControls
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Speakers off and on in a car: the strip's speaker, the roller and the quick settings slider (CarButtonsRunner) through
 * the real bridge code to an amplifier that has a level and a mute, and the strip reading it back. What the strip says has
 * to be what is heard, whoever muted the car and whatever its reading does.
 */
class SpeakersTest {
    @get:Rule val paparazzi = Paparazzi(theme = "android:Theme.Material.NoActionBar")

    private val setLevel = "SETI 557843777 "; private val setMute = "SETI 557843778 "
    private val getLevel = "GETI 557842824"; private val getMute = "GETI 557842822"

    /** The amplifier. */
    private var level = 12
    private var muted = false
    private val heard: Int get() = if (muted) 0 else level
    /** What it reads for its mute; an answer that never comes is thrown. */
    private var muteReads: () -> String = { if (muted) "1" else "0" }
    /** Runs before (true) and after (false) a line is carried out. */
    private var on: (String, Boolean) -> Unit = { _, _ -> }
    private var levelReads: () -> String = { "OK $level" }
    private val sent = java.util.Collections.synchronizedList(ArrayList<String>())
    private fun sets() = synchronized(sent) { sent.filter { it.startsWith("SET") } }

    private lateinit var c: Context

    @Before fun setUp() {
        c = KeptSettings(paparazzi.context)
        VhalBridge.resetForTest(); VhalBridge.ownerBuild = { true }; VhalBridge.sleep = {}
        VhalBridge.transport = VhalBridge.Transport { l ->
            on(l, true); sent += l
            val r = when {
                l == getLevel -> levelReads()
                l == getMute -> "OK ${muteReads()}"
                l.startsWith(setLevel) -> { level = l.removePrefix(setLevel).toInt(); "OK" }
                l.startsWith(setMute) -> { muted = l.removePrefix(setMute) == "1"; "OK" }
                else -> "OK 0"
            }
            on(l, false); r
        }
        CarButtonsRunner.startedForTest(c)
        ClimateOverlay.setForPreview(up = ClimateOverlay.previewStrip(c))
    }

    @After fun back() { CarButtonsRunner.startedForTest(null); ClimateOverlay.setForPreview(); VhalBridge.resetForTest() }

    private fun wait(start: ((Int?, Int?) -> Unit) -> Boolean): Int? {
        val done = CountDownLatch(1); var v: Int? = null
        assertTrue("taken", start { l, _ -> v = l; done.countDown() }); assertTrue("done", done.await(5, TimeUnit.SECONDS)); pass()
        return v
    }
    private fun tap() = wait { CarButtonsRunner.toggleMute(c, it) }
    private fun roll(dir: Int) = wait { CarButtonsRunner.volume(dir, done = it) }

    /** What the strip says once it has read the car [ms] later: the number, or "Off". */
    private fun strip(ms: Long = 1_200): String {
        // a reading that a step before this one started is over first: while it runs no other begins
        stripHasRead(); goesBy(ms)
        ClimateOverlay.flash("reads the car again"); pass(1_200); stripHasRead(); pass()
        return ClimateOverlay.previewReadings.let { if (it.muted) "Off" else "${it.volume}" }
    }

    // ---- the car is silent and the strip says so ----

    @Test fun aMuteThatGotNoAnswer() {
        assertEquals("12", strip())
        on = { l, before -> if (!before && l == setMute + "1") throw VhalBridge.NoReplyException() }
        assertEquals(null, tap()); assertTrue("the car did it all the same", muted)
        assertEquals("Off", strip())
        roll(+1); assertEquals("louder brings the sound back, at the level it had", 12, heard)
        assertEquals("12", strip(3_000))
        // the same with the next tap in place of louder, and before the strip has read anything
        tap(); assertTrue(muted); tap(); assertEquals(12, heard)
    }

    @Test fun aMuteFromElsewhere() {
        assertEquals("12", strip())
        muted = true                                                // camping mode, or Car data
        assertEquals("Off", strip(3_000))
        roll(+1); assertEquals(12, heard); assertEquals("12", strip(3_000))
        // with nobody looking at the strip
        for (what in listOf("the roller", "the slider", "the speaker")) {
            muted = true; goesBy(3_000)
            when (what) { "the roller" -> roll(+1); "the slider" -> CarButtonsRunner.slideTo(c, 12); else -> tap() }
            assertEquals(what, 12, heard); strip(3_000)
        }
        // turned on elsewhere again: the number
        tap(); assertEquals("Off", strip(3_000)); muted = false; assertEquals("12", strip(3_000))
    }

    /** A quick roll asks about the mute once, not at every notch. */
    @Test fun aRollAsksOnce() {
        repeat(6) { goesBy(100); roll(+1) }
        assertEquals(18, level); assertEquals(1, sent.count { it == getMute })
    }

    /** The mute's reading never answers (each one takes 1.5 s): it is hardly asked for any more, and everything else goes on. */
    @Test fun aReadingThatNeverAnswers() {
        muteReads = { throw VhalBridge.NoReplyException() }
        repeat(3) { assertEquals("12", strip(3_000)) }
        repeat(3) { assertEquals("${level}", strip(3_000)); goesBy(3_000); roll(+1) }
        assertEquals(15, heard); level = 12; assertEquals(3, sent.count { it == getMute })
        strip(60_000); assertEquals(4, sent.count { it == getMute }); strip(3_000); assertEquals(4, sent.count { it == getMute })
        tap(); assertEquals("Off", strip(3_000)); tap(); assertEquals(12, heard); assertEquals("12", strip(3_000))
    }

    // ---- a reading that isn't what it should be ----

    @Test fun aReadingThatStaysAtNotMuted() {
        muteReads = { "0" }
        repeat(2) {
            tap(); assertEquals(0, heard)
            repeat(3) { assertEquals("Off", strip(3_000)) }
            CarButtonsRunner.startedForTest(c); assertEquals("after a restart", "Off", strip(3_000))
            tap(); assertEquals("every second tap brings the sound back", 12, heard); assertEquals("12", strip(3_000))
        }
        tap(); roll(+1); assertEquals(12, heard)
        tap(); CarButtonsRunner.slideTo(c, 7); assertEquals(7, heard)
    }

    @Test fun aReadingThatStaysAtMuted() {
        muteReads = { "1" }
        assertEquals("12", strip()); roll(+1); assertEquals("louder still goes up", 13, heard); assertEquals("13", strip(3_000))
        tap(); assertEquals("Off", strip(3_000)); tap(); assertEquals(13, heard)
        repeat(2) { assertEquals("13", strip(3_000)) }
        goesBy(3_000); roll(+1); assertEquals(14, heard)
    }

    @Test fun aReadingThatComesLate() {
        assertEquals("12", strip())
        muteReads = { "0" }; tap(); assertEquals("Off", strip(3_000)); assertEquals("Off", strip(3_000))
        muteReads = { "1" }; assertEquals("Off", strip(3_000))
        tap(); assertEquals("12", strip(3_000)); muteReads = { "0" }; assertEquals("12", strip(3_000))
    }

    /** The unmute was taken, but the car still reads muted, and is: louder sends it again before the level rises unheard. */
    @Test fun anUnmuteTheCarDidNotFollow() {
        assertEquals("12", strip()); tap(); assertEquals("Off", strip(3_000))
        on = { l, before -> if (!before && l == setMute + "0") muted = true }
        tap(); on = { _, _ -> }; assertTrue(muted)
        strip(3_000); roll(+1); assertEquals(13, heard)
    }

    // ---- by voice ----

    /** "Mute" or "unmute": true when the car took it, or nothing had to go out. */
    private fun said(off: Boolean): Boolean {
        val done = CountDownLatch(1); var ok = false
        assertTrue("taken", CarButtonsRunner.mute(c, off) { o, _, _ -> ok = o; done.countDown() }); assertTrue(done.await(5, TimeUnit.SECONDS)); pass()
        return ok
    }

    /** Said twice it is done once; and it is the same mute as the strip's: the car's own for the owner, else the level 0. */
    @Test fun muteAndUnmuteAsSaid() {
        assertTrue(said(true)); assertEquals(listOf(setMute + "1"), sets()); assertEquals("Off", strip(3_000))
        sent.clear(); assertTrue(said(true)); assertTrue("off already", sets().isEmpty())
        assertTrue(said(false)); assertEquals(12, heard); assertEquals("12", strip(3_000))
        sent.clear(); assertTrue(said(false)); assertTrue("on already", sets().isEmpty())
        VhalBridge.ownerBuild = { false }
        assertTrue(said(true)); assertEquals(listOf(setLevel + "0"), sets()); assertEquals("Off", strip(3_000))
        assertTrue(said(false)); assertEquals(12, heard)
    }

    /** "Unmute" while the car stays muted although it was turned on from here: it goes out again. */
    @Test fun unmuteWhatTheCarDidNotFollow() {
        assertEquals("12", strip()); tap(); assertEquals("Off", strip(3_000))
        on = { l, before -> if (!before && l == setMute + "0") muted = true }
        tap(); on = { _, _ -> }; assertTrue(muted)
        strip(3_000); assertTrue(said(false)); assertEquals(12, heard)
    }

    /** "Volume 12" while they are off turns them on, and says so when the car didn't take it. */
    @Test fun aLevelAsSaid() {
        tap(); assertTrue(CarButtonsRunner.slideTo(c, 14)); assertEquals(14, heard)
        on = { l, before -> if (before && l == setLevel + "9") throw VhalBridge.NoReplyException() }
        assertFalse(CarButtonsRunner.slideTo(c, 9)); assertEquals(14, heard)
    }

    // ---- until it was heard in a car ----

    /** Everyone but the owner with the switch on: off is the level 0, in every gear, and the car's own mute never goes out. */
    @Test fun onlyTheOwnerMutesTheCar() {
        VhalBridge.ownerBuild = { false }
        for (g in listOf(Gear.D, Gear.P, null)) {
            VhalBridge.gear = { g }; sent.clear()
            tap(); assertEquals(listOf(setLevel + "0"), sets()); assertEquals("Off", strip(3_000))
            sent.clear(); tap(); assertEquals(listOf(setMute + "0", setLevel + "12"), sets()); assertEquals("12", strip(3_000))
        }
        tap(); roll(+1); assertEquals("louder brings it back", 12, heard)
        // whatever sends a level again undoes it, and the strip says so
        tap(); level = 9; assertEquals("9", strip(3_000))
        assertTrue(VhalBridge.writeMute(true) is VhalBridge.Result.Err); assertTrue("the sound may always come back", VhalBridge.writeMute(false).isOk)
    }

    // ---- the level that comes back ----

    @Test fun turnedDownToNothingItComesBackLow() {
        level = 30; tap(); tap(); assertEquals(30, heard)
        // days later: listening at 8, and rolled down
        goesBy(3_000); level = 8
        repeat(8) { roll(-1) }; assertEquals("Off", strip(3_000))
        tap(); assertTrue("$heard", heard in 1..10)
    }

    @Test fun rolledDownWhileOff() {
        level = 30; strip(); tap(); goesBy(3_000)
        repeat(30) { roll(-1) }; assertEquals(0, level); assertTrue(muted)
        roll(+1); assertEquals(1, heard)
        // and the slider, right to its end
        CarButtonsRunner.slideTo(c, 30); tap(); CarButtonsRunner.slideTo(c, 0); goesBy(3_000)
        roll(+1); assertTrue("$heard", heard in 1..10)
    }

    /** Speakers off from 2.5.2 (the level 0, and only that kept): Off after the update, and the old level comes back, also when the level can't be read. */
    @Test fun offFromBeforeTheUpdate() {
        fun updated() {
            level = 0; muted = false
            c.getSharedPreferences("nova", Context.MODE_PRIVATE).edit().putBoolean(AmpMute.PREF_MUTED, true).putInt(AmpMute.PREF_SAVED, 17).remove(AmpMute.PREF_SEEN).apply()
            CarButtonsRunner.startedForTest(c); goesBy(3_000)
        }
        updated(); assertEquals("Off", strip()); tap(); assertEquals(17, heard)
        updated(); assertEquals("Off", strip()); roll(+1); assertEquals(17, heard)
        updated(); level = 9; assertEquals("turned up elsewhere", "9", strip(3_000))
        updated(); levelReads = { "ERR no value" }; tap(); assertEquals(17, heard)
        levelReads = { "OK $level" }
        // the level doesn't go out: still off, and the next tap brings it
        updated(); on = { l, before -> if (before && l == setLevel + "17") throw VhalBridge.NoReplyException() }
        tap(); on = { _, _ -> }; assertEquals("Off", strip()); tap(); assertEquals(17, heard)
    }

    // ---- without the bridge, and more than one at a time ----

    @Test fun theBridgeGoesWhileOff() {
        tap(); assertEquals("Off", strip(3_000))
        val was = VhalBridge.transport
        VhalBridge.transport = VhalBridge.Transport { throw java.net.ConnectException("refused") }
        assertEquals("nobody turned them on", "Off", strip(3_000)); assertEquals("Off", strip(3_000))
        assertFalse(ClimateOverlay.previewAct(StockStripPages.Act.Mute))
        roll(+1); assertEquals("Off", strip(3_000))
        VhalBridge.transport = was; VhalBridge.recheck(); assertEquals("Off", strip(3_000)); tap(); assertEquals(12, heard)
    }

    /** A notch while the slider's last value is on its way goes on from that one. */
    @Test fun aNotchDuringTheSlider() {
        CarButtonsRunner.slideTo(c, 28)
        val going = CountDownLatch(1); val go = CountDownLatch(1)
        on = { l, before -> if (before && l == setLevel + "3") { going.countDown(); go.await(5, TimeUnit.SECONDS) } }
        val drag = Thread { CarButtonsRunner.slideTo(c, 3) }.apply { start() }
        assertTrue(going.await(5, TimeUnit.SECONDS))
        val done = CountDownLatch(1); assertTrue(CarButtonsRunner.volume(+1) { _, _ -> done.countDown() })
        Thread.sleep(50); go.countDown(); assertTrue(done.await(5, TimeUnit.SECONDS)); drag.join()
        assertEquals(4, level)
    }

    /** Quick settings while they are off: at its end, so a drag from there doesn't turn them on at the old level. */
    @Test fun theSliderWhileOff() {
        level = 30; assertTrue(VhalBridge.available()); assertEquals(.75f, QuickControls.volume(c))
        tap(); assertEquals(0f, QuickControls.volume(c)); tap(); assertEquals(.75f, QuickControls.volume(c))
    }

    /** The clock stands still in these tests, but for this. */
    private fun goesBy(ms: Long) {
        val clock = Class.forName("com.android.internal.lang.System_Delegate")
        fun now() = clock.getMethod("nanoTime").invoke(null) as Long
        fun set(t: Long) = clock.getMethod("setNanosTime", Long::class.javaPrimitiveType).invoke(null, t)
        val was = now()
        // it counts from the time set before, on top of one of its own
        set(0); set(0); set(was + ms * 1_000_000 - now())
        assertEquals(ms, (now() - was) / 1_000_000)
    }

    /** Runs what was posted to the main thread, as if [ms] had gone by. */
    private fun pass(ms: Long = 0) {
        val run = Class.forName("android.os.Handler_Delegate").getMethod("executeCallbacks", Long::class.javaPrimitiveType)
        repeat(50) { run.invoke(null, (SystemClock.uptimeMillis() + ms) * 1_000_000 + 999_999) }
    }
}
