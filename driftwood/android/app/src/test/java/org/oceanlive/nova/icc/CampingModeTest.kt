package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.CampingModeLogic.Check
import org.oceanlive.nova.icc.CampingModeLogic.Counters
import org.oceanlive.nova.icc.CampingModeLogic.Decision
import org.oceanlive.nova.icc.CampingModeLogic.Park
import org.oceanlive.nova.link.Gear
import java.io.File

class CampingModeTest {
    private val L = CampingModeLogic
    private val ok = Check(bridge = true, powerMode = 4, soc = 80.0, v12 = 13.8, floor = 20)

    private fun start(agreed: Boolean = true, gear: Gear? = Gear.P, demo: Boolean = false, dog: Boolean = false,
                      bridge: Boolean = true, soc: Double? = 80.0, v12: Double? = 13.8, floor: Int = 20) =
        L.mayStart(agreed, gear, demo, dog, bridge, soc, v12, floor)

    // ---- the agreement ----

    @Test fun agreementIsVersioned() {
        assertFalse(L.agreed(0))                                   // never agreed
        assertTrue(L.agreed(L.AGREEMENT_VERSION))
        assertFalse(L.agreed(L.AGREEMENT_VERSION - 1))             // agreed to an older text: asked again
        assertFalse(L.agreed(L.AGREEMENT_VERSION + 1))
        assertEquals(L.NEED_AGREEMENT, start(agreed = false))
        // the agreement comes first: nothing else is even looked at without it
        assertEquals(L.NEED_AGREEMENT, start(agreed = false, gear = Gear.D, bridge = false))
    }

    @Test fun agreementSaysWhatItMust() {
        val own = L.agreementText(true); val public = L.agreementText(false)
        for (t in listOf(own, public)) for (s in listOf("Park", "high-voltage battery", "12 V battery", "flat or very low battery", "may not start",
                "your own risk", "Ocean Live LLC is not responsible", "towing", "any other loss", "window",
                "Fisker's owner's", "children, pets", "can't keep your car on", "about 10 minutes", "without warning", "chimes and alerts",
                "hours you set")) assertTrue(s, t.contains(s))
        for (s in listOf("Workshop Mode keeps the car powered with no limit other than Driftwood's automatic stops", "the car could roll",
                "level ground with the parking brake on")) { assertTrue(s, own.contains(s)); assertFalse(s, public.contains(s)) }
        // the public build doesn't have the option: its text doesn't mention it, and agreeing to it doesn't count for the owner's
        for (s in listOf("Workshop", "Keep the car on", "confirm that each time")) assertFalse(s, public.contains(s))
        assertTrue(code("ui/CampingModeSettings.kt").contains("CampingModeLogic.agreementText(CampingMode.canKeepOn)"))
        assertTrue(code("icc/CampingMode.kt").contains("if (canKeepOn) \"${'$'}{KEY_AGREED}_owner\" else KEY_AGREED"))
    }

    /** Any change to the text needs a new version: this pins the text's hash to the version. */
    @Test fun changingTheTextNeedsANewVersion() {
        // version 4: by build (the owner's text, the public one); add the new version's hashes when a text changes
        val pinned = mapOf(4 to (-152380881 to 1620569053))
        assertEquals("agreementText changed: raise AGREEMENT_VERSION", pinned[L.AGREEMENT_VERSION],
            L.agreementText(true).hashCode() to L.agreementText(false).hashCode())
    }

    // ---- starting ----

    @Test fun startsOnlyInKnownPark() {
        assertNull(start())
        for (g in listOf(Gear.D, Gear.R, Gear.N, Gear.UNKNOWN, null)) assertEquals("$g", L.PARK_ONLY, start(gear = g))
        assertEquals(L.NO_DEMO, start(demo = true))
        assertFalse(L.parked(null, false)); assertFalse(L.parked(Gear.UNKNOWN, false)); assertFalse(L.parked(Gear.P, true))
        assertTrue(L.parked(Gear.P, false))
    }

