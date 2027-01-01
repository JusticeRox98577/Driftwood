package org.oceanlive.nova.media

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oceanlive.nova.icc.FiskerLauncher
import org.oceanlive.nova.icc.VhalBridge
import org.oceanlive.nova.icc.VhalBridge.WriteRules
import org.oceanlive.nova.icc.VhalProps
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.media.SoundRules.Area
import org.oceanlive.nova.media.SoundRules.Settings
import org.oceanlive.nova.media.SoundRules.Tones
import org.oceanlive.nova.ui.KeptSettings

/** The car's sound as it goes out: only where it may, only what changed, and back to the driver's own whatever stops it. */
class CarSoundTest {
    private val calls = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val sent = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val sets get() = synchronized(sent) { sent.filter { it.startsWith("SET") } }
    private val context = KeptSettings(android.content.ContextWrapper(null))
    @Volatile private var broken = false
    @Volatile private var up = true
    @Volatile private var drives = false
    /** What the amplifier reads for the outer tones (null: the car has no such reading), and whether it takes them. */
    @Volatile private var outer: String? = null
    @Volatile private var takes = true
    /** What it reads for surround. */
    @Volatile private var surround: String? = "0"

    @Before fun car() {
        VhalBridge.resetForTest(); fresh()
        VhalBridge.gear = { Gear.P }
        VhalBridge.transport = VhalBridge.Transport { l -> if (!up) throw java.net.ConnectException("refused"); sent += l
            if (l.startsWith("SET")) (if (takes || SUB !in l && HIGH !in l) "OK" else "ERR no") else if ("557847228" in l || "557847229" in l) outer?.let { "OK $it" } ?: "ERR no such property" else if ("$SURROUND" in l) surround?.let { "OK $it" } ?: "ERR no such property" else "OK 0" }
    }
    @After fun away() { CarSound.forgetForTest(); VhalBridge.resetForTest() }

    /** Driftwood as it starts: it knows nothing any more, but what is kept is kept. */
    private fun fresh(here: Boolean = false) {
        CarSound.forgetForTest(); CarSound.launcher = { FiskerLauncher.State.REMOVED }; CarSound.startLookMs = 5L
        CarSound.make = { object : CarSound.Effects {
            override fun level(band: Int, level: Int) { if (broken) error("gone"); calls += "band$band=$level" }
            override fun balance(value: Int) { calls += "balance=$value" }
            override fun fade(value: Int) { calls += "fade=$value" }
        } }
        if (here) CarSound.setForPreview(CarSound.State(here = true))
    }
    private fun five() = CarSound.setForPreview(CarSound.flow.value.copy(here = true, five = true))
    private fun set(s: Settings): String? { var why: String? = null; CarSound.set(context, { s }) { why = it }; CarSound.settleForTest(); return why }
    private fun clear() { calls.clear(); sent.clear() }
    private fun soon(what: String = "", ok: () -> Boolean) { val t = System.currentTimeMillis(); while (!ok()) { assertTrue("$what $calls $sets", System.currentTimeMillis() - t < 5_000); Thread.sleep(5) } }
    private fun kept() = SoundRules.decode(context.getSharedPreferences("nova", 0).getString(CarSound.KEY, null))
    /** The words on the page about the last change, once the amplifier was looked at. */
    private fun kept(what: String?) { soon("$what, not ${CarSound.flow.value.kept}") { CarSound.flow.value.kept == what } }

    /** Every build has it: the page's own keys ask for no switch. */
    @Test fun everyBuildHasIt() {
        for (build in listOf(true, false)) { VhalBridge.ownerBuild = { build }; five(); clear()
            assertNull(set(Settings(Tones(sub = if (build) 3 else 4, bass = if (build) 4 else 5), Area.DRIVER.place, build))); assertEquals(2, sets.size); assertTrue(calls.isNotEmpty()) }
    }

    @Test fun onlyWhatChanged() {
        assertNull(set(Settings(Tones(bass = 4)))); assertEquals(listOf("band0=4", "band1=0", "band2=0", "balance=0", "fade=0"), calls.toList())
        clear(); set(Settings(Tones(bass = 4), Area.DRIVER.place)); assertEquals(listOf("balance=-10", "fade=10"), calls.toList())
        clear(); set(Settings(Tones(bass = 4), Area.DRIVER.place)); assertTrue(calls.isEmpty())
        clear(); set(CarSound.flow.value.settings.reset(five = false)); assertEquals(listOf("band0=0", "balance=0", "fade=0"), calls.toList()); assertEquals(Settings(mine = Tones(bass = 4)), CarSound.flow.value.settings)
        assertEquals("the driver's own stays one tap away", Tones(bass = 4), CarSound.flow.value.settings.mine)
        assertTrue("surround wasn't chosen, and this car has no outer tones: no signal goes out", sets.isEmpty())
    }

