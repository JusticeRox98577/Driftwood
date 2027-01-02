package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oceanlive.nova.car.Holiday
import org.oceanlive.nova.car.Tariff
import org.oceanlive.nova.icc.OffPeak.Settings
import org.oceanlive.nova.icc.OffPeak.State
import org.oceanlive.nova.icc.VhalBridge.WriteRules
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.ui.KeptSettings
import java.time.LocalDateTime

/** Charging in the cheap hours: what goes out, where it may, and what the page says about it. */
class OffPeakTest {
    private val sent = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val sets get() = synchronized(sent) { sent.filter { it.startsWith("SET") } }
    private val night = Settings(on = true, start = 23 * 60 + 15, end = 6 * 60)
    private val context = KeptSettings(android.content.ContextWrapper(null))

    @Before fun bridge() {
        VhalBridge.resetForTest(); VhalBridge.gear = { Gear.P }
        VhalBridge.transport = VhalBridge.Transport { l -> sent += l; "OK" }
        OffPeakRunner.forgetForTest()
    }
    @After fun away() { VhalBridge.resetForTest(); OffPeakRunner.forgetForTest() }

    @Test fun theHoursFirstThenTheSwitch() {
        assertTrue(VhalBridge.writeOffPeak(OffPeak.commands(night)).isOk)
        assertEquals(listOf("SETI 557847188 23", "SETI 557847186 15", "SETI 557847187 6", "SETI 557847185 0", "SETI 557844327 1"), sets)
        sent.clear(); assertTrue(VhalBridge.writeOffPeak(OffPeak.commands(night.copy(on = false))).isOk)
        assertEquals("off is always the 2, and nothing else", listOf("SETI 557844327 2"), sets)
    }

    /** Park, never Demo; an hour that isn't one never goes out, on any way there is. */
    @Test fun onlyWhereItMay() {
        val plan = OffPeak.commands(night)
        for (g in listOf(null, Gear.D, Gear.R, Gear.N)) { VhalBridge.gear = { g }; assertFalse("$g", VhalBridge.writeOffPeak(plan).isOk) }
        VhalBridge.gear = { Gear.P }
        VhalBridge.demo = { true }; assertFalse(VhalBridge.writeOffPeak(plan).isOk); VhalBridge.demo = { false }
        assertTrue(sets.isEmpty())
        fun p(n: String) = VhalProps.byName.getValue(n)
        for ((n, good, bad) in listOf(Triple(WriteRules.OFFPEAK_START_HR, 0..23, listOf(-1, 24)), Triple(WriteRules.OFFPEAK_END_HR, 0..23, listOf(24)), Triple(WriteRules.OFFPEAK_START_MIN, 0..59, listOf(60)),
            Triple(WriteRules.OFFPEAK_END_MIN, 0..59, listOf(60, 255)), Triple(WriteRules.OFFPEAK_SET, 1..2, listOf(0, 3)))) {
            for (v in good) assertNull("$n $v", WriteRules.checkProp(p(n), "$v", Gear.P)); for (v in bad) assertNotNull("$n $v", WriteRules.checkProp(p(n), "$v", Gear.P))
            assertNotNull(n, WriteRules.checkProp(p(n), "1", Gear.D))
        }
        // nothing else gets in by this way, and "keep to them" never without all four numbers
        for (bad in listOf(emptyList(), plan.dropLast(1), plan.drop(1), listOf(plan.last()), plan.reversed(), plan + (WriteRules.CHARGE_LIMIT_SET to 80), listOf(WriteRules.CHARGE_START_BTN to 1)))
            assertNotNull("$bad", WriteRules.checkOffPeak(bad, gear = Gear.P))
    }

