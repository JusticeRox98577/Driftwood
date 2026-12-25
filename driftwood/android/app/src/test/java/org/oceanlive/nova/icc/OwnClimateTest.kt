package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oceanlive.nova.icc.ClimateProgram.Part
import org.oceanlive.nova.icc.ClimateProgram.Part.*
import org.oceanlive.nova.icc.OwnClimate.Next

/** When a driver's saved climate may go out by itself (icc/OwnClimate.kt). */
class OwnClimateTest {
    private val on = mapOf(AC to 1.0, AUTO to 0.0, RECIRC to 0.0, FRONT to 0.0, REAR to 0.0, WHEEL to 0.0, FAN to 3.0, AIR to 1.0, DRIVER to 21.0, PASSENGER to 21.0, POWER to 1.0)
    private val off = on + mapOf(POWER to 0.0, FAN to 0.0, AC to 0.0)
    private var t = 100_000L
    private fun OwnClimate.at(now: Map<Part, Double>, runs: Boolean = false, byHand: Int = 0, alone: Int = 0, starts: Boolean = false, door: Boolean = false) =
        look(OwnClimate.Look(t, now, runs, byHand, alone, starts, door)).also { t += 2_000 }

    @Test fun goesOutWhenNobodyWantedAnything() {
        val c = OwnClimate(0)
        assertEquals("the car hasn't answered", Next.WAIT, c.at(emptyMap())); assertEquals(Next.SEND, c.at(on)); assertEquals(Next.SEND, c.at(on)); assertEquals("", c.why)
    }

    /** Foggy glass on a cold start: what clears it stays, however late the phone connects. */
    @Test fun neverAgainstTheWindshieldDefrost() {
        assertEquals(Next.LEAVE, OwnClimate(0).at(on + (FRONT to 1.0)))
        OwnClimate(0).let { c -> assertEquals("it may be on", Next.WAIT, c.at(on - FRONT)); assertEquals("the windshield defrost isn't read", c.why); assertEquals(Next.SEND, c.at(on)) }
        assertEquals("a program or MAX A/C", Next.LEAVE, OwnClimate(0).at(on, runs = true))
        // pressed after the first look, on the car's own keys, or here
        for (now in listOf(on + (FRONT to 1.0), on + (DRIVER to 24.0), on + (AC to 0.0), on + (RECIRC to 1.0), on + (FAN to 6.0), on + (AUTO to 1.0)))
            OwnClimate(0).let { c -> c.at(on); assertEquals("$now", Next.LEAVE, c.at(now)); assertEquals(if (now[FRONT] == 1.0) "the windshield defrost is on" else "somebody set the climate", c.why) }
        OwnClimate(3).let { c -> assertEquals(Next.SEND, c.at(on, byHand = 3)); assertEquals(Next.LEAVE, c.at(on, byHand = 4)) }
    }

    @Test fun whatTheCarDoesByItselfDoesntCount() {
        val auto = on + (AUTO to 1.0)
        OwnClimate(0).let { c -> c.at(auto); assertEquals("AUTO moves these", Next.SEND, c.at(auto + mapOf(FAN to 6.0, AIR to 3.0, AC to 0.0, RECIRC to 1.0))) }
        OwnClimate(0).let { c -> c.at(on - DRIVER); assertEquals("a reading that wasn't there", Next.SEND, c.at(on)) }
        OwnClimate(0).let { c -> c.at(on + mapOf(FAN to 0.0)); assertEquals("the fan only starts", Next.SEND, c.at(on)) }
        // the climate from before a program came back by itself: a new beginning, once the car has followed
        OwnClimate(0).let { c ->
            c.at(on + (DRIVER to 28.0)); assertEquals(Next.WAIT, c.at(on + (DRIVER to 28.0), alone = 4)); assertEquals(Next.WAIT, c.at(on, alone = 4))
            t += OwnClimate.SETTLE_MS; assertEquals(Next.SEND, c.at(on, alone = 4)); assertEquals(Next.LEAVE, c.at(on + (DRIVER to 23.0), alone = 4))
        }
        // AUTO is being pressed for this start
        OwnClimate(0).let { c -> assertEquals(Next.WAIT, c.at(on, starts = true)); t += OwnClimate.SETTLE_MS; assertEquals(Next.SEND, c.at(auto)) }
    }