    @Test fun nothingWithFiskersLauncherOnTheScreen() {
        fun no(): String? { CarSound.move(context) { Settings(Tones(bass = 2)) }; return set(Settings(Tones(bass = 4), surround = true)) }
        for (st in listOf(FiskerLauncher.State.INSTALLED, null)) { CarSound.launcher = { st }; assertNotNull("$st", no()); assertEquals("as it was", Settings(), CarSound.flow.value.settings) }
        CarSound.launcher = { FiskerLauncher.State.REMOVED }
        VhalBridge.demo = { true }; assertTrue("Demo" in no()!!)
        assertTrue(calls.isEmpty() && sets.isEmpty()); assertNull(kept())
    }

    // ---- while a finger drags ----

    /** A second of dragging: the first step at once, then one in a quarter of a second at most, always the latest; the end is what is kept. */
    @Test fun fourTimesASecondWhileAFingerDrags() {
        set(Settings()); clear()
        val began = System.nanoTime(); var steps = 0
        while (System.nanoTime() - began < 1_000_000_000L) { val l = steps++ % 21 - 10; CarSound.move(context) { Settings(Tones(mid = l)) }; Thread.sleep(4) }
        val during = calls.toList(); assertTrue("$steps steps, sent $during", steps > 50 && during.size in 2..6); assertNull("nothing is kept yet", kept()!!.mine)
        assertEquals("the page is where the finger is", (steps - 1) % 21 - 10, CarSound.flow.value.settings.tones.mid)
        assertNull(set(Settings(Tones(mid = 7)))); assertEquals("band1=7", calls.last()); assertEquals(Tones(mid = 7), kept()!!.tones)
        val n = calls.size; Thread.sleep(300); CarSound.settleForTest(); assertEquals("nothing comes after the end", n, calls.size)
    }

    /** It isn't taken: one try under a finger, not four a second, and the end of the drag says why and puts the page back. */
    @Test fun aDragThatIsntTaken() {
        set(Settings(Tones(bass = 2))); clear(); broken = true
        var asked = 0; CarSound.launcher = { asked++; FiskerLauncher.State.REMOVED }; CarSound.clock = { 1_000_000_000L * asked }
        for (l in 3..9) { CarSound.move(context) { Settings(Tones(bass = l)) }; CarSound.settleForTest(); Thread.sleep(10) }
        assertEquals("the launcher is looked for once a finger", 1, asked)
        assertEquals(CarSound.FAILED, set(Settings(Tones(bass = 9)))); assertEquals(2, CarSound.flow.value.settings.tones.bass); assertEquals(2, kept()!!.tones.bass)
    }

    /** Two sliders at once, each told only of its own: both are heard and kept, whichever finger lifts first. */
    @Test fun twoFingers() {
        set(Settings()); clear()
        fun bass(l: Int): (Settings) -> Settings = { it.copy(tones = it.tones.copy(bass = l)) }
        fun treble(l: Int): (Settings) -> Settings = { it.copy(tones = it.tones.copy(treble = l)) }
        for (l in 1..6) { CarSound.move(context, bass(l)); CarSound.move(context, treble(-l)) }
        CarSound.set(context, bass(6)); CarSound.set(context, treble(-6)); CarSound.settleForTest()
        assertEquals(Tones(bass = 6, treble = -6), kept()!!.tones); assertEquals("band0=6", calls.last { "band0" in it }); assertEquals("band2=-6", calls.last { "band2" in it })
        // one stays down while the other lifts
        CarSound.move(context, bass(1)); CarSound.move(context, treble(1)); CarSound.set(context, bass(2)); CarSound.move(context, treble(2)); CarSound.set(context, treble(3)); CarSound.settleForTest()
        assertEquals(Tones(bass = 2, treble = 3), kept()!!.tones)
    }

