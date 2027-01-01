package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeSetupTest {
    @Test fun onlyRetiresTheStandaloneBridgeAfterSuccessfulStartupWithAnIntegratedBridge() {
        for (up in listOf(false, true)) for (integrated in listOf(false, true)) {
            var removals = 0
            val result = BridgeSetup.finishStartup(up, { integrated }) { removals++ }
            assertEquals(up, result)
            assertEquals(if (up && integrated) 1 else 0, removals)
        }
    }

    @Test fun aFailedCleanupDoesNotChangeSuccessfulStartup() {
        assertTrue(BridgeSetup.finishStartup(true, { true }) { error("uninstall denied") })
    }

    @Test fun parsesTheServersUpdateReply() {
        val info = BridgeSetup.parse(
            """{"update":{"id":7,"target":"app-bridge","version":2,"label":"x","size":945342,
               "sha256":"a206e4e15134cb62d102d6b002ad8865c38c5467981e4dfbfcb43090399ac253","url":"/api/updates/file/7"}}""")
        assertEquals("/api/updates/file/7", info?.url)
        assertEquals(2, info?.version)
        assertEquals(945342L, info?.size)
        assertEquals("a206e4e15134cb62d102d6b002ad8865c38c5467981e4dfbfcb43090399ac253", info?.sha256)
    }

    @Test fun noUpdateMeansNoDownload() {
        assertNull(BridgeSetup.parse("""{"update":null}"""))
        assertNull(BridgeSetup.parse("{}"))
        assertNull(BridgeSetup.parse(""))
        assertNull(BridgeSetup.parse(null))
        assertNull(BridgeSetup.parse("not json"))
        // an entry with no download address is no use
        assertNull(BridgeSetup.parse("""{"update":{"version":1,"url":""}}"""))
    }

    @Test fun onlyANewerBridgeIsAnUpdate() {
        fun info(v: Int) = BridgeSetup.Info("/api/updates/file/9", "ab".repeat(32), v, 0)
        assertFalse(BridgeSetup.isNewer(null, 1))
        assertFalse(BridgeSetup.isNewer(info(1), 1))    // same version
        assertFalse(BridgeSetup.isNewer(info(1), 2))    // the car already has a newer one
        assertTrue(BridgeSetup.isNewer(info(2), 1))     // newer on the server
        assertTrue(BridgeSetup.isNewer(info(1), 0))     // 0 = not installed
    }

    @Test fun theDownloadAddressIsMadeAbsolute() {
        assertEquals("${BridgeSetup.BASE}/api/updates/file/7",
            BridgeSetup.fullUrl(BridgeSetup.Info("/api/updates/file/7", "", 1, 0)))
        // an absolute URL is left as it is
        assertEquals("https://cdn.example.com/b.apk",
            BridgeSetup.fullUrl(BridgeSetup.Info("https://cdn.example.com/b.apk", "", 1, 0)))
    }

    /** Its start presses Home: never over the camera or another app, never on the road. */
    @Test fun itStartsByItselfOnlyUnderDriftwoodAndNotOnTheRoad() {
        assertTrue(BridgeSetup.mayStartByItself(inFront = true, driving = false, reverse = false, sampleGear = false))
        assertFalse(BridgeSetup.mayStartByItself(inFront = false, driving = false, reverse = false, sampleGear = false))
        assertFalse(BridgeSetup.mayStartByItself(inFront = true, driving = true, reverse = false, sampleGear = false))
        assertFalse(BridgeSetup.mayStartByItself(inFront = true, driving = false, reverse = true, sampleGear = false))
        assertFalse(BridgeSetup.mayStartByItself(inFront = true, driving = false, reverse = false, sampleGear = true))
    }

    @Test fun aCarThatIsNotReadyYetIsTriedAgain() {
        val slept = ArrayList<Long>()
        fun run(wanted: () -> Boolean = { true }, may: () -> Boolean = { true }, up: () -> Boolean = { false }, start: () -> Boolean): Int {
            slept.clear(); return BridgeSetup.tryToStart(wanted, may, up, start) { slept += it }
        }
        assertEquals("at once", 1, run { true }); assertEquals(emptyList<Long>(), slept)
        var n = 0
        assertEquals("the third time", 3, run { ++n == 3 }); assertEquals(listOf(20_000L, 60_000L), slept)
        assertEquals("it gives up", 5, run { false }); assertEquals(BridgeSetup.TRY_PAUSES_MS.drop(1), slept)
        assertEquals("up already", 0, run(up = { true }) { error("not started again") })
        // driving off, or another app in front: it waits, and starts when it may
        var looks = 0
        assertEquals(1, run(may = { ++looks > 4 }) { true }); assertEquals(List(4) { BridgeSetup.LOOK_MS }, slept)
        // the service ended while it waited
        var left = 3
        assertEquals(0, run(wanted = { left-- > 0 }, may = { false }) { error("nobody wants it") })
    }

    /** It is brought back whenever it is gone, not only right after Driftwood started. */
    @Test fun itIsKeptRunning() {
        var clock = 0L; var up = false; var on = true; val starts = ArrayList<Long>(); var works = true
        fun run(until: Long, at: (Long) -> Unit = {}) = BridgeSetup.keepRunning(wanted = { clock < until }, on = { on }, up = { up }, may = { true },
            start = { starts += clock; if (works) up = true; works }, sleep = { clock += it; at(clock) })
        run(60_000); assertEquals("at once", 1, starts.size); assertTrue(up)
        // it stops while the car sleeps
        starts.clear(); var ended = false
        run(clock + 600_000) { if (!ended && it > 300_000) { ended = true; up = false } }
        assertEquals("started again", 1, starts.size); assertTrue(starts.single() - 300_000 <= 2 * BridgeSetup.CHECK_MS)
        // one lost answer is no reason
        starts.clear(); var asked = 0
        BridgeSetup.keepRunning(wanted = { clock < 5_000_000 }, on = { true }, up = { ++asked % 2 == 0 }, may = { true }, start = { error("it runs") }, sleep = { clock += it })
        // a car that can't: five tries, then one every quarter of an hour, for as long as it takes
        up = false; works = false; val from = clock
        run(from + 4 * 3600_000L); assertTrue("${starts.size}", starts.size in 15..21); starts.zipWithNext { a, b -> assertTrue(b - a >= 20_000) }
        assertTrue(starts.last() > from + 3 * 3600_000L)
        // switched off in the list
        starts.clear(); on = false; run(clock + 3600_000); assertTrue(starts.isEmpty())
    }

    /** The driving lock is on until the first speed is read: 205 s on 2026-12-31, Driftwood's screen new every 0.2 s. It starts right after. */
    @Test fun theDrivingLockAtTheStartUsesUpNoTry() {
        val front = org.oceanlive.nova.update.NovaFront
        var clock = 0L; var up = false; val starts = ArrayList<Long>(); val lockEnds = 205_000L; val adbFrom = 230_000L
        fun resumedSince() = if (clock < lockEnds) clock - clock % 200 else lockEnds
        BridgeSetup.keepRunning(wanted = { clock < 600_000 }, on = { true }, up = { up },
            may = { BridgeSetup.mayTry(front.steady(true, resumedSince(), clock), { false }, { clock >= adbFrom }) },
            start = { starts += clock; up = true; true }, sleep = { clock += it })
        assertEquals("one start, no try before", 1, starts.size)
        assertTrue("${starts.single()}", starts.single() in adbFrom..adbFrom + 2 * BridgeSetup.LOOK_MS)
        assertFalse("not in front", front.steady(false, 0, 60_000))
        assertTrue("over the car's own home", BridgeSetup.mayTry(false, { true }, { true }))
        assertFalse("ADB isn't asked for nothing", BridgeSetup.mayTry(false, { false }, { error("asked") }))
    }

    /** Set up in the tour, it starts by itself again, also where it was switched off. */
    @Test fun theTourSwitchesItOnAgain() {
        val off = StartWithCar.Config(listOf(StartWithCar.Entry(StartWithCar.BRIDGE, on = false)), null)
        assertFalse(StartWithCar.bridgeOn(off)); assertTrue(StartWithCar.bridgeOn(StartWithCar.setOn(off, StartWithCar.BRIDGE, true)))
        val src = java.io.File("src/main/java/org/oceanlive/nova/icc/BridgeSetup.kt").readText()
        assertTrue("if (said == null && !PulseCompanion.active(app)) runCatching { StartWithCar.bridgeOnAgain(app) }" in src)
    }

    /** Pulse's companion app has its bridge in the same updater: two that start themselves end each other for ever. */
    @Test fun itLeavesTheUpdaterToPulseCompanion() {
        val src = java.io.File("src/main/java/org/oceanlive/nova/icc/BridgeSetup.kt").readText()
        assertTrue("StartWithCar.bridgeOn(StartWithCar.load(app)) && !leftToCompanion(app)" in src)
        assertTrue("no other way starts it either", "if (!installed(app) || companionHere(app)) return false" in src)
        assertTrue("read before it goes", org.oceanlive.nova.message.MessageRules.showMs(BridgeSetup.COMPANION_WHY) >= 8_000)
    }

    /** Download, the driver's one tap, start: without a second press. */
    @Test fun theSetupGoesTheWholeWay() {
        val did = ArrayList<String>(); var here = false; var up = false; var taps = 5; var front = 3
        fun run(said: String = AppInstaller.OPENED) = BridgeSetup.wholeWay(installed = { if (taps == 0) here = true; here }, up = { up }, may = { taps == 0 && front == 0 },
            install = { did += "install"; said }, start = { did += "start"; up = true; null }, progress = { },
            sleep = { if (taps > 0) taps-- else if (front > 0) front-- })
        assertNull(run()); assertEquals("only once Driftwood is in front again", listOf("install", "start"), did); assertEquals(0, front)
        did.clear(); assertNull("runs already", run()); assertTrue(did.isEmpty())
        up = false; assertNull("installed already", run()); assertEquals(listOf("start"), did)
        // a download that failed, and nobody tapping Install
        did.clear(); up = false; here = false; taps = 5
        assertEquals("no net", run("no net")); assertEquals(listOf("install"), did)
        did.clear(); taps = Int.MAX_VALUE; assertEquals(BridgeSetup.NOT_TAPPED, run()); assertEquals("not started", listOf("install"), did)
        assertEquals("never in front", BridgeSetup.DID_NOT_START, BridgeSetup.wholeWay({ true }, { false }, { false }, { "" }, { error("not over another app") }, { }, { }))
    }

    /** A bridge that doesn't come up says why: Fisker's update app, the car's ADB, or its own last words. */
    @Test fun aBridgeThatDoesNotStartSaysWhy() {
        fun why(log: String, early: Boolean = false) = BridgeSetup.whyNot(true, true, early, log)
        assertEquals(BridgeSetup.NO_UPDATER, BridgeSetup.whyNot(null, true, false, ""))
        assertEquals(BridgeSetup.UPDATER_OFF, BridgeSetup.whyNot(false, true, false, ""))
        assertEquals(BridgeSetup.NO_ADB, BridgeSetup.whyNot(true, false, false, ""))
        assertEquals(BridgeSetup.NO_ADB, why("error: connect to adbd failed"))
        assertEquals(BridgeSetup.EARLY_SCREEN, why("error: connect to adbd failed", early = true))
        assertEquals(BridgeSetup.ADB_LOCKED, why("error: adbd requires AUTH; keyless connect refused\ndone: false"))
        assertEquals(BridgeSetup.UPDATER_BUSY, why("--------- beginning of main\nadbd connected\nfailed: OTA process did not start\ndone: false\n"))
        // an older try's reason isn't this one's
        assertEquals(BridgeSetup.DID_NOT_START, why("jdwp inject failed after retries\ndone: false\nadbd connected\ninjected, probe: \ndone: false"))
        assertEquals(BridgeSetup.DID_NOT_START, why(""))
    }

    /** The tour looks at the bridge itself: granted permissions don't mean that it is there. */
    @Test fun theTourAsksTheBridge() {
        val src = java.io.File("src/main/java/org/oceanlive/nova/ui/Onboarding.kt").readText()
        assertTrue("Check(\"Car data bridge\", { org.oceanlive.nova.icc.BridgeSetup.bridgeUp() }, bridge = true" in src)
        assertTrue("if (!offline) org.oceanlive.nova.icc.BridgeSetup.setUpByItself(context)" in src)
        // online first: the Wi-Fi step comes before the download
        assertTrue(src.indexOf("Step(\"Connect to Wi-Fi\"") in 0 until src.indexOf("Step(\"Setting up\""))
    }

    private fun info(v: Int) = BridgeSetup.Info("/f", "ab".repeat(32), v, 0)

    @Test fun whatTheRowSays() {
        assertEquals(BridgeSetup.NOT_THERE, BridgeSetup.Look(0, false, null).line)
        assertEquals("Version 3, running", BridgeSetup.Look(3, true, 3).line)
        assertEquals("Version 1, running", BridgeSetup.Look(1, true, null).line)
        assertEquals("Version 3, not running", BridgeSetup.Look(3, false, null).line)
        val updated = BridgeSetup.Look(4, true, 3)
        assertEquals("Version 4 installed, version 3 still runs. Restart the screen to use the new one", updated.line)
        assertTrue(updated.waits); assertFalse(BridgeSetup.Look(3, true, 4).waits)
        // the row after a press: what came of it, and the restart only once
        val line = org.oceanlive.nova.ui.BridgeRowState.Companion::line
        assertEquals("Checking…", line(null, null)); assertEquals(updated.line, line(updated, BridgeSetup.answer(updated, info(4))))
        assertEquals("Version 3, running. Up to date", line(BridgeSetup.Look(3, true, 3), "Up to date"))
    }

    /** An update runs only after the screen has restarted, and the first bridge doesn't know its own version. */
    @Test fun theFirstBridgeIsNotTakenForTheInstalledOne() {
        assertEquals(1, CameraBridge.running("ERR unknown sub VER")); assertEquals(3, CameraBridge.running("OK 3 3.0-own-camera"))
        assertNull("no answer isn't an old one", CameraBridge.running(null))
        val old = BridgeSetup.Look(3, true, CameraBridge.running("ERR unknown sub VER"))
        assertTrue(old.waits); assertEquals("Version 3 installed, version 1 still runs. Restart the screen to use the new one", old.line)
        assertEquals("Version 1, running", BridgeSetup.Look(1, true, 1).line)
        val r = VhalBridge.parse("ERR java.lang.NumberFormatException: For input string: \"22.0\"")
        assertEquals(VhalBridge.OLD_BRIDGE, (r as VhalBridge.Result.Err).message); assertFalse(VhalBridge.unanswered(r.message))
    }

    @Test fun theButtonsAnswer() {
        val v3 = BridgeSetup.Look(3, true, 3)
        assertNull("newer: installed", BridgeSetup.answer(v3, info(4))); assertEquals("Up to date", BridgeSetup.answer(v3, info(3)))
        assertEquals(BridgeSetup.NO_ANSWER, BridgeSetup.answer(v3, null))
        assertNull("none there: installed", BridgeSetup.answer(BridgeSetup.Look(0, false, null), info(1)))
        assertEquals(BridgeSetup.NO_DOWNLOAD, BridgeSetup.answer(BridgeSetup.Look(0, false, null), null))
        assertNull("removed, but its shell still answers", BridgeSetup.answer(BridgeSetup.Look(0, true, 5), info(5)))
        assertEquals("Up to date. ${BridgeSetup.RESTART}", BridgeSetup.answer(BridgeSetup.Look(4, true, 3), info(4)))
        for (g in org.oceanlive.nova.link.Gear.entries) assertEquals("$g", g == org.oceanlive.nova.link.Gear.P || g == org.oceanlive.nova.link.Gear.UNKNOWN, BridgeSetup.mayUpdate(g))
        assertTrue(BridgeSetup.mayUpdate(null))
        assertEquals("Installed. ${BridgeSetup.RESTART}", BridgeSetup.installedWord(BridgeSetup.PKG, up = true))
        assertEquals("the first one: nothing old runs", "", BridgeSetup.installedWord(BridgeSetup.PKG, up = false)); assertEquals("", BridgeSetup.installedWord("org.other", up = true))
    }

    @Test fun byItselfOnceADayAndSoonAfterTheStart() {
        val day = 24 * 3600_000L; val t = 1_800_000_000_000L
        assertTrue(BridgeSetup.mayOffer(4, 0, 0, t)); assertFalse(BridgeSetup.mayOffer(4, 4, t, t + day - 1)); assertTrue(BridgeSetup.mayOffer(4, 4, t, t + day))
        assertTrue("a newer one at once", BridgeSetup.mayOffer(5, 4, t, t + 1)); assertTrue("a clock that jumped back", BridgeSetup.mayOffer(4, 4, t, 0))
        // the screen has been up for a minute: it looks, but not on the road and not over another app
        val p = org.oceanlive.nova.link.Gear.P
        assertTrue(BridgeSetup.checkDue(60_000, 0, p, true)); assertTrue(BridgeSetup.checkDue(60_000, 0, null, true))
        assertFalse(BridgeSetup.checkDue(60_000, 0, org.oceanlive.nova.link.Gear.D, true)); assertFalse(BridgeSetup.checkDue(60_000, 0, p, false))
        assertFalse(BridgeSetup.checkDue(60_000, 60_001, p, true))
        assertEquals(15 * 60_000L, BridgeSetup.checkAgainIn(BridgeSetup.Checked.NO_ANSWER)); assertEquals(6 * 3600_000L, BridgeSetup.checkAgainIn(BridgeSetup.Checked.NOTHING_NEW))
    }

    @Test fun aFailedUpdateIsNotTriedAgainAtEveryStart() {
        var version = 0; var at = 0L; var downloads = 0
        fun start(now: Long, v: Int = 4, install: () -> String) =
            BridgeSetup.offer(v, version, at, now, { a, b -> version = a; at = b }) { downloads++; install() }
        val t = 1_800_000_000_000L; val day = 24 * 3600_000L
        assertEquals(BridgeSetup.Checked.FAILED, start(t) { "Checksum differs" })
        assertEquals(BridgeSetup.Checked.OFFERED_LATELY, start(t + 60_000) { error("not again") }); assertEquals(1, downloads)
        assertEquals("a newer one at once, also when it breaks", BridgeSetup.Checked.FAILED, start(t + 120_000, 5) { error("no connection") })
        assertEquals(BridgeSetup.Checked.OFFERED_LATELY, start(t + 180_000, 5) { error("not again") })
        assertEquals("a day later", BridgeSetup.Checked.OFFERED, start(t + 120_000 + day, 5) { AppInstaller.OPENED })
        assertEquals(3, downloads)
    }

    /** The row in Settings and on OV Oops' first view, on the car's own screen only. */
    @Test fun theRowIsWhereUpdatesAre() {
        val src = java.io.File("src/main/java/org/oceanlive/nova/ui")
        assertTrue("if (icc) OnFirst(StockFirst.BRIDGE) { BridgeRow(" in java.io.File(src, "SettingsScreen.kt").readText().substringAfter("Group(\"Updates\")").substringBefore("Group(\"About\")"))
        val first = java.io.File(src, "StockFirst.kt").readText()
        assertTrue("BRIDGE(\"Car data bridge\", StockName.SOFTWARE, \"Updates\")" in first)
        assertTrue(Regex("private val ICC = setOf\\([^)]*BRIDGE").containsMatchIn(first))
    }
}
