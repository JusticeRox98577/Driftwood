package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.CarButtons.Action
import org.oceanlive.nova.icc.CarButtons.Button
import org.oceanlive.nova.icc.CarButtons.DOWN
import org.oceanlive.nova.icc.CarButtons.Kind
import org.oceanlive.nova.icc.CarButtons.NONE
import org.oceanlive.nova.icc.CarButtons.Rocker
import org.oceanlive.nova.icc.CarButtons.UNREAD
import org.oceanlive.nova.icc.CarButtons.UP
import java.net.ConnectException

/** The car's buttons: the properties, decoding, edges, repeat, debounce, the owner's choices, and the batched read. */
class CarButtonsTest {
    @After fun tearDown() = VhalBridge.resetForTest()

    // ---- the properties ----

    @Test fun everyButtonIsAnExactReadableGlobalIntProp() {
        assertEquals(13, CarButtons.BUTTONS.size)
        for (b in CarButtons.BUTTONS) {
            val p = VhalProps.byName.getValue(b.prop)
            assertEquals(b.prop, b.id, p.id)
            assertEquals("I", p.t); assertTrue(p.global)
            assertTrue(VhalBridge.readable(p))
            assertFalse(b.prop, VhalBridge.WriteRules.writable(p))      // a button reading is never something we set
        }
        assertEquals(CarButtons.BUTTONS.map { it.id }, CarButtons.PROPS.map { it.id })
        assertTrue(CarButtons.PROPS.size <= VhalBridge.MAX_BATCH)
        // the ids measured on the car
        assertEquals(557843070, Button.DRIVER_TEMP.id); assertEquals(557843072, Button.PASSENGER_TEMP.id)
        assertEquals(557843073, Button.FAN.id); assertEquals(557843076, Button.VOLUME.id); assertEquals(557843077, Button.HOME.id)
        assertEquals(listOf(557842800, 557842801, 557842802, 557842803),
            listOf(Button.RIGHT_UP, Button.RIGHT_DOWN, Button.RIGHT_LEFT, Button.RIGHT_RIGHT).map { it.id })
        assertEquals(listOf(557842793, 557842794, 557842795, 557842796),
            listOf(Button.LEFT_UP, Button.LEFT_DOWN, Button.LEFT_LEFT, Button.LEFT_RIGHT).map { it.id })
    }

    // ---- decoding ----

    @Test fun rockersDecodeOneUpTwoDownAndFlip() {
        assertEquals(NONE, CarButtons.decode(Kind.ROCKER, 0, false))
        assertEquals(UP, CarButtons.decode(Kind.ROCKER, 1, false))
        assertEquals(DOWN, CarButtons.decode(Kind.ROCKER, 2, false))
        assertEquals(DOWN, CarButtons.decode(Kind.ROCKER, 1, true))
        assertEquals(UP, CarButtons.decode(Kind.ROCKER, 2, true))
        assertEquals(NONE, CarButtons.decode(Kind.ROCKER, 3, false))      // an unknown code never acts
        assertEquals(UNREAD, CarButtons.decode(Kind.ROCKER, UNREAD, false))
        assertEquals(UP, CarButtons.decode(Kind.PUSH, 1, false))
        assertEquals(UP, CarButtons.decode(Kind.PUSH, 2, true))           // a push button can't be flipped
        assertEquals(NONE, CarButtons.decode(Kind.PUSH, 0, false))
    }

    @Test fun rawValues() {
        assertEquals(1, CarButtons.rawValue("1")); assertEquals(2, CarButtons.rawValue(" 2.0 "))
        assertEquals(0, CarButtons.rawValue("0"))
        assertEquals(UNREAD, CarButtons.rawValue(null)); assertEquals(UNREAD, CarButtons.rawValue("x"))
        assertEquals(UNREAD, CarButtons.rawValue("1.5")); assertEquals(UNREAD, CarButtons.rawValue("NaN"))
    }

    // ---- mapping ----