    @Test fun startNeedsTheBridgeAndTheBattery() {
        assertEquals(L.DOG_ON, start(dog = true))
        assertEquals(L.NO_BRIDGE, start(bridge = false))
        assertEquals(L.NO_SOC, start(soc = null))
        assertTrue(start(soc = 20.0)!!.contains("minimum"))       // at the floor: refused
        assertTrue(start(soc = 15.0)!!.contains("minimum"))
        assertNull(start(soc = 21.0))
        assertEquals(L.V12_LOW, start(v12 = 11.9))
        assertNull(start(v12 = null))                             // 12 V unreadable: only checked when it reads
    }

    @Test fun socFloorDefaultAndRange() {
        assertEquals(20, L.DEFAULT_SOC_FLOOR)
        assertEquals(10, L.socFloor(5)); assertEquals(10, L.socFloor(-100))
        assertEquals(50, L.socFloor(90)); assertEquals(25, L.socFloor(25))
        // a floor saved out of range still guards at 10 %
        assertTrue(start(soc = 9.0, floor = 0)!!.contains("minimum"))
    }

    @Test fun autoPressedOnlyWhenItReadsOff() {
        assertTrue(L.startPlan(autoOn = false, climateOn = null).pressAuto)
        assertFalse(L.startPlan(autoOn = null, climateOn = true).pressAuto)    // a toggle is never sent blind
        assertEquals(L.HINT_AUTO_UNKNOWN, L.startPlan(null, null).hint)
        assertFalse(L.startPlan(autoOn = true, climateOn = false).pressAuto)
        assertEquals(L.HINT_CLIMATE_OFF, L.startPlan(true, false).hint)
        assertNull(L.startPlan(true, true).hint)
    }

    // ---- the guard ----

    private fun end(c: Check, prev: Counters = Counters()) = (L.guard(c, prev) as? Decision.End)?.reason

    @Test fun leavingParkEndsAtOnce() {
        assertTrue(L.guard(ok, Counters()) is Decision.Keep)
        val still = 0; val moving = HeadUnit.MOVING_CENTI_KMH + 1
        assertEquals(Park.IN, L.park(Gear.P, Gear.P, still, confirmed = false))
        for (g in listOf(Gear.D, Gear.R, Gear.N)) for (seen in listOf(g, null)) assertEquals("$g", Park.LEFT, L.park(seen, g, still, confirmed = true))
        // it moves: whatever the gear reads
        for (g in listOf(Gear.D, Gear.UNKNOWN, Gear.P, null)) assertEquals("$g", Park.LEFT, L.park(null, g, moving, confirmed = false))
        assertEquals(L.ENDED_LEFT_PARK, L.parkEnds(Park.LEFT, demo = false, unknownLooks = 0))
        assertEquals("Demo is never the real Park", L.ENDED_NO_GEAR, L.parkEnds(Park.UNKNOWN, demo = true, unknownLooks = 1))
        assertNotNull(L.parkEnds(Park.IN, demo = true, unknownLooks = 0))
    }

    /** One missed answer from the bridge at 3 am: the gear is unknown for a moment, or an old D shows. That isn't the end. */
    @Test fun aGearThatIsGoneForAMomentDoesntEndTheNight() {
        for ((seen, shown) in listOf(null to Gear.UNKNOWN, null to null, Gear.UNKNOWN to Gear.UNKNOWN, Gear.D to Gear.D, Gear.N to Gear.N, null to Gear.P))
            assertEquals("$shown", Park.UNKNOWN, L.park(seen, shown, 0, confirmed = false))
        assertEquals("no reading at all", Park.UNKNOWN, L.park(null, null, null, confirmed = false))
        for (n in 1 until L.NO_GEAR_CHECKS) assertNull("$n", L.parkEnds(Park.UNKNOWN, false, n))
        assertEquals(L.ENDED_NO_GEAR, L.parkEnds(Park.UNKNOWN, false, L.NO_GEAR_CHECKS))
        assertTrue("about ten seconds", L.NO_GEAR_CHECKS * L.PARK_CHECK_MS in 5_000L..15_000L)
        assertNull(L.parkEnds(Park.IN, false, 0))
        // it only decides when camping mode ends: an unknown gear is still no Park for a write or a start
        assertFalse(L.parked(null, false)); assertEquals(L.PARK_ONLY, start(gear = Gear.UNKNOWN))
        // both loops look at it the same way, and start counting again with every known gear
        val m = code("icc/CampingMode.kt")
        assertEquals(2, m.split("unknown = if (park == CampingModeLogic.Park.UNKNOWN) unknown + 1 else 0").size - 1)
        assertEquals(2, m.split("CampingModeLogic.parkEnds(park, demo(), unknown)?.let { stop(it); return }").size - 1)
    }

