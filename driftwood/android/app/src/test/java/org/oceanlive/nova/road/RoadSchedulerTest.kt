package org.oceanlive.nova.road

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.road.RoadScheduler.Tier

class RoadSchedulerTest {
    /** Runs [s] for [ms] on a fake clock (1 ms steps), reading whenever it allows. Returns each property's read times. */
    private fun run(s: RoadScheduler, ms: Long, start: Long = 0L): Map<String, List<Long>> {
        val out = HashMap<String, MutableList<Long>>()
        var t = start
        while (t < start + ms) {
            s.next(t)?.let { out.getOrPut(it.name) { ArrayList() } += t }
            t += 1
        }
        return out
    }

    private fun maxGap(times: List<Long>?): Long =
        times.orEmpty().zipWithNext { a, b -> b - a }.maxOrNull() ?: Long.MAX_VALUE

    private fun meanGap(times: List<Long>?): Double {
        val t = times.orEmpty()
        return if (t.size < 2) Double.MAX_VALUE else (t.last() - t.first()).toDouble() / (t.size - 1)
    }

    private val threeObjects = RoadScheduler.tiers(setOf(1, 2, 3), mapOf(1 to 20f, 2 to 45f, 3 to 8f))

    @Test fun theBudgetIsCappedAndHasAHardMax() {
        assertEquals(12, RoadScheduler().budgetPerSec)
        assertEquals(RoadScheduler.MAX_BUDGET, RoadScheduler(100).budgetPerSec)
        assertEquals(15, RoadScheduler.MAX_BUDGET)
        assertEquals(1, RoadScheduler(0).budgetPerSec)
    }

    @Test fun neverMoreThanTheBudgetInAnySecond() {
        for (budget in listOf(4, 12, 15)) {
            val s = RoadScheduler(budget)
            s.setItems(RoadScheduler.plan(RoadScheduler.tiers((1..8).toSet(), emptyMap()), debug = true))
            val all = run(s, 30_000).values.flatten().sorted()
            for (i in all.indices) {
                val inWindow = all.subList(i, all.size).takeWhile { it < all[i] + 1000 }.size
                assertTrue("budget $budget: $inWindow reads in 1 s", inWindow <= budget)
            }
            // and it uses what the plan asks for (fitted to the default budget), up to the budget
            val expect = minOf(budget.toDouble(), RoadScheduler.DEFAULT_BUDGET * RoadScheduler.FILL)
            assertTrue("budget $budget: ${all.size}", all.size >= expect * 27)
        }
    }

    @Test fun underTheUsualLoadNothingStarvesAndPositionsComeFirst() {
        val s = RoadScheduler()
        s.setItems(RoadScheduler.plan(threeObjects, debug = false))
        val reads = run(s, 60_000)
        // nothing waits longer than about 4 of its periods (after the first round)
        for (item in s.items()) {
            val times = reads[item.prop.name].orEmpty().filter { it > 10_000 }
            assertTrue("${item.prop.name} read ${times.size} times", times.size >= 2)
            assertTrue("${item.prop.name}: ${maxGap(times)} ms > 4 x ${item.periodMs}", maxGap(times) <= 4 * item.periodMs)
        }
        // the object count (when trusted; otherwise the cruise's target in its place) stays near its rate
        val core = if (RoadDecode.A_OBJNR_FILLS_FIRST_SLOTS) RoadProps.Scene.OBJNR else RoadProps.Scene.ACC_PRIMARY_TARGET
        assertTrue(meanGap(reads[core.name]) <= 1_600.0)
        // the nearest object's position (slot 3: FAST) is read far more often than its slow attributes
        val near = RoadProps.slot(3)
        assertEquals(Tier.FAST, threeObjects[3])
        val pos = reads[near.longDist.name].orEmpty().size
        val slow = reads[near.width.name].orEmpty().size
        assertTrue("positions $pos vs width $slow", pos >= 5 * slow)
        assertTrue(meanGap(reads[near.longDist.name]) <= 800.0)
        // and positions beat the lane widths
        assertTrue(pos > reads[RoadProps.Scene.LEFT_LANE_WIDTH.name].orEmpty().size * 3)
    }