    /** Each press would switch it on: it comes with the climate, not before. */
    @Test fun waitsWhileTheClimateIsOff() {
        val c = OwnClimate(0)
        assertEquals(Next.WAIT, c.at(off)); assertEquals("the climate is off", c.why); assertEquals("it only comes on", Next.WAIT, c.at(on + (AUTO to 1.0)))
        t += OwnClimate.SETTLE_MS; assertEquals(Next.SEND, c.at(on)); assertEquals(Next.LEAVE, c.at(on + (DRIVER to 25.0)))
    }

    /** At a charger the screen goes dark and is tapped awake: what the driver set by hand before that stays. */
    @Test fun aScreenThatWakesIsNoNewStart() {
        OwnClimate(7, woke = true).let { c -> assertEquals(Next.LEAVE, c.at(on, byHand = 7)); assertEquals("nobody had left the car", c.why); assertEquals(Next.LEAVE, c.at(on, byHand = 7)) }
        // left: the climate was off, or somebody got in or out
        OwnClimate(7, woke = true).let { c -> assertEquals(Next.WAIT, c.at(off, byHand = 7)); t += OwnClimate.SETTLE_MS; assertEquals(Next.SEND, c.at(on, byHand = 7)) }
        assertEquals(Next.SEND, OwnClimate(7, woke = true).at(on, byHand = 7, door = true))
        assertEquals("it went off only later", Next.LEAVE, OwnClimate(0, woke = true).also { it.at(on) }.at(off))
        // the head unit slept as well: the car starts anew (profile/Profiles.kt)
        assertTrue(org.oceanlive.nova.profile.WhoDrives.slept(8 * 3_600_000L, 40_000L)); assertFalse(org.oceanlive.nova.profile.WhoDrives.slept(3_600_000L, 3_600_000L - 500))
    }

    // ---- the whole way to a pretend car ----

    /** Keys flip, readings follow [lag] ms behind, and AUTO ends with the fan. */
    private val values = HashMap<String, String>()
    private val history = mutableListOf<Pair<Long, Map<String, String>>>()
    private val sent = java.util.Collections.synchronizedList(mutableListOf<String>())
    private var clock = 1_000_000L
    private var lag = 1_500L
    private val was = Triple(ClimatePrograms.clock, ClimatePrograms.nap, CarProfiles.nap)
    private val clockWas = CarProfiles.clock

    private fun s(n: String) = "FISKER_BUS1_$n"
    private val keys = mapOf("ICC_ACSWTREQ" to "ECC_ACSTS", "ICC_ECCAUTOREQ" to "ECC_AUTOSTS", "ICC_ECCINTEXTCIRCREQ" to "ECC_CIRCSTS", "ICC_MAXFRNTDEFRSTSET" to "ECC_MAXFRNTDEFRST", "ICC_REDEFRSTOPENREQ" to "BCM_REDEFRSTHEATGCMD", "ICC_SWH_REQ" to "BCM_HEATEDSTEERWHLST")
    private val levels = mapOf("ICC_AIRVOLSET" to "ECC_WINDSPDSTS", "ICC_DRVRTSET" to "ECC_DRVRTSETSTS", "ICC_PASSTSET" to "ECC_PASSTSETSTS", "ICC_DRVRBLOWMODREQ" to "ECC_DRVRAIROUTLMOD")

    private fun car(vararg v: Pair<String, String>) { for ((n, x) in v) values[s(n)] = x; history.clear(); history += Long.MIN_VALUE / 2 to values.toMap(); sent.clear() }