    @Test fun stepsAndMidnight() {
        var s = Settings(start = 23 * 60 + 45, end = 0)
        assertEquals("the two never meet", 15, OffPeak.start(s, up = true).start); assertEquals(23 * 60 + 30, OffPeak.start(s, up = false).start)
        s = Settings(start = 0, end = 15); assertEquals(23 * 60 + 45, OffPeak.end(s, up = false).end)
        for (start in 0 until 1440 step 15) for (up in listOf(true, false)) OffPeak.start(Settings(start = start, end = 6 * 60), up).let { assertTrue(it.start in 0..1425 && it.start != it.end && it.start % 15 == 0) }
        assertTrue(OffPeak.inside(night, 23 * 60 + 15) && OffPeak.inside(night, 0) && OffPeak.inside(night, 359)); assertFalse(OffPeak.inside(night, 360) || OffPeak.inside(night, 23 * 60 + 14))
        val day = Settings(true, 10 * 60, 14 * 60); assertTrue(OffPeak.inside(day, 600) && OffPeak.inside(day, 839)); assertFalse(OffPeak.inside(day, 840) || OffPeak.inside(day, 0))
        assertEquals(405, OffPeak.lasts(night)); assertEquals(240, OffPeak.lasts(day))
        assertEquals("23:15", OffPeak.clock(1395, true)); assertEquals("11:15 PM", OffPeak.clock(1395, false)); assertEquals("12:00 AM", OffPeak.clock(0, false)); assertEquals("12:30 PM", OffPeak.clock(750, false))
        assertEquals(night, OffPeak.decode(OffPeak.encode(night))); for (bad in listOf(null, "", "true,1", "true,60,60", "true,1440,0", "yes,0,15")) assertNull("$bad", OffPeak.decode(bad))
    }

    private fun daily(on: Boolean, start: Int, end: Int) = OffPeak.Want(on, week = listOf(Settings(true, start, end)))
    private fun car(kw: Double?, cable: Int? = 2, code: Int? = null) = ChargeStartStop.State(kw, cable, code, null)
    /** By the charging power, as no reading says what the car keeps. */
    @Test fun whatTheCarDoes() {
        val s = State(night); val noon = 720
        assertEquals(OffPeak.Does.WAITS, OffPeak.does(s, car(-1.2), noon)); assertEquals("Plugged in. Starts at 23:15", OffPeak.line(s, OffPeak.Does.WAITS, true))
        assertEquals(OffPeak.Does.STARTED_ANYWAY, OffPeak.does(s, car(6.0), noon)); assertEquals("The car started anyway", OffPeak.line(s, OffPeak.Does.STARTED_ANYWAY, true))
        assertNull("in the cheap hours", OffPeak.does(s, car(6.0), 30)); assertNull("started on purpose", OffPeak.does(s.copy(byHand = true), car(6.0), noon))
        assertNull("a fast charger, or no cable", OffPeak.does(s, car(120.0, cable = 0), noon)); assertNull(OffPeak.does(s, car(-.5, cable = 1), noon))
        assertNull("not read", OffPeak.does(s, car(null), noon)); assertNull(OffPeak.does(s, null, noon)); assertNull(OffPeak.does(s, car(6.0, cable = null), noon))
        for (code in listOf(ChargeCodes.FINISHED, ChargeCodes.ERROR)) assertNull("full, or gone wrong: it waits for nothing", OffPeak.does(s, car(-.5, code = code), noon))
        assertEquals(OffPeak.Does.WAITS, OffPeak.does(s, car(-.5, code = 1), noon))
        // in the hours: it should charge by now
        val not = OffPeak.Does.NOT_CHARGING; val start = night.start
        assertEquals(not, OffPeak.does(s, car(-1.2), 30)); assertEquals(not, OffPeak.does(s, car(0.0, code = 1), 359)); assertEquals("Plugged in, but not charging in these hours", OffPeak.line(s, not, true))
        assertNull("it has a moment to begin", OffPeak.does(s, car(-1.2), start + OffPeak.BEGINS_IN - 1)); assertEquals(not, OffPeak.does(s, car(-1.2), start + OffPeak.BEGINS_IN))
        for (c in listOf(car(null), car(-1.2, cable = 1), car(120.0, cable = 0), car(-1.2, code = ChargeCodes.FINISHED), car(-1.2, code = ChargeCodes.ERROR))) assertNull("$c", OffPeak.does(s, c, 30))
        assertNull(OffPeak.does(s.copy(open = true), car(-1.2), 30))
        // off, or it never reached the car: nothing is claimed
        for (x in listOf(State(night.copy(on = false)), s.copy(open = true))) assertNull(OffPeak.does(x, car(-1.2), noon))
        assertEquals("Not sent to the car yet", OffPeak.line(s.copy(open = true), null, true)); assertEquals("Not sent to the car yet", OffPeak.line(State(night.copy(on = false), open = true), null, true))
        assertEquals("23:15 to 06:00, sent to the car", OffPeak.line(s, null, true)); assertEquals("Lets the car wait for your night rate", OffPeak.line(State(), null, true)); assertTrue("Sending" in OffPeak.line(s.copy(busy = true, open = true), null, true))
    }