    @Test fun defaultsAreWhatTheButtonsSay() {
        val d = CarButtons.DEFAULTS
        assertEquals(Action.DRIVER_WARMER, d.action(Button.DRIVER_TEMP, UP))
        assertEquals(Action.DRIVER_COOLER, d.action(Button.DRIVER_TEMP, DOWN))
        assertEquals(Action.PASSENGER_WARMER, d.action(Button.PASSENGER_TEMP, UP))
        assertEquals(Action.FAN_DOWN, d.action(Button.FAN, DOWN))
        assertEquals(Action.VOLUME_UP, d.action(Button.VOLUME, UP))
        assertEquals(Action.HOME, d.action(Button.HOME, UP))
        assertEquals(Action.ROTATE_SCREEN, d.long(Button.HOME))            // Home held: turn the screen
        // both pads do nothing by default: the right pad's top is cruise control, its innermost the drive mode
        for (pad in listOf("RIGHT", "LEFT")) for (dir in listOf("UP", "DOWN", "LEFT", "RIGHT")) {
            assertEquals(Action.NOTHING, d.action(Button.valueOf("${pad}_$dir"), UP))
            assertNull(d.long(Button.valueOf("${pad}_$dir")))
        }
        assertEquals(Action.NOTHING, d.action(Button.HOME, NONE))
        // what repeats: temperature, fan, volume; never tracks or home
        assertTrue(Action.DRIVER_WARMER.repeats && Action.FAN_UP.repeats && Action.VOLUME_DOWN.repeats)
        assertFalse(Action.NEXT_TRACK.repeats || Action.HOME.repeats || Action.PLAY_PAUSE.repeats)
        assertTrue(Action.NOTHING in CarButtons.PUSH_CHOICES && Rocker.NOTHING in CarButtons.ROCKER_CHOICES)
    }

    @Test fun flippedRockerSwapsItsHalves() {
        val c = CarButtons.DEFAULTS.copy(flipped = setOf(Button.DRIVER_TEMP))
        val fired = mutableListOf<Action>()
        val e = CarButtons.Engine()
        val raw = IntArray(13)
        e.tick(raw, 0, c) { _, _, a, _ -> fired += a }
        raw[Button.DRIVER_TEMP.ordinal] = 1
        e.tick(raw, 100, c) { _, _, a, _ -> fired += a }
        assertEquals(listOf(Action.DRIVER_COOLER), fired)
    }

    // ---- the engine ----

    private class Rec : CarButtons.Sink {
        val fired = mutableListOf<Triple<Button, Action, Boolean>>()
        override fun fire(b: Button, dir: Int, action: Action, repeat: Boolean) { fired += Triple(b, action, repeat) }
    }

    private fun raw(vararg set: Pair<Button, Int>) = IntArray(13).also { a -> for ((b, v) in set) a[b.ordinal] = v }

    /** The pads do nothing by default: these tests give them actions. */
    private val pads = CarButtons.DEFAULTS.copy(pushes = CarButtons.DEFAULTS.pushes + (Button.RIGHT_RIGHT to Action.NEXT_TRACK) +
        (Button.RIGHT_UP to Action.VOLUME_UP) + (Button.RIGHT_LEFT to Action.PREVIOUS_TRACK))

    @Test fun firesOnceOnAPressNotWhileHeldOrOnRelease() {
        val e = CarButtons.Engine(); val r = Rec(); val c = pads
        e.tick(raw(), 0, c, r)
        e.tick(raw(Button.RIGHT_RIGHT to 1), 80, c, r)
        e.tick(raw(Button.RIGHT_RIGHT to 1), 160, c, r)
        e.tick(raw(Button.RIGHT_RIGHT to 1), 2000, c, r)                  // held long: tracks don't repeat
        e.tick(raw(), 2080, c, r)
        assertEquals(listOf(Triple(Button.RIGHT_RIGHT, Action.NEXT_TRACK, false)), r.fired)
    }

    @Test fun heldRockerRepeatsAfterHalfASecondEvery300ms() {
        val e = CarButtons.Engine(); val r = Rec(); val c = CarButtons.DEFAULTS
        e.tick(raw(), 0, c, r)
        var t = 80L
        while (t <= 1500) { e.tick(raw(Button.DRIVER_TEMP to 1), t, c, r); t += 80 }
        // press at 80, repeats from 580 then every 300 ms: ~580, ~880, ~1200, ~1520 (ticks are 80 ms apart)
        assertEquals(Triple(Button.DRIVER_TEMP, Action.DRIVER_WARMER, false), r.fired.first())
        val repeats = r.fired.drop(1)
        assertTrue(repeats.all { it.third && it.second == Action.DRIVER_WARMER })
        assertEquals(3, repeats.size)
        e.tick(raw(), 1600, c, r)
        val n = r.fired.size
        e.tick(raw(), 2000, c, r)
        assertEquals(n, r.fired.size)                                     // released: nothing more
    }

    @Test fun aStuckButtonStopsRepeating() {
        val e = CarButtons.Engine(); val r = Rec(); val c = CarButtons.DEFAULTS
        e.tick(raw(), 0, c, r)
        var t = 80L
        while (t <= 30_000) { e.tick(raw(Button.FAN to 1), t, c, r); t += 80 }
        val maxRepeats = ((CarButtons.MAX_HOLD_MS - CarButtons.REPEAT_DELAY_MS) / CarButtons.REPEAT_EVERY_MS + 2).toInt()
        assertTrue("${r.fired.size}", r.fired.size <= maxRepeats + 1)
    }

