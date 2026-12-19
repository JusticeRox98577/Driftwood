package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oceanlive.nova.icc.AmbientLight.Obs
import org.oceanlive.nova.icc.AmbientLight.Reading
import org.oceanlive.nova.icc.AmbientLight.Settings
import org.oceanlive.nova.icc.AmbientLight.State
import org.oceanlive.nova.icc.AmbientLight.Why
import org.oceanlive.nova.icc.VhalBridge.Result
import org.oceanlive.nova.icc.VhalBridge.WriteRules
import org.oceanlive.nova.link.Gear
import java.net.ConnectException

/** The cabin's ambient lighting (icc/AmbientLight.kt, VhalBridge.writeAmbient). */
class AmbientLightTest {
    private val sent = mutableListOf<String>()
    private var clock = 1_000_000L
    private var up = true
    private var briReply = "OK"

    @Before fun setUp() {
        VhalBridge.resetForTest()
        VhalBridge.now = { clock }
        VhalBridge.sleep = { clock += it }
        VhalBridge.transport = VhalBridge.Transport { line ->
            if (!up) throw ConnectException("refused")
            sent += line
            if (line.startsWith("SETI $briId")) briReply else "OK"
        }
    }

    @After fun tearDown() = VhalBridge.resetForTest()

    private val briId = 557843819
    private val openId = 557843822
    private val on = Settings()

    // ---- the properties and the rules ----

    @Test fun confirmedProperties() {
        val bri = VhalProps.byName.getValue(WriteRules.AMBIENT_BRI_SET)
        val open = VhalProps.byName.getValue(WriteRules.AMBIENT_OPEN_CMD)
        assertEquals(briId, bri.id); assertEquals(openId, open.id)
        for (p in listOf(bri, open)) { assertEquals("I", p.t); assertTrue(p.global); assertTrue(WriteRules.writable(p)) }
    }

    @Test fun consoleReadbackIsReadable() {
        val sts = VhalProps.byName.getValue(WriteRules.AMBIENT_STATUS)
        val bri = VhalProps.byName.getValue(WriteRules.AMBIENT_BRI_STATUS)
        assertEquals(557842827, sts.id); assertEquals(557842835, bri.id)
        assertEquals("GETI 557842827", VhalBridge.readCommand(sts, 0))
        assertEquals("GETI 557842835", VhalBridge.readCommand(bri, 0))
        assertFalse(WriteRules.writable(sts)); assertFalse(WriteRules.writable(bri))   // the console's, never written
    }

    @Test fun ruleIsAnyGearExactlyZeroTo15() {
        for (v in 0..15) assertNull("$v", WriteRules.checkAmbient(v, demo = false))
        for (v in listOf(-1, 16, 31, 50, 100, 255, 65535)) assertNotNull("$v", WriteRules.checkAmbient(v, demo = false))
        assertNotNull(WriteRules.checkAmbient(4, demo = true))
        assertEquals(listOf("SETI $briId 4", "SETI $openId 1"), WriteRules.ambientCommands(4))
    }

    @Test fun genericPathBoundedTo15AndOpenOnlyOne() {
        val bri = VhalProps.byName.getValue(WriteRules.AMBIENT_BRI_SET)
        val open = VhalProps.byName.getValue(WriteRules.AMBIENT_OPEN_CMD)
        assertEquals("15", WriteRules.value(bri, "15"))
        assertNull(WriteRules.value(bri, "16")); assertNull(WriteRules.value(bri, "100"))
        assertEquals("1", WriteRules.value(open, "1"))
        assertNull(WriteRules.value(open, "0")); assertNull(WriteRules.value(open, "2"))
        assertNull(WriteRules.checkProp(open, "1", Gear.P))
        assertNotNull(WriteRules.checkProp(open, "0", Gear.P))
        assertNotNull(WriteRules.checkProp(bri, "31", Gear.P))
    }

    @Test fun fourBitBrightnessAsTheCarApplies() {
        for (v in 0..15) assertEquals(v, AmbientLight.carBrightness(v))
        assertEquals(15, AmbientLight.carBrightness(31))
        assertEquals(2, AmbientLight.carBrightness(50))
        assertEquals(4, AmbientLight.carBrightness(100))
        assertEquals(AmbientLight.RANGE, 0..15)
        assertEquals(15, AmbientLight.sanitize(Settings(brightness = 100)).brightness)
        assertEquals(0, AmbientLight.sanitize(Settings(brightness = -3)).brightness)
    }