    @Before fun bridge() {
        CarProfiles.forgetForTest(); StartRuns.resetForTest()
        VhalBridge.resetForTest(); ClimateActions.resetSeatsForTest(); ClimatePrograms.setForPreview(ClimateProgram.State())
        VhalBridge.now = { clock }; VhalBridge.sleep = { clock += it }; ClimatePrograms.clock = { clock }; ClimatePrograms.nap = { clock += it }; CarProfiles.nap = { clock += it }; CarProfiles.clock = { clock }
        car("ECC_ACSTS" to "1", "ECC_AUTOSTS" to "0", "ECC_CIRCSTS" to "0", "ECC_MAXFRNTDEFRST" to "0", "BCM_REDEFRSTHEATGCMD" to "0", "BCM_HEATEDSTEERWHLST" to "0", "ECC_WINDSPDSTS" to "3",
            "ECC_DRVRTSETSTS" to "21.0", "ECC_PASSTSETSTS" to "21.0", "ECC_DRVRAIROUTLMOD" to "1", "ECC_ICCSYSSWTCMDFB" to "1")
        VhalBridge.transport = VhalBridge.Transport { l ->
            val p = l.split(' '); val name = VhalProps.byId[p[1].toInt()]?.name.orEmpty()
            clock += 5
            if (p[0].startsWith("GET")) history.last { it.first <= clock - lag }.second[name]?.let { "OK $it" } ?: "ERR not available"
            else {
                val n = name.removePrefix("FISKER_BUS1_")
                if (n != "ICC_ECCSYSSWTCMD") sent += n
                keys[n]?.let { values[s(it)] = if (values[s(it)] == "1") "0" else "1" }; levels[n]?.let { values[s(it)] = p[2] }
                if (n == "ICC_AIRVOLSET" || n == "ICC_DRVRBLOWMODREQ") values[s("ECC_AUTOSTS")] = "0"
                history += clock to values.toMap(); "OK"
            }
        }
    }

    @After fun over() {
        ClimatePrograms.setForPreview(ClimateProgram.State()); ClimatePrograms.clock = was.first; ClimatePrograms.nap = was.second; CarProfiles.nap = was.third; CarProfiles.clock = clockWas
        VhalBridge.resetForTest(); ClimateActions.resetSeatsForTest()
    }

    private var n = 0
    private fun jane(c: CarProfileModel.Climate) = CarProfileModel.Profile("jane${n++}", "Jane", climate = c)
    private val stuffy = CarProfileModel.Climate(acStatus = 0, autoStatus = 0, recircStatus = 1, fanLevel = 2, driverC = 24.0, passengerC = 21.0)

    /** The windows are being cleared as the phone connects: the saved climate, with recirculation and a low fan, stays away. */
    @Test fun clearTheWindowsGoesOn() {
        val first = CarProfiles.GetsIn(); assertEquals(Next.SEND, first.look())
        val l = java.util.concurrent.CountDownLatch(1); ClimatePrograms.press(ClimateProgram.Kind.CLEAR) { _, _ -> l.countDown() }; assertTrue(l.await(10, java.util.concurrent.TimeUnit.SECONDS))
        sent.clear(); clock += 20_000
        val (next, r) = CarProfiles.byItself(jane(stuffy), first, "driver known")
        assertEquals(Next.LEAVE, next); assertNull(r); assertTrue("$sent", sent.isEmpty()); assertEquals(ClimateProgram.Kind.CLEAR, ClimatePrograms.running?.kind)
        // asked for by a tap: the glass keeps its air, the temperatures are Jane's, and the windows still clear
        CarProfiles.apply(jane(stuffy)); assertEquals(listOf("ICC_DRVRTSET", "ICC_PASSTSET"), sent.toList()); assertEquals(ClimateProgram.Kind.CLEAR, ClimatePrograms.running?.kind)
        assertEquals("1", values[s("ECC_MAXFRNTDEFRST")]); assertEquals("0", values[s("ECC_CIRCSTS")])
        // said once, not for each key
        assertEquals("Jane: set. The air stays with the windshield defrost", org.oceanlive.nova.ui.stockReport(CarProfiles.apply(jane(stuffy))))
    }

    @Test fun theDefrostAloneToo() {
        car("ECC_MAXFRNTDEFRST" to "1", "ECC_WINDSPDSTS" to "7")
        assertEquals(Next.LEAVE, CarProfiles.byItself(jane(stuffy), CarProfiles.GetsIn(), "driver known").first); assertTrue(sent.isEmpty())
        // nor when somebody only set the temperature
        car("ECC_MAXFRNTDEFRST" to "0", "ECC_WINDSPDSTS" to "3")
        val first = CarProfiles.GetsIn(); first.look(); ClimateControl.setTemp(ClimateControl.Temp.DRIVER, 19.0); sent.clear()
        assertEquals(Next.LEAVE, CarProfiles.byItself(jane(stuffy), first, "driver known").first); assertTrue(sent.isEmpty())
    }