    // ---- how it ended ----

    /** An end he may have slept through stays on the screen; his own Off and driving off don't. */
    @Test fun anEndInTheNightIsToldUntilItIsSeen() {
        assertNull(L.endNotice(L.ENDED_BY_OWNER, false)); assertNull(L.endNotice(L.ENDED_LEFT_PARK, false))
        for (w in listOf(L.ENDED_LOW_SOC, L.ENDED_RESTARTED, L.ENDED_NO_GEAR)) {
            val t = L.endNotice(w, false)!!
            for (s in listOf(w, "isn't watching the battery any more", L.CLIMATE_LEFT_ON)) assertTrue(s, t.contains(s))
        }
        assertEquals("Camping mode ended: Driftwood restarted.", L.endNotice(L.ENDED_RESTARTED, true))
        // the mark that camping mode runs: this start of the car's screen, or an earlier one
        assertEquals(5_000L, L.stampTime(L.stamp("boot-a", 5_000), "boot-a"))
        for (s in listOf(L.stamp("boot-b", 5_000), "", null, "boot-a", "boot-a;x", "boot-a;1;2")) assertNull("$s", L.stampTime(s, "boot-a"))
        val m = code("icc/CampingMode.kt")
        assertTrue("saved while it runs", m.substringAfter("private fun begin(").substringBefore("private fun running(").contains("putString(KEY_RUNNING"))
        assertTrue("taken back at the end", m.substringAfter("fun stop(why: String)").substringBefore("private fun saveEnd(").contains("saveEnd(c, why, endedAt, notice)"))
        assertTrue(m.substringAfter("private fun saveEnd(").substringBefore("fun dismissNotice(").contains("remove(KEY_RUNNING)"))
        val load = m.substringAfter("private fun loadLastEnd(").substringBefore("private fun launchPutBack(")
        assertTrue(load.contains("CampingChip.show(c)")); assertFalse("never started again by itself", load.contains("start("))
        assertTrue(m.substringAfter("fun atServiceStart(").contains("loadLastEnd(c)"))
    }

    /** The dark screen, the chip and the prompt go above the floating Driftwood and its buttons, and stay there. */
    @Test fun campingWindowsStayOnTop() {
        for (f in listOf("icc/CampingChip.kt", "icc/CampingScreen.kt", "icc/WorkshopPrompt.kt")) {
            val c = code(f)
            assertTrue(f, c.contains("CampingWindows.add(")); assertTrue(f, c.contains("CampingWindows.remove("))
            assertFalse(f, Regex("\\bwm?\\??\\.(addView|removeView)\\(").containsMatchIn(c))
        }
        val b = code("icc/BackButtonService.kt")
        assertTrue(b.substringAfter("private fun raiseButtons()").substringBefore("override fun onInterrupt()").contains("CampingWindows.again()"))
        assertTrue(b.substringAfter("override fun onDestroy()").contains("CampingWindows.again()"))
        assertTrue(b.substringAfter("override fun onServiceConnected()").substringBefore("private var fiskerChosen").contains("CampingWindows.again()"))
        assertEquals(listOf("CHIP", "DARK", "MESSAGE", "PROMPT"), CampingWindows.Level.entries.map { it.name })
    }

