package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.UartRetry
import org.oceanlive.nova.ui.FiskerPlace

/** The cheap, quiet paths for cars without the bridge, without local ADB, or with Fisker's launcher hidden or shown. */
class QuietWithoutBridgeTest {
    @Test fun onlyALongRefusedWaitMeansNoAdbd() {
        val refused = java.net.ConnectException("Connection refused")
        assertTrue(LocalAdb.showsAbsent(refused, 12_000))
        assertTrue(LocalAdb.showsAbsent(java.io.IOException("wrapped", refused), 15_000))
        // a short try may just have met adbd restarting
        assertFalse(LocalAdb.showsAbsent(refused, 1_500))
        // a time-out or a key prompt isn't "no adbd"
        assertFalse(LocalAdb.showsAbsent(java.net.SocketTimeoutException("slow"), 15_000))
        assertFalse(LocalAdb.showsAbsent(IllegalStateException("adbd wants a key"), 15_000))
    }

    @Test fun noAdbdIsRememberedAndForgotten() {
        LocalAdb.resetForTest()
        assertFalse(LocalAdb.knownAbsent())
        LocalAdb.forgetAbsent()
        assertFalse(LocalAdb.knownAbsent())
    }

    @Test fun carButtonsSettleWhenTheBridgeNeverAnswers() {
        // the first minute as before (0.5 s, 1 s, then 2 s), so a bridge that is starting is found quickly
        for (f in 1..CarButtons.IDLE_AFTER_FAILURES) assertEquals(CarButtons.backoffMs(f), CarButtons.absentBackoffMs(f))
        assertEquals(CarButtons.IDLE_BACKOFF_MS, CarButtons.absentBackoffMs(CarButtons.IDLE_AFTER_FAILURES + 1))
        assertEquals(CarButtons.IDLE_BACKOFF_MS, CarButtons.absentBackoffMs(Int.MAX_VALUE))
        assertEquals(CarButtons.TICK_MS, CarButtons.absentBackoffMs(0))
        // short waits look every 100 ms, the idle one every second (and still ends early once the bridge answers)
        assertEquals(CarButtons.BACKOFF_SLICE_MS, CarButtons.backoffSliceMs(CarButtons.BACKOFF_MAX_MS))
        assertEquals(CarButtons.IDLE_SLICE_MS, CarButtons.backoffSliceMs(CarButtons.IDLE_BACKOFF_MS))
        assertTrue(CarButtons.backoffEndsEarly(wasUp = false, upNow = true))
    }

    @Test fun climateBarDefaultLeavesFiskersWorkingBarWithoutTheBridge() {
        val installed = FiskerLauncher.State.INSTALLED
        assertNull(ClimateBar.parseSaved(null))
        assertEquals(ClimateBar.Choice.FISKER, ClimateBar.parseSaved("FISKER"))
        assertEquals(ClimateBar.Choice.DRIFTWOOD, ClimateBar.parseSaved("NOVA"))
        // never chosen: Fisker's bar while Fisker is shown and the bridge isn't known up
        assertEquals(ClimateBar.Choice.FISKER, ClimateBar.effective(null, installed, null))
        assertEquals(ClimateBar.Choice.FISKER, ClimateBar.effective(null, installed, false))
        assertEquals(ClimateBar.Choice.DRIFTWOOD, ClimateBar.effective(null, installed, true))
        // Fisker hidden, gone or not read yet: Driftwood's, so the display is never empty
        for (st in listOf(FiskerLauncher.State.REMOVED, FiskerLauncher.State.UNINSTALLED, FiskerLauncher.State.UNKNOWN, null))
            assertEquals(ClimateBar.Choice.DRIFTWOOD, ClimateBar.effective(null, st, false))
        // the owner's own choice always wins
        assertEquals(ClimateBar.Choice.DRIFTWOOD, ClimateBar.effective(ClimateBar.Choice.DRIFTWOOD, installed, false))
        assertEquals(ClimateBar.Choice.FISKER, ClimateBar.effective(ClimateBar.Choice.FISKER, installed, true))
        assertEquals(ClimateBar.Shown.FISKER, ClimateBar.decide(ClimateBar.effective(null, installed, null), installed, true, false).shown)
    }