    @Test fun theFirstReadingOnlyPrimes() {
        val e = CarButtons.Engine(); val r = Rec(); val c = CarButtons.DEFAULTS
        e.tick(raw(Button.HOME to 1), 0, c, r)                            // already held when Driftwood started
        e.tick(raw(Button.HOME to 1), 80, c, r)
        assertTrue(r.fired.isEmpty())
        e.tick(raw(), 160, c, r); e.tick(raw(Button.HOME to 1), 400, c, r)
        assertTrue(r.fired.isEmpty())                                     // Home has a hold action: decided on release
        e.tick(raw(), 480, c, r)
        assertEquals(listOf(Triple(Button.HOME, Action.HOME, false)), r.fired)
    }

    @Test fun aButtonTheFirstPollCouldntReadIsPrimedLater() {
        val e = CarButtons.Engine(); val r = Rec(); val c = CarButtons.DEFAULTS
        e.tick(raw(Button.FAN to UNREAD), 0, c, r)                        // Driftwood just started: no answer for the fan yet
        var t = 80L
        while (t <= 10_000) { e.tick(raw(Button.FAN to 1), t, c, r); t += 80 }
        assertTrue("where it was, not a press", r.fired.isEmpty())
        e.tick(raw(), 10_080, c, r); e.tick(raw(Button.FAN to 1), 10_400, c, r)
        assertEquals(listOf(Triple(Button.FAN, Action.FAN_UP, false)), r.fired)
        e.reset()
        e.tick(raw(Button.FAN to 1), 20_000, c, r); e.tick(raw(Button.FAN to 1), 21_000, c, r)
        assertEquals("after a reset the same", 1, r.fired.size)
    }

    @Test fun aFailedReadIsNeitherReleaseNorPress() {
        val e = CarButtons.Engine(); val r = Rec(); val c = pads
        e.tick(raw(), 0, c, r)
        e.tick(raw(Button.RIGHT_UP to 1), 80, c, r)
        e.tick(raw(Button.RIGHT_UP to UNREAD), 160, c, r)
        e.tick(raw(Button.RIGHT_UP to 1), 240, c, r)
        assertEquals(1, r.fired.count { !it.third })
    }

    @Test fun bouncesAreIgnored() {
        val e = CarButtons.Engine(); val r = Rec(); val c = pads
        e.tick(raw(), 0, c, r)
        e.tick(raw(Button.RIGHT_LEFT to 1), 80, c, r)
        e.tick(raw(), 120, c, r)
        e.tick(raw(Button.RIGHT_LEFT to 1), 160, c, r)                    // 80 ms later: a bounce
        assertEquals(1, r.fired.size)
        e.tick(raw(), 240, c, r)
        e.tick(raw(Button.RIGHT_LEFT to 1), 400, c, r)                    // a real second press
        assertEquals(2, r.fired.size)
    }

    @Test fun aRockerFlippedStraightOverFiresTheOtherHalf() {
        val e = CarButtons.Engine(); val r = Rec(); val c = CarButtons.DEFAULTS
        e.tick(raw(), 0, c, r)
        e.tick(raw(Button.PASSENGER_TEMP to 1), 80, c, r)
        e.tick(raw(Button.PASSENGER_TEMP to 2), 160, c, r)
        assertEquals(listOf(Action.PASSENGER_WARMER, Action.PASSENGER_COOLER), r.fired.map { it.second })
    }

    @Test fun padsDoNothingByDefault() {
        val e = CarButtons.Engine(); val r = Rec(); val c = CarButtons.DEFAULTS
        e.tick(raw(), 0, c, r)
        for (b in listOf(Button.RIGHT_UP, Button.RIGHT_DOWN, Button.RIGHT_LEFT, Button.RIGHT_RIGHT, Button.LEFT_UP)) {
            e.tick(raw(b to 1), 80, c, r); e.tick(raw(b to 1), 1500, c, r); e.tick(raw(), 1600, c, r)
        }
        assertTrue(r.fired.isEmpty())
    }

    @Test fun homeShortPressFiresHomeOnRelease() {
        val e = CarButtons.Engine(); val r = Rec(); val c = CarButtons.DEFAULTS
        e.tick(raw(), 0, c, r)
        e.tick(raw(Button.HOME to 1), 100, c, r)
        e.tick(raw(Button.HOME to 1), 500, c, r)
        assertTrue(r.fired.isEmpty())                                     // still pending: could become a hold
        e.tick(raw(), 700, c, r)
        assertEquals(listOf(Triple(Button.HOME, Action.HOME, false)), r.fired)
    }

