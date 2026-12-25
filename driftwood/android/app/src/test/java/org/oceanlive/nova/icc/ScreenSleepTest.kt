package org.oceanlive.nova.icc

import app.cash.paparazzi.Paparazzi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.BuildConfig
import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.icc.ScreenSleep.Back
import org.oceanlive.nova.icc.ScreenSleep.Outcome
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.ui.KeptSettings
import org.oceanlive.nova.ui.ScreenSleepText
import java.io.File

/** "Screen sleep time": read first, sent once, read back; and never a number Fisker's launcher doesn't know while it can read it. */
class ScreenSleepTest {
    @get:Rule val paparazzi = Paparazzi()
    private val context by lazy { KeptSettings(paparazzi.context) }
    private val car = FakeCar()
    /** What Fisker's launcher is on this pretend car. */
    private var launcher = FiskerLauncher.State.REMOVED
    private var version: String? = "APK-1.1.51-RC193"
    private var takes = true

    @Before fun start() {
        car.install()
        VhalBridge.ownerBuild = { true }
        car.values[ScreenSleep.GET] = "7200"
        car.onSet = { n, v -> if (n == ScreenSleep.SET && takes) car.values[ScreenSleep.GET] = v }
        ScreenSleep.resetForTest()
        ScreenSleep.sleep = { car.clock += it }
        ScreenSleep.launcherState = { launcher }; ScreenSleep.launcherVersion = { version }; ScreenSleep.here = { true }
    }
    @After fun end() { car.uninstall(); ScreenSleep.resetForTest(); OwnerPreview.setNewControlsForTest(false) }

    private val W = VhalBridge.WriteRules

    // ---- the bridge's list

    @Test fun theTwoPropertiesAndTheFixedList() {
        val get = VhalProps.byName.getValue(ScreenSleep.GET); val set = VhalProps.byName.getValue(ScreenSleep.SET)
        assertEquals(557845015, get.id); assertEquals(557845016, set.id)
        for (p in listOf(get, set)) { assertEquals("I", p.t); assertTrue(p.global); assertFalse("not an ordinary command: Car data and the rest can't set it", W.writable(p)) }
        assertEquals(10, W.SLEEP_VALUES.first()); assertEquals(24 * 3600, W.SLEEP_VALUES.last()); assertEquals(W.SLEEP_VALUES.sorted().distinct(), W.SLEEP_VALUES)
        assertTrue(W.SLEEP_VALUES.containsAll(ScreenSleep.OLDER + ScreenSleep.NEWER))
        assertEquals("SETI 557845016 300", W.sleepCommand(300))
    }

    @Test fun onlyTheseInParkAndOnlyWhereItMayBeTried() {
        assertFalse("not before its test in the car", ScreenSleep.CONFIRMED)
        for (v in listOf(-1, 0, 5, 45, 29, 86401, 65536)) assertTrue("$v", VhalBridge.writeSleep(v) is VhalBridge.Result.Err)
        for (g in listOf(null, Gear.D, Gear.R, Gear.N, Gear.UNKNOWN)) { VhalBridge.gear = { g }; assertTrue("$g", VhalBridge.writeSleep(300) is VhalBridge.Result.Err) }
        VhalBridge.gear = { Gear.P }
        VhalBridge.ownerBuild = { false }; assertTrue("the public build, the testers', the switch off", VhalBridge.writeSleep(300) is VhalBridge.Result.Err)
        VhalBridge.ownerBuild = { true }
        VhalBridge.demo = { true }; assertTrue(VhalBridge.writeSleep(300) is VhalBridge.Result.Err); VhalBridge.demo = { false }
        VhalBridge.onMainThread = { true }; assertTrue(VhalBridge.writeSleep(300) is VhalBridge.Result.Err); VhalBridge.onMainThread = { false }
        VhalBridge.flashing = { true }; assertTrue(VhalBridge.writeSleep(300) is VhalBridge.Result.Err); VhalBridge.flashing = { false }
        assertEquals(emptyList<String>(), car.sets)
        assertTrue(VhalBridge.writeSleep(300).isOk); assertEquals(listOf("SETI 557845016 300"), car.sets)
    }