    /** In every build. */
    @Test fun sentOncePerChange() {
        VhalBridge.ownerBuild = { false }
        // the hours alone, while it is off, are nothing for the car
        OffPeakRunner.set(context, daily(false, 60, 300)); OffPeakRunner.settleForTest(); assertTrue(sets.isEmpty()); assertFalse(OffPeakRunner.flow.value.open)
        OffPeakRunner.set(context, daily(true, 60, 300)); OffPeakRunner.settleForTest()
        assertEquals(5, sets.size); assertFalse(OffPeakRunner.flow.value.open)
        // a few taps on the hours: one send, of the last
        sent.clear(); for (m in listOf(75, 90, 105)) OffPeakRunner.set(context, daily(true, m, 300)); OffPeakRunner.settleForTest()
        assertEquals(listOf("SETI 557847188 1", "SETI 557847186 45"), sets.take(2)); assertEquals(5, sets.size)
        // it doesn't answer: said, kept over a restart, and sent again only when asked
        VhalBridge.transport = VhalBridge.Transport { l -> sent += l; if (l.startsWith("SETI 557844327")) "ERR no" else "OK" }
        var why: String? = null
        OffPeakRunner.set(context, daily(false, 105, 300)) { why = it }; OffPeakRunner.settleForTest()
        assertEquals("no", why); assertTrue(OffPeakRunner.flow.value.open)
        OffPeakRunner.forgetForTest(); OffPeakRunner.load(context); OffPeakRunner.flow.value.let { assertEquals(daily(false, 105, 300), it.want); assertTrue(it.open); assertEquals(Settings(true, 105, 300), it.sent) }
        VhalBridge.transport = VhalBridge.Transport { l -> sent += l; "OK" }; sent.clear()
        OffPeakRunner.again(context); OffPeakRunner.settleForTest(); assertEquals(listOf("SETI 557844327 2"), sets); assertFalse(OffPeakRunner.flow.value.open)
        // the demo car, or not in Park: nothing goes out
        sent.clear(); VhalBridge.demo = { true }; OffPeakRunner.set(context, daily(true, 105, 300)); OffPeakRunner.settleForTest(); assertTrue(sets.isEmpty() && OffPeakRunner.flow.value.open)
        VhalBridge.demo = { false }; VhalBridge.gear = { Gear.D }; OffPeakRunner.again(context) { why = it }; OffPeakRunner.settleForTest(); assertTrue(sets.isEmpty()); assertEquals("In Park only", why)
        OffPeakRunner.started(); OffPeakRunner.observe(car(5.0)); assertTrue(OffPeakRunner.flow.value.byHand); OffPeakRunner.observe(car(0.0, cable = 1)); assertFalse(OffPeakRunner.flow.value.byHand)
    }

    // ---- several windows, the plan's, and the one that applies next
    private val plan = Tariff(listOf(.8, .5, .1), Tariff.hoursOf("aaaaaaaaaaaa|c0b360c600b840a960b1260/c0b840a960b1260", 3)!!.first, holidays = setOf(Holiday.INDEPENDENCE), onMonday = true)
    private val cheapest = OffPeak.Want(true, cheapest = true)
    private fun at(day: Int, h: Int, m: Int = 0) = LocalDateTime.of(2026, 7, day, h, m)          // the 1st is a Wednesday
    private fun due(w: OffPeak.Want, t: LocalDateTime, home: Tariff = plan) = OffPeak.toCar(OffPeak.next(w, home, t), t).let { if (!it.on) "off" else OffPeak.clock(it.start, true) + "-" + OffPeak.clock(it.end, true) }