    /** "Warm me up" from the drive before gives the climate back and Jane's comes, in that order: no key is pressed twice for the same. */
    @Test fun aProgramThatIsDueComesFirst() {
        car("ECC_ACSTS" to "1", "ECC_AUTOSTS" to "0", "ECC_WINDSPDSTS" to "5", "ECC_DRVRTSETSTS" to "28.0", "ECC_PASSTSETSTS" to "28.0", "ECC_DRVRAIROUTLMOD" to "2", "BCM_HEATEDSTEERWHLST" to "1")
        val before = mapOf(AUTO to 1.0, WHEEL to 0.0, FAN to 2.0, AIR to 1.0, DRIVER to 21.0, PASSENGER to 21.0)
        ClimatePrograms.setForPreview(ClimateProgram.State(ClimateProgram.Kind.WARM, before, mapOf(AUTO to 0.0, WHEEL to 1.0, FAN to 5.0, AIR to 2.0, DRIVER to 28.0, PASSENGER to 28.0), since = clock, due = true))
        val (next, r) = CarProfiles.byItself(jane(CarProfileModel.Climate(autoStatus = 1, acStatus = 1, driverC = 23.0, passengerC = 21.0)), CarProfiles.GetsIn(), "driver known")
        assertEquals(Next.SEND, next); assertNull(r?.refused)
        assertEquals("AUTO once, and it is on", 1, sent.count { it == "ICC_ECCAUTOREQ" }); assertEquals("1", values[s("ECC_AUTOSTS")])
        assertEquals("23.0", values[s("ECC_DRVRTSETSTS")]); assertEquals("0", values[s("BCM_HEATEDSTEERWHLST")]); assertNull(ClimatePrograms.state.value.kind)
        assertEquals("none of it was asked for by hand", r!!.items.size, 4)
        // once per start: the key that says the same a little later changes nothing
        sent.clear(); assertEquals(Next.LEAVE, CarProfiles.byItself(jane(CarProfileModel.Climate(driverC = 19.0)).copy(id = "jane${n - 2}"), CarProfiles.GetsIn(), "key fob 1, in Park").first); assertTrue(sent.isEmpty())
    }

    // ---- once per car start, and after what is set for it in Fisker's app ----

    private val kept = org.oceanlive.nova.ui.KeptSettings(android.content.ContextWrapper(null))
    private val temps = CarProfileModel.Climate(driverC = 24.0)

    /** Driftwood ends and starts again within the two minutes a crash has: the climate that went out doesn't go out a second time. */
    @Test fun aRestartSendsNothingASecondTime() {
        CarProfiles.forgetForTest(); val p = jane(temps)
        assertEquals(Next.SEND, CarProfiles.byItself(p, CarProfiles.GetsIn.atStart(kept), "driver known").first); assertEquals(listOf("ICC_DRVRTSET"), sent.toList())
        // set by hand at 40 s, then the crash
        ClimateControl.setTemp(ClimateControl.Temp.DRIVER, 19.0); sent.clear(); CarProfiles.forgetForTest(); clock += 50_000
        val again = CarProfiles.GetsIn.atStart(kept)
        assertEquals(Next.LEAVE, CarProfiles.byItself(p, again, "driver known").first); assertTrue(sent.isEmpty()); assertEquals("settled at this start already", again.why)
        // the car was left and woke: a new round
        CarProfiles.forgetForTest(); values[s("ECC_WINDSPDSTS")] = "3"
        assertEquals(Next.SEND, CarProfiles.byItself(p, CarProfiles.GetsIn(kept), "driver known").first)
    }

    /** It is written down before the first command: also when Driftwood ends in the middle of them. */
    @Test fun writtenDownBeforeItGoesOut() {
        CarProfiles.forgetForTest()
        var at: Boolean? = null; val real = VhalBridge.transport
        VhalBridge.transport = VhalBridge.Transport { l -> if (l.startsWith("SET") && at == null) at = CarProfiles.settled(kept); real.exchange(l) }
        CarProfiles.byItself(jane(temps), CarProfiles.GetsIn.atStart(kept), "driver known"); assertEquals(true, at)
    }