    /** A preset tapped while another finger drags: the slider goes on from there. */
    @Test fun aPresetDuringADrag() {
        set(Settings()); clear(); val night = SoundRules.Preset.NIGHT.tones.on(false)
        CarSound.move(context) { it.copy(tones = it.tones.copy(treble = 3)) }
        CarSound.set(context, { SoundRules.choose(it, SoundRules.Preset.NIGHT.ordinal, false) }); assertEquals(night, CarSound.flow.value.settings.tones); CarSound.settleForTest(); assertEquals(night, kept()!!.tones); assertNull(kept()!!.mine)
        CarSound.move(context) { it.copy(tones = it.tones.copy(treble = 4)) }; CarSound.set(context, { it.copy(tones = it.tones.copy(treble = 4)) }); CarSound.settleForTest()
        assertEquals(night.copy(treble = 4), kept()!!.tones); assertEquals(kept()!!.tones, kept()!!.mine); Thread.sleep(300); CarSound.settleForTest(); assertEquals("band2=4", calls.last())
    }

    // ---- the outer two ----

    /** Exactly these two signals and 0 to 20: the level plus 10. In any gear, as the volume. */
    @Test fun theOuterTonesValues() {
        assertEquals(listOf(557847181, 557847182), listOf(WriteRules.SUB_BASS_SET, WriteRules.HIGH_TREBLE_SET).map { VhalProps.byName.getValue(it).id })
        for (n in listOf(WriteRules.SUB_BASS_SET, WriteRules.HIGH_TREBLE_SET)) {
            for (l in -10..10) { assertNull("$l", WriteRules.checkTone(n, l, demo = false)); assertEquals("SETI ${VhalProps.byName.getValue(n).id} ${l + 10}", WriteRules.toneCommand(n, l)) }
            for (l in listOf(-11, 11, 100)) assertNotNull("$l", WriteRules.checkTone(n, l, demo = false))
            assertNotNull(WriteRules.checkTone(n, 0, demo = true))
            for (v in listOf("21", "-1", "x")) assertNotNull("any other way it is written: $v", WriteRules.checkProp(VhalProps.byName.getValue(n), v, Gear.P))
        }
        for (other in listOf("FISKER_BUS1_ICC_LOFRQAUDIOSET", WriteRules.VOLUME_SET, WriteRules.CHIME_VOLUME_SET, WriteRules.ALERT_VOLUME_SET, WriteRules.SURROUND_SET)) assertNotNull(other, WriteRules.checkTone(other, 0, demo = false))
        for (p in listOf<() -> Unit>({ VhalBridge.demo = { true } }, { VhalBridge.onMainThread = { true } })) { p(); assertFalse(VhalBridge.writeTone(WriteRules.SUB_BASS_SET, 3).isOk) }
        assertTrue(sets.isEmpty())
    }

    @Test fun fiveTonesOnTheBiggestSoundSystem() {
        five(); VhalBridge.gear = { Gear.D }
        assertNull(set(Settings(Tones(sub = 4, bass = 6, high = -3)))); assertEquals(listOf("SETI $SUB 14", "SETI $HIGH 7"), sets); assertTrue("band0=6" in calls)
        clear(); assertNull(set(Settings(Tones(sub = 5, bass = 6, high = -3)))); assertEquals(listOf("SETI $SUB 15"), sets); assertTrue(calls.isEmpty())
        // the car says no: all of it as it was, and the page too
        clear(); takes = false; assertEquals(CarSound.NOT_TAKEN, set(Settings(Tones(sub = 9, bass = 1)))); assertEquals(5, CarSound.flow.value.settings.tones.sub); assertEquals(6, kept()!!.tones.bass); assertTrue("$calls", calls.isEmpty())
        // without the bridge the middle three still go, and the outer two say what they need, then go out as soon as it is there
        takes = true; up = false; VhalBridge.recheck(); clear()
        assertNull(set(Settings(Tones(sub = 5, bass = 2, high = -3)))); assertEquals("band0=2", calls.first { "band0" in it })
        assertEquals(CarSound.NEEDS_BRIDGE, set(Settings(Tones(sub = 8, bass = 2, high = -3)))); assertEquals(5, CarSound.flow.value.settings.tones.sub); assertTrue(sets.isEmpty())
        up = true; VhalBridge.recheck(); soon("the bridge is back") { "SETI $SUB 15" in sets }
    }