    @Test fun theWindowThatAppliesNext() {
        assertEquals("00:00-06:00", due(cheapest, at(1, 0))); assertEquals("00:00-06:00", due(cheapest, at(1, 5, 59)))
        assertEquals("its end is no longer in it", "10:00-14:00", due(cheapest, at(1, 6))); assertEquals("10:00-14:00", due(cheapest, at(1, 13, 59)))
        assertEquals("00:00-06:00", due(cheapest, at(1, 14)))
        // Friday the 3rd, then a weekend whose Monday counts as one too (the 4th is a Saturday: not moved), then Monday
        assertEquals("00:00-14:00", due(cheapest, at(3, 14))); assertEquals("00:00-14:00", due(cheapest, at(5, 13))); assertEquals("00:00-06:00", due(cheapest, at(5, 14)))
        assertEquals("a holiday on a Sunday is kept on the Monday", "00:00-14:00", due(cheapest, LocalDateTime.of(2027, 7, 4, 15, 0)))
        // by hand: over midnight, touching, one in another
        val own = OffPeak.Want(true, week = listOf(Settings(true, 1320, 0), Settings(true, 0, 360), Settings(true, 300, 420), Settings(true, 720, 780)), weekend = listOf(Settings(true, 1380, 540)))
        assertEquals("one over midnight", "22:00-07:00", due(own, at(1, 23))); assertEquals("22:00-07:00", due(own, at(2, 3))); assertEquals("12:00-13:00", due(own, at(2, 7)))
        assertEquals("Friday evening's end, as Saturday morning has none of its own", "22:00-00:00", due(own, at(3, 13))); assertEquals("23:00-09:00", due(own, at(4, 1)))
        assertEquals("Sunday's runs into Monday's", "23:00-09:00", due(own, at(6, 8)))
        assertTrue(OffPeak.several(cheapest, plan, at(1, 0))); assertTrue(OffPeak.several(own, plan, at(1, 0))); assertFalse(OffPeak.several(daily(true, 1380, 360), plan, at(1, 0)))
    }

    /** A plan as the list has it, read, saved and read again, to the hours the car gets. */
    private fun listed(line: String): Tariff = Tariff.read(org.json.JSONObject("=0\n$line\n".reader().buffered().use { org.oceanlive.nova.car.RateBook.plans(it, org.oceanlive.nova.car.RateBook.Utility(0, "A utility", 1, null)) }.single().tariff.json().toString()))!!
    private fun due(line: Tariff, y: Int, m: Int, d: Int, h: Int) = due(cheapest, LocalDateTime.of(y, m, d, h, 0), line)

    /** Three cheap windows a day, one over midnight: each in its turn. */
    @Test fun severalCheapWindowsOfAPlan() {
        val t = listed("EV\t20270101\t20270102\tc\t0.5,0.3,0.1\taaaaaaaaaaaa|c0b300c600b720c840b960a1020b1260c1380")
        assertEquals(listOf("23:00-05:00", "10:00-12:00", "14:00-16:00", "23:00-05:00"), listOf(1, 6, 12, 17).map { due(t, 2027, 3, 2, it) })
        OffPeakRunner.clock = { LocalDateTime.of(2027, 3, 2, 6, 0) }; OffPeakRunner.home = { t }; OffPeakRunner.set(context, cheapest); OffPeakRunner.settleForTest()
        assertEquals(listOf("SETI 557847188 10", "SETI 557847186 0", "SETI 557847187 12", "SETI 557847185 0", "SETI 557844327 1"), sets)
    }

    /** Summer and winter have other hours, and in spring every hour costs the same. */
    @Test fun seasonsOfAPlan() {
        val t = listed("EV\t20270101\t20270102\tc\t0.5,0.3,0.1\taaabbccccbaa|b0c60b360;b0;a0c600a840")
        assertEquals("01:00-06:00", due(t, 2027, 1, 12, 20)); assertEquals("10:00-14:00", due(t, 2027, 7, 13, 20))
        assertEquals("the last night of winter", "01:00-06:00", due(t, 2027, 3, 31, 3)); assertEquals("April: nothing to wait for", "off", due(t, 2027, 4, 12, 3))
        assertEquals("the last of September", "10:00-14:00", due(t, 2027, 9, 30, 12)); assertEquals("November", "01:00-06:00", due(t, 2027, 11, 1, 0))
    }

    /** A holiday has the weekend's hours; one on a Sunday also on the Monday after it, where the plan says so. */
    @Test fun holidaysOfAPlan() {
        fun plan(days: String) = listed("EV\t20270101\t20270102\tc\t0.4,0.1\taaaaaaaaaaaa|b0a420b1380/b0a960b1260\t$days")
        // November 25, 2027 is Thanksgiving, a Thursday; July 4 a Sunday
        assertEquals("a Saturday", "21:00-16:00", due(plan(""), 2027, 11, 27, 21))
        assertEquals("a weekday without holidays", "23:00-07:00", due(plan(""), 2027, 11, 25, 8)); assertEquals("until the evening", "23:00-16:00", due(plan("TH"), 2027, 11, 25, 8))
        assertEquals("21:00-07:00", due(plan("TH"), 2027, 11, 25, 17))
        assertEquals("the Monday", "21:00-16:00", due(plan("IN +"), 2027, 7, 5, 8)); assertEquals("21:00-07:00", due(plan("IN"), 2027, 7, 5, 6)); assertEquals("23:00-07:00", due(plan("IN"), 2027, 7, 5, 8))
    }

