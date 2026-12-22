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
}