    @Test fun homeHeldRotatesTheScreenAndNothingOnRelease() {
        val e = CarButtons.Engine(); val r = Rec(); val c = CarButtons.DEFAULTS
        e.tick(raw(), 0, c, r)
        e.tick(raw(Button.HOME to 1), 100, c, r)
        e.tick(raw(Button.HOME to 1), 100 + CarButtons.LONG_PRESS_MS - 1, c, r)
        assertTrue(r.fired.isEmpty())
        e.tick(raw(Button.HOME to 1), 100 + CarButtons.LONG_PRESS_MS, c, r)
        assertEquals(listOf(Triple(Button.HOME, Action.ROTATE_SCREEN, false)), r.fired)
        e.tick(raw(Button.HOME to 1), 3000, c, r)                         // held on: once only
        e.tick(raw(), 3100, c, r)                                         // the release does nothing
        assertEquals(1, r.fired.size)
    }

    @Test fun aBounceAfterAHomePressIsIgnored() {
        val e = CarButtons.Engine(); val r = Rec(); val c = CarButtons.DEFAULTS
        e.tick(raw(), 0, c, r)
        e.tick(raw(Button.HOME to 1), 100, c, r)
        e.tick(raw(), 150, c, r)                                          // short press: Home
        e.tick(raw(Button.HOME to 1), 180, c, r)                          // a bounce within the debounce time
        e.tick(raw(Button.HOME to 1), 180 + CarButtons.LONG_PRESS_MS + 100, c, r)   // even held: no rotate
        e.tick(raw(), 1500, c, r)
        assertEquals(listOf(Triple(Button.HOME, Action.HOME, false)), r.fired)
    }

    @Test fun nothingFiresNothing() {
        val c = CarButtons.DEFAULTS.copy(pushes = CarButtons.DEFAULTS.pushes + (Button.HOME to Action.NOTHING),
            rockers = CarButtons.DEFAULTS.rockers + (Button.FAN to Rocker.NOTHING),
            longs = CarButtons.DEFAULTS.longs + (Button.HOME to Action.NOTHING))
        val e = CarButtons.Engine(); val r = Rec()
        e.tick(raw(), 0, c, r)
        e.tick(raw(Button.HOME to 1, Button.FAN to 2), 80, c, r)
        e.tick(raw(Button.HOME to 1, Button.FAN to 2), 1500, c, r)
        assertTrue(r.fired.isEmpty())
        assertEquals(DOWN, e.held(Button.FAN.ordinal))                     // still shown as held in Settings
    }

    @Test fun backoffEndsEarlyOnlyWhenTheBridgeCameUp() {
        // bridge down at the start of the wait, someone else got an answer: stop waiting
        assertTrue(CarButtons.backoffEndsEarly(wasUp = false, upNow = true))
        // still down / unknown: keep waiting
        assertFalse(CarButtons.backoffEndsEarly(wasUp = false, upNow = false))
        assertFalse(CarButtons.backoffEndsEarly(wasUp = false, upNow = null))
        // bridge already up (it replied, but every button read ERR): the full back-off runs, no 100 ms busy loop
        assertFalse(CarButtons.backoffEndsEarly(wasUp = true, upNow = true))
        assertFalse(CarButtons.backoffEndsEarly(wasUp = true, upNow = false))
        assertFalse(CarButtons.backoffEndsEarly(wasUp = true, upNow = null))
        // so with the bridge up and answering errors, re-asks are spaced by backoffMs, never faster than the idle tick
        for (f in 1..10) assertTrue(CarButtons.backoffMs(f) >= CarButtons.IDLE_TICK_MS)
    }

    @Test fun backoff() {
        assertEquals(CarButtons.TICK_MS, CarButtons.backoffMs(0))
        assertEquals(500L, CarButtons.backoffMs(1))
        assertEquals(1_000L, CarButtons.backoffMs(2))
        assertEquals(2_000L, CarButtons.backoffMs(3))
        assertEquals(2_000L, CarButtons.backoffMs(4))
        assertEquals(2_000L, CarButtons.backoffMs(50))
        assertEquals(2_000L, CarButtons.backoffMs(Int.MAX_VALUE))
        // a bridge that comes back is used within ~2 s, whatever happened before (was: up to 15 s, plus the 30 s probe)
        for (f in 0..1000) assertTrue(CarButtons.backoffMs(f) <= CarButtons.BACKOFF_MAX_MS)
        assertTrue(CarButtons.BACKOFF_MAX_MS <= 2_000)
        assertTrue(CarButtons.BACKOFF_SLICE_MS <= 150)
        // worst case from a down bridge to the first tick: the down answer's life plus one back-off
        assertTrue(VhalBridge.PROBE_DOWN_TTL_MS + CarButtons.BACKOFF_MAX_MS <= 4_000)
    }