    @Test fun driftwoodDefaultsYieldToFiskersLauncher() {
        assertFalse(FiskerLauncher.defaultMayAct(ownerSaved = false, launcher = FiskerLauncher.State.INSTALLED))
        assertTrue(FiskerLauncher.defaultMayAct(ownerSaved = true, launcher = FiskerLauncher.State.INSTALLED))
        assertTrue(FiskerLauncher.defaultMayAct(ownerSaved = false, launcher = FiskerLauncher.State.REMOVED))
        assertFalse(FiskerLauncher.defaultMayAct(ownerSaved = false, launcher = null))          // not looked for yet (just started)
        assertTrue(FiskerLauncher.defaultMayAct(ownerSaved = true, launcher = null))
        assertTrue(FiskerLauncher.defaultMayAct(ownerSaved = false, launcher = FiskerLauncher.State.DISABLED))
    }

    @Test fun removeSaysItNeedsTheBridgeBeforeTheDialog() {
        assertEquals(FiskerLauncher.NEEDS_BRIDGE, FiskerLauncher.gate(FiskerLauncher.Command.REMOVE, icc = true, parked = true, driftwoodIsHome = true, bridge = false))
        assertEquals(FiskerLauncher.NEEDS_BRIDGE, FiskerLauncher.gate(FiskerLauncher.Command.BRING_BACK, icc = true, parked = true, driftwoodIsHome = true, bridge = false))
        assertNull(FiskerLauncher.gate(FiskerLauncher.Command.REMOVE, icc = true, parked = true, driftwoodIsHome = true, bridge = true))
        // Park still comes before it (unchanged order for the other reasons)
        assertEquals("Only on the car's own screen", FiskerLauncher.gate(FiskerLauncher.Command.REMOVE, icc = false, parked = true, driftwoodIsHome = true, bridge = false))
    }

    @Test fun volumeKeysAreLeftAloneWithoutTheBridge() {
        assertTrue(CarKeys.volumeNeedsBridge(CarButtons.Action.VOLUME_UP, null))
        assertTrue(CarKeys.volumeNeedsBridge(CarButtons.Action.VOLUME_DOWN, false))
        assertFalse(CarKeys.volumeNeedsBridge(CarButtons.Action.VOLUME_UP, true))
        assertFalse(CarKeys.volumeNeedsBridge(CarButtons.Action.NEXT_TRACK, false))
        assertFalse(CarKeys.volumeNeedsBridge(null, false))
    }

    @Test fun volumeKeyPassesThroughThePathWithoutTheBridge() {
        val fired = mutableListOf<CarButtons.Action>()
        var up: Boolean? = false
        val cfg = CarKeys.fromSaved(emptyMap())
        val code = CarKeys.VOLUME_UP
        assertEquals(CarButtons.Action.VOLUME_UP, cfg.action(code))
        val path = CarKeys.Path(enabled = { true }, config = { cfg }, mediaToInApp = { false }, log = {},
            fire = { _, a, _ -> fired += a }, bridgeUp = { up })
        assertFalse(path.on("test", code, down = true, repeatCount = 0))
        assertFalse(path.on("test", code, down = false, repeatCount = 0))
        assertTrue(fired.isEmpty())
        up = true
        assertTrue(path.on("test", code, down = true, repeatCount = 0))
        path.on("test", code, down = false, repeatCount = 0)
        assertEquals(listOf(CarButtons.Action.VOLUME_UP), fired)
    }

    @Test fun remoteDiagBacksOffWhenRefused() {
        assertEquals(20_000L, RemoteDiag.waitMs(0, burst = false))
        assertEquals(2_000L, RemoteDiag.waitMs(0, burst = true))
        assertEquals(20_000L, RemoteDiag.waitMs(1, burst = true))
        assertEquals(60_000L, RemoteDiag.waitMs(2, burst = false))
        assertEquals(300_000L, RemoteDiag.waitMs(3, burst = false))
        assertEquals(300_000L, RemoteDiag.waitMs(1_000, burst = false))
    }