    @Test fun writeSendsBrightnessThenOpenInAnyGear() {
        VhalBridge.gear = { Gear.D }
        assertTrue(VhalBridge.writeAmbient(4) is Result.Ok)
        assertEquals(listOf("SETI $briId 4", "SETI $openId 1"), sent.filter { it.startsWith("SET") })
    }

    @Test fun openNotSentWhenBrightnessFails() {
        briReply = "ERR boom"
        assertTrue(VhalBridge.writeAmbient(4) is Result.Err)
        assertEquals(listOf("SETI $briId 4"), sent.filter { it.startsWith("SET") })
    }

    @Test fun writeRefusedOutOfRangeInDemoOnMainThreadAndWithoutBridge() {
        assertTrue(VhalBridge.writeAmbient(16) is Result.Err)
        VhalBridge.demo = { true }
        assertTrue(VhalBridge.writeAmbient(4) is Result.Err)
        VhalBridge.demo = { false }
        VhalBridge.onMainThread = { true }
        assertTrue(VhalBridge.writeAmbient(4) is Result.Err)
        VhalBridge.onMainThread = { false }
        assertTrue(sent.none { it.startsWith("SET") })
        up = false
        assertTrue(VhalBridge.writeAmbient(4) is Result.Err)
        assertTrue(sent.none { it.startsWith("SET") })
    }

    // ---- settings and the console's reading ----

    @Test fun defaultsAreOnAtFour() {
        assertTrue(Settings().on); assertEquals(4, Settings().brightness)
    }

    @Test fun describeAndConfirm() {
        assertEquals("The car's ambient lighting: not read yet", AmbientLight.describe(null))
        assertEquals("The car reports: on, brightness 4", AmbientLight.describe(Reading(1, 4)))
        assertEquals("The car reports: off", AmbientLight.describe(Reading(0, 4)))
        assertTrue(AmbientLight.confirms(Reading(1, 4), 4))
        assertFalse(AmbientLight.confirms(Reading(1, 5), 4))
        assertFalse(AmbientLight.confirms(Reading(0, 4), 4))
        assertFalse(AmbientLight.confirms(Reading(null, null), 4))
        assertFalse(AmbientLight.confirms(null, 4))
    }

    // ---- when to send ----

    private fun obs(t: Long, bridge: Boolean = true, s: Settings = on, demo: Boolean = false) = Obs(t, bridge, s, demo)

    /** Runs looks every TICK_MS from [from] to [to] (exclusive); [car] is what the console reports after a send. */
    private fun run(s0: State, from: Long, to: Long, bridge: (Long) -> Boolean = { true }, settings: (Long) -> Settings = { on },
                    writesOk: Boolean = true, car: (Long, Int) -> Reading? = { _, b -> Reading(1, b) }): Pair<State, List<Pair<Long, Why>>> {
        var s = s0; val out = mutableListOf<Pair<Long, Why>>()
        var t = from
        while (t < to) {
            val step = AmbientLight.decide(s, obs(t, bridge(t), settings(t)))
            s = step.state
            step.send?.let { b -> out += t to step.why!!; s = AmbientLight.sent(s, b, t, writesOk, if (writesOk) car(t, b) else null) }
            t += AmbientLight.TICK_MS
        }
        return s to out
    }

    @Test fun confirmedOnceAtStartThenOnlyKeepAliveEveryFiveMinutes() {
        val (s, sends) = run(State(), 0, 16 * 60_000L)
        assertEquals(0L to Why.START, sends.first())
        assertTrue(sends.zipWithNext { a, b -> b.first - a.first }.all { it == AmbientLight.KEEP_ALIVE_MS })
        assertTrue(sends.drop(1).all { it.second == Why.KEEP_ALIVE })
        assertEquals(4, sends.size)   // 0, 5, 10, 15 min
        assertEquals(0, s.misses)
    }