    @Test fun repeatsNeverPileUpBehindAWrite() {
        assertTrue(CarButtons.admit(0, repeat = true))
        assertFalse(CarButtons.admit(1, repeat = true))                 // a write in flight: the repeat is dropped
        assertTrue(CarButtons.admit(0, repeat = false))
        assertTrue(CarButtons.admit(1, repeat = false))                 // a quick second press still counts
        assertFalse(CarButtons.admit(CarButtons.MAX_IN_FLIGHT, repeat = false))
        assertTrue(CarButtons.MAX_IN_FLIGHT <= 2)
    }

    @Test fun staleRepeatsAreDropped() {
        assertFalse(CarButtons.stale(1_000, 1_000 + CarButtons.STALE_MS, repeat = true))
        assertTrue(CarButtons.stale(1_000, 1_001 + CarButtons.STALE_MS, repeat = true))
        assertFalse(CarButtons.stale(1_000, 60_000, repeat = false))   // a press is never dropped
        // a press reaches its action within ~150 ms of the poll that saw it: the idle poll is at most that
        assertTrue(CarButtons.IDLE_TICK_MS in 150..220)
    }

    // ---- climate steps ----

    @Test fun pendingValueStandsInBrieflyThenTheCarsReading() {
        assertEquals(22.0, CarButtons.base(21.0, 22.0, 300)!!, 0.0)
        assertEquals(21.0, CarButtons.base(21.0, 22.0, CarButtons.PENDING_MS + 1)!!, 0.0)
        assertEquals(21.0, CarButtons.base(21.0, null, 0)!!, 0.0)
        assertNull(CarButtons.base<Double>(null, null, null))
        assertEquals(4, CarButtons.base(3, 4, 10))
    }

    @Test fun linkedTemperaturesMoveBothSides() {
        val both = listOf(ClimateControl.Temp.DRIVER, ClimateControl.Temp.PASSENGER)
        assertEquals(both, CarButtons.tempTargets(true, true))
        assertEquals(both, CarButtons.tempTargets(false, true))
        assertEquals(listOf(ClimateControl.Temp.DRIVER), CarButtons.tempTargets(true, false))
        assertEquals(listOf(ClimateControl.Temp.PASSENGER), CarButtons.tempTargets(false, null))
        assertEquals("Driver 21.5°", CarButtons.tempNote(listOf(ClimateControl.Temp.DRIVER), 21.5, fahrenheit = false))
        assertEquals("Both ${ClimateControl.tempDisplay(22.0, false)}", CarButtons.tempNote(both, 22.0, fahrenheit = false))
        // in Fahrenheit the same number the strip shows
        assertEquals("Driver ${ClimateControl.tempDisplay(21.5, true)}", CarButtons.tempNote(listOf(ClimateControl.Temp.DRIVER), 21.5, fahrenheit = true))
        assertTrue(CarButtons.tempNote(both, 22.0, fahrenheit = true).startsWith("Both 7"))
    }

    // ---- settings persistence ----

    @Test fun savedChoicesRoundTrip() {
        val c = CarButtons.DEFAULTS.copy(
            rockers = CarButtons.DEFAULTS.rockers + (Button.VOLUME to Rocker.TRACKS) + (Button.FAN to Rocker.NOTHING),
            pushes = CarButtons.DEFAULTS.pushes + (Button.LEFT_UP to Action.PLAY_PAUSE) + (Button.HOME to Action.NOTHING),
            flipped = setOf(Button.DRIVER_TEMP, Button.FAN),
            longs = CarButtons.DEFAULTS.longs + (Button.HOME to Action.HOME) + (Button.RIGHT_UP to Action.ROTATE_SCREEN))
        val saved = CarButtons.toSaved(c)
        assertEquals(c, CarButtons.fromSaved(saved))
        assertEquals("TRACKS", saved["carButtons.VOLUME"]); assertEquals("1", saved["carButtons.DRIVER_TEMP.flip"])
        assertEquals("0", saved["carButtons.PASSENGER_TEMP.flip"])
        assertEquals("HOME", saved["carButtons.HOME.long"]); assertEquals("ROTATE_SCREEN", saved["carButtons.RIGHT_UP.long"])
        assertEquals("NOTHING", saved["carButtons.LEFT_UP.long"])
        assertFalse(saved.containsKey("carButtons.FAN.long"))                // rockers have no hold action
        // a saved hold action survives; junk falls back to the default (Home: rotate)
        assertEquals(Action.ROTATE_SCREEN, CarButtons.fromSaved(mapOf("carButtons.HOME.long" to "JUNK")).long(Button.HOME))
        assertNull(CarButtons.fromSaved(mapOf("carButtons.HOME.long" to "NOTHING")).long(Button.HOME))
        // nothing saved, or junk: the defaults
        assertEquals(CarButtons.DEFAULTS, CarButtons.fromSaved(emptyMap()))
        assertEquals(CarButtons.DEFAULTS, CarButtons.fromSaved(mapOf("carButtons.HOME" to "LAUNCH_MISSILES", "carButtons.FAN" to null)))
        // a push button never gets flipped, a rocker never a push action
        assertFalse(Button.HOME in CarButtons.fromSaved(mapOf("carButtons.HOME.flip" to "1")).flipped)
        assertEquals(Rocker.FAN, CarButtons.fromSaved(mapOf("carButtons.FAN" to "HOME")).rockers[Button.FAN])
        assertEquals(CarButtons.DEFAULTS, CarButtons.fromSaved(CarButtons.toSaved(CarButtons.DEFAULTS)))
    }