    /**
     * The biggest sound system has them whatever the amplifier reads; else the amplifier decides. It stays that way. The size is asked for until there
     * is a clear answer, and both are in the Drive log after every start.
     */
    @Test fun whichCarHasFive() {
        val asked = java.util.concurrent.atomic.AtomicInteger(); val prefs = context.getSharedPreferences("nova", 0)
        /** A start of a car that answers [size], or not at all; [new]: one that never started before. */
        fun start(size: String?, new: Boolean = true): Boolean {
            if (new) prefs.edit().remove("soundSystemSize").remove("soundOuterTones").apply()
            fresh(); asked.set(0); CarSound.there = { true }; CarSound.sizeOf = { asked.incrementAndGet(); size ?: error("no ADB") }
            val from = "a start ${System.nanoTime()}"; org.oceanlive.nova.icc.DriveLog.add(from)
            CarSound.look(context); fun said() = org.oceanlive.nova.icc.DriveLog.recent().dropWhile { from !in it }
            soon("$size ${said()}") { said().any { "the amplifier reads" in it } && said().any { "sound system" in it } }; CarSound.settleForTest()
            assertTrue(CarSound.flow.value.here!!); return CarSound.flow.value.five
        }
        for (size in listOf("2", "1", "0", "", "error: closed", null)) {
            outer = null; assertEquals("no such readings: $size", size == "2", start(size)); assertEquals(1, asked.get())
            outer = "10"; assertTrue("whatever it says: $size", start(size)); assertEquals(size.takeIf { it in listOf("0", "1", "2") }, prefs.getString("soundSystemSize", null))
            assertTrue("it stays, also while the amplifier hasn't said anything yet", start(size, new = false)); assertEquals("asked again only without a clear answer", if (size in listOf("0", "1", "2")) 0 else 1, asked.get())
            outer = "0"; assertEquals("0 for both: only the biggest is believed", size == "2", start(size))
        }
        // the size was kept by a Driftwood that still waited for the readings
        outer = null; prefs.edit().putString("soundSystemSize", "2").remove("soundOuterTones").apply(); assertTrue(start("2", new = false)); assertTrue(CarSound.flow.value.els)
        // the car's ADB comes up later than Driftwood
        CarSound.sizeAgainMs = 20L
        try {
            prefs.edit().remove("soundSystemSize").remove("soundOuterTones").apply(); fresh(); CarSound.there = { true }; val tries = java.util.concurrent.atomic.AtomicInteger()
            CarSound.sizeOf = { if (tries.incrementAndGet() < 4) error("no ADB yet") else "2" }
            CarSound.look(context); soon("asked again") { CarSound.flow.value.five && CarSound.flow.value.els }; CarSound.settleForTest(); assertEquals(4, tries.get())
        } finally { CarSound.sizeAgainMs = 15_000L }
        fresh(); CarSound.look(context); CarSound.settleForTest(); assertFalse("no such library", CarSound.flow.value.here!!)
        assertTrue(sets.isEmpty())
    }

    /** An outer tone the driver never set stays as the car has it: with the page open, at the start, at another change, held flat. */
    @Test fun anOuterToneNobodySetIsLeftAlone() {
        outer = "16"
        // kept by a Driftwood that knew three tones
        context.getSharedPreferences("nova", 0).edit().putString(CarSound.KEY, "4,0,0,ALL,").apply()
        fresh(); CarSound.there = { true }; CarSound.atServiceStart(context); soon { CarSound.flow.value.five && "band0=4" in calls }
        CarSound.refresh(context); Thread.sleep(60); CarSound.settleForTest(); assertEquals(emptyList<String>(), sets)
        assertEquals(Tones(null, 4, 0, 0, null), CarSound.flow.value.settings.tones)
        clear(); CarSound.set(context, { it.copy(tones = it.tones.copy(mid = 2)) }); CarSound.settleForTest(); assertEquals(listOf("band1=2"), calls.toList())
        CarSound.flat(context, true); CarSound.settleForTest(); CarSound.flat(context, false); CarSound.settleForTest(); assertEquals(emptyList<String>(), sets)
        // one that is set goes out, and only that one; the other when a preset sets it
        CarSound.set(context, { it.copy(tones = it.tones.copy(sub = 3)) }); CarSound.settleForTest(); assertEquals(listOf("SETI $SUB 13"), sets); assertNull(kept()!!.tones.high)
        clear(); CarSound.set(context, { SoundRules.choose(it, SoundRules.Preset.FLAT.ordinal, true) }); CarSound.settleForTest(); assertEquals(listOf("SETI $SUB 10", "SETI $HIGH 10"), sets)
    }