    /** Where Saturday has the weekday's hours, only Sunday and the holidays have the other ones, a holiday on a Saturday too; "weekends" set by hand keep their Saturday. */
    @Test fun saturdayAsAWeekday() {
        fun plan(days: String) = listed("EV\t20270101\t20270102\tc\t0.4,0.1\taaaaaaaaaaaa|b0a420b1380/b0a960b1260\t$days")
        // March 6, 2027 is a Saturday, December 25 too
        assertEquals("23:00-07:00", due(plan("S"), 2027, 3, 6, 3)); assertEquals("over midnight into Sunday's", "23:00-16:00", due(plan("S"), 2027, 3, 6, 8))
        assertEquals("21:00-07:00", due(plan("S"), 2027, 3, 7, 17)); assertEquals("as before without it", "23:00-16:00", due(plan(""), 2027, 3, 6, 3))
        assertEquals("23:00-16:00", due(plan("CH S"), 2027, 12, 25, 8)); assertEquals("21:00-16:00", due(plan("CH S"), 2027, 12, 25, 17))
        val own = OffPeak.Want(true, week = listOf(Settings(true, 60, 300)), weekend = listOf(Settings(true, 600, 840)))
        assertEquals("10:00-14:00", due(own, LocalDateTime.of(2027, 3, 6, 8, 0), plan("S")))
        assertTrue(plan("CH S").untouched); assertFalse(plan("CH S").copy(workSaturday = false).untouched); assertTrue(plan("CH S").changedIn(plan("CH")))
    }

    /** Every hour the same, or no price: nothing to wait for, and the car doesn't wait either. */
    @Test fun nothingToWaitFor() {
        for (t in listOf(Tariff.simple(), Tariff.simple(.3, .3), Tariff.simple(.3, null))) assertEquals("off", due(cheapest, at(1, 3), t))
        assertEquals("23:00-06:00", due(cheapest, at(1, 3), Tariff.simple(.3, .1)))
        assertFalse(OffPeak.several(cheapest, Tariff.simple(.3, .3), at(1, 3)))
    }

    /** A whole weekend: what the car gets is never empty, has the time now in it, and ends when the window does. */
    @Test fun longerThanADay() {
        val t = Tariff(listOf(.5, .1), Tariff.hoursOf("aaaaaaaaaaaa|b0a420b1380/b0", 2)!!.first)
        assertEquals("Friday: from its start", "23:00-22:45", due(cheapest, at(3, 12), t)); assertEquals("07:15-07:00", due(cheapest, at(4, 12), t)); assertEquals("07:15-07:00", due(cheapest, at(6, 6), t))
        assertEquals("23:00-07:00", due(cheapest, at(6, 7), t))
        for (h in 0..150) { val n = at(1, 0).plusHours(h.toLong()); val s = OffPeak.next(cheapest, t, n)!!; val c = OffPeak.toCar(s, n); assertTrue(c.start != c.end)
            if (n >= s.start && n.hour != 7) assertTrue("$n $c", OffPeak.inside(c, n.hour * 60)) }
    }

    /** What was saved before there was more than one window. */
    @Test fun oldSettings() {
        assertEquals(OffPeak.Want(true, week = listOf(night)), OffPeak.decodeWant(OffPeak.encode(night)))
        for (w in listOf(cheapest, OffPeak.Want(), OffPeak.Want(false, week = listOf(Settings(true, 0, 15), Settings(true, 600, 840)), weekend = listOf(Settings(true, 0, 840))))) assertEquals(w, OffPeak.decodeWant(OffPeak.encode(w)))
        for (bad in listOf(null, "", "2;true;false;;", "3;true;false;0-15;0-15", "2;true;false;15-15;0-15", "2;true;false;0-1440;0-15")) assertNull("$bad", OffPeak.decodeWant(bad))
        fun saved(open: Boolean) { context.getSharedPreferences("nova", 0).edit().clear().putString("offPeak", "true,1395,360").putBoolean("offPeakOpen", open).apply(); OffPeakRunner.forgetForTest(); OffPeakRunner.clock = { at(1, 12) }; OffPeakRunner.home = { plan } }
        for (open in listOf(false, true)) {
            saved(open); repeat(3) { OffPeakRunner.look(context, car(-.5)) }; OffPeakRunner.settleForTest()
            assertTrue("the car has it, or the driver was told that it hasn't", sets.isEmpty()); assertEquals(open, OffPeakRunner.flow.value.open)
        }
    }

