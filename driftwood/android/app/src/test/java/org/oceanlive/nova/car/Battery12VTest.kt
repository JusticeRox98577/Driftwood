package org.oceanlive.nova.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.PowerState
import org.oceanlive.nova.link.Status
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.link.Why
import org.oceanlive.nova.obd.ObdState
import org.oceanlive.nova.obd.ObdStatus
import org.oceanlive.nova.obd.Snapshot
import org.oceanlive.nova.ui.V12_NO_SOURCE
import org.oceanlive.nova.ui.v12Advice
import org.oceanlive.nova.ui.v12Headline
import org.oceanlive.nova.ui.v12Subline

class Battery12VTest {
    private val day = V12Rules.DAY_MS
    private val hour = 3_600_000L
    private val t0 = 1_760_000_000_000L

    private fun V12Tracker.feedAll(start: Long, stepMs: Long, vararg volts: Double): List<V12Step> =
        volts.mapIndexed { i, v -> feed(V12Input(start + i * stepMs, v)) }

    // ── Classifier ──────────────────────────────────────────

    @Test fun healthyWakeGivesRestAndDip() {
        val t = V12Tracker()
        // ICC up before the converter: 12.62 resting, modules power up (dip), recovers, then DC-DC starts.
        val steps = t.feedAll(t0, 1_000, 12.62, 12.58, 11.9, 12.4, 12.55, 14.2, 14.3)
        assertEquals(listOf(V12Kind.Resting, V12Kind.Resting, V12Kind.Dip, V12Kind.Resting, V12Kind.Resting, V12Kind.Charging, V12Kind.Charging),
            steps.map { it.kind })
        val pts = steps.flatMap { it.points }
        assertEquals(listOf(V12Point(t0, 12.62, 11.9, loaded = true)), pts)   // first reading after app start: loaded
        assertFalse(t.windowOpen)
    }

    @Test fun smallWobbleIsNoDip() {
        val t = V12Tracker()
        val pts = t.feedAll(t0, 1_000, 12.5, 12.4, 12.45, 14.0).flatMap { it.points }
        assertEquals(listOf(V12Point(t0, 12.5, null, loaded = true)), pts)
    }

    @Test fun firstReadingDuringDipStillCountsAsDip() {
        val t = V12Tracker()
        val pts = t.feedAll(t0, 1_000, 10.2, 11.8, 12.3, 14.1).flatMap { it.points }
        assertEquals(listOf(V12Point(t0, 12.3, 10.2, loaded = true)), pts)
    }

    @Test fun iccStartingAfterConverterGivesNothing() {
        val t = V12Tracker()
        val steps = t.feedAll(t0, 1_000, 14.1, 14.2, 12.9, 14.0)
        assertTrue(steps.all { it.points.isEmpty() })
        assertEquals(V12Kind.Loaded, steps[2].kind)   // converter blipped off while awake: under load, not graded
    }

    @Test fun windowClosesAfter90Seconds() {
        val t = V12Tracker()
        val a = t.feed(V12Input(t0, 12.6))
        assertEquals(V12Kind.Resting, a.kind)
        val b = t.feed(V12Input(t0 + 60_000, 12.55))
        assertEquals(V12Kind.Resting, b.kind)
        val c = t.feed(V12Input(t0 + 95_000, 12.3))
        assertEquals(V12Kind.Loaded, c.kind)
        assertEquals(listOf(V12Point(t0, 12.6, null, loaded = true)), c.points)
    }

    @Test fun movingIsNeverResting() {
        val t = V12Tracker()
        t.feed(V12Input(t0, 12.6))
        val s = t.feed(V12Input(t0 + 1_000, 12.4, speedKmh = 20.0))
        assertEquals(V12Kind.Loaded, s.kind)
        assertEquals(listOf(V12Point(t0, 12.6, null, loaded = true)), s.points)
    }

