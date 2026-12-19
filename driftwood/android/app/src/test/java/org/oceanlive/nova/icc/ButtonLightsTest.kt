package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oceanlive.nova.icc.ButtonLights.Obs
import org.oceanlive.nova.icc.ButtonLights.Settings
import org.oceanlive.nova.icc.ButtonLights.State
import org.oceanlive.nova.icc.ButtonLights.Why
import org.oceanlive.nova.icc.VhalBridge.Result
import org.oceanlive.nova.icc.VhalBridge.WriteRules
import org.oceanlive.nova.link.Gear
import java.net.ConnectException

/** The floating buttons' backlight (icc/ButtonLights.kt, VhalBridge.writeBacklight). */
class ButtonLightsTest {
    private val sent = mutableListOf<String>()
    private var clock = 1_000_000L
    private var up = true

    @Before fun setUp() {
        VhalBridge.resetForTest()
        VhalBridge.now = { clock }
        VhalBridge.sleep = { clock += it }
        VhalBridge.transport = VhalBridge.Transport { line ->
            if (!up) throw ConnectException("refused")
            sent += line; "OK"
        }
    }

    @After fun tearDown() = VhalBridge.resetForTest()

    private val id = 557843853
    private val on = Settings()

    // ---- the property and the rule ----

    @Test fun confirmedProperty() {
        val p = VhalProps.byName.getValue(WriteRules.BACKLIGHT_SET)
        assertEquals(id, p.id); assertEquals("I", p.t); assertTrue(p.global)
        assertTrue(WriteRules.writable(p))
    }

    @Test fun ruleIsAnyGearExactlyZeroTo255() {
        for (v in listOf(0, 1, 40, 120, 200, 255)) assertNull("$v", WriteRules.checkBacklight(v, demo = false))
        for (v in listOf(-1, 256, 1000, 65535)) assertNotNull("$v", WriteRules.checkBacklight(v, demo = false))
        assertNotNull(WriteRules.checkBacklight(255, demo = true))
        assertEquals("SETI $id 255", WriteRules.backlightCommand(255))
    }

    @Test fun genericPathAlsoBoundedTo255() {
        val p = VhalProps.byName.getValue(WriteRules.BACKLIGHT_SET)
        assertEquals("255", WriteRules.value(p, "255"))
        assertNull(WriteRules.value(p, "256"))
        assertNull(WriteRules.checkProp(p, "255", Gear.P))
        assertNotNull(WriteRules.checkProp(p, "300", Gear.P))
    }

    @Test fun writeSendsOneSetiInAnyGear() {
        VhalBridge.gear = { Gear.D }
        val r = VhalBridge.writeBacklight(255)
        assertTrue(r is Result.Ok)
        assertEquals(listOf("SETI $id 255"), sent.filter { it.startsWith("SET") })
    }

    @Test fun writeRefusedOutOfRangeInDemoOnMainThreadAndWithoutBridge() {
        assertTrue(VhalBridge.writeBacklight(256) is Result.Err)
        VhalBridge.demo = { true }
        assertTrue(VhalBridge.writeBacklight(255) is Result.Err)
        VhalBridge.demo = { false }
        VhalBridge.onMainThread = { true }
        assertTrue(VhalBridge.writeBacklight(255) is Result.Err)
        VhalBridge.onMainThread = { false }
        assertTrue(sent.none { it.startsWith("SET") })
        up = false
        assertTrue(VhalBridge.writeBacklight(255) is Result.Err)
        assertTrue(sent.none { it.startsWith("SET") })
    }

    // ---- presets and settings ----

    @Test fun defaultsAreOnAtMax() {
        assertTrue(Settings().on); assertEquals(255, Settings().level)
        assertEquals(ButtonLights.Preset.MAX, ButtonLights.presetOf(255))
        assertEquals(listOf(40, 120, 200, 255), ButtonLights.Preset.entries.map { it.level })
        assertEquals("Max", ButtonLights.label(255)); assertEquals("Custom (77)", ButtonLights.label(77))
        assertEquals(255, ButtonLights.sanitize(Settings(level = 999)).level)
        assertEquals(0, ButtonLights.sanitize(Settings(level = -5)).level)
    }