    /** The first change of an outer tone isn't taken after all: what stood there is gone, so it is 0, on the page and in the car. */
    @Test fun aFirstOuterToneThatIsntKept() {
        five(); assertNull(set(Settings(Tones(bass = 2)))); clear()
        CarSound.move(context) { it.copy(tones = it.tones.copy(sub = 5)) }; soon { "SETI $SUB 15" in sets }; broken = true
        assertEquals(CarSound.FAILED, set(Settings(Tones(sub = 6, bass = 3)))); assertEquals("SETI $SUB 10", sets.last()); assertEquals(Tones(0, 2, 0, 0, null), CarSound.flow.value.settings.tones)
    }

    // ---- heard flat ----

    @Test fun heldFlatAndBack() {
        five(); val own = Settings(Tones(3, 6, -1, 2, 5), Area.DRIVER.place); assertNull(set(own)); clear()
        CarSound.flat(context, true); CarSound.settleForTest(); assertTrue(CarSound.flow.value.flat)
        assertEquals(listOf("band0=0", "band1=0", "band2=0"), calls.toList()); assertEquals(listOf("SETI $SUB 10", "SETI $HIGH 10"), sets)
        assertEquals("the sliders stay, and so does what is kept", own.tones, CarSound.flow.value.settings.tones); assertEquals(own.tones, kept()!!.tones)
        clear(); CarSound.flat(context, false); CarSound.settleForTest(); assertFalse(CarSound.flow.value.flat)
        assertEquals(listOf("band0=6", "band1=-1", "band2=2"), calls.toList()); assertEquals(listOf("SETI $SUB 13", "SETI $HIGH 15"), sets)
        // a finger that never seems to lift: it ends by itself
        clear(); CarSound.flatMs = 30L; CarSound.flat(context, true); soon("by itself") { "band0=6" in calls }; soon { !CarSound.flow.value.flat }
        // a change while it is held: that one counts, and lifting the finger afterwards changes nothing
        CarSound.flatMs = CarSound.FLAT_MS; CarSound.flat(context, true); CarSound.settleForTest(); assertNull(set(own.copy(tones = Tones(bass = 1)))); assertFalse(CarSound.flow.value.flat); assertEquals("band0=1", calls.last { "band0" in it })
        clear(); CarSound.flat(context, false); CarSound.settleForTest(); assertTrue(calls.isEmpty() && sets.isEmpty())
    }

    /** Held right after a preset, while the car still has to take that: the preset goes out and is kept, and comes back after the hold. */
    @Test fun heldWhileAChangeStillWaits() {
        five(); assertNull(set(Settings(Tones(sub = 0, bass = 2, high = 0)))); clear()
        val busy = java.util.concurrent.CountDownLatch(1); val b = SoundRules.Preset.BASS
        // the sound's thread waits for an answer
        CarSound.launcher = { busy.await(); FiskerLauncher.State.REMOVED }; CarSound.set(context, { it.copy(place = Area.FRONT.place) })
        CarSound.set(context, { SoundRules.choose(it, b.ordinal, true) }); CarSound.flat(context, true); Thread.sleep(20); busy.countDown(); CarSound.settleForTest()
        assertTrue(CarSound.flow.value.flat); assertEquals(b.tones, kept()!!.tones); assertEquals(Area.FRONT.place, kept()!!.place); assertEquals(listOf("band0=6", "band0=0"), calls.filter { "band0" in it })
        CarSound.flat(context, false); CarSound.settleForTest(); assertEquals("band0=6", calls.last()); assertEquals("SETI $SUB 14", sets.last()); assertEquals(b.tones, CarSound.flow.value.settings.tones)
        // pressed and let go before the change had its turn
        clear(); val again = java.util.concurrent.CountDownLatch(1); CarSound.launcher = { again.await(); FiskerLauncher.State.REMOVED }
        CarSound.set(context, { it.reset(true) }); CarSound.set(context, { SoundRules.choose(it, SoundRules.Preset.NIGHT.ordinal, true) }); CarSound.flat(context, true); CarSound.flat(context, false); again.countDown(); CarSound.settleForTest()
        assertEquals(SoundRules.Preset.NIGHT.tones, kept()!!.tones); assertEquals("band0=-6", calls.last { "band0" in it }); assertFalse(CarSound.flow.value.flat)
    }