    /** Quiet also ends what would come back by itself: a station that is reconnecting, or a pause for a call. */
    @Test fun quietStopsTheRadioForGood() {
        val quiet = code("icc/CampingMode.kt").substringAfter("private fun quietSelf(").substringBefore("private fun warn(")
        assertTrue(quiet.contains("InApp.silence()")); assertFalse(quiet.contains("playing"))
        val silence = code("bb/Player.kt").substringAfter("fun silence()").substringBefore("private fun pauseNow()")
        assertTrue(silence.contains("req++") && silence.contains("resumeOnGain = false") && silence.contains("pauseNow()"))
        assertTrue(code("bb/Player.kt").substringAfter("private fun pauseNow()").trimStart(' ', '{', '\n').startsWith("want = false"))
    }

    /** Nobody relies on a 12 V stop that isn't there. */
    @Test fun a12VBatteryThatCantBeReadIsSaid() {
        assertTrue(L.HINT_NO_V12.contains("isn't watching it"))
        assertTrue(L.NO_V12_HINT_CHECKS < L.NO_V12_CHECKS)
        for (f in listOf("icc/CampingChip.kt", "ui/CampingModeSettings.kt")) assertTrue(f, code(f).contains("CampingModeLogic.HINT_NO_V12"))
    }

    @Test fun aLostBridgeOrPowerReadingEndsAfterTwoChecks() {
        for (gone in listOf(ok.copy(bridge = false, powerMode = null), ok.copy(powerMode = null))) {
            val first = L.guard(gone, Counters()) as Decision.Keep
            assertEquals("one missed read doesn't end the night", 1, first.counters.noBridge)
            assertEquals(L.ENDED_BRIDGE, end(gone, first.counters))
            assertEquals(0, (L.guard(ok, first.counters) as Decision.Keep).counters.noBridge)
            // everything else still counts meanwhile
            assertEquals(L.ENDED_MAX_HOURS, end(gone.copy(elapsedMs = 24 * 3_600_000L)))
        }
    }

    @Test fun carPoweringDownEnds() {
        for (m in listOf(0, 1, 15)) assertEquals("$m", L.ENDED_POWER_DOWN, end(ok.copy(powerMode = m)))
        for (m in listOf(4, 10, 12, 13)) assertTrue("$m", L.guard(ok.copy(powerMode = m), Counters()) is Decision.Keep)
    }

    @Test fun lowBatteryEndsAfterTwoChecks() {
        val low = ok.copy(soc = 19.0)
        val first = L.guard(low, Counters()) as Decision.Keep
        assertEquals(1, first.counters.lowSoc)
        assertEquals(L.ENDED_LOW_SOC, end(low, first.counters))
        // one odd reading, then fine again: the count starts over
        val again = L.guard(ok, first.counters) as Decision.Keep
        assertEquals(0, again.counters.lowSoc)
        assertTrue(L.guard(low, again.counters) is Decision.Keep)
        // the owner's floor is used
        assertTrue(L.guard(ok.copy(soc = 25.0, floor = 30), Counters(lowSoc = 0)) is Decision.Keep)
        assertEquals(L.ENDED_LOW_SOC, end(ok.copy(soc = 25.0, floor = 30), Counters(lowSoc = 1)))
    }

    @Test fun low12VEndsAfterTwoChecksWhenReadable() {
        val low = ok.copy(v12 = 11.8)
        val first = L.guard(low, Counters()) as Decision.Keep
        assertEquals(L.ENDED_LOW_12V, end(low, first.counters))
        assertTrue(L.guard(ok.copy(v12 = null), Counters(lowV12 = 1)) is Decision.Keep)   // unreadable: not checked
        assertTrue(L.guard(ok.copy(v12 = 12.0), Counters(lowV12 = 1)) is Decision.Keep)
    }

    @Test fun lostBatteryReadingEnds() {
        val none = ok.copy(soc = null)
        val first = L.guard(none, Counters()) as Decision.Keep
        assertEquals(L.ENDED_NO_SOC, end(none, first.counters))
    }

