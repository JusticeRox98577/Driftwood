package org.oceanlive.nova.road

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.VhalBridge
import org.oceanlive.nova.icc.VhalProps

class RoadSnapshotTest {
    @After fun tearDown() = VhalBridge.resetForTest()

    @Test fun everySignalIsReadAndNothingElse() {
        val all = RoadSnapshot.CORE + RoadSnapshot.EXTRAS
        assertEquals(all.size, all.toSet().size)                       // nothing twice
        assertEquals(RoadProps.ALL.toSet(), all.toSet())               // every Road view signal, no other
        assertTrue(all.all { VhalProps.adasViewById[it.id] == it })     // only the ADAS_VIEW exception's exact entries
        assertEquals(64, RoadSnapshot.CORE.size)
    }

    @Test fun eachSlotsCoreFieldsComeOnOneConnection() {
        assertEquals(2, RoadSnapshot.CORE_BATCHES.size)
        for (b in RoadSnapshot.CORE_BATCHES) {
            assertTrue(b.size <= VhalBridge.ADAS_MAX_BATCH)
            assertNotNull(VhalBridge.adasViewBatchCommands(b))
        }
        for (s in RoadProps.SLOTS) {
            val holding = RoadSnapshot.CORE_BATCHES.count { b -> RoadSnapshot.core(s).any { it in b } }
            assertEquals("slot ${s.n} split over connections", 1, holding)
            assertTrue(RoadSnapshot.CORE_BATCHES.any { it.containsAll(RoadSnapshot.core(s)) })
        }
        for (b in RoadSnapshot.EXTRAS_BATCHES) assertNotNull(VhalBridge.adasViewBatchCommands(b))
    }

    @Test fun cadenceAndBudget() {
        assertEquals(250L, RoadSnapshot.SNAPSHOT_MS)
        assertEquals(10.0, RoadSnapshot.CONNECTIONS_PER_SEC, 1e-9)   // the old poller's share was 12
        assertEquals(1_000L, RoadSnapshot.EXTRAS_PERIOD_MS)
        assertEquals(250L, RoadSnapshot.PERIODS.getValue(RoadProps.slot(5).latSign.name))
        assertEquals(1_000L, RoadSnapshot.PERIODS.getValue(RoadProps.Scene.LANE_CURVATURE.name))
        // the extras come round in turn
        val seen = HashSet<VhalProps.Prop>()
        for (t in 0L until 4L) {
            val b = RoadSnapshot.batches(t)
            assertTrue(b.take(2) == RoadSnapshot.CORE_BATCHES)
            assertEquals(if (t % 2 == 0L) 3 else 2, b.size)
            if (b.size == 3) seen += b[2]
        }
        assertEquals(RoadSnapshot.EXTRAS.toSet(), seen)
    }

    /** What a drive needs: the slots with something in them whole, one field of each other one, the slow round now and then. */
    @Test fun thePlanReadsWhatIsThere() {
        fun taken(vararg n: Int) = BooleanArray(8) { it + 1 in n }
        for (t in 0L until 8L) for (who in listOf(taken(), taken(1), taken(2, 5, 7), taken(1, 2, 3, 4, 5, 6, 7, 8))) {
            val plan = RoadSnapshot.plan(t, who)
            val all = plan.flatten()
            assertEquals("nothing twice", all.size, all.toSet().size)
            for (b in plan) assertNotNull(VhalBridge.adasViewBatchCommands(b))
            for (s in RoadProps.SLOTS) {
                if (who[s.n - 1]) assertEquals("slot ${s.n} on one connection", 1, plan.count { b -> RoadSnapshot.core(s).any { it in b } })
                else assertEquals(listOf(if (t % 2 == 0L) s.longDist else s.length), all.filter { RoadProps.slotOf[it.name] == s.n })
            }
            assertEquals("the lanes once a second", t % 4 == 0L, RoadProps.Scene.LEFT_LANE_TYPE in all)
            assertEquals("the brake lights once a second", t % 4 == 2L && who.any { it }, all.any { it.name.endsWith("BRKLGHT") })
            // up to three objects: one connection, two when a slow round is due
            val n = who.count { it }
            if (n <= 3) assertTrue("$n at $t: ${plan.size}", plan.size <= if (t % 2 == 0L && n == 3) 2 else 1)
        }
        assertEquals(listOf(RoadSnapshot.core(RoadProps.slot(3)) + RoadSnapshot.core(RoadProps.slot(8))), RoadSnapshot.whole(listOf(3, 8)))
        assertTrue(RoadSnapshot.whole(emptyList()).isEmpty())
    }

    // ---- the bridge's batched read: GET lines only, ADAS_VIEW entries only ----

    @Test fun theBatchRefusesAnythingElseAndSendsNothing() {
        val ok = RoadSnapshot.CORE_BATCHES[0]
        assertNull(VhalBridge.adasViewBatchCommands(emptyList()))
        assertNull(VhalBridge.adasViewBatchCommands(RoadSnapshot.CORE))                 // 64 lines: too many
        assertNull(VhalBridge.adasViewBatchCommands(ok + VhalProps.byName.getValue("FISKER_POWER_MODE")))
        assertNull(VhalBridge.adasViewBatchCommands(listOf(ok[0].copy(id = ok[0].id + 1))))  // a made-up id
        val sent = ArrayList<String>()
        var clock = 1_000_000L
        VhalBridge.resetForTest()
        VhalBridge.now = { clock }
        VhalBridge.sleep = { clock += it }
        VhalBridge.transport = VhalBridge.Transport { line -> sent += line; "OK 0" }
        val refused = VhalBridge.readAdasViewBatch(listOf(VhalProps.byName.getValue("FISKER_POWER_MODE")))
        assertTrue(refused.all { it is VhalBridge.Result.Err })
        assertTrue(sent.none { !it.startsWith("GETI ${VhalProps.byName.getValue("FISKER_POWER_MODE").id}") }) // only the probe
    }

    @Test fun theBatchIsOneConnectionOfGetLines() {
        val connections = ArrayList<List<String>>()
        var clock = 1_000_000L
        VhalBridge.resetForTest()
        VhalBridge.now = { clock }
        VhalBridge.sleep = { clock += it }
        VhalBridge.transport = object : VhalBridge.Transport {
            override fun exchange(line: String): String = "OK 1"            // the availability probe
            override fun exchangeAll(lines: List<String>): List<String?> {
                connections += lines
                return lines.map { if (it.startsWith("GETF")) "OK 26.000000" else "OK 0" }
            }
        }
        val b = RoadSnapshot.CORE_BATCHES[1]
        val r = VhalBridge.readAdasViewBatch(b)
        assertEquals(1, connections.size)
        assertEquals(b.size, connections[0].size)
        for ((i, line) in connections[0].withIndex()) {
            val p = b[i]
            assertEquals("${if (p.t == "F") "GETF" else "GETI"} ${p.id}", line)
        }
        assertEquals(VhalBridge.Result.Ok("26.000000"), r[b.indexOf(RoadProps.slot(5).longDist)])
        assertEquals(VhalBridge.Result.Ok("0"), r[b.indexOf(RoadProps.slot(5).id)])
    }
}