    /** It isn't there as the finger lifts: the driver's own is tried again until it is. */
    @Test fun flatNeverStays() {
        five(); assertNull(set(Settings(Tones(sub = 4, bass = 6)))); CarSound.startLookMs = 20L
        CarSound.flat(context, true); CarSound.settleForTest(); broken = true; up = false; VhalBridge.recheck(); clear()
        CarSound.flat(context, false); CarSound.settleForTest(); assertTrue(CarSound.flow.value.failed); assertTrue(calls.isEmpty() && sets.isEmpty())
        broken = false; up = true; VhalBridge.recheck(); soon("the library") { "band0=6" in calls }; soon("the outer tone") { "SETI $SUB 14" in sets }; soon { !CarSound.flow.value.failed }
        // Driftwood is gone while it is held: its next start brings the driver's own
        CarSound.flat(context, true); CarSound.settleForTest(); fresh(here = true); five(); clear()
        CarSound.atServiceStart(context); soon("the start") { "band0=6" in calls && sets.isNotEmpty() }; CarSound.settleForTest(); assertEquals("the high treble was never set", listOf("SETI $SUB 14"), sets)
        // it can't be heard flat with Fisker's launcher there, and that is said
        clear(); CarSound.launcher = { FiskerLauncher.State.INSTALLED }; var why: String? = null; CarSound.flat(context, true) { why = it }; CarSound.settleForTest(); assertEquals(SoundRules.LAUNCHER, why); assertFalse(CarSound.flow.value.flat); assertTrue(calls.isEmpty() && sets.isEmpty())
    }

    // ---- another driver ----

    @Test fun eachDriverTheirOwn() {
        five(); assertNull(set(Settings(Tones(sub = 4, bass = 6), Area.DRIVER.place))); clear()
        next(Settings(Tones(treble = 3), Area.ALL.place)); CarSound.settleForTest()
        // the deep bass was never this driver's own, and the one before had changed it: 0, not what that one left there
        assertEquals(listOf("band0=0", "band2=3", "balance=0", "fade=0"), calls.toList()); assertEquals(listOf("SETI $SUB 10"), sets); assertEquals(Tones(sub = 0, treble = 3), CarSound.flow.value.settings.tones)
        clear(); CarSound.launcher = { FiskerLauncher.State.INSTALLED }; next(Settings(Tones(bass = 1))); CarSound.settleForTest(); assertTrue(calls.isEmpty() && sets.isEmpty())
    }
    /** Another driver, who keeps [s], as profile/Profiles.kt puts them there. */
    private fun next(s: Settings) = CarSound.driver(context) { context.getSharedPreferences("nova", 0).edit().putString(CarSound.KEY, SoundRules.encode(s)).apply() }

    /** Another driver while a change of the one before is still going out: that change never becomes theirs. */
    @Test fun aLateChangeOfTheDriverBefore() {
        five(); assertNull(set(Settings(Tones(0, 1, 0, 0, 0)))); clear()
        val on = java.util.concurrent.CountDownLatch(1); val go = java.util.concurrent.CountDownLatch(1)
        CarSound.launcher = { on.countDown(); go.await(); FiskerLauncher.State.REMOVED }
        CarSound.set(context, { it.copy(tones = Tones(5, 6, 0, 0, 0)) }); on.await()
        val b = Settings(Tones(0, 0, 0, 3, 0)); next(b); assertEquals("the page has theirs at once", b.tones, CarSound.flow.value.settings.tones); go.countDown(); CarSound.settleForTest()
        assertEquals(b, kept()); assertEquals(b.tones, CarSound.flow.value.settings.tones); assertEquals(listOf("band0=0", "band2=3"), calls.takeLast(2)); assertEquals("SETI $SUB 10", sets.last())
        // and one that was still waiting never goes out
        clear(); CarSound.launcher = { FiskerLauncher.State.REMOVED }; val wait = java.util.concurrent.CountDownLatch(1); val first = java.util.concurrent.CountDownLatch(1)
        CarSound.launcher = { first.countDown(); wait.await(); FiskerLauncher.State.REMOVED }; CarSound.set(context, { it.copy(place = Area.BACK.place) }); first.await(); CarSound.set(context, { it.copy(tones = Tones(0, 9, 0, 0, 0)) })
        next(b); wait.countDown(); CarSound.settleForTest(); assertEquals(b, kept()); assertFalse("band0=9" in calls)
    }