    @Test fun inactiveSlotsAreProbedSlowly() {
        val s = RoadScheduler()
        s.setItems(RoadScheduler.plan(threeObjects, debug = false))
        val reads = run(s, 60_000)
        for (n in 4..8) {
            val sl = RoadProps.slot(n)
            assertTrue(reads[sl.longDist.name].orEmpty().size >= 2)           // its distance, every 6 to 21 s under load
            assertNull(reads[sl.latDist.name])                                // nothing else
            assertNull(reads[sl.brakeLight.name])
        }
    }

    @Test fun debugOnlySignalsOnlyWithThePanelOpen() {
        val off = RoadScheduler().apply { setItems(RoadScheduler.plan(threeObjects, debug = false)) }
        val on = RoadScheduler().apply { setItems(RoadScheduler.plan(threeObjects, debug = true)) }
        val debugOnly = listOf(RoadProps.slot(1).height, RoadProps.slot(1).heading, RoadProps.slot(1).classConf,
            RoadProps.Scene.EGO_LANE_TYPE, RoadProps.Scene.EGO_CARPOOL_LANE)
        val r0 = run(off, 30_000)
        val r1 = run(on, 30_000)
        for (p in debugOnly) {
            assertNull(p.name, r0[p.name])
            assertTrue(p.name, r1[p.name].orEmpty().isNotEmpty())
        }
    }

    @Test fun withNoObjectsItReadsLittle() {
        val s = RoadScheduler()
        s.setItems(RoadScheduler.plan(emptyMap(), debug = false))
        val n = run(s, 60_000).values.sumOf { it.size }
        val perSec = n / 60.0
        assertTrue("$perSec/s", perSec in 3.0..6.0)
    }

    @Test fun nothingTwiceWithinItsPeriod() {
        val s = RoadScheduler()
        s.setItems(RoadScheduler.plan(threeObjects, debug = false))
        val reads = run(s, 30_000)
        val period = s.items().associate { it.prop.name to it.periodMs }
        for ((name, times) in reads) for ((a, b) in times.zipWithNext()) assertTrue(name, b - a >= period.getValue(name))
    }

    @Test fun waitTellsWhenTheNextReadCanBe() {
        val s = RoadScheduler(10)
        s.setItems(listOf(RoadScheduler.Item(RoadProps.Scene.OBJNR, 1000, 3)))
        assertEquals(0L, s.waitMs(0))
        assertEquals(RoadProps.Scene.OBJNR, s.next(0))
        assertNull(s.next(50))                       // the budget's spacing
        assertEquals(50L, s.waitMs(50))
        assertNull(s.next(500))                      // not due yet
        assertEquals(500L, s.waitMs(500))
        assertEquals(RoadProps.Scene.OBJNR, s.next(1000))
        s.reset()
        assertEquals(RoadProps.Scene.OBJNR, s.next(1001))
    }

    @Test fun tiersGoByDistance() {
        val t = RoadScheduler.tiers(setOf(1, 2, 3, 4, 5, 6), mapOf(1 to 50f, 2 to 5f, 3 to 30f, 4 to 12f, 5 to 70f))
        assertEquals(Tier.FAST, t[2])
        assertEquals(Tier.NEAR, t[4]); assertEquals(Tier.NEAR, t[3]); assertEquals(Tier.NEAR, t[1])
        assertEquals(Tier.FAR, t[5]); assertEquals(Tier.FAR, t[6])          // unknown distance: last
        assertTrue(RoadScheduler.tiers(emptySet(), emptyMap()).isEmpty())
    }

    @Test fun thePlanOnlyHasRoadViewProperties() {
        val ids = RoadProps.ALL.map { it.id }.toSet()
        val plan = RoadScheduler.plan(RoadScheduler.tiers((1..8).toSet(), emptyMap()), debug = true)
        assertTrue(plan.all { it.prop.id in ids })
        assertEquals(plan.size, plan.map { it.prop.name }.toSet().size)        // each once
        assertFalse(plan.isEmpty())
    }