    @Test fun surfaceChargeAfterShortStopIsNotTrusted() {
        val t = V12Tracker()
        t.feedAll(t0, 1_000, 14.3, 14.2)                         // drive
        // 30 min stop, wake: 12.9 is surface charge, not resting; the dip still counts.
        val pts = t.feedAll(t0 + 30 * 60_000L, 1_000, 12.9, 12.1, 12.8, 14.2).flatMap { it.points }
        assertEquals(listOf(V12Point(t0 + 30 * 60_000L, null, 12.1)), pts)
        // After an 8 h night it is trusted again.
        val night = t0 + 8 * hour
        val pts2 = t.feedAll(night, 1_000, 12.6, 14.2).flatMap { it.points }
        assertEquals(listOf(V12Point(night, 12.6, null, loaded = true)), pts2)
    }

    @Test fun gapStartsNewWakeAndClosesOpenWindow() {
        val t = V12Tracker()
        t.feed(V12Input(t0, 12.5))                                // ICC switched off mid-window
        val s = t.feed(V12Input(t0 + 12 * hour, 12.45))
        assertEquals(listOf(V12Point(t0, 12.5, null, loaded = true)), s.points)
        assertTrue(t.windowOpen)
        assertEquals(V12Point(t0 + 12 * hour, 12.45, null, loaded = true), t.flush())
    }

    @Test fun asleepReadingsKeepAPointEverySixHoursAfterSurfaceCharge() {
        val t = V12Tracker(lastChargingAt = t0)
        var pts = emptyList<V12Point>()
        var time = t0 + 60_000
        while (time < t0 + 20 * hour) {
            val s = t.feed(V12Input(time, 12.6, asleep = true))
            assertEquals(V12Kind.Resting, s.kind)
            pts = pts + s.points
            time += 5 * 60_000
        }
        // First trusted at 2 h, then every 6 h: 2, 8, 14 h (the 20 h one is beyond the loop).
        assertEquals(3, pts.size)
        assertTrue(pts.first().time >= t0 + 2 * hour)
        // Waking from sleep opens a wake window for the dip.
        t.feed(V12Input(time, 12.6))
        assertTrue(t.windowOpen)
    }

    // ── Grading ────────────────────────────────────────────

    private fun daily(vararg rests: Double, dip: Double? = null): List<V12Point> =
        rests.mapIndexed { i, r -> V12Point(t0 + i * day, r, if (i == rests.lastIndex) dip else null) }

    private fun now(points: List<V12Point>) = points.last().time + hour

    @Test fun gradesByRestingVoltage() {
        fun g(v: Double) = daily(v).let { V12Grade.grade(it, now(it)).health }
        assertEquals(V12Health.Ok, g(12.6))
        assertEquals(V12Health.Ok, g(12.4))
        assertEquals(V12Health.Watch, g(12.3))
        assertEquals(V12Health.Weak, g(12.1))
        assertEquals(V12Health.Critical, g(11.6))
    }

    @Test fun noDataIsUnknown() {
        assertEquals(V12Health.Unknown, V12Grade.grade(emptyList(), t0).health)
        // A gentle dip without a resting reading says nothing either.
        assertEquals(V12Health.Unknown, V12Grade.grade(listOf(V12Point(t0, null, 11.6)), t0 + hour).health)
    }

    @Test fun deepWakeDipIsWeakEvenWithGoodRest() {
        val p = daily(12.6, 12.55, 12.5, dip = 10.2)
        val v = V12Grade.grade(p, now(p))
        assertEquals(V12Health.Weak, v.health)
        assertEquals(10.2, v.worstDip!!, 1e-9)
        assertEquals("Charge or replace the 12 V soon.", V12Grade.advice(v))
    }

    @Test fun oldDipIsForgotten() {
        val p = daily(12.6, dip = 10.2)
        assertEquals(V12Health.Ok, V12Grade.grade(p, p.last().time + 15 * day).health)
    }

    @Test fun healthyNoisyFlatHistoryIsOk() {
        val p = daily(12.62, 12.58, 12.66, 12.6, 12.55, 12.63, 12.59, 12.61, 12.57, 12.64)
        val v = V12Grade.grade(p, now(p))
        assertEquals(V12Health.Ok, v.health)
        assertFalse(v.fallingTrend)
        assertNull(V12Grade.advice(v))
    }