    @Test fun unconfirmedRetriesAfter30sBoundedThenKeepAlivePace() {
        val (s, sends) = run(State(), 0, 12 * 60_000L, car = { _, _ -> Reading(0, 0) })
        assertEquals(listOf(0L to Why.START, 30_000L to Why.RETRY, 60_000L to Why.RETRY, 90_000L to Why.RETRY),
            sends.take(4))
        // after FAST_TRIES unconfirmed in a row: one try per keep-alive
        assertEquals(listOf(90_000L + 300_000L, 90_000L + 600_000L), sends.drop(4).map { it.first })
        assertTrue(sends.drop(4).all { it.second == Why.KEEP_ALIVE })
        assertTrue(s.misses > AmbientLight.FAST_TRIES)
    }

    @Test fun wrongBrightnessReadBackIsNotConfirmed() {
        val (_, sends) = run(State(), 0, 45_000L, car = { _, _ -> Reading(1, 7) })
        assertEquals(listOf(0L to Why.START, 30_000L to Why.RETRY), sends)
    }

    @Test fun confirmedOnRetryStopsRetrying() {
        val (s, sends) = run(State(), 0, 4 * 60_000L, car = { t, b -> if (t >= 30_000L) Reading(1, b) else Reading(0, 0) })
        assertEquals(listOf(0L to Why.START, 30_000L to Why.RETRY), sends)
        assertEquals(30_000L, s.confirmedAt); assertEquals(0, s.misses)
    }

    @Test fun failedWritesAlsoRetryAfterAWait() {
        val (_, sends) = run(State(), 0, 65_000L, writesOk = false)
        assertEquals(listOf(0L to Why.START, 30_000L to Why.RETRY, 60_000L to Why.RETRY), sends)
    }

    @Test fun nothingWhileBridgeDownThenSendsWhenItAnswers() {
        val (_, sends) = run(State(), 0, 120_000L, bridge = { it >= 60_000L })
        assertEquals(listOf(60_000L to Why.BRIDGE_BACK), sends)
        val (_, again) = run(State(), 0, 200_000L, bridge = { it < 30_000L || it >= 100_000L })
        assertEquals(listOf(0L to Why.START, 100_000L to Why.BRIDGE_BACK), again)
    }

    @Test fun offSendsNothingEver() {
        val (_, sends) = run(State(), 0, 20 * 60_000L, settings = { on.copy(on = false) })
        assertTrue(sends.isEmpty())
        assertNull(AmbientLight.decide(State(), obs(0, s = Settings(on = false, brightness = 0))).send)
    }

    @Test fun neverInDemo() {
        val first = AmbientLight.decide(State(), obs(0, demo = true))
        assertNull(first.send)
        assertNull(AmbientLight.decide(first.state, obs(10_000, demo = true)).send)
    }

    @Test fun brightnessChangeSendsAtOnceAndResetsRetries() {
        val (_, sends) = run(State(), 0, 60_000L, settings = { if (it >= 30_000L) on.copy(brightness = 9) else on })
        assertEquals(listOf(0L to Why.START, 30_000L to Why.CHANGED), sends)
        var s = State(target = 4, failedAt = 0, misses = 9, bridgeUp = true, lastLook = 0)
        val step = AmbientLight.decide(s, obs(10_000, s = on.copy(brightness = 9)))
        assertEquals(9, step.send); assertEquals(Why.CHANGED, step.why); assertEquals(0, step.state.misses)
        s = AmbientLight.sent(step.state, 9, 10_000, true, Reading(0, 0))
        for (t in listOf(20_000L, 30_000L)) s = AmbientLight.decide(s, obs(t, s = on.copy(brightness = 9))).also { assertNull(it.send) }.state
        assertEquals(Why.RETRY, AmbientLight.decide(s, obs(40_000, s = on.copy(brightness = 9))).why)
    }

    @Test fun turningBackOnSendsAtOnce() {
        val (_, sends) = run(State(), 0, 60_000L, settings = { on.copy(on = it !in 10_000L until 40_000L) })
        assertEquals(listOf(0L, 40_000L), sends.map { it.first })
    }

    @Test fun longGapMeansTheCarSleptAndSendsAgain() {
        var s = AmbientLight.sent(AmbientLight.decide(State(), obs(0)).state, 4, 0, true, Reading(1, 4))
        s = AmbientLight.decide(s, obs(10_000)).also { assertNull(it.send) }.state
        val wake = AmbientLight.decide(s, obs(10_000 + 2 * 3_600_000L))
        assertEquals(4, wake.send); assertEquals(Why.WAKE, wake.why)
    }
}