    /** The one switch of the owner's car, asked by the setting and by the bridge alike. */
    @Test fun theSwitchForNewControls() {
        assertEquals(BuildConfig.OWNER_PREVIEW_FEATURES && BuildConfig.NOVA_ICC_TEST, ScreenSleep.offeredHere)
        assertFalse(ScreenSleep.mayChange)
        OwnerPreview.setNewControlsForTest(true); assertEquals(OwnerPreview.untriedCommands, ScreenSleep.mayChange)
        val bridge = File("src/main/java/org/oceanlive/nova/icc/VhalBridge.kt").readText()
        assertTrue("WriteRules.checkSleep(value, gear(), demo(), ScreenSleep.CONFIRMED || ownerBuild())" in bridge)
    }

    @Test fun oneWriterAlone() {
        val src = File("src/main/java").walkTopDown().filter { it.extension == "kt" }.associate { it.name to it.readText() }
        assertEquals(listOf("ScreenSleep.kt"), src.filter { (n, t) -> n != "VhalBridge.kt" && "writeSleep(" in t }.keys.toList())
        assertEquals("the number is on one list and in the car's own", setOf("VhalBridge.kt", "VhalProps.kt"), src.filter { "FISKER_SET_ENERGY_SAVING_MODE" in it.value }.keys)
        assertEquals("Fisker's launcher only comes back through the check", listOf("FiskerLauncher.kt"),
            src.filter { (n, t) -> n != "VhalBridge.kt" && Regex("""\bVhalBridge\.fiskerLauncher\(\w""").containsMatchIn(t) }.keys.toList())
        // CoastPlay's settings door knows nothing of it
        assertFalse(src.getValue("SettingsProvider.kt").contains("leep"))
    }

    // ---- what is shown and offered

    @Test fun anyNumberTheCarHas() {
        assertEquals(listOf("10 s", "30 s", "1 min", "2 min", "5 min", "10 min", "15 min", "30 min", "1 h", "2 h", "4 h", "8 h", "12 h", "24 h"), ScreenSleep.STEPS.map { ScreenSleep.label(it) })
        assertEquals("1 min 30 s", ScreenSleep.label(90)); assertEquals("1 h 30 min", ScreenSleep.label(5400)); assertEquals("0 s", ScreenSleep.label(0))
        assertEquals(1800, ScreenSleep.seconds("1800")); assertEquals(1800, ScreenSleep.seconds(" 1800.0 ")); assertNull(ScreenSleep.seconds("")); assertNull(ScreenSleep.seconds("-1")); assertNull(ScreenSleep.seconds(null))
    }

    @Test fun withFiskersLauncherItsOwnTimesAlone() {
        assertEquals(listOf(30, 7200, 86400), ScreenSleep.offered(7200, reads = true, own = ScreenSleep.NEWER))
        assertEquals(listOf(30, 300, 7200, 86400), ScreenSleep.offered(300, reads = true, own = ScreenSleep.NEWER))
        assertEquals("software 2.2 has others", listOf(10, 1800, 86400), ScreenSleep.offered(1800, reads = true, own = ScreenSleep.OLDER))
        assertEquals("not known which: the one both have", listOf(300, 86400), ScreenSleep.offered(300, reads = true, own = null))
        assertEquals(ScreenSleep.STEPS, ScreenSleep.offered(300, reads = false, own = ScreenSleep.NEWER))
        assertEquals("a number of the car's own is among them", ScreenSleep.STEPS.size + 1, ScreenSleep.offered(45, reads = false, own = null).size)
        // hidden or gone it reads nothing; switched off it may be switched on again, and not known is not hidden
        assertEquals(setOf(FiskerLauncher.State.REMOVED, FiskerLauncher.State.UNINSTALLED), FiskerLauncher.State.entries.filterNot { ScreenSleep.launcherReads(it) }.toSet())
        assertTrue(ScreenSleep.launcherReads(null))
    }

    @Test fun whichThreeItKnows() {
        for ((v, own) in mapOf("APK-1.1.47" to ScreenSleep.OLDER, "ICC390C49-APK-1.1.49-RC81" to ScreenSleep.OLDER, "APK-1.1.51-RC193" to ScreenSleep.NEWER, "1.1.52" to ScreenSleep.NEWER))
            for (before in listOf(null, 10, 30, 86400)) assertEquals("$v $before", own, ScreenSleep.ownTimes(v, before))
        for (v in listOf(null, "", "APK-1.1.50-RC154", "2.6")) {
            assertNull("$v", ScreenSleep.ownTimes(v, null)); assertNull("both have it", ScreenSleep.ownTimes(v, 86400))
            assertEquals(ScreenSleep.OLDER, ScreenSleep.ownTimes(v, 1800)); assertEquals(ScreenSleep.NEWER, ScreenSleep.ownTimes(v, 30))
        }
    }