    @Test fun slowDeclineOverDaysIsWatch() {
        // 12.72 down to 12.45 over 12 days, still above 12.4: the trend alone says Watch.
        val p = daily(12.72, 12.70, 12.69, 12.66, 12.64, 12.62, 12.60, 12.58, 12.55, 12.53, 12.50, 12.48, 12.45)
        val v = V12Grade.grade(p, now(p))
        assertTrue(v.fallingTrend)
        assertTrue(v.slopePerDay!! < -0.02)
        assertEquals(V12Health.Watch, v.health)
        assertTrue(V12Grade.advice(v)!!.contains("slowly falling"))
    }

    @Test fun trendNeedsEnoughDays() {
        // Five readings in two days: no trend.
        val p = (0 until 5).map { V12Point(t0 + it * 10 * hour, 12.7 - it * 0.05, null) }
        val v = V12Grade.grade(p, p.last().time)
        assertNull(v.slopePerDay)
        assertEquals(V12Health.Ok, v.health)
    }

    @Test fun oneOddReadingDoesNotDecideButTwoDo() {
        // the median of the latest three: one low reading among good ones doesn't alert
        val p = daily(12.6, 12.6, 12.6) + V12Point(t0 + 3 * day, 11.7, null)
        assertEquals(V12Health.Ok, V12Grade.grade(p, t0 + 3 * day + hour).health)
        assertEquals(11.7, V12Grade.grade(p, t0 + 3 * day + hour).restingV!!, 1e-9)   // the card still shows the latest
        val p2 = p + V12Point(t0 + 4 * day, 11.6, null)
        assertEquals(V12Health.Critical, V12Grade.grade(p2, t0 + 4 * day + hour).health)
    }

    @Test fun loadedPointsUseLowerLimits() {
        // the owner in Park with HV off, Nova restarts: 12.15 V under load is a healthy battery, not "weak"
        fun g(v: Double) = V12Grade.grade(listOf(V12Point(t0, v, null, loaded = true)), t0 + hour).health
        assertEquals(V12Health.Watch, g(12.15))
        assertEquals(V12Health.Ok, g(12.25))
        assertEquals(V12Health.Weak, g(11.8))
        assertEquals(V12Health.Critical, g(11.4))
    }

    @Test fun wakeFromSleepIsOpenCircuitOtherWakesAreLoaded() {
        val t = V12Tracker(lastChargingAt = t0 - 10 * hour)
        t.feed(V12Input(t0, 12.6, asleep = true))
        val pts = t.feedAll(t0 + 5_000, 1_000, 12.55, 12.5, 14.1).flatMap { it.points }
        assertEquals(listOf(V12Point(t0 + 5_000, 12.55, null, loaded = false)), pts)
    }

    @Test fun converterRampDoesNotInflateRestOrMakeADip() {
        // the DC-DC soft-starts 12.4 -> 12.6 -> 12.8 -> 13.4: 12.8 is the ramp, and the rise is no dip
        val t = V12Tracker()
        val pts = t.feedAll(t0, 1_000, 12.4, 12.6, 12.8, 13.4).flatMap { it.points }
        assertEquals(listOf(V12Point(t0, 12.6, null, loaded = true)), pts)
    }

    @Test fun surfaceChargedPointsDontHideGoodRest() {
        val p = daily(12.6) + V12Point(t0 + day, null, 12.2)   // untrusted wake with a mild dip
        val v = V12Grade.grade(p, t0 + day + hour)
        assertEquals(V12Health.Ok, v.health)
        assertEquals(12.6, v.restingV!!, 1e-9)
    }

    // ── Alerts ─────────────────────────────────────────────

