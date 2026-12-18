package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oceanlive.nova.icc.AmpVolume.Plan
import org.oceanlive.nova.icc.VhalBridge.Result
import org.oceanlive.nova.icc.VhalBridge.WriteRules
import org.oceanlive.nova.link.Gear
import java.net.ConnectException

/** The amplifier volume (icc/AmpVolume.kt, VhalBridge.writeVolume) and the bridge's quick recovery after it was down. */
class AmpVolumeTest {
    private val sent = mutableListOf<String>()
    private val logs = mutableListOf<String>()
    private var clock = 1_000_000L
    private var reply: (String) -> String? = { "OK" }
    private var up = true

    @Before fun setUp() {
        VhalBridge.resetForTest()
        VhalBridge.now = { clock }
        VhalBridge.sleep = { clock += it }
        VhalBridge.log = { logs += it }
        VhalBridge.transport = VhalBridge.Transport { line ->
            if (!up) throw ConnectException("refused")
            sent += line; reply(line)
        }
    }

    @After fun tearDown() = VhalBridge.resetForTest()

    private val sets get() = sent.filter { it.startsWith("SET") }
    private val setId = 557843777

    // ---- the properties ----

    @Test fun confirmedProperties() {
        assertEquals(setId, VhalProps.byName.getValue(AmpVolume.SET).id)
        assertEquals(557842824, VhalProps.byName.getValue(AmpVolume.STATUS).id)
        assertEquals("I", VhalProps.byName.getValue(AmpVolume.SET).t)
        assertTrue(VhalProps.byName.getValue(AmpVolume.STATUS).global)
        assertTrue(WriteRules.writable(VhalProps.byName.getValue(AmpVolume.SET)))
        assertEquals(0..40, AmpVolume.RANGE); assertEquals(40, AmpVolume.MAX)
    }

    // ---- the rules ----

    @Test fun volumeRuleIsAnyGearZeroToForty() {
        for (v in 0..40) assertNull("$v", WriteRules.checkVolume(v, demo = false))
        for (v in listOf(-1, 41, 49, 100, 65535)) assertNotNull("$v", WriteRules.checkVolume(v, demo = false))
        assertNotNull(WriteRules.checkVolume(10, demo = true))
        assertEquals("SETI $setId 11", WriteRules.volumeCommand(11))
    }

    @Test fun everyWritePathKeepsTheRange() {
        val p = VhalProps.byName.getValue(AmpVolume.SET)
        assertEquals("40", WriteRules.value(p, "40")); assertEquals("0", WriteRules.value(p, "0"))
        assertNull(WriteRules.value(p, "41")); assertNull(WriteRules.value(p, "-1")); assertNull(WriteRules.value(p, "1000"))
        assertNull(WriteRules.checkProp(p, "12", Gear.P))
        assertTrue(WriteRules.checkProp(p, "41", Gear.P)!!.contains("0 to 40"))
        // other head-unit commands keep their 0..65535
        assertEquals("1000", WriteRules.value(VhalProps.byName.getValue("FISKER_BUS1_ICC_DRVRSEATHEATGREQ"), "1000"))
    }

    @Test fun writeVolumeSendsOneSetiInAnyGear() {
        for (g in listOf(Gear.D, Gear.R, null)) {
            VhalBridge.gear = { g }
            assertTrue(VhalBridge.writeVolume(11).isOk)
        }
        assertEquals(List(3) { "SETI $setId 11" }, sets)
        assertTrue(logs.any { it.startsWith("volume=11") })
    }

    @Test fun writeVolumeRefusals() {
        assertTrue(VhalBridge.writeVolume(41) is Result.Err)
        assertTrue(VhalBridge.writeVolume(-1) is Result.Err)
        VhalBridge.demo = { true }
        assertTrue(VhalBridge.writeVolume(10) is Result.Err)
        VhalBridge.demo = { false }
        VhalBridge.onMainThread = { true }
        assertEquals(Result.Err("not on the main thread"), VhalBridge.writeVolume(10))
        assertTrue(sent.isEmpty())
        VhalBridge.onMainThread = { false }
        up = false
        assertEquals(Result.Err(VhalBridge.NOT_AVAILABLE), VhalBridge.writeVolume(10))
        assertTrue(sets.isEmpty())
    }

    // ---- one press ----

    @Test fun stepsOneFromTheReading() {
        assertEquals(Plan.Send(11), AmpVolume.plan(10, null, null, +1))
        assertEquals(Plan.Send(9), AmpVolume.plan(10, null, null, -1))
        assertEquals(Plan.Send(11), AmpVolume.plan(10, null, null, +5))      // never more than one step
        assertEquals(Plan.NotRead, AmpVolume.plan(null, null, null, +1))
    }

    @Test fun pendingValueMakesRepeatsSmooth() {
        assertEquals(Plan.Send(13), AmpVolume.plan(10, 12, 300, +1))         // the value just sent, not the lagging reading
        assertEquals(Plan.Send(13), AmpVolume.plan(null, 12, CarButtons.PENDING_MS, +1))
        assertEquals(Plan.Send(11), AmpVolume.plan(10, 12, CarButtons.PENDING_MS + 1, +1))   // old: the reading
        assertEquals(Plan.NotRead, AmpVolume.plan(null, 12, 5_000, +1))
    }