    // ---- the batched read ----

    private val lines = mutableListOf<String>()
    private var connections = 0

    private fun bridge(up: () -> Boolean = { true }, reply: (String) -> String? = { "OK 0" }) {
        VhalBridge.resetForTest()
        var clock = 1_000_000L
        VhalBridge.now = { clock }
        VhalBridge.sleep = { clock += it }
        VhalBridge.transport = object : VhalBridge.Transport {
            override fun exchange(line: String): String? {
                if (!up()) throw ConnectException("refused")
                connections++; lines += line; return reply(line)
            }
            override fun exchangeAll(lines: List<String>): List<String?> {
                if (!up()) throw ConnectException("refused")
                connections++; this@CarButtonsTest.lines += lines; return lines.map(reply)
            }
        }
    }

    @Test fun batchIsOneConnectionOfReadsOnly() {
        bridge(reply = { l -> if (l == "GETI 557842800") "OK 1" else "OK 0" })
        VhalBridge.available()                             // the probe
        val before = connections; lines.clear()
        val r = VhalBridge.readBatch(CarButtons.PROPS)
        assertEquals(1, connections - before)
        assertEquals(CarButtons.PROPS.map { "GETI ${it.id}" }, lines)
        assertTrue(lines.all { it.startsWith("GET") })
        assertEquals(VhalBridge.Result.Ok("1"), r[Button.RIGHT_UP.ordinal])
        assertEquals(VhalBridge.Result.Ok("0"), r[Button.HOME.ordinal])
    }

    @Test fun batchRefusesAnythingNotInVhalProps() {
        bridge()
        val fake = VhalProps.Prop("FISKER_BUS1_MADE_UP", 1, "0x1", "I", true, "x")
        assertNull(VhalBridge.batchCommands(CarButtons.PROPS + fake))
        assertNull(VhalBridge.batchCommands(emptyList()))
        assertNull(VhalBridge.batchCommands(List(VhalBridge.MAX_BATCH + 1) { CarButtons.PROPS[0] }))
        lines.clear()
        val r = VhalBridge.readBatch(listOf(CarButtons.PROPS[0], fake))
        assertTrue(r.all { it is VhalBridge.Result.Err })
        assertTrue(lines.none { "557842800" in it || it.startsWith("SET") })
        // forbidden ADAS-view entries aren't readable here either
        VhalProps.ADAS_VIEW.firstOrNull()?.let { assertNull(VhalBridge.batchCommands(listOf(it))) }
    }

    @Test fun batchWithoutTheBridgeIsQuietAndOnTheMainThreadRefused() {
        var up = false
        bridge(up = { up })
        val r = VhalBridge.readBatch(CarButtons.PROPS)
        assertEquals(13, r.size)
        assertTrue(r.all { it == VhalBridge.Result.Err(VhalBridge.NOT_AVAILABLE) })
        up = true
        VhalBridge.onMainThread = { true }
        assertTrue(VhalBridge.readBatch(CarButtons.PROPS).all { it is VhalBridge.Result.Err })
    }

    @Test fun shortReplyMeansNoResponseForTheRest() {
        bridge()
        VhalBridge.transport = object : VhalBridge.Transport {
            override fun exchange(line: String): String? = "OK 0"
            override fun exchangeAll(lines: List<String>): List<String?> = listOf("OK 1", "OK 2")
        }
        val r = VhalBridge.readBatch(CarButtons.PROPS)
        assertEquals(VhalBridge.Result.Ok("2"), r[1])
        assertTrue(r.drop(2).all { it is VhalBridge.Result.Err })
    }