    @Test fun alertsWhenItGetsWorseAndRepeatsWhileWeak() {
        assertFalse(V12Alerts.shouldAlert(V12Health.Ok, null, null, t0))
        assertFalse(V12Alerts.shouldAlert(V12Health.Unknown, null, null, t0))
        assertFalse(V12Alerts.shouldAlert(V12Health.Watch, null, null, t0))   // "a bit low": the Home card only, no toast
        assertFalse(V12Alerts.shouldAlert(V12Health.Watch, V12Health.Watch, t0, t0 + 10 * day))
        assertTrue(V12Alerts.shouldAlert(V12Health.Weak, null, null, t0))
        assertTrue(V12Alerts.shouldAlert(V12Health.Weak, V12Health.Watch, t0, t0 + hour))
        assertFalse(V12Alerts.shouldAlert(V12Health.Weak, V12Health.Weak, t0, t0 + day))
        assertTrue(V12Alerts.shouldAlert(V12Health.Weak, V12Health.Weak, t0, t0 + 3 * day))
        assertFalse(V12Alerts.shouldAlert(V12Health.Weak, V12Health.Critical, t0, t0 + day))
        assertTrue(V12Alerts.shouldAlert(V12Health.Critical, V12Health.Weak, t0, t0 + hour))
    }

    @Test fun alertClearsOnlyWithMargin() {
        // back to OK at 12.42 V a day after a Weak alert: keep it (a cold night would alert again); 12.6 V clears it
        assertFalse(V12Store.recovered(V12Verdict(V12Health.Ok, restingV = 12.42), t0, t0 + day))
        assertTrue(V12Store.recovered(V12Verdict(V12Health.Ok, restingV = 12.6), t0, t0 + day))
        assertTrue(V12Store.recovered(V12Verdict(V12Health.Ok, restingV = 12.42), t0, t0 + 3 * day))
        assertFalse(V12Store.recovered(V12Verdict(V12Health.Watch, restingV = 12.3), t0, t0 + 10 * day))
    }

    @Test fun alertText() {
        val a = V12Alerts.alertFor(V12Verdict(V12Health.Critical, restingV = 11.62), t0)
        assertEquals("12 V battery critical (11.6 V resting)", a.title)
        assertTrue(a.text.startsWith("Charge or replace the 12 V now"))
    }

    // ── Store ──────────────────────────────────────────────

    @Test fun storeRoundTripsCompactly() {
        val p = listOf(V12Point(t0, 12.62, null), V12Point(t0 + day, null, 10.85), V12Point(t0 + 2 * day, 12.41, 11.9, loaded = true))
        val s = V12Store.encode(p)
        assertEquals(p, V12Store.decode(s))
        assertTrue(s.length < 100)
        assertEquals(emptyList<V12Point>(), V12Store.decode("not json"))
        assertEquals(emptyList<V12Point>(), V12Store.decode(null))
    }

    @Test fun storeKeepsSixtyDaysAndAtMost300Points() {
        val now = t0 + 100 * day
        var pts = emptyList<V12Point>()
        for (i in 0 until 1000) pts = V12Store.add(pts, V12Point(t0 + i * 2 * hour, 12.6, null), now)
        assertEquals(V12Rules.MAX_POINTS, pts.size)
        assertTrue(pts.all { now - it.time <= V12Rules.KEEP_MS })
        assertEquals(t0 + 999 * 2 * hour, pts.last().time)
        val spark = V12Store.spark(pts, now)
        assertTrue(spark.all { now - it.time <= V12Rules.SPARK_MS })
    }

    // ── Sources ────────────────────────────────────────────

    private fun hub(mV: Int, power: PowerState = PowerState.RUN, linkUp: Boolean = true, speedCenti: Int = 0) =
        NovaState(linkUp = linkUp, status = Status(power, false, Why.NONE, mV, 0), vehicle = Vehicle(Gear.P, speedCenti, true))

    @Test fun obdLiveWinsOverHub() {
        val obd = ObdState(status = ObdStatus.Live, snapshot = Snapshot(aux12v = 12.61), lastUpdate = t0 - 2_000)
        val r = Battery12VGuard.pick(obd, hub(14200), t0, t0)!!
        assertEquals(12.61, r.volts, 1e-9)
        assertEquals("OBD", r.source)
    }