    @Test fun minusAndPlus() {
        val s = ScreenSleep.Shown(now = 45, asked = true, reads = false)
        assertEquals(60, s.step(up = true)); assertEquals(30, s.step(up = false))
        assertEquals("a run of taps goes on from the last one", 120, s.copy(wanted = 60).step(up = true))
        assertNull(ScreenSleep.Shown(now = 86400, reads = false).step(up = true)); assertNull(ScreenSleep.Shown(now = 10, reads = false).step(up = false))
        assertNull("nothing before the car's own is known", ScreenSleep.Shown().step(up = true))
        assertTrue(ScreenSleep.Shown(now = 300, own = ScreenSleep.NEWER).foreign); assertFalse(ScreenSleep.Shown(now = 30, own = ScreenSleep.NEWER).foreign)
        assertFalse("nobody reads it", ScreenSleep.Shown(now = 300, own = ScreenSleep.NEWER, reads = false).foreign)
    }

    // ---- a change

    @Test fun readFirstSentOnceReadBack() {
        assertEquals(Outcome.Done(300), ScreenSleep.set(context, 300))
        assertEquals(listOf("SETI 557845016 300"), car.sets)
        assertTrue("the car's own time comes first", car.sent.indexOf("GETI 557845015") < car.sent.indexOf(car.sets[0]))
        assertTrue("and once more after it", car.sent.last() == "GETI 557845015")
        car.sent.clear()
        assertEquals("it has it already: nothing is sent", Outcome.Done(300), ScreenSleep.set(context, 300)); assertEquals(emptyList<String>(), car.sets)
    }

    @Test fun theCarKeptItsOldOne() {
        takes = false
        val from = car.clock
        val o = ScreenSleep.set(context, 300)
        assertEquals(Outcome.Kept(7200), o); assertEquals("once, not again and again", 1, car.sets.size)
        assertTrue("within a few seconds", car.clock - from in 1_000..8_000)
        assertEquals("The car kept 2 h. It didn't take the new time", ScreenSleep.words(o))
        // the number is the car's still, so the launcher can come back at once
        launcher = FiskerLauncher.State.REMOVED; car.sent.clear()
        assertEquals("back", ScreenSleep.beforeLauncher(context, { it }) { "back" }); assertEquals(emptyList<String>(), car.sets)
    }

    @Test fun nothingIsSentBlind() {
        car.values.remove(ScreenSleep.GET)
        assertTrue(ScreenSleep.set(context, 300) is Outcome.No); assertEquals(emptyList<String>(), car.sets)
        car.values[ScreenSleep.GET] = "7200"
        car.onSet = { n, _ -> if (n == ScreenSleep.SET) car.values.remove(ScreenSleep.GET) }
        assertEquals(Outcome.NotRead, ScreenSleep.set(context, 300)); assertEquals(1, car.sets.size)
    }