    // ---- the prepared, allocation-light batch ----

    @Test fun preparedBatchReadsIntoTheCallersArrays() {
        bridge(reply = { l -> when (l) { "GETI 557842800" -> "OK 1"; "GETI 557843070" -> "OK 2.0"; "GETI 557843077" -> "ERR x"; else -> "OK 0" } })
        val batch = VhalBridge.prepareBatch(CarButtons.PROPS)!!
        assertEquals(13, batch.size)
        assertEquals(CarButtons.PROPS.map { "GETI ${it.id}\n" }.joinToString(""), String(batch.bytes, Charsets.US_ASCII))
        VhalBridge.available()
        val before = connections; lines.clear()
        val replies = arrayOfNulls<String>(13); val out = IntArray(13)
        assertEquals(12, VhalBridge.readBatchInto(batch, replies, out))
        assertEquals(1, connections - before)
        assertTrue(lines.all { it.startsWith("GET") })
        assertEquals(1, out[Button.RIGHT_UP.ordinal])
        assertEquals(2, out[Button.DRIVER_TEMP.ordinal])
        assertEquals(UNREAD, out[Button.HOME.ordinal])
        assertEquals(0, out[Button.FAN.ordinal])
        // refused and not-there batches aren't prepared / read
        assertNull(VhalBridge.prepareBatch(CarButtons.PROPS + VhalProps.Prop("FISKER_BUS1_MADE_UP", 1, "0x1", "I", true, "x")))
        VhalBridge.onMainThread = { true }
        assertEquals(VhalBridge.BATCH_NOT_READ, VhalBridge.readBatchInto(batch, replies, out))
        VhalBridge.onMainThread = { false }
        var up = true
        bridge(up = { up }); up = false
        assertEquals(VhalBridge.BATCH_NOT_READ, VhalBridge.readBatchInto(batch, replies, out))
    }

    @Test fun okIntParsesWithoutSurprises() {
        assertEquals(1, VhalBridge.okInt("OK 1"))
        assertEquals(2, VhalBridge.okInt("OK 2.0"))
        assertEquals(0, VhalBridge.okInt(" OK 0 \r"))
        assertEquals(-3, VhalBridge.okInt("OK -3"))
        assertEquals(UNREAD, VhalBridge.okInt("OK 1.5"))
        assertEquals(UNREAD, VhalBridge.okInt("OK"))
        assertEquals(UNREAD, VhalBridge.okInt("ERR busy"))
        assertEquals(UNREAD, VhalBridge.okInt(null))
        assertEquals(UNREAD, VhalBridge.okInt("OK abc"))
        assertEquals(UNREAD, VhalBridge.okInt("OK 99999999999"))
    }

    @Test fun linesAreReadWithOneSmallBuffer() {
        val replies = arrayOfNulls<String>(4)
        VhalBridge.readLinesInto("OK 1\r\nOK 2\nERR x\n".byteInputStream(), replies)
        assertEquals(listOf("OK 1", "OK 2", "ERR x", null), replies.toList())
        // dribbled in one byte at a time
        val slow = object : java.io.InputStream() {
            val b = "OK 7\nOK 8\n".toByteArray(); var i = 0
            override fun read(): Int = if (i < b.size) b[i++].toInt() else -1
            override fun read(buf: ByteArray, off: Int, len: Int): Int = if (i >= b.size) -1 else { buf[off] = b[i++]; 1 }
        }
        val r2 = arrayOfNulls<String>(2)
        VhalBridge.readLinesInto(slow, r2)
        assertEquals(listOf("OK 7", "OK 8"), r2.toList())
    }

    // ---- poll rate, car on, media routing ----

    @Test fun pollIsFastOnlyShortlyAfterAPress() {
        assertEquals(CarButtons.IDLE_TICK_MS, CarButtons.tickMs(10_000, null))
        assertEquals(CarButtons.TICK_MS, CarButtons.tickMs(10_000, 10_000))
        assertEquals(CarButtons.TICK_MS, CarButtons.tickMs(11_900, 10_000))
        assertEquals(CarButtons.IDLE_TICK_MS, CarButtons.tickMs(12_100, 10_000))
        assertTrue(1000.0 / CarButtons.IDLE_TICK_MS in 4.5..7.0)       // ~6-7 a second idle, well under the bridge's 20
    }