    /** One who has no sound of their own goes on hearing what plays there, but it isn't theirs until they set something. */
    @Test fun aDriverWithoutOne() {
        val kv = object : org.oceanlive.nova.profile.Kv {
            val p = context.getSharedPreferences("nova", 0)
            override fun get(file: String, key: String, type: org.oceanlive.nova.profile.KvType): Any? = p.all[key]
            override fun put(changes: List<Pair<org.oceanlive.nova.profile.Tracked, Any?>>) { for ((k, v) in changes) p.edit().run { when (v) { null -> remove(k.key); is Boolean -> putBoolean(k.key, v); else -> putString(k.key, v as String) } } }
        }
        fun drives(sound: String?) { CarSound.driver(context) { org.oceanlive.nova.profile.ProfileCodec.applySound(sound, kv) }; CarSound.settleForTest() }
        fun own() = org.oceanlive.nova.profile.ProfileCodec.sound(kv)
        assertNull(set(Settings(Tones(bass = 6), surround = true))); val first = own(); assertNotNull(first); clear()
        drives(null); assertNull("not theirs", own()); assertEquals(6, CarSound.flow.value.settings.tones.bass); assertTrue("$calls $sets", calls.isEmpty() && sets.isEmpty())
        CarSound.set(context, { it.copy(tones = it.tones.copy(treble = 2)) }); CarSound.settleForTest(); assertEquals(Tones(bass = 6, treble = 2), SoundRules.decode(own())!!.tones)
        drives(null); assertNull(own()); drives(first); assertEquals(first, own())
    }

    // ---- surround, and the start ----

    @Test fun surroundInParkOnly() {
        assertEquals(557843784, VhalProps.byName.getValue(WriteRules.SURROUND_SET).id)
        assertNull(set(Settings(surround = true))); assertEquals(listOf("SETI 557843784 1"), sets)
        VhalBridge.gear = { Gear.D }; sent.clear(); assertEquals("Surround changes in Park only", set(Settings(surround = false))); assertTrue(sets.isEmpty())
        // the tones may change on the road
        assertNull(set(Settings(Tones(treble = 2), surround = true))); assertTrue("band2=2" in calls)
        for (v in listOf("2", "-1", "x")) assertNotNull(v, WriteRules.checkProp(VhalProps.byName.getValue(WriteRules.SURROUND_SET), v, Gear.P))
        VhalBridge.gear = { Gear.P }; VhalBridge.demo = { true }; assertFalse(VhalBridge.writeSurround(true).isOk)
    }

    // ---- what the amplifier says to it ----

    /** A change it shows nothing of is said on the page, until the next one; one it follows, or says nothing about, is not. */
    @Test fun aChangeThatChangedNothing() {
        five(); CarSound.lookBackMs = 5L; outer = "10"; set(Settings(Tones(sub = 0))); CarSound.refresh(context); CarSound.settleForTest(); kept(null)
        // the deep bass stays at its 10 whatever goes out; the middle three read 0 all the time in this car
        set(Settings(Tones(sub = 5))); kept(SoundRules.UNMOVED); set(Settings(Tones(sub = 0, bass = 3))); kept(SoundRules.UNMOVED)
        CarSound.move(context) { it.copy(tones = it.tones.copy(sub = 1)) }; assertNull("a new one: nothing is said yet", CarSound.flow.value.kept)
        outer = "17"; set(Settings(Tones(sub = 7, bass = 3))); Thread.sleep(80); CarSound.settleForTest(); assertNull("it follows", CarSound.flow.value.kept)
    }

    /** Surround is what the amplifier says. A car whose amplifier never says it hasn't got it, and the page has no key for it. */
    @Test fun surroundThatStays() {
        CarSound.lookBackMs = 5L; surround = "1"; set(Settings(surround = true)); Thread.sleep(60); CarSound.settleForTest(); assertNull(CarSound.flow.value.kept); assertEquals(true, CarSound.flow.value.surround)
        set(Settings(surround = false)); kept("The car kept surround on"); assertEquals("the page shows how it is", true, CarSound.flow.value.surround)
        surround = null; set(Settings(surround = true)); kept("The car doesn't say whether surround is on now")
        assertTrue("one look that misses it doesn't take it away", CarSound.flow.value.around)
        context.getSharedPreferences("nova", 0).edit().clear().commit(); fresh(here = true); assertTrue("not asked yet", CarSound.flow.value.around)
        up = false; VhalBridge.recheck(); CarSound.refresh(context); CarSound.settleForTest(); assertTrue("the bridge is down", CarSound.flow.value.around)
        up = true; VhalBridge.recheck(); CarSound.refresh(context); CarSound.settleForTest(); assertFalse(CarSound.flow.value.around)
        surround = "0"; CarSound.refresh(context); CarSound.settleForTest(); assertTrue(CarSound.flow.value.around)
        val page = java.io.File("src/main/java/org/oceanlive/nova/ui/SoundPage.kt").readText(); assertTrue("if (s.around) {" in page.substringAfter("val surround: @Composable () -> Unit = {"))
    }