    /** The bridge went away: nothing went out, it says so, and the number before is still known to be Driftwood's. */
    @Test fun aBridgeThatIsGoneChangesNothing() {
        assertEquals(Outcome.Done(1800), ScreenSleep.set(context, 1800)); car.sets.size.let { assertEquals(1, it) }
        val there = VhalBridge.transport
        for (gone in listOf(java.net.ConnectException("refused"), java.io.IOException("reset"))) {
            // it answers the first look, and not when the time would go out
            VhalBridge.transport = VhalBridge.Transport { l -> if (l.startsWith("SETI")) { VhalBridge.transport = VhalBridge.Transport { throw gone }; throw gone } else there.exchange(l) }
            val o = ScreenSleep.set(context, 3600)
            if (gone is java.net.ConnectException) assertEquals(Outcome.No("Nothing was changed. ${ScreenSleep.NO_BRIDGE}"), o) else assertEquals("it may have gone out", Outcome.NotRead, o)
            VhalBridge.transport = there; VhalBridge.recheck()
            // 30 min is Driftwood's own still, and not one of this launcher's: never taken for the car's, and never good enough
            assertEquals("1800", car.values[ScreenSleep.GET]); car.sent.clear()
            assertEquals("back", ScreenSleep.beforeLauncher(context, { it }) { "back" }); assertEquals("7200", car.values[ScreenSleep.GET])
            assertEquals(Outcome.Done(1800), ScreenSleep.set(context, 1800))
        }
        // no bridge at all: refused before anything is sent
        VhalBridge.transport = VhalBridge.Transport { throw java.net.ConnectException("refused") }; VhalBridge.recheck()
        val r = VhalBridge.writeSleep(300) as VhalBridge.Result.Err
        assertFalse(r.message, VhalBridge.unanswered(r.message)); assertEquals("Nothing was changed. ${ScreenSleep.NO_BRIDGE}", ScreenSleep.refusal(r.message))
    }

    /** What the car had before Driftwood: a time of this launcher's, and never one Driftwood may have sent. */
    @Test fun whatIsKeptAsTheCarsOwn() {
        val new = ScreenSleep.NEWER; val old = ScreenSleep.OLDER; val none = emptySet<Int>()
        for (now in ScreenSleep.STEPS + listOf(0, 45)) for (had in listOf(null, 10, 30, 1800, 7200, 86400)) for (own in listOf(new, old, null)) {
            assertFalse("Driftwood's", ScreenSleep.worthKeeping(now, had, setOf(now, 300), own))
            if (ScreenSleep.worthKeeping(now, had, none, own)) {
                assertTrue("$now", now in new || now in old); if (own != null) assertTrue("$now $own", now in own)
                // not known which launcher: never one of the other list over what is there
                if (own == null && had != null && had != 86400) assertEquals("$now over $had", had in old, now in old && now != 86400)
                if (now == 86400) assertTrue("$had", had == null || (own != null && had !in own))
            }
        }
        assertTrue(ScreenSleep.worthKeeping(7200, null, none, null)); assertTrue(ScreenSleep.worthKeeping(1800, 86400, none, null))
        assertTrue("the launcher's version is known by now", ScreenSleep.worthKeeping(7200, 1800, none, new)); assertFalse(ScreenSleep.worthKeeping(1800, 7200, none, new))
    }

    /** The page may be old: what counts is the launcher as it is when the number would go out. */
    @Test fun aLauncherThatCameBackMeanwhile() {
        launcher = FiskerLauncher.State.INSTALLED
        for (v in ScreenSleep.STEPS - ScreenSleep.NEWER) assertTrue("$v", ScreenSleep.set(context, v) is Outcome.No)
        assertEquals(emptyList<String>(), car.sets)
        assertEquals(Outcome.Done(30), ScreenSleep.set(context, 30))
        version = null; car.values[ScreenSleep.GET] = "86400"
        // (what the car had at first tells: 2 h is a newer launcher's)
        assertEquals(Outcome.Done(7200), ScreenSleep.set(context, 7200))
    }

    @Test fun whyNotInADriversWords() {
        VhalBridge.gear = { Gear.D }; assertEquals(Outcome.No("Only in Park"), ScreenSleep.set(context, 300))
        VhalBridge.gear = { Gear.P }; VhalBridge.ownerBuild = { false }
        assertEquals(Outcome.No("To change it, ${OwnerPreview.newControlsOff}"), ScreenSleep.set(context, 300))
        assertEquals(emptyList<String>(), car.sets)
    }

    // ---- before Fisker's launcher comes back