    @Test fun linkLoopSleepsWhenNoPortIsOpen() {
        assertEquals(20L, UartRetry.pollWaitMs(anyOpen = true, now = 0, nextRetryAt = 300_000))
        assertEquals(1_000L, UartRetry.pollWaitMs(anyOpen = false, now = 0, nextRetryAt = 300_000))
        assertEquals(400L, UartRetry.pollWaitMs(anyOpen = false, now = 1_000, nextRetryAt = 1_400))
        assertEquals(20L, UartRetry.pollWaitMs(anyOpen = false, now = 5_000, nextRetryAt = 0))     // a retry is due
    }

    @Test fun fiskerShortcutsOnlyWhereFiskerIsThere() {
        assertTrue(FiskerPlace.here(icc = true, hardware = false, launcher = null, openable = null))
        assertTrue(FiskerPlace.here(icc = true, hardware = false, launcher = FiskerLauncher.State.INSTALLED, openable = true))
        assertTrue(FiskerPlace.here(icc = true, hardware = false, launcher = FiskerLauncher.State.UNKNOWN, openable = true))
        assertFalse(FiskerPlace.here(icc = true, hardware = false, launcher = FiskerLauncher.State.REMOVED, openable = null))
        assertFalse(FiskerPlace.here(icc = true, hardware = false, launcher = FiskerLauncher.State.UNINSTALLED, openable = true))
        assertFalse(FiskerPlace.here(icc = true, hardware = false, launcher = null, openable = false))
        assertFalse(FiskerPlace.here(icc = true, hardware = true, launcher = null, openable = true))
        assertFalse(FiskerPlace.here(icc = false, hardware = false, launcher = null, openable = true))
    }

    @Test fun liveDataReadsDuePropertiesInBatches() {
        var clock = 1_000L
        val singles = mutableListOf<String>()
        val batches = mutableListOf<List<String>>()
        val engine = LiveCarData.Engine(
            LiveCatalog.ALL,
            read = { p -> singles += p.name; VhalBridge.Result.Ok("1") },
            available = { true }, now = { clock }, launch = {}, sleep = { clock += it },
            readBatch = { ps -> batches += ps.map { it.name }; ps.map { VhalBridge.Result.Ok("31") } },
            batchable = { true }, maxBatch = 16,
        )
        engine.pollOnce()
        assertTrue(singles.isEmpty())
        assertTrue(batches.all { it.size <= 16 })
        assertEquals(LiveCatalog.ALL.map { it.prop }.toSet(), batches.flatten().toSet())
        assertEquals((LiveCatalog.ALL.size + 15) / 16, batches.size)
        assertEquals("31%", engine.values.value.getValue(LiveCatalog.SOC_USABLE).text)
    }

    @Test fun liveDataStopsWhenABatchFindsTheBridgeGone() {
        var up = true
        val batches = mutableListOf<Int>()
        val engine = LiveCarData.Engine(
            LiveCatalog.ALL,
            read = { VhalBridge.Result.Err("no") }, available = { up }, now = { 1_000L }, launch = {}, sleep = {},
            readBatch = { ps -> batches += ps.size; up = false; ps.map { VhalBridge.Result.Err("refused") } },
            batchable = { true }, maxBatch = 16,
        )
        engine.pollOnce()
        assertEquals(1, batches.size)              // the rest waits for the bridge
        assertTrue(engine.values.value.isEmpty())
    }

    /** The reader in the background: without the bridge only a cheap question every 5 s, asleep or in Demo not even that. */
    @Test fun theReaderInTheBackgroundIsQuietWithoutTheBridge() {
        var now = 1_000_000L; var asked = 0; var reads = 0; var demo = false; var screen = true
        val r = BackgroundCar.Reader(readBatch = { ps -> reads++; ps.map { VhalBridge.Result.Err("no") } }, available = { asked++; false },
            moving = { BackgroundCar.Moving(org.oceanlive.nova.link.Gear.D, 80.0) }, screenOn = { screen }, demo = { demo }, page = { null }, now = { now })
        repeat(12) { val wait = r.look(); assertEquals(BackgroundCar.ABSENT_MS, wait); now += wait }
        assertEquals(0, reads); assertEquals(12, asked); assertTrue(r.signals().isEmpty())
        demo = true; repeat(12) { now += r.look() }
        assertEquals(0, reads); assertEquals(12, asked)
        // it starts with the head unit's own readings only, and only in the builds that try it
        assertNull(BackgroundCar.doing); assertTrue(BackgroundCar.signals().isEmpty())
    }