    @Test fun nothingAtTheStartBeforeTheFirstChange() {
        fresh(here = true); five(); CarSound.carStarted = { true }; CarSound.atServiceStart(context); CarSound.driver(context) { }; Thread.sleep(60); CarSound.settleForTest(); assertTrue(calls.isEmpty() && sets.isEmpty())
    }

    /** After a car start all of it goes out once; after an update only what ended with the old Driftwood: surround is the car's own. */
    @Test fun surroundOnlyWhenTheCarStarted() {
        assertNull(set(Settings(Tones(bass = 4), surround = true)))
        for (car in listOf(false, true)) {
            fresh(here = true); CarSound.carStarted = { car }; clear()
            CarSound.atServiceStart(context); CarSound.settleForTest()
            assertEquals(5, calls.size); assertTrue("band0=4" in calls)
            assertEquals(if (car) listOf("SETI 557843784 1") else emptyList<String>(), sets)
        }
    }

    /** After a restart of the screen the bridge and the gear come later than Driftwood: surround and the outer tones wait for them, and go out once. */
    @Test fun surroundWaitsForTheBridgeAndPark() {
        fun start(gear: Gear? = null, up: Boolean = true, drives: Boolean = false) {
            VhalBridge.gear = { Gear.P }; assertNull(set(Settings(Tones(sub = 2, bass = 4), surround = true)))
            fresh(here = true); if (!up) five(); CarSound.carStarted = { true }; CarSound.drives = { this.drives }; this.up = up; this.drives = drives; VhalBridge.gear = { gear }
            VhalBridge.recheck(); clear(); CarSound.atServiceStart(context); soon { calls.size >= 5 }; Thread.sleep(60); CarSound.settleForTest()
            assertEquals("the tones don't wait", 5, calls.size); assertEquals(emptyList<String>(), sets)
        }
        fun soonAll(n: Int) { soon { sets.size >= n }; Thread.sleep(60); CarSound.settleForTest() }
        start(up = false); VhalBridge.gear = { Gear.P }; up = true; VhalBridge.recheck(); soonAll(2); assertEquals("the bridge comes", setOf("SETI $SUB 12", "SETI 557843784 1"), sets.toSet()); assertEquals(2, sets.size)
        start(gear = null); VhalBridge.gear = { Gear.P }; soonAll(1); assertEquals("the gear comes", listOf("SETI 557843784 1"), sets)
        // on the road it is over, also when the car parks again
        start(gear = Gear.D); drives = true; Thread.sleep(60); drives = false; VhalBridge.gear = { Gear.P }; Thread.sleep(80); assertEquals(emptyList<String>(), sets)
        // the driver chose something else meanwhile
        start(gear = null); assertNull(set(Settings(Tones(bass = 6), surround = true))); VhalBridge.gear = { Gear.P }; Thread.sleep(80); assertEquals(emptyList<String>(), sets)
    }

    /** The library goes away: said, the page shows what still holds, and the next change sends all of it anew. */
    @Test fun whenItDoesntAnswer() {
        set(Settings(Tones(bass = 2))); broken = true
        assertEquals(CarSound.FAILED, set(Settings(Tones(bass = 6)))); assertTrue(CarSound.flow.value.failed); assertEquals(2, CarSound.flow.value.settings.tones.bass)
        broken = false; clear(); assertNull(set(Settings(Tones(bass = 4)))); assertEquals(5, calls.size); assertFalse(CarSound.flow.value.failed)
    }

    /** The car has the library or the page isn't there: it is asked for, not required. And nothing here knows a volume or a chime. */
    @Test fun whatItAsksFor() {
        assertTrue("""<uses-library android:name="com.harman.audioeffect" android:required="false" />""" in java.io.File("src/main/AndroidManifest.xml").readText())
        val code = listOf("CarSound", "SoundRules").joinToString("") { java.io.File("src/main/java/org/oceanlive/nova/media/$it.kt").readText() }
        for (no in listOf("writeVolume", "writeMute", "AudioManager", "VOLUME", "CHIME", "ALERT")) assertFalse(no, no in code)
    }

    private companion object { const val SUB = "557847181"; const val HIGH = "557847182"; const val SURROUND = "557842811" }
}