    @Test fun thePlanFitsTheBudgetSoEveryPositionKeepsItsPeriod() {
        for (n in 1..8) for (debug in listOf(false, true)) {
            val tiers = RoadScheduler.tiers((1..n).toSet(), (1..n).associateWith { it * 9f })
            val plan = RoadScheduler.plan(tiers, debug)
            assertTrue("$n objects: ${RoadScheduler.demand(plan)}/s",
                RoadScheduler.demand(plan) <= RoadScheduler.DEFAULT_BUDGET * RoadScheduler.FILL + 0.05)
            // the object count (when trusted) and the cruise's target are never slowed, and positions are slowed last
            if (RoadDecode.A_OBJNR_FILLS_FIRST_SLOTS) assertEquals(RoadScheduler.OBJNR_MS, plan.first { it.prop == RoadProps.Scene.OBJNR }.periodMs)
            assertEquals(RoadScheduler.ACC_TARGET_MS, plan.first { it.prop == RoadProps.Scene.ACC_PRIMARY_TARGET }.periodMs)
            val pos = RoadScheduler.positionPeriods(plan)
            assertEquals((1..n).toSet(), pos.keys)
            val s = RoadScheduler()
            s.setItems(plan)
            val reads = run(s, 60_000)
            for (slot in 1..n) {
                val times = reads[RoadProps.slot(slot).longDist.name].orEmpty().filter { it > 10_000 }
                // read close to its (fitted) period: well inside the poller's freshness window (3 periods)
                assertTrue("$n objects, slot $slot: ${maxGap(times)} vs ${pos[slot]}",
                    maxGap(times) <= pos.getValue(slot) * 2)
            }
        }
        // under the usual load the nearest object keeps its fast rate
        assertEquals(RoadScheduler.POS_FAST_MS, RoadScheduler.positionPeriods(RoadScheduler.plan(threeObjects, false))[3])
    }

    @Test fun aSignAboutToFlipIsReadWithThePosition() {
        val s3 = RoadProps.slot(3)
        val plan = RoadScheduler.plan(threeObjects, false, hotSigns = setOf(s3.longSign))
        val sign = plan.first { it.prop == s3.longSign }
        val pos = plan.first { it.prop == s3.longDist }
        assertEquals(pos.periodMs, sign.periodMs)
        assertEquals(RoadScheduler.Kind.POS, sign.kind)
        assertEquals(RoadScheduler.Kind.SIGN, plan.first { it.prop == s3.latSign }.kind)
    }

    @Test fun forgetReadsAPropertyAgainAtOnce() {
        val s = RoadScheduler(10)
        val a = RoadProps.Scene.OBJNR
        val b = RoadProps.Scene.ACC_GAP
        s.setItems(listOf(RoadScheduler.Item(a, 1000, 3), RoadScheduler.Item(b, 60_000, 0)))
        s.next(0); s.next(100)
        assertNull(s.next(200))
        s.forget(listOf(b))
        assertEquals(b, s.next(200))
    }

    @Test fun theCruisesTargetIsReadAboutOnceASecondWithObjectsAndRarelyWithout() {
        val sc = RoadProps.Scene
        val with = RoadScheduler().apply { setItems(RoadScheduler.plan(threeObjects, debug = false)) }
        val r = run(with, 60_000)
        assertTrue(meanGap(r[sc.ACC_PRIMARY_TARGET.name]) <= 1_600.0)
        assertTrue(meanGap(r[sc.ACC_STATE.name]) <= 8_500.0)               // slowed first under load (it is for the hint)
        assertTrue(r[sc.ACC_SECOND_TARGET.name].orEmpty().size >= 2)
        val without = RoadScheduler().apply { setItems(RoadScheduler.plan(emptyMap(), debug = false)) }
        val r0 = run(without, 60_000)
        assertTrue(meanGap(r0[sc.ACC_PRIMARY_TARGET.name]) >= 5_000.0)
        assertTrue(meanGap(r0[sc.ACC_STATE.name]) <= 3_000.0)             // the status line's hint needs it
        // all three are in every plan, inside the budget
        for (plan in listOf(RoadScheduler.plan(threeObjects, false), RoadScheduler.plan(RoadScheduler.tiers((1..8).toSet(), emptyMap()), true))) {
            val props = plan.map { it.prop }
            assertTrue(sc.ACC_PRIMARY_TARGET in props && sc.ACC_SECOND_TARGET in props && sc.ACC_STATE in props)
            assertTrue(RoadScheduler.demand(plan) <= RoadScheduler.DEFAULT_BUDGET * RoadScheduler.FILL + 1e-6)
        }
    }
}