    @Test fun whatHasToHappenFirst() {
        val new = ScreenSleep.NEWER; val old = ScreenSleep.OLDER
        assertEquals("nobody touched it", Back.Go, ScreenSleep.back(7200, new, null, false))
        for (own in listOf(new, old, null)) assertEquals("24 h is every launcher's", Back.Go, ScreenSleep.back(86400, own, 30, true))
        assertEquals("what the car had", Back.Put(7200), ScreenSleep.back(300, new, 7200, true))
        assertEquals("a time of the launcher's own that isn't this one's", Back.Put(30), ScreenSleep.back(10, new, null, true))
        assertEquals("not even when the car had it before", Back.Put(7200), ScreenSleep.back(1800, new, 1800, true))
        assertEquals("the nearest it knows", Back.Put(7200), ScreenSleep.back(3600, new, null, true)); assertEquals(Back.Put(1800), ScreenSleep.back(600, old, null, true))
        assertEquals("not known which: what the car had, else what all know", Back.Put(1800), ScreenSleep.back(300, null, 1800, true)); assertEquals(Back.Put(86400), ScreenSleep.back(300, null, null, true))
        assertEquals("another install of Driftwood may have set it", Back.Put(30), ScreenSleep.back(60, new, null, false)); assertEquals(Back.Put(7200), ScreenSleep.back(1800, new, 1800, false))
        assertEquals("not known which, and not Driftwood's: as ever", Back.Go, ScreenSleep.back(45, null, null, false)); assertEquals(Back.Go, ScreenSleep.back(1800, null, 1800, false))
        assertEquals(Back.Go, ScreenSleep.back(null, new, null, false)); assertEquals("changed before, and not read now", Back.Stop, ScreenSleep.back(null, new, 7200, true))
        // a launcher whose times are known comes back at one of those and nothing else, whoever set the number and whatever came before
        for (now in ScreenSleep.STEPS + listOf(45, 0)) for (own in listOf(new, old)) for (before in listOf(null, 10, 30, 1800, 7200, 86400)) for (touched in listOf(true, false))
            when (val b = ScreenSleep.back(now, own, before, touched)) {
                Back.Go -> assertTrue("$now $own $before", now in own)
                is Back.Put -> { assertTrue("$now $own $before", b.seconds in own); assertFalse(now in own) }
                Back.Stop -> assertTrue("only when it isn't read", false)
            }
        // a build without the setting, in a car it never touched: as it always was
        for (now in ScreenSleep.STEPS + listOf(45, 0, null)) for (own in listOf(new, old, null)) assertEquals(Back.Go, ScreenSleep.back(now, own, null, touched = false, here = false))
    }

    /** After a reinstall nothing is known any more, and the car may have a time of the other list from the Driftwood before. */
    @Test fun aNumberFromAnInstallBefore() {
        car.values[ScreenSleep.GET] = "1800"
        assertEquals("back", ScreenSleep.beforeLauncher(context, { it }) { assertEquals("7200", car.values[ScreenSleep.GET]); "back" })
        assertEquals(listOf("SETI 557845016 7200"), car.sets)
    }

    /** The public and the testers' build can't set a time: they never send one, and never point to a switch they don't have. */
    @Test fun aBuildWithoutTheSetting() {
        // the owner's build set it, and this one was installed over it
        assertEquals(Outcome.Done(300), ScreenSleep.set(context, 300)); car.sent.clear()
        ScreenSleep.here = { false }; VhalBridge.ownerBuild = { false }
        var back = false
        val why = ScreenSleep.beforeLauncher(context, { it }) { back = true; "" }
        assertFalse(back); assertEquals(emptyList<String>(), car.sets)
        assertTrue(why, "stays hidden" in why && "The car has 5 min" in why && "Set 2 h with the Driftwood that has Screen sleep time" in why && "Developer tools" !in why)
        // a time the launcher knows, or 24 h: it comes back
        for (v in listOf("30", "86400")) { car.values[ScreenSleep.GET] = v; assertEquals("back", ScreenSleep.beforeLauncher(context, { it }) { "back" }) }
    }

    // ---- the launcher came back without Driftwood

    @Test fun aFiskerUpdateBroughtItBack() {
        assertEquals(Outcome.Done(300), ScreenSleep.set(context, 300)); car.sent.clear()
        // hidden still, or gone: the driver's own time stays
        for (s in listOf(FiskerLauncher.State.REMOVED, FiskerLauncher.State.UNINSTALLED, FiskerLauncher.State.UNKNOWN)) { launcher = s; assertTrue("$s", ScreenSleep.mend(context)); assertEquals(emptyList<String>(), car.sets) }
        launcher = FiskerLauncher.State.INSTALLED
        // not out of Park and not without an answer, but later
        for (g in listOf(null, Gear.D, Gear.UNKNOWN)) { VhalBridge.gear = { g }; assertFalse("$g", ScreenSleep.mend(context)) }; VhalBridge.gear = { Gear.P }
        val was = car.values.remove(ScreenSleep.GET); assertFalse(ScreenSleep.mend(context)); car.values[ScreenSleep.GET] = was!!
        VhalBridge.demo = { true }; assertFalse(ScreenSleep.mend(context)); VhalBridge.demo = { false }
        assertEquals(emptyList<String>(), car.sets)
        // then once, and it says so
        assertTrue(ScreenSleep.mend(context)); assertEquals(listOf("SETI 557845016 7200"), car.sets)
        assertEquals("Set to 2 h for Fisker's launcher", ScreenSleep.shown.value.note)
        assertTrue(ScreenSleep.mend(context)); assertEquals("not again", 1, car.sets.size)
    }