    @Test fun theTimeLimitEnds() {
        val h = 3_600_000L
        assertTrue(L.guard(ok.copy(elapsedMs = 10 * h - 1), Counters()) is Decision.Keep)
        assertEquals("10 hours by default", L.ENDED_MAX_HOURS, end(ok.copy(elapsedMs = 10 * h)))
        assertEquals(L.ENDED_MAX_HOURS, end(ok.copy(elapsedMs = h, maxHours = 1)))
        assertTrue(L.guard(ok.copy(elapsedMs = 23 * h, maxHours = 24), Counters()) is Decision.Keep)
        assertEquals("never more than 24", L.ENDED_MAX_HOURS, end(ok.copy(elapsedMs = 24 * h, maxHours = 500)))
        assertEquals("never less than 1", null, end(ok.copy(elapsedMs = h - 1, maxHours = 0)))
    }

    /** Kept on by Workshop Mode, the 12 V battery has to stay readable. */
    @Test fun lost12VEndsWhileKeptOn() {
        val none = ok.copy(v12 = null, keptOn = true)
        var c = Counters()
        for (i in 1 until L.NO_V12_CHECKS) c = (L.guard(none, c) as Decision.Keep).counters
        assertEquals(L.ENDED_NO_12V, end(none, c))
        assertEquals("a reading in between starts over", 0, (L.guard(ok.copy(keptOn = true), c) as Decision.Keep).counters.noV12)
        // low, unread, low: still two low readings
        val low = ok.copy(v12 = 11.8, keptOn = true)
        c = (L.guard(low, Counters()) as Decision.Keep).counters
        c = (L.guard(none, c) as Decision.Keep).counters
        assertEquals(L.ENDED_LOW_12V, end(low, c))
        for (i in 0..50) c = (L.guard(ok.copy(v12 = null), c) as Decision.Keep).counters      // not kept on: as before
    }

    // ---- without the vehicle-data bridge ----

    @Test fun withoutTheBridgeOnlyTheScreenAndDriftwoodsOwnSound() {
        val o = CampingOptions(screenOff = true, lightsOff = true, quiet = true, freshAir = true, dryMinutes = 60, maxHours = 4)
        assertEquals(CampingOptions(keepOn = false, screenOff = true, lightsOff = false, quiet = true, freshAir = false, dryMinutes = 0, maxHours = 4),
            L.limited(o.copy(keepOn = true)))
        assertNull(L.mayStartLimited(true, Gear.P, false, false, o))
        assertEquals(L.NEED_AGREEMENT, L.mayStartLimited(false, Gear.P, false, false, o))
        assertEquals(L.NO_DEMO, L.mayStartLimited(true, Gear.P, true, false, o))
        for (g in listOf(Gear.D, Gear.R, Gear.N, Gear.UNKNOWN, null)) assertEquals(L.PARK_ONLY, L.mayStartLimited(true, g, false, false, o))
        assertEquals(L.DOG_ON, L.mayStartLimited(true, Gear.P, false, true, o))
        assertEquals("never kept on with nothing watching", L.NO_BRIDGE, L.mayStartLimited(true, Gear.P, false, false, o.copy(keepOn = true)))
        assertEquals(L.LIMITED_NOTHING, L.mayStartLimited(true, Gear.P, false, false, o.copy(screenOff = false, quiet = false)))
        assertFalse(L.timeUp(4 * 3_600_000L - 1, 4)); assertTrue(L.timeUp(4 * 3_600_000L, 4))
        assertTrue(L.LIMITED_HINT.contains("isn't watching the battery"))
    }

    @Test fun texts() {
        assertEquals("under a minute", L.elapsed(30_000))
        assertEquals("12 min", L.elapsed(12 * 60_000L))
        assertEquals("1 h 05 min", L.elapsed(65 * 60_000L))
        assertEquals(3, L.used(80.0, 77.0)); assertEquals(0, L.used(80.0, 81.0)); assertNull(L.used(null, 70.0))
        assertEquals("Camping · 12 min · used 3% · 77%", L.chipText(12 * 60_000L, 3, 77.0))
        assertEquals("Camping · under a minute", L.chipText(0, null, null))
    }