    @Test fun clampedToZeroToForty() {
        assertEquals(Plan.AtEnd(40), AmpVolume.plan(40, null, null, +1))
        assertEquals(Plan.AtEnd(0), AmpVolume.plan(0, null, null, -1))
        assertEquals(Plan.Send(39), AmpVolume.plan(40, null, null, -1))
        assertEquals(Plan.Send(1), AmpVolume.plan(0, null, null, +1))
        assertEquals(Plan.AtEnd(10), AmpVolume.plan(10, null, null, 0))
        // a level outside the range is never jumped into range
        assertEquals(Plan.OutOfRange(49), AmpVolume.plan(49, null, null, -1))
        assertEquals(Plan.OutOfRange(49), AmpVolume.plan(49, null, null, +1))
        // every plan sends at most one away from its base, and only in range
        for (base in 0..40) for (d in listOf(-1, 1)) {
            val p = AmpVolume.plan(base, null, null, d)
            if (p is Plan.Send) { assertEquals(1, Math.abs(p.value - base)); assertTrue(p.value in 0..40) }
        }
    }

    @Test fun notes() {
        assertEquals("Volume 11", AmpVolume.note(Plan.Send(11)))
        assertEquals("Volume 40 (the loudest)", AmpVolume.note(Plan.AtEnd(40)))
        assertEquals("Volume 0 (the quietest)", AmpVolume.note(Plan.AtEnd(0)))
        assertEquals("Volume not read: nothing sent", AmpVolume.note(Plan.NotRead))
        assertTrue(AmpVolume.note(Plan.OutOfRange(49)).contains("nothing sent"))
    }

    @Test fun readings() {
        assertEquals(10, AmpVolume.reading("10")); assertEquals(10, AmpVolume.reading(" 10.0 "))
        assertNull(AmpVolume.reading(null)); assertNull(AmpVolume.reading("ERR x")); assertNull(AmpVolume.reading("10.5"))
        assertNull(AmpVolume.reading("-3"))
        assertEquals(49, AmpVolume.reading("49"))
    }

    @Test fun androidVolumeOnlyWithoutTheBridge() {
        assertTrue(AmpVolume.fallback(bridgeUp = false))
        assertFalse(AmpVolume.fallback(bridgeUp = true))
    }

    // ---- the bridge comes back quickly ----

    @Test fun downIsBelievedOnlyBriefly() {
        var asks = 0; var answer = false
        val p = VhalBridge.Probe(30_000, { clock }, 2_000) { asks++; answer }
        assertFalse(p.available()); assertFalse(p.available()); assertEquals(1, asks)
        answer = true
        clock += 1_999; assertFalse(p.available()); assertEquals(1, asks)
        clock += 1; assertTrue(p.available()); assertEquals(2, asks)
        clock += 29_999; assertTrue(p.available()); assertEquals(2, asks)       // "up" still believed 30 s
    }

    @Test fun anAnswerTurnsDownToUpAtOnce() {
        var asks = 0
        val p = VhalBridge.Probe(30_000, { clock }, 2_000) { asks++; true }
        p.down(); assertEquals(false, p.cached())
        p.up(); assertEquals(true, p.cached()); assertTrue(p.available()); assertEquals(0, asks)
        // an "up" keeps its time: the bridge is still asked every 30 s
        clock += 20_000; p.up(); clock += 10_000; p.available(); assertEquals(1, asks)
    }

    @Test fun bridgeBackWithinTwoSecondsNotThirty() {
        up = false
        assertEquals(Result.Err(VhalBridge.NOT_AVAILABLE), VhalBridge.read(AmpVolume.STATUS))
        up = true
        clock += VhalBridge.PROBE_DOWN_TTL_MS
        reply = { "OK 10" }
        assertEquals(Result.Ok("10"), VhalBridge.read(AmpVolume.STATUS))
        assertTrue(VhalBridge.PROBE_DOWN_TTL_MS <= 2_000)
    }

    @Test fun aFailedBatchIsRetriedWithinTwoSeconds() {
        val batch = VhalBridge.prepareBatch(CarButtons.PROPS)!!
        val replies = arrayOfNulls<String>(batch.size); val out = IntArray(batch.size)
        VhalBridge.transport = object : VhalBridge.Transport {
            override fun exchange(line: String): String? { if (!up) throw ConnectException("x"); sent += line; return "OK 1" }
            override fun exchangeInto(batch: VhalBridge.Batch, replies: Array<String?>) {
                if (!up) throw ConnectException("x")
                for (i in replies.indices) replies[i] = "OK 0"
            }
        }
        assertEquals(batch.size, VhalBridge.readBatchInto(batch, replies, out))
        up = false
        assertEquals(VhalBridge.BATCH_NOT_READ, VhalBridge.readBatchInto(batch, replies, out))   // the bridge drops
        up = true
        assertEquals(VhalBridge.BATCH_NOT_READ, VhalBridge.readBatchInto(batch, replies, out))   // "down" still cached
        clock += VhalBridge.PROBE_DOWN_TTL_MS
        assertEquals(batch.size, VhalBridge.readBatchInto(batch, replies, out))                  // back, ~2 s, not 30
    }
}
