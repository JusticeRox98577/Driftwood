package org.oceanlive.nova.ui

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oceanlive.nova.car.ChargeSession
import org.oceanlive.nova.car.LiveRecording
import org.oceanlive.nova.icc.ChargeStartStop
import org.oceanlive.nova.icc.LiveCarData
import org.oceanlive.nova.icc.LiveCatalog
import org.oceanlive.nova.ui.BatteryCharging.Kind
import org.oceanlive.nova.ui.ChargeWords.Doing
import java.util.Locale
import java.util.TimeZone

/** Charging in plain words (ui/ChargeWords.kt). */
class ChargeWordsTest {
    private val zone = TimeZone.getDefault()
    private val locale = Locale.getDefault()
    @Before fun here() { TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles")); Locale.setDefault(Locale.US) }
    @After fun back() { TimeZone.setDefault(zone); Locale.setDefault(locale) }

    private fun at(h: Int, m: Int): Long = java.util.GregorianCalendar(2026, 2, 5, h, m).timeInMillis

    /** Every code with every power and cable: what is measured always goes first. */
    @Test fun theMeasuredPowerGoesBeforeTheCode() {
        for (code in listOf(null) + (0..7)) for (mode in listOf(null) + (0..6)) for (cable in listOf(null, 0, 1, 2, 3, 4)) for (lamp in listOf(null, 0, 1)) for (kw in listOf(null, -3.0, 0.0, .6, 7.0, 90.0)) {
            val s = ChargeStartStop.State(kw, cable, code, null, lamp)
            val kind = BatteryCharging.kind(true, s)
            val d = ChargeWords.doing(kind, kw, code, mode)
            val what = "code $code mode $mode cable $cable lamp $lamp kw $kw: $d"
            if (ChargeStartStop.charging(s)) assertEquals(what, Doing.CHARGING, d)
            if (kw != null && kw < 1.0) assertTrue(what, d != Doing.CHARGING)
            if (d == Doing.CHARGING && kw == null) assertTrue(what, code == 2 || code == 3)
            // a cable that isn't in has no error and no finished charge
            if (kind == Kind.NOT_PLUGGED_IN) assertTrue(what, d in setOf(Doing.UNPLUGGED, Doing.POWER_OUT, Doing.OTHER_CAR, Doing.TRUNK_OUTLET))
            if (kind == Kind.NOT_READ) assertNull(what, d)
            if (d == Doing.POWER_OUT || d == Doing.OTHER_CAR || d == Doing.TRUNK_OUTLET) assertTrue(what, kw == null || kw < 0)
        }
    }

    @Test fun whatHappensAtTheCable() {
        fun plugged(kw: Double?, code: Int?, mode: Int? = null) = ChargeWords.doing(Kind.PLUGGED_IN, kw, code, mode)
        assertEquals(Doing.PLUGGED_IN, plugged(-.4, 1)); assertEquals(Doing.PLUGGED_IN, plugged(.2, null)); assertEquals(Doing.PLUGGED_IN, plugged(-.4, 2))
        assertEquals(Doing.FINISHED, plugged(-.4, 4)); assertEquals(Doing.ERROR, plugged(0.0, 5))
        assertEquals("nothing says it doesn't charge", Doing.CABLE_ONLY, plugged(null, null)); assertEquals(Doing.CHARGING, plugged(null, 3))
        assertEquals(Doing.OTHER_CAR, plugged(-6.0, 1, 3)); assertEquals(Doing.PLUGGED_IN, plugged(.4, 1, 3))
        assertEquals(Doing.POWER_OUT, ChargeWords.doing(Kind.NOT_PLUGGED_IN, -2.0, 0, 2)); assertEquals(Doing.TRUNK_OUTLET, ChargeWords.doing(Kind.NOT_PLUGGED_IN, null, 0, 5))
        assertEquals(Doing.UNPLUGGED, ChargeWords.doing(Kind.NOT_PLUGGED_IN, -.5, 5, 0))
        // without the bridge the car's own signal, and nothing when there is none
        for (k in listOf(Kind.NO_BRIDGE, Kind.CHECKING, Kind.NOT_READ)) {
            assertEquals(Doing.CHARGING, ChargeWords.doing(k, null, null, null, 1.0)); assertEquals(Doing.NOT_CHARGING, ChargeWords.doing(k, null, null, null, 0.0))
            assertNull(ChargeWords.doing(k, null, null, null, null))
        }
    }

    @Test fun theTimeItIsDone() {
        val now = at(17, 21)
        assertEquals(at(18, 40), ChargeWords.doneAt(now, 78.0)); assertEquals(at(18, 40), ChargeWords.doneAt(now, 81.0)); assertEquals(at(18, 45), ChargeWords.doneAt(now, 82.0))
        for (m in listOf(null, 0.0, .5, -5.0, 1441.0, 65535.0, Double.NaN)) assertNull("$m", ChargeWords.doneAt(now, m))
        assertEquals("a day", at(17, 20) + 86_400_000L, ChargeWords.doneAt(now, 1440.0))
        // never a time that has passed already
        assertEquals(at(17, 25), ChargeWords.doneAt(now, 1.0)); assertEquals(at(17, 25), ChargeWords.doneAt(at(17, 20), 1.0))
        // over midnight, and what it reads then
        assertEquals(at(0, 0) + 86_400_000L, ChargeWords.doneAt(at(23, 30), 28.0))
        assertEquals("00:00", ChargeWords.clock(ChargeWords.doneAt(at(23, 30), 28.0)!!, true)); assertEquals("12:00 AM", ChargeWords.clock(ChargeWords.doneAt(at(23, 30), 28.0)!!, false))
        assertEquals("18:40", ChargeWords.clock(at(18, 40), true)); assertEquals("6:40 PM", ChargeWords.clock(at(18, 40), false))
        assertEquals("6:40", ChargeWords.clock(at(18, 40), false, short = true)); assertEquals("18:40", ChargeWords.clock(at(18, 40), true, short = true))
    }

    /** A minute more or less from the car doesn't make the time jump to and fro; a real change does. */
    @Test fun theTimeStandsStillWhileItIsHardlyOff() {
        val now = at(17, 21)
        assertEquals(at(18, 40), ChargeWords.doneAt(now, 82.0, shown = at(18, 40))); assertEquals(at(18, 40), ChargeWords.doneAt(now, 76.0, shown = at(18, 40)))
        assertEquals(at(18, 45), ChargeWords.doneAt(now, 84.0, shown = at(18, 40))); assertEquals(at(20, 0), ChargeWords.doneAt(now, 160.0, shown = at(18, 40)))
        assertNull("not known any more", ChargeWords.doneAt(now, null, shown = at(18, 40)))
        assertEquals("what stood there is over", at(17, 25), ChargeWords.doneAt(now, 1.0, shown = at(17, 20)))
    }

    @Test fun theWords() {
        assertEquals("Charging, 80 % at 18:40", ChargeWords.headline(Doing.CHARGING, 80, "18:40")); assertEquals("Charging, done at 18:40", ChargeWords.headline(Doing.CHARGING, null, "18:40"))
        assertEquals("Charging", ChargeWords.headline(Doing.CHARGING, 80, null)); assertEquals("Plugged in, not charging", ChargeWords.headline(Doing.PLUGGED_IN, 80, "18:40"))
        assertEquals("80 % at 18:40", ChargeWords.home(Doing.CHARGING, 80, "18:40")); assertEquals("Done at 18:40", ChargeWords.home(Doing.CHARGING, null, "18:40"))
        assertEquals("Charging error", ChargeWords.home(Doing.ERROR, 80, null)); assertNull(ChargeWords.home(Doing.CHARGING, 80, null)); assertNull(ChargeWords.home(Doing.FINISHED, 80, "18:40")); assertNull(ChargeWords.home(null, 80, "18:40"))
        assertEquals("Till 18:40", ChargeWords.brief(Doing.CHARGING, "18:40")); assertEquals("Error", ChargeWords.brief(Doing.ERROR, null)); assertNull(ChargeWords.brief(Doing.CHARGING, null)); assertNull(ChargeWords.brief(Doing.PLUGGED_IN, "18:40"))
        for (d in Doing.entries) assertFalse(d.name, Regex("(?i)\\b(ac|dc|code|mode|soc|fault|unconfirmed)\\b").containsMatchIn(d.words + d.help.orEmpty()))
        assertTrue(ChargeNow(Doing.ERROR, "", null).matters && ChargeNow(Doing.CHARGING, "", null).matters); assertFalse(ChargeNow(Doing.FINISHED, "", null).matters)
    }

    @Test fun whatItTookAndWhatThatCosts() {
        assertEquals("6.2 kWh so far, cost 0.93", ChargeWords.soFar(6.2, .15)); assertEquals("no price set: no money", "6.2 kWh so far", ChargeWords.soFar(6.2, null))
        assertEquals("6.2 kWh so far, cost 0.00", ChargeWords.soFar(6.2, 0.0))
        assertNull(ChargeWords.soFar(null, .15)); assertNull(ChargeWords.soFar(.04, .15)); assertNull(ChargeWords.soFar(Double.NaN, .15))
        val l = LiveRecording(false, 0, 0.0, 5.6, 7.2, 60.0)
        assertEquals(5.6, ChargeWords.energy(l)!!, 0.0); assertEquals("the charger's own count", 6.2, ChargeWords.energy(l.copy(takenKwh = 6.2))!!, 0.0)
        assertNull(ChargeWords.energy(null)); assertNull("a drive", ChargeWords.energy(l.copy(trip = true)))
        val c = ChargeSession(0, 1, 5.6)
        assertEquals(.84, TripText.cost(c, .15)!!, 1e-9); assertEquals(.93, TripText.cost(c.copy(takenKwh = 6.2), .15)!!, 1e-9)
        assertNull("no power seen: neither slow nor fast", TripText.charger(c)); assertEquals("AC", TripText.charger(c.copy(peakKw = 11.0))); assertEquals("DC", TripText.charger(c.copy(peakKw = 90.0)))
    }

    @Test fun howOftenSlowAndFast() {
        assertEquals("Charged 412 times slow, 87 times fast", ChargeWords.counts(412, 87)); assertEquals("Charged once slow, 0 times fast", ChargeWords.counts(1, 0))
        for ((a, b) in listOf(null to 87, 412 to null, 0 to 0, 65535 to 87, 412 to -1)) assertNull(ChargeWords.counts(a, b))
    }

    @Test fun theStateFromAPagesReadings() {
        fun live(vararg v: Pair<String, String>) = LiveCatalog.resolve(v.associate { (n, raw) -> LiveCatalog.convert(LiveCatalog.byProp.getValue(n), raw).let { n to LiveCarData.Value(raw, it.number, it.text, 0) } })
        assertNull(ChargeWords.stateOf(emptyMap())); assertNull(ChargeWords.stateOf(live(LiveCatalog.SOC_SHOWN to "50")))
        // a fast charger: the cable reads 0 and only the lamp says it is in
        val s = ChargeWords.stateOf(live(LiveCatalog.CHARGE_KW to "90.5", LiveCatalog.CABLE to "0", ChargeStartStop.CONNECT_LAMP to "1", LiveCatalog.CHARGE_STATE to "3"))!!
        assertEquals(ChargeStartStop.State(90.5, 0, 3, null, 1), s); assertEquals(Kind.CHARGING, BatteryCharging.kind(true, s))
    }
}