    /** What somebody set before Driftwood's first window was there counts too, in this run and after a crash. */
    @Test fun setByHandBeforeTheFirstWindow() {
        CarProfiles.forgetForTest(); VhalBridge.onByHand = { CarProfiles.settle(kept) }
        assertFalse(CarProfiles.settled(kept)); ClimateControl.setTemp(ClimateControl.Temp.DRIVER, 19.0); assertTrue(CarProfiles.settled(kept)); sent.clear()
        for (crash in listOf(false, true)) {
            if (crash) CarProfiles.forgetForTest()
            assertEquals(Next.LEAVE, CarProfiles.byItself(jane(temps), CarProfiles.GetsIn.atStart(kept), "driver known").first); assertTrue(sent.isEmpty())
        }
        val app = java.io.File("src/main/java/org/oceanlive/nova/DriftwoodApp.kt").readText()
        assertTrue("told from the very start of the process", "VhalBridge.onByHand = { org.oceanlive.nova.icc.CarProfiles.settle(this) }" in app)
    }

    private fun runs(on: Boolean) = FiPilotShortcut::class.java.getDeclaredField("running").apply { isAccessible = true }.setBoolean(FiPilotShortcut, on)

    /** The FiPilot page brings Fisker's app up, which sends its own stored climate: the driver's own comes after it, and nobody is taken for having touched anything. */
    @Test fun afterTheFiPilotPage() {
        CarProfiles.forgetForTest(); val p = jane(temps); val first = CarProfiles.GetsIn.atStart(kept)
        try {
            StartRuns.soon = { true }; FiPilotShortcut.setEnabled(kept, true)
            assertEquals("still to come", Next.WAIT, CarProfiles.byItself(p, first, "driver known").first); assertTrue(first.waits)
            runs(true); StartRuns.over(); car("ECC_DRVRTSETSTS" to "26.0", "ECC_WINDSPDSTS" to "6"); clock += 2_000
            assertEquals("while it runs", Next.WAIT, CarProfiles.byItself(p, first, "driver known").first)
            runs(false); clock += 2_000; assertFalse(first.waits); assertEquals("the readings settle", Next.WAIT, CarProfiles.byItself(p, first, "driver known").first)
            assertTrue(sent.isEmpty()); clock += OwnClimate.SETTLE_MS
            assertEquals(Next.SEND, CarProfiles.byItself(p, first, "driver known").first); assertEquals("24.0", values[s("ECC_DRVRTSETSTS")])
        } finally { runs(false); StartRuns.resetForTest() }
    }

    /** Climate AUTO at the start: waited for from the first moment, until it ran or was left out. */
    @Test fun afterClimateAuto() {
        try {
            assertFalse("nothing is set for the start", StartRuns.wait(kept))
            StartRuns.soon = { true }; assertFalse(StartRuns.wait(kept))
            ClimateAutoOnStart.setEnabled(kept, true); assertFalse("it can't read AUTO yet, so it won't run", StartRuns.wait(kept))
            kept.getSharedPreferences("nova", 0).edit().putBoolean("climateAutoSawOn", true).putBoolean("climateAutoSawOff", true).apply()
            assertTrue(StartRuns.wait(kept))
            StartRuns.soon = { false }; assertFalse("long after the start, or no service that would begin it", StartRuns.wait(kept)); StartRuns.soon = { true }
            StartRuns.over(); assertFalse(StartRuns.wait(kept))
        } finally { StartRuns.resetForTest() }
        // every end of the two runs says so
        fun code(f: String) = java.io.File("src/main/java/org/oceanlive/nova/icc/$f").readText()
        assertEquals(2, Regex("""StartRuns\.over\(\)""").findAll(code("FiPilotShortcut.kt").substringAfter("fun atStart(").substringBefore("fun run(")).count())
        assertTrue("if (!ownerRun) StartRuns.over(); return }" in code("ClimateAutoOnStart.kt"))
    }
}