    /** A time that isn't Driftwood's is left alone, and a car that keeps its own isn't asked again and again. */
    @Test fun whatIsNotDriftwoodsStays() {
        launcher = FiskerLauncher.State.INSTALLED; car.values[ScreenSleep.GET] = "45"
        assertTrue(ScreenSleep.mend(context)); assertEquals(emptyList<String>(), car.sets)
        launcher = FiskerLauncher.State.REMOVED; car.values[ScreenSleep.GET] = "7200"
        assertEquals(Outcome.Done(300), ScreenSleep.set(context, 300)); car.sent.clear()
        launcher = FiskerLauncher.State.INSTALLED; takes = false
        assertTrue(ScreenSleep.mend(context)); assertEquals(1, car.sets.size)
        VhalBridge.ownerBuild = { false }; car.sent.clear(); assertTrue("the switch is off: nothing is even read", ScreenSleep.mend(context)); assertEquals(emptyList<String>(), car.sent)
        // asked at each look for the launcher, the first one when Driftwood starts
        val strip = File("src/main/java/org/oceanlive/nova/icc/ClimateOverlay.kt").readText()
        assertTrue("ScreenSleep.launcherSeen(app, st)" in strip.substringAfter("fun refreshLauncher(").substringBefore("\n    }\n"))
        assertTrue("if (launcherState.value == null) refreshLauncher(app)" in strip.substringAfter("fun start(context: Context) {"))
    }

    /** The whole way: the launcher is hidden, the time is changed, the launcher comes back. */
    @Test fun itComesBackOnlyAfterTheReadBack() {
        assertEquals(Outcome.Done(300), ScreenSleep.set(context, 300)); car.sent.clear()
        val shell = mutableListOf<String>()
        VhalBridge.transport = object : VhalBridge.Transport {
            override fun exchange(line: String): String { car.sent += line; return car.reply(line) }
            override fun exchangeReply(line: String): List<String> {
                shell += line
                assertEquals("the car says so before", "7200", car.values[ScreenSleep.GET])
                return listOf("OK exit=0", if ("unhide" in line) FiskerLauncher.SHOWN_LINE else FiskerLauncher.HIDDEN_LINE)
            }
        }
        assertEquals(FiskerLauncher.Outcome.Done(FiskerLauncher.Command.BRING_BACK), FiskerLauncher.run(context, FiskerLauncher.Command.BRING_BACK))
        assertEquals(listOf("SETI 557845016 7200"), car.sets); assertEquals(1, shell.size)

        // the car doesn't take it: the launcher stays hidden and it says why
        assertEquals(Outcome.Done(300), ScreenSleep.set(context, 300)); shell.clear(); takes = false
        val o = FiskerLauncher.run(context, FiskerLauncher.Command.BRING_BACK)
        assertTrue("$o", o is FiskerLauncher.Outcome.Refused && "stays hidden" in FiskerLauncher.message(o) && "2 h couldn't be set" in FiskerLauncher.message(o))
        assertEquals(emptyList<String>(), shell)
        // its number can't be read, or it mayn't be set now: the same
        val was = car.values.remove(ScreenSleep.GET)
        assertTrue(FiskerLauncher.run(context, FiskerLauncher.Command.BRING_BACK) is FiskerLauncher.Outcome.Refused); car.values[ScreenSleep.GET] = was!!
        takes = true; VhalBridge.ownerBuild = { false }
        assertTrue(FiskerLauncher.run(context, FiskerLauncher.Command.BRING_BACK) is FiskerLauncher.Outcome.Refused)
        assertEquals(emptyList<String>(), shell)
    }