    // ---- when to send ----

    private fun obs(t: Long, bridge: Boolean = true, s: Settings = on, demo: Boolean = false) = Obs(t, bridge, s, demo)

    /** Runs looks every TICK_MS from [from] to [to] (exclusive), sends succeeding; returns the send times and whys. */
    private fun run(s0: State, from: Long, to: Long, bridge: (Long) -> Boolean = { true }, settings: (Long) -> Settings = { on },
                    ok: Boolean = true): Pair<State, List<Pair<Long, Why>>> {
        var s = s0; val out = mutableListOf<Pair<Long, Why>>()
        var t = from
        while (t < to) {
            val step = ButtonLights.decide(s, obs(t, bridge(t), settings(t)))
            s = step.state
            step.send?.let { lvl -> out += t to step.why!!; s = ButtonLights.sent(s, lvl, t, ok) }
            t += ButtonLights.TICK_MS
        }
        return s to out
    }

    @Test fun sendsOnceAtStartThenKeepAliveEveryFiveMinutes() {
        val (_, sends) = run(State(), 0, 16 * 60_000L)
        assertEquals(Why.START, sends.first().second)
        assertEquals(0L, sends.first().first)
        val gaps = sends.zipWithNext { a, b -> b.first - a.first }
        assertTrue(gaps.all { it == ButtonLights.KEEP_ALIVE_MS })
        assertTrue(sends.drop(1).all { it.second == Why.KEEP_ALIVE })
        assertEquals(4, sends.size)   // 0, 5, 10, 15 min
    }

    @Test fun nothingWhileBridgeDownThenSendsWhenItAnswers() {
        val (_, sends) = run(State(), 0, 120_000L, bridge = { it >= 60_000L })
        assertEquals(listOf(60_000L to Why.BRIDGE_BACK), sends)
        // was up, went down, came back
        val (_, again) = run(State(), 0, 200_000L, bridge = { it < 30_000L || it >= 100_000L })
        assertEquals(listOf(0L to Why.START, 100_000L to Why.BRIDGE_BACK), again)
    }

    @Test fun offSendsNothingNeverZero() {
        val (_, sends) = run(State(), 0, 20 * 60_000L, settings = { on.copy(on = false) })
        assertTrue(sends.isEmpty())
        val step = ButtonLights.decide(State(), obs(0, s = Settings(on = false, level = 0)))
        assertNull(step.send)
    }

    @Test fun neverInDemo() {
        assertNull(ButtonLights.decide(State(), obs(0, demo = true)).send)
        val after = ButtonLights.decide(State(), obs(0, demo = true)).state
        assertNull(ButtonLights.decide(after, obs(10_000, demo = true)).send)
    }

    @Test fun levelChangeSendsAtOnce() {
        val (_, sends) = run(State(), 0, 60_000L, settings = { if (it >= 30_000L) on.copy(level = 120) else on })
        assertEquals(listOf(0L to Why.START, 30_000L to Why.CHANGED), sends)
    }

    @Test fun turningBackOnSendsAtOnce() {
        val (_, sends) = run(State(), 0, 60_000L, settings = { on.copy(on = it !in 10_000L until 40_000L) })
        assertEquals(listOf(0L, 40_000L), sends.map { it.first })
    }

    @Test fun longGapMeansTheCarSleptAndSendsAgain() {
        var s = ButtonLights.sent(ButtonLights.decide(State(), obs(0)).state, 255, 0, true)
        s = ButtonLights.decide(s, obs(10_000)).also { assertNull(it.send) }.state
        val wake = ButtonLights.decide(s, obs(10_000 + 2 * 3_600_000L))
        assertEquals(255, wake.send); assertEquals(Why.WAKE, wake.why)
    }

    @Test fun failedSendRetriesAfterAWaitNotEveryLook() {
        val (_, sends) = run(State(), 0, 95_000L, ok = false)
        assertEquals(listOf(0L to Why.START, 30_000L to Why.RETRY, 60_000L to Why.RETRY, 90_000L to Why.RETRY), sends)
    }
}