    @Test fun staleSourcesGiveNothing() {
        val staleObd = ObdState(status = ObdStatus.Live, snapshot = Snapshot(aux12v = 12.6), lastUpdate = t0 - 60_000)
        assertNull(Battery12VGuard.pick(staleObd, hub(12600), t0 - 60_000, t0))
        assertNull(Battery12VGuard.pick(ObdState(), NovaState(), t0, t0))
        val r = Battery12VGuard.pick(staleObd, hub(12600), t0 - 1_000, t0)
        assertNotNull(r)
        assertEquals(12.6, r!!.volts, 1e-9)
    }

    @Test fun novaHardwareAsleepIsReadEvenWithoutSignals() {
        val r = Battery12VGuard.pick(ObdState(), hub(12580, PowerState.SLEEP), 0L, t0)!!
        assertTrue(r.asleep)
        assertNull(Battery12VGuard.pick(ObdState(), hub(12580, PowerState.SLEEP, linkUp = false), 0L, t0))
    }

    // ── Card text ──────────────────────────────────────────

    @Test fun aFreshStatusCountsWithoutCarSignals() {
        // the Nova link brings the 12 V with every status, also while no car signal is decoded
        assertEquals(12.6, Battery12VGuard.pick(ObdState(), hub(12600), 0L, t0, hubStateAt = t0 - 1_000)!!.volts, .001)
        assertNull(Battery12VGuard.pick(ObdState(), hub(12600), 0L, t0, hubStateAt = t0 - 60_000))
    }

    @Test fun pointsFromTheFutureDontStayTheNewest() {
        val good = (1..5).map { V12Point(t0 - it * day, rest = 12.6, dip = null) }
        val ahead = V12Point(t0 + 400 * day, rest = 11.0, dip = null)
        assertEquals(good.sortedBy { it.time }, V12Store.prune(good + ahead, t0))
        assertEquals(V12Grade.grade(good, t0), V12Grade.grade(good + ahead, t0))
        // a clock behind just after the start doesn't wipe the whole history
        assertEquals(5, V12Store.prune(good, t0 - 90 * day).size)
    }

    @Test fun aChargeInTheFutureSaysNothing() {
        fun points(lastCharge: Long?) = V12Tracker(lastCharge).feedAll(t0, 1_000, 12.62, 12.61, 12.1, 12.5, 13.9).flatMap { it.points }
        assertTrue(points(null).isNotEmpty())
        assertEquals(points(null), points(t0 + 400 * day))
        assertEquals("a charge just before is a different matter", null, points(t0 - 60_000).firstOrNull()?.rest)
    }

    @Test fun headlineAndSubline() {
        val ok = V12UiState(V12Verdict(V12Health.Ok, restingV = 12.52, restingAt = t0), lastVolts = 14.2, lastKind = V12Kind.Charging, lastAt = t0 + hour)
        assertEquals("12 V battery OK · 12.5 V resting", v12Headline(ok))
        assertEquals("Resting reading 2 h ago · now 14.2 V charging", v12Subline(ok, t0 + 2 * hour))
        val none = V12UiState(lastVolts = 14.21, lastKind = V12Kind.Charging, lastAt = t0)
        assertEquals("12 V battery · 14.2 V charging", v12Headline(none))
        assertEquals("12 V battery: no reading yet", v12Headline(V12UiState()))
        assertEquals(V12_NO_SOURCE, v12Advice(V12UiState()))
        assertNull(v12Advice(ok))
    }

    @Test fun summaryCardsFallBackToTheHubReadingUntilTheGuardHasOne() {
        // no guard sample yet: the hub's live 12 V (the header chip's) instead of "no reading yet"
        assertEquals("12 V battery · 12.7 V now", v12Headline(V12UiState(), 12700))
        assertEquals("12 V battery: no reading yet", v12Headline(V12UiState(), null))
        assertEquals("12 V battery: no reading yet", v12Headline(V12UiState(), 0))
        // once the guard has a reading, its own words win
        val none = V12UiState(lastVolts = 14.21, lastKind = V12Kind.Charging, lastAt = t0)
        assertEquals("12 V battery · 14.2 V charging", v12Headline(none, 12700))
    }
}