    // ---- what camping mode touches ----

    private val root = File("src/main/java/org/oceanlive/nova").let { if (it.exists()) it else File("app/src/main/java/org/oceanlive/nova") }
    private fun code(vararg files: String) = files.joinToString("\n") {
        File(root, it).readText().replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "").replace(Regex("""//[^\n]*"""), "")
    }
    private val files = arrayOf("icc/CampingMode.kt", "icc/CampingChip.kt", "icc/CampingScreen.kt", "icc/WorkshopPrompt.kt", "ui/CampingModeSettings.kt")

    /** The only write here is the AUTO press through writeClimate (the options' own are in CampingCarTest), checked against Park in code right before it. */
    @Test fun writesOnlyTheAutoPress() {
        val c = code(*files)
        assertEquals(1, Regex("""writeClimate\(""").findAll(c).count())
        assertTrue(c.contains("writeClimate(ClimateControl.Control.AUTO, 1)"))
        for (bad in listOf("writeProp(", "VhalBridge.write(", "transport", "SETI", "SETF", "WakeLock", "PowerManager"))
            assertFalse(bad, c.contains(bad))
        val m = code("icc/CampingMode.kt")
        val write = m.indexOf("writeClimate(")
        val parkCheck = m.lastIndexOf("CampingModeLogic.parked(DogMode.gear(), demo())", write)
        assertTrue("Park is checked right before the AUTO press", parkCheck in 0 until write)
    }

    /** Every property camping mode reads is a VhalProps entry and none is forbidden (or a wake/power write). */
    @Test fun readsNoForbiddenProperty() {
        // the review's read-only tier may be read; the gated, stay-off and unknown ones are never named here
        val forbidden = File("src/test/resources/vhal_forbidden.csv").let { if (it.exists()) it else File("app/src/test/resources/vhal_forbidden.csv") }
            .readLines().filter { it.isNotBlank() && !it.startsWith("#") && !it.endsWith(",read-only") }.map { it.substringBefore(',').trim() }.toSet()
        assertTrue(forbidden.size > 180)
        val c = code(*files, "icc/CampingCar.kt")
        val names = Regex(""""(FISKER_[A-Z0-9_]*[A-Z0-9])"""").findAll(c).map { it.groupValues[1] }.toSet() +
            setOf(LiveCatalog.SOC_SHOWN, LiveCatalog.SOC_USABLE, LiveCatalog.V12_VOLTS, DogModeLogic.AUTO_STATUS, DogModeLogic.CLIMATE_ON)
        assertTrue(names.containsAll(setOf("FISKER_POWER_MODE", "FISKER_BUS1_BCM_KL15_OFF_ANNOUNCEMENT")))
        for (n in names) {
            assertFalse(n, n in forbidden)
            assertTrue(n, VhalProps.byName.containsKey(n))
            assertTrue(n, VhalBridge.readable(VhalProps.byName.getValue(n)))
        }
        // the power-off-prevent and workshop flags are never named (GatedWrites is their single writer)
        for (bad in listOf("KL15PWROFFPREVFLAG", "WORKSHOPMODE", "LV_WAKEUP_REQ", "REMKL15PWRONREQ", "557847206", "557847207"))
            assertFalse(bad, c.contains(bad))
    }

    /** A failing check ends camping mode instead of leaving it on with nothing watching the battery. */
    @Test fun aFailingGuardEndsCampingMode() {
        val m = code("icc/CampingMode.kt")
        val loop = m.substringAfter("private suspend fun guardLoop(").substringBefore("private suspend fun guardChecks(")
        assertTrue(loop.contains("guardChecks(c)")); assertTrue(loop.contains("limitedChecks()"))
        assertTrue(loop.contains("catch (e: Throwable)"))
        assertTrue(loop.contains("stop(CampingModeLogic.ENDED_GUARD_FAILED)"))
        assertTrue(code("ui/CampingModeSettings.kt").contains("runCatching { CampingMode.start(context, tap) }"))
        // the options' own check and their start fail the same way, and every end puts everything back
        val tick = m.substringAfter("private fun tick(").substringBefore("internal fun resetForTest(")
        assertTrue(tick.contains("catch (e: Throwable)") && tick.contains("stop(CampingModeLogic.ENDED_GUARD_FAILED)"))
        val start = m.substringAfter("fun start(").substringBefore("private fun startLimited(")
        assertTrue(start.contains("catch (e: Throwable)") && start.contains("stop(CampingModeLogic.ENDED_GUARD_FAILED)"))
        assertTrue(m.substringAfter("fun stop(why: String)").substringBefore("private fun launchPutBack(").contains("launchPutBack(c, why,"))
    }

    /** Workshop Mode is never switched on by a remembered switch: only the answer to its own question carries the token. */
    @Test fun keepingTheCarOnIsConfirmedAtEveryStart() {
        val ui = code("ui/CampingModeSettings.kt")
        assertEquals("one place makes it", 1, Regex("""GatedWrites\.confirm\(""").findAll(ui).count())
        assertTrue(ui.contains("onKeepOn = { askKeepOn = false; launchStart(GatedWrites.confirm("))
        assertTrue(ui.contains("if (CampingMode.options(context).keepOn) { askKeepOn = true; return }"))
        assertFalse(ui.contains("GatedWrites.tap("))
        val m = code("icc/CampingMode.kt")
        assertTrue(m.contains("if (tap?.confirmed == true) it else it.copy(keepOn = false)"))
        assertTrue(m.contains("keepOn = keepOnLocked == null && p.getBoolean(KEY_KEEP_ON"))
        for (f in arrayOf("icc/CampingMode.kt", "icc/CampingCar.kt", "icc/WorkshopPrompt.kt", "icc/CampingChip.kt")) assertFalse(f, code(f).contains("GatedWrites.confirm("))
    }

    /** What isn't back yet is told to the owner; the end also asks again about a Workshop Mode that isn't Driftwood's. */
    @Test fun theWayBackIsToldAndEndsTheRestoringState() {
        val m = code("icc/CampingMode.kt")
        val back = m.substringAfter("private fun launchPutBack(").substringBefore("private fun toast(")
        for (s in listOf("CampingCarLogic.notBack(", "toast(c, left)", "tellPowerOff(c, parts)", "WorkshopPrompt.start(c)", "restoring = false"))
            assertTrue(s, back.contains(s))
        assertTrue("a new start clears it too", m.substringAfter("private fun finishLast(").substringBefore("fun atServiceStart(").contains("restoring = false"))
        assertNull(CampingCarLogic.notBack(CampingBefore(powerOff = true)))
        assertTrue(CampingCarLogic.notBack(CampingBefore(chime = 12))!!.contains("chimes"))
    }

    /** The record belongs to this car: it is in no backup or transfer. */
    @Test fun campingSettingsAreNotBackedUp() {
        val dir = File("src/main/res/xml").let { if (it.exists()) it else File("app/src/main/res/xml") }
        for (f in listOf("camping_mode", VhalBridge.CAR_STATE_PREFS)) {
            val line = """<exclude domain="sharedpref" path="$f.xml" />"""
            assertEquals(f, 1, File(dir, "backup_rules.xml").readText().split(line).size - 1)
            assertEquals(f, 2, File(dir, "data_extraction_rules.xml").readText().split(line).size - 1)
        }
        assertTrue(code("icc/CampingMode.kt").contains("PREFS = \"camping_mode\""))
    }

    /** Camping mode adds no exported component: it lives in Settings and a window of Driftwood's own. */
    @Test fun noNewManifestEntries() {
        val manifest = File("src/main/AndroidManifest.xml").let { if (it.exists()) it else File("app/src/main/AndroidManifest.xml") }.readText()
        assertFalse(manifest.contains("Camping", ignoreCase = true))
    }
}