    /** What is open, the car's health and the speed limit read along with that one reader: no bridge, Demo or a sleeping car means nothing for them too. */
    @Test fun whoReadsAlongIsAsQuiet() {
        var now = 1_000_000L; var reads = 0; var bridge = false; var demo = false; var screen = true; var gear = org.oceanlive.nova.link.Gear.P
        val r = BackgroundCar.Reader(readBatch = { ps -> reads++; ps.map { VhalBridge.Result.Ok("0") } }, available = { bridge },
            moving = { BackgroundCar.Moving(gear, if (gear == org.oceanlive.nova.link.Gear.P) 0.0 else 50.0) }, screenOn = { screen }, demo = { demo }, page = { null }, now = { now })
        val open = OpenWatch.Engine(OpenParts.Seen(), { now }, { gear == org.oceanlive.nova.link.Gear.P }, { true }, { false }, {}, {}).also { it.pages = 1 }
        val health = org.oceanlive.nova.car.HealthWatch.Engine({ now }, { now }, {}, {}).also { it.ask() }
        val got = mutableSetOf<String>()
        r.also(OpenParts.NAMES, { d, _ -> open.every(d) }) { if (it.isNotEmpty()) got += "open"; open.got(it) }
        r.also(org.oceanlive.nova.car.CarHealth.NAMES, { d, _ -> health.every(d) }) { if (it.isNotEmpty()) got += "health"; health.got(it) }
        r.also(org.oceanlive.nova.nav.guide.CarLimit.NAMES, { d, _ -> if (d == BackgroundCar.Doing.DRIVING) 2_000L else null }) { if (it.isNotEmpty()) got += "limit" }
        fun run(ms: Long) { val end = now + ms; while (now < end) now += r.look() }
        for (g in listOf(org.oceanlive.nova.link.Gear.D, org.oceanlive.nova.link.Gear.P)) { gear = g; run(120_000) }
        assertEquals("no bridge", 0, reads); assertTrue(open.raws.value.isEmpty()); assertNull(health.last.value)
        bridge = true; demo = true; run(120_000); assertEquals("Demo", 0, reads)
        demo = false; screen = false; run(BackgroundCar.DARK_MS + 60_000); reads = 0; run(600_000); assertEquals("asleep", 0, reads)
        screen = true; health.ask(); gear = org.oceanlive.nova.link.Gear.D; run(10_000)
        assertEquals(setOf("open", "health", "limit"), got)
        // and they have no other way to the car: no bridge, no thread and no write of their own
        val src = java.io.File("src/main/java/org/oceanlive/nova")
        for (f in listOf("icc/OpenWatch.kt", "icc/OpenParts.kt", "icc/OpenCard.kt", "car/HealthWatch.kt", "car/CarHealth.kt", "nav/guide/CarLimit.kt", "ui/OpenCar.kt", "ui/HomeNow.kt", "ui/CarHealthPage.kt"))
            assertFalse(f, Regex("VhalBridge|writeProp|Executors|thread\\(").containsMatchIn(java.io.File(src, f).readText()))
    }

    /** What sends to the car on a tap, or keeps a time, has one timer at most: nothing there looks at the car again and again. */
    @Test fun nobodyElseReadsInTheBackground() {
        val src = java.io.File("src/main/java/org/oceanlive/nova")
        for (f in listOf("icc/OffPeak.kt", "icc/ClimateProgram.kt", "icc/ClimatePrograms.kt", "media/CarSound.kt", "media/SleepTimer.kt", "media/Played.kt", "media/PlayAgain.kt", "voice/ClimateByVoice.kt", "profile/WhoDrives.kt"))
            assertFalse(f, Regex("while \\(true\\)|AtFixedRate|WithFixedDelay|BackgroundCar|LiveCarData\\.subscribe").containsMatchIn(java.io.File(src, f).readText()))
    }
}