    /** A car whose time Driftwood never touched: bringing the launcher back is what it was, with nothing sent. */
    @Test fun withoutAChangeNothingIsDifferent() {
        VhalBridge.ownerBuild = { false }; ScreenSleep.here = { false }
        for (known in listOf(null, "APK-1.1.49-RC81", "APK-1.1.51-RC193")) for (v in listOf("30", "7200", "86400", "10", "1800", "0", "45", "60", "300", "3600", null)) {
            context.getSharedPreferences("nova", 0).edit().clear().commit(); version = known
            if (v == null) car.values.remove(ScreenSleep.GET) else car.values[ScreenSleep.GET] = v
            assertEquals("$known $v", "back", ScreenSleep.beforeLauncher(context, { it }) { "back" })
        }
        assertEquals("hiding it asks nothing", 0, car.sets.size)
        car.sent.clear(); FiskerLauncher.run(context, FiskerLauncher.Command.REMOVE); assertFalse(car.sent.any { "55784501" in it })
    }

    // ---- the words

    @Test fun plainWords() {
        val off = OwnerPreview.NEW_CONTROLS_OFF
        fun lines(s: ScreenSleep.Shown, may: Boolean = true, parked: Boolean = true) = ScreenSleepText.lines(s, may, parked, off)
        val hidden = ScreenSleep.Shown(now = 300, asked = true, reads = false, own = ScreenSleep.NEWER)
        // as long as it isn't one of Fisker's: what to do before its launcher can come back without Driftwood
        val before = "Before a factory reset or a Fisker update, choose 30 s, 2 h or 24 h"
        assertEquals(listOf(before, ScreenSleepText.BATTERY), lines(hidden)); assertTrue(before in lines(hidden, may = false))
        for (v in ScreenSleep.NEWER) assertEquals(listOf(ScreenSleepText.BATTERY), lines(hidden.copy(now = v))); assertTrue("at the tap already", before in lines(hidden.copy(now = 30, wanted = 60)))
        assertEquals("Before a factory reset or a Fisker update, choose 10 s, 30 min or 24 h", ScreenSleepText.beforeReset(hidden.copy(own = ScreenSleep.OLDER)))
        assertEquals("Before a factory reset or a Fisker update, choose 24 h", ScreenSleepText.beforeReset(hidden.copy(own = null))); assertNull(ScreenSleepText.beforeReset(ScreenSleep.Shown()))
        val help = File("src/main/assets/help/nova_help.json").readText()
        assertTrue("$before (10 s, 30 min or 24 h on older software)" in help)
        for (s in FiskerLauncher.State.entries + null) {
            assertEquals("$s", s == FiskerLauncher.State.REMOVED || s == FiskerLauncher.State.UNINSTALLED, org.oceanlive.nova.ui.sleepWarning(s, offered = true)); assertFalse(org.oceanlive.nova.ui.sleepWarning(s, offered = false))
        }
        assertTrue("always said", listOf(hidden, ScreenSleep.Shown(), hidden.copy(note = "x")).all { ScreenSleepText.BATTERY in lines(it) } && "12 V battery" in ScreenSleepText.BATTERY)
        assertEquals("Change it in Park", lines(hidden, parked = false).first()); assertEquals("To change it, $off", lines(hidden, may = false).first())
        assertEquals(ScreenSleep.NO_BRIDGE, lines(ScreenSleep.Shown(asked = true)).first()); assertEquals("Sending 10 min", lines(hidden.copy(wanted = 600)).first())
        assertEquals("The car kept 5 min. It didn't take the new time", lines(hidden.copy(note = ScreenSleep.words(Outcome.Kept(300)))).first())
        assertTrue(ScreenSleepText.FISKERS in lines(hidden.copy(reads = true, now = 30, own = ScreenSleep.NEWER)))
        lines(hidden.copy(reads = true)).let { l -> assertTrue(l.any { "5 min" in it && "own times" in it }); assertFalse("not both", before in l) }
        assertEquals("5 min", ScreenSleepText.value(hidden)); assertEquals("10 min", ScreenSleepText.value(hidden.copy(wanted = 600))); assertEquals("…", ScreenSleepText.value(ScreenSleep.Shown()))
    }
}