    @Test fun pollOnlyWhileTheCarIsOn() {
        assertTrue(CarButtons.carOn(true, true))
        assertTrue(CarButtons.carOn(null, null))
        assertTrue(CarButtons.carOn(true, null))
        assertFalse(CarButtons.carOn(false, true))
        assertFalse(CarButtons.carOn(true, false))
    }

    @Test fun mediaKeysGoToTheInAppPlayerOnlyWhileItPlays() {
        assertTrue(CarButtons.mediaToInApp(inAppSource = true, playing = true))
        assertFalse(CarButtons.mediaToInApp(inAppSource = true, playing = false))   // paused / focus lost: the active session
        assertFalse(CarButtons.mediaToInApp(inAppSource = false, playing = false))
    }

    // ---- press and hold (Home: short = Driftwood home, held 800 ms = rotate the screen) ----

    @Test fun homeShortPressIsHomeAndAHoldRotatesOnce() {
        val c = CarButtons.DEFAULTS
        // short: released after 300 ms
        run {
            val e = CarButtons.Engine(); val r = Rec()
            e.tick(raw(), 0, c, r)
            e.tick(raw(Button.HOME to 1), 100, c, r)
            e.tick(raw(Button.HOME to 1), 400, c, r)
            assertTrue(r.fired.isEmpty())
            e.tick(raw(), 480, c, r)
            assertEquals(listOf(Triple(Button.HOME, Action.HOME, false)), r.fired)
        }
        // held: the rotation fires once at 800 ms, nothing on release, nothing repeats
        run {
            val e = CarButtons.Engine(); val r = Rec()
            e.tick(raw(), 0, c, r)
            var t = 100L
            while (t <= 3_000) { e.tick(raw(Button.HOME to 1), t, c, r); t += 80 }
            e.tick(raw(), t, c, r)
            assertEquals(listOf(Triple(Button.HOME, Action.ROTATE_SCREEN, false)), r.fired)
        }
        // exactly at the hold time counts as held
        run {
            val e = CarButtons.Engine(); val r = Rec()
            e.tick(raw(), 0, c, r)
            e.tick(raw(Button.HOME to 1), 100, c, r)
            e.tick(raw(Button.HOME to 1), 100 + CarButtons.LONG_PRESS_MS, c, r)
            assertEquals(Action.ROTATE_SCREEN, r.fired.single().second)
        }
        // a flaky read while held is neither a release nor a short press
        run {
            val e = CarButtons.Engine(); val r = Rec()
            e.tick(raw(), 0, c, r)
            e.tick(raw(Button.HOME to 1), 100, c, r)
            e.tick(raw(Button.HOME to UNREAD), 200, c, r)
            assertTrue(r.fired.isEmpty())
        }
    }

    @Test fun withoutAHoldActionHomeFiresAtOnce() {
        val c = CarButtons.DEFAULTS.copy(longs = emptyMap())
        val e = CarButtons.Engine(); val r = Rec()
        e.tick(raw(), 0, c, r)
        e.tick(raw(Button.HOME to 1), 100, c, r)
        assertEquals(listOf(Triple(Button.HOME, Action.HOME, false)), r.fired)
        assertNull(c.long(Button.HOME))
        // rockers never have a hold action
        assertNull(c.copy(longs = mapOf(Button.FAN to Action.ROTATE_SCREEN)).long(Button.FAN))
    }

    @Test fun holdDecision() {
        assertEquals(CarButtons.Hold.SHORT, CarButtons.hold(300, released = true))
        assertEquals(CarButtons.Hold.PENDING, CarButtons.hold(300, released = false))
        assertEquals(CarButtons.Hold.LONG, CarButtons.hold(800, released = false))
        assertEquals(CarButtons.Hold.LONG, CarButtons.hold(1200, released = true))
        assertEquals(800L, CarButtons.LONG_PRESS_MS)
        assertFalse(Action.ROTATE_SCREEN.repeats)
        assertTrue(Action.ROTATE_SCREEN in CarButtons.PUSH_CHOICES)
    }

    @Test fun holdActionsAreSavedAndJunkFallsBack() {
        val saved = CarButtons.toSaved(CarButtons.DEFAULTS)
        assertEquals("ROTATE_SCREEN", saved["carButtons.HOME.long"])
        assertEquals("NOTHING", saved["carButtons.RIGHT_UP.long"])
        assertEquals(Action.ROTATE_SCREEN, CarButtons.fromSaved(mapOf("carButtons.HOME.long" to "BOGUS")).longs[Button.HOME])
        assertNull(CarButtons.fromSaved(mapOf("carButtons.HOME.long" to "NOTHING")).long(Button.HOME))   // no hold action
        assertFalse(saved.keys.any { it.startsWith("carButtons.DRIVER_TEMP.long") })
    }
}