    /** By itself: each window once, in Park, never in Demo, never into a charge, and not before one is over. */
    @Test fun theNextOneGoesOutByItself() {
        var t = at(1, 9); OffPeakRunner.clock = { t }; OffPeakRunner.home = { plan }
        fun look(kw: Double? = -.5) { OffPeakRunner.look(context, car(kw)); OffPeakRunner.settleForTest() }
        fun hour() = sets.firstOrNull { it.startsWith("SETI 557847188") }?.substringAfterLast(' ')?.toInt()
        look(); assertTrue("off", sets.isEmpty())
        OffPeakRunner.set(context, cheapest); OffPeakRunner.settleForTest(); assertEquals(10, hour()); assertEquals(5, sets.size)
        sent.clear(); repeat(5) { look() }; t = at(1, 13, 59); look(); assertTrue("it has it", sets.isEmpty())
        t = at(1, 14)
        look(7.0); assertTrue("it still charges", sets.isEmpty()); assertTrue(OffPeakRunner.flow.value.later); assertEquals("Next hours: Thu 00:00 to 06:00, not sent yet", OffPeak.line(OffPeakRunner.flow.value, null, true, t.toLocalDate()))
        look(null); assertTrue("not known", sets.isEmpty())
        VhalBridge.demo = { true }; look(); VhalBridge.demo = { false }
        for (g in listOf(null, Gear.D, Gear.N, Gear.R)) { VhalBridge.gear = { g }; look() }; VhalBridge.gear = { Gear.P }
        assertTrue(sets.isEmpty())
        repeat(5) { look() }; assertEquals("once, all five", 5, sets.size); assertEquals(0, hour()); assertFalse(OffPeakRunner.flow.value.later)
        // it doesn't arrive: the driver is told, and it isn't tried again; the one after it is
        VhalBridge.transport = VhalBridge.Transport { l -> sent += l; "ERR no" }; sent.clear(); t = at(2, 6); look(); val once = sets.size
        assertTrue(once > 0 && OffPeakRunner.flow.value.open); repeat(5) { look() }; assertEquals(once, sets.size)
        VhalBridge.transport = VhalBridge.Transport { l -> sent += l; "OK" }; OffPeakRunner.forgetForTest(); OffPeakRunner.clock = { t }; OffPeakRunner.home = { plan }
        sent.clear(); look(); assertTrue("nor after a restart", sets.isEmpty())
        t = at(2, 14); look(); assertTrue("the car has that one still", OffPeakRunner.flow.value.sent == Settings(true, 0, 360)); assertEquals(5, sets.size); assertFalse(OffPeakRunner.flow.value.open)
        // other hours that change nothing today stay here; switched off, only that goes out
        sent.clear(); OffPeakRunner.set(context, OffPeak.Want(true, week = listOf(Settings(true, 0, 360)), weekend = listOf(Settings(true, 0, 840)))); OffPeakRunner.settleForTest(); assertTrue(sets.isEmpty()); assertFalse(OffPeakRunner.flow.value.open)
        OffPeakRunner.set(context, cheapest.copy(on = false)); OffPeakRunner.settleForTest(); assertEquals(listOf("SETI 557844327 2"), sets)
        assertEquals(Settings(true, 0, 360), OffPeakRunner.kept(context, 0)); assertNull(OffPeakRunner.kept(context, Long.MAX_VALUE))
    }

    @Test fun oneMoreByHand() {
        assertEquals(240, OffPeak.lasts(OffPeak.another(listOf(Settings(true, 1380, 360)))))
        var all = listOf(Settings(true, 1380, 360)); repeat(3) { val n = OffPeak.another(all); for (w in all) for (m in 0 until 1440) assertFalse("$n $w", OffPeak.inside(w, m) && OffPeak.inside(n, m)); all = all + n }
    }
}
