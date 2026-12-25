package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.Platform
import org.oceanlive.nova.icc.InlayDisplay.Info
import org.oceanlive.nova.icc.InlayTestRules.Car
import org.oceanlive.nova.icc.InlayTestRules.End
import org.oceanlive.nova.icc.InlayTestRules.Kept
import org.oceanlive.nova.icc.InlayTestRules.Look
import org.oceanlive.nova.icc.InlayTestRules.Read
import org.oceanlive.nova.icc.InlayTestRules.Seen
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.Vehicle
import java.io.File

/** The driver display test: only on the one display, never too large, only in Park and not for long, and it says what it saw. */
class InlayTestTest {
    // ---- the display ----

    private val strip = Info(1, true, 1280, 400)
    private val lower = Info(2, true, 1280, 400)
    private val centre = Info(0, true, 1080, 1920)

    @Test fun onlyTheOneDisplay() {
        fun pick(vararg d: Info, on: Platform = Platform.ICC, stripOn: Int? = 1) = InlayDisplay.pick(on, d.toList(), stripOn)
        assertEquals(InlayDisplay.Choice(lower, null), pick(centre, strip, lower))
        assertEquals("before the strip is up too", lower, pick(centre, strip, lower, stripOn = null).display)
        val wide = Info(2, true, 1920, 360); assertEquals(wide, pick(centre, strip, wide).display)
        for ((name, c) in listOf(
            "another computer" to pick(centre, strip, lower, on = Platform.AI_BOX), "a SuperNova" to pick(centre, strip, lower, on = Platform.NOVA_HW),
            "no display 2" to pick(centre, strip), "never the first other one" to pick(centre, strip, Info(3, true, 1280, 400)),
            "no climate display" to pick(centre, lower), "a private one" to pick(centre, strip, lower.copy(isPublic = false)),
            "another size" to pick(centre, strip, Info(2, true, 1920, 1080)), "turned" to pick(centre, strip, Info(2, true, 400, 1280)),
            "the strip is on it" to pick(centre, strip, lower, stripOn = 2), "nothing at all" to pick(),
        )) { assertNull(name, c.display); assertTrue(name, c.why!!.length > 15) }
    }

    @Test fun neverLargerThanItMayBe() {
        for (w in listOf(400, 1280, 1920, 4000)) for (h in listOf(200, 360, 361, 400, 1080)) {
            val (a, b) = InlayDisplay.window(w, h)
            assertTrue("$w x $h", a <= 1280 && b <= 360 && a <= w && b <= h)
        }
        assertEquals(1280 to 360, InlayDisplay.window(1280, 400)); assertEquals(1280 to 360, InlayDisplay.window(1920, 360))
        // the screen test's label there is held to the same, the climate strip's is as it was
        assertEquals(1280 to 360, ScreenTest.size(2, 1280, 400)); assertEquals(800 to 360, ScreenTest.size(2, 800, 480))
        assertNull(ScreenTest.size(1, 1280, 400)); assertNull(ScreenTest.size(3, 1920, 1080))
    }

    /** The climate strip comes late at a cold start: it waits for its own display and never goes on the driver display. */
    @Test fun theClimateStripNeverGoesOnTheDriverDisplay() {
        val other = Info(3, true, 1280, 400)
        assertEquals(1, InlayDisplay.strip(listOf(centre, strip, lower))); assertEquals(1, InlayDisplay.strip(listOf(centre, lower, strip)))
        assertNull(InlayDisplay.strip(listOf(centre, lower))); assertNull(InlayDisplay.strip(listOf(centre))); assertNull(InlayDisplay.strip(emptyList()))
        assertEquals("a new number", 3, InlayDisplay.strip(listOf(centre, lower, other))); assertNull(InlayDisplay.strip(listOf(centre, lower, Info(3, true, 1920, 1080))))
        assertNull("the centre screen, whatever its size", InlayDisplay.strip(listOf(Info(0, true, 1280, 400))))
        assertTrue("return InlayDisplay.strip(" in File("src/main/java/org/oceanlive/nova/icc/ClimateOverlay.kt").readText().substringAfter("private fun display(c: Context): Display?").take(300))
    }

    /** Its labels lie on the driver display and over the climate strip: the same Park, one run at a time, and gone at once. */
    @Test fun theScreenTestOnlyInPark() {
        assertNull(ScreenTest.refused(running = false, card = false, parked))
        assertTrue("already" in ScreenTest.refused(running = true, card = false, parked)!!); assertTrue("Stop" in ScreenTest.refused(running = false, card = true, parked)!!)
        for (c in listOf(Car(Gear.D, 0.0), Car(Gear.R, 0.0), Car(null, 0.0), Car(Gear.P, 2.0), Car(Gear.P, null), Car(null, null, bridge = false))) {
            assertEquals(InlayTestRules.whyNot(c), ScreenTest.refused(running = false, card = false, c)); assertTrue("$c", ScreenTest.over(c, 15_000))
        }
        assertFalse(ScreenTest.over(parked, 1)); assertTrue(ScreenTest.over(parked, 0))
        // it looks at the car before it shows anything, and nobody else puts a label up
        val run = File("src/main/java/org/oceanlive/nova/icc/ScreenTest.kt").readText().substringAfter("fun run(context: Context)")
        assertTrue(run.indexOf("refused(running, InlayTest.busy, car())?.let { return it }") in 0 until run.indexOf("p.show()"))
    }

    // ---- Park, and standing ----

    private val parked = Car(Gear.P, 0.0)

    @Test fun onlyAKnownParkAndAKnownStandstill() {
        assertNull(InlayTestRules.whyNot(parked))
        for (g in Gear.entries + null) if (g != Gear.P) { assertNotNull("$g", InlayTestRules.whyNot(Car(g, 0.0))); assertNotNull("$g", InlayTestRules.end(Car(g, 0.0), 0)) }
        for (v in listOf(null, Double.NaN, 0.01, 30.0)) { assertNotNull("$v", InlayTestRules.whyNot(Car(Gear.P, v))); assertNotNull("$v", InlayTestRules.end(Car(Gear.P, v), 0)) }
        assertEquals(End.GEAR, InlayTestRules.end(Car(Gear.R, 0.0), 0)); assertEquals(End.NO_GEAR, InlayTestRules.end(Car(Gear.UNKNOWN, 0.0), 0))
        assertEquals(End.MOVES, InlayTestRules.end(Car(Gear.P, 0.1), 0)); assertEquals(End.NO_SPEED, InlayTestRules.end(Car(Gear.P, null), 0))
        assertEquals(End.NO_BRIDGE, InlayTestRules.end(Car(Gear.P, 0.0, bridge = false), 0)); assertTrue("bridge" in InlayTestRules.whyNot(Car(null, null, bridge = false))!!)
        // what a driver can do is said wherever something isn't read
        for (c in listOf(Car(null, 0.0), Car(Gear.P, null))) assertTrue(InlayTestRules.whyNot(c)!!.endsWith("Press the brake once and wait ten seconds"))
        assertNull(InlayTestRules.end(parked, 0)); assertNull(InlayTestRules.end(parked, 19_999)); assertEquals(End.TIME, InlayTestRules.end(parked, 20_000))
        assertEquals("a clock that jumped", End.TIME, InlayTestRules.end(parked, -1)); assertEquals("The 20 seconds are over", End.TIME.words)
        assertEquals(listOf(20, 20, 19, 1, 0), listOf(0L, 1L, 1_000L, 19_500L, 25_000L).map { InlayTestRules.secondsLeft(it) })
    }

    /** Park and the standstill are the bridge's word alone; the head unit's own can be old, so it only ever stops. */
    @Test fun parkIsWhatTheBridgeSaysNow() {
        val now = 100_000L; val d = BridgeGear.Reading(4, 1, 0.0, 1, now); val p = d.copy(sig = sigOf(Gear.P))
        fun unit(g: Gear) = Vehicle(g, 0, true)
        fun car(r: BridgeGear.Reading?, v: Vehicle? = null, at: Long? = now, speed: Pair<Int, Long>? = null, without: Boolean = false) = InlayTestRules.car(r, v, at, speed, now, without)
        assertEquals(parked, car(p)); assertEquals(parked, car(p, unit(Gear.P), speed = 0 to now))
        assertEquals("the head unit's old Park isn't enough", Car(null, null, bridge = false), car(null, unit(Gear.P), speed = 0 to now))
        assertEquals(Gear.D, car(p.copy(sig = sigOf(Gear.D)), unit(Gear.P)).gear); assertEquals("not valid", Gear.UNKNOWN, car(p.copy(valid = 2), unit(Gear.P)).gear); assertNull(car(p.copy(valid = null)).gear)
        for (g in listOf(Gear.D, Gear.R, Gear.N, Gear.UNKNOWN)) assertEquals("any other gear stops", g, car(p, unit(g)).gear)
        assertEquals("one from before doesn't", Gear.P, car(p, unit(Gear.D), at = now - 3_001).gear); assertEquals(Gear.P, car(p, unit(Gear.D), at = null).gear)
        assertEquals("a little noise while it stands", 0.0, car(p.copy(speedKmh = 0.2)).speedKmh); assertEquals(3.0, car(p.copy(speedKmh = 3.0)).speedKmh); assertEquals(4.0, car(p.copy(speedKmh = -4.0)).speedKmh)
        assertEquals("the car service's 0 is no standstill", null, car(p.copy(speedKmh = null), speed = 0 to now).speedKmh); assertNull(car(p.copy(speedValid = 0), speed = 0 to now).speedKmh)
        assertEquals("but what it says rolls does", 0.05, car(p, speed = 5 to now).speedKmh); assertEquals(0.0, car(p, speed = 500 to now - 3_001).speedKmh)
        // a car without a bridge, for the screen test: the head unit's own, while it is fresh
        assertEquals(parked, car(null, unit(Gear.P), speed = 0 to now, without = true)); assertEquals(Car(null, null), car(null, unit(Gear.P), at = now - 3_001, speed = 0 to now - 3_001, without = true))
        assertEquals("with one it counts for nothing", Gear.D, car(p.copy(sig = sigOf(Gear.D)), unit(Gear.P), without = true).gear)
    }
    private fun sigOf(g: Gear) = (0..20).first { HeadUnit.bridgeGear(it, 1, 0.0, 1) == g }

    /** The main thread hangs: somebody else has to take the card away. Counted, so a car that slept in between isn't a hang. */
    @Test fun aHangEndsWithTheProcess() {
        val g = InlayGuard.Looks(20_000L); var beat = 0L
        repeat(50) { assertNull("$it", g.look(beat++)) }
        assertNotNull("25 seconds and still up", g.look(beat))
        val stuck = InlayGuard.Looks(20_000L); repeat(4) { assertNull(stuck.look(beat++)) }
        repeat(9) { assertNull("$it", stuck.look(beat - 1)) }; assertNotNull("five seconds without a word", stuck.look(beat - 1))
        val slow = InlayGuard.Looks(20_000L); repeat(40) { assertNull(slow.look(it / 8L)) }
        assertEquals(500L, InlayGuard.LOOK_MS); assertEquals(5_000L, InlayGuard.GRACE_MS)
    }

    // ---- the fields and the looks ----

    @Test fun theFields() {
        assertEquals(24, InlayTestRules.FIELDS.size); assertEquals("A1", InlayTestRules.FIELDS.first()); assertEquals("H3", InlayTestRules.FIELDS.last()); assertEquals("H1", InlayTestRules.FIELDS[7])
        assertEquals(160f, InlayCard.FIELD_W); assertEquals(120f, InlayCard.FIELD_H)
        val s = Seen().tapped("B2").tapped("A1").tapped("H3").tapped("H3")
        assertEquals("A1 B2", s.words); assertEquals("2 fields", s.short); assertTrue(s.said); assertFalse(Seen().said)
        assertEquals(Seen(none = true), s.nothing()); assertEquals("none of it", s.nothing().words); assertEquals(Seen(setOf("C1")), s.nothing().tapped("C1")); assertEquals(Seen(), s.nothing().nothing())
        assertEquals("not yet", Seen().short); assertEquals("the other answer stays", true, Seen(clear = true).tapped("A1").nothing().clear)
    }

    @Test fun theLookDriftwoodKnows() {
        assertEquals(Look.CHARGING, InlayTestRules.lookOf(1.0, trip = true)); assertEquals(Look.TRIP, InlayTestRules.lookOf(0.0, trip = true)); assertEquals(Look.TRIP, InlayTestRules.lookOf(null, trip = true))
        assertEquals(Look.NORMAL, InlayTestRules.lookOf(null, trip = false)); assertEquals(Look.NORMAL, InlayTestRules.lookOf(0.0, trip = false))
    }

    @Test fun nothingIsAskedOfTheCar() {
        val src = File("src/main/java").walkTopDown().filter { it.extension == "kt" }.associate { it.name to it.readText() }
        assertEquals("nobody asks for a view", emptySet<String>(), src.filterValues { "bjev.hmi." in it }.keys)
        val test = src.filterKeys { it.startsWith("Inlay") }; assertTrue(test.size >= 6)
        for ((f, code) in test) for (no in listOf("setClusterView", "setSettingByKey", "requestFactoryReset", "VhalBridge", "sendGated", "bindService", "sendBroadcast", "registerReceiver", "startActivity", "startService", "am broadcast", "getService(", "HwBinder")) assertTrue("$f: $no", no !in code)
        // all of them are readings that would be let through on the road too
        for (c in listOf(InlayTestRules.WHICH, InlayTestRules.DISPLAYS, InlayTestRules.ASKED, InlayTestRules.LAYERS, InlayTestRules.CARD_LAYER, InlayTestRules.AFTER)) assertTrue(c, RemoteRead.allowed(c))
    }

    /** The owner's own car only: the button, and whoever opens it another way. */
    @Test fun nobodyElseHasIt() {
        val base = File("src/main/java/org/oceanlive/nova")
        assertTrue("fun here(context: Context): Boolean = OwnerPreview.untriedCommands && Platform.get(context) == Platform.ICC" in File(base, "icc/InlayTest.kt").readText())
        assertTrue("if (!here(context)) return" in File(base, "icc/InlayTest.kt").readText().substringAfter("fun open(context: Context)").take(80))
        val adb = File(base, "ui/AdbScreen.kt").readText()
        assertTrue(adb.substringAfter("InlayTest.here(context)) Group(\"Driver display test\", open = true) {").take(500).contains("InlayTest.open(context)")); assertEquals(1, Regex("InlayTest\\.open\\(").findAll(adb).count())
        // the first thing on the page that Open developer tools opens, and that button right under the switch
        assertTrue(adb.indexOf("Group(\"Driver display test\"") in 1 until adb.indexOf("Group(\"Remote diagnostics\""))
        val settings = File(base, "ui/SettingsScreen.kt").readText().substringAfter("SettingSwitch(\"Developer options\"")
        assertTrue(settings.indexOf("if (icc && dev) Button(onClick = { devPage = true }") in 1 until settings.indexOf("Group("))
        assertTrue("Driver display test" !in File("src/main/assets/help/whats_new.txt").readText())
        // over all of Driftwood, but under the car's cameras
        val main = File(base, "ui/MainActivity.kt").readText(); assertTrue(main.indexOf(" InlayTestHost()") in 1 until main.indexOf(" LiveCameraHost()"))
    }

    // ---- what Android says about the card ----

    private fun list(type: String = "Device", frame: String = "   0    0 1280  360", under: Int = 2, name: String = InlayTestRules.TITLE) = """
Display $under HWC layers:
-------------------------------------------------------------------------------
 Layer name
           Z |  Comp Type |   Disp Frame (LTRB) |          Source Crop (LTRB)
-------------------------------------------------------------------------------
 $name#0
       21010 | ${type.padStart(10)} | $frame |    0.0    0.0 1280.0  360.0
- - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - -
"""

    @Test fun howTheCardCameOut() {
        val l = InlayTestRules.layer(list())!!
        assertEquals("1280 x 360 at 0, 0, Device", l.words); assertEquals(2, l.display); assertEquals("1280 x 360", l.picture(lower))
        assertNull("another window", InlayTestRules.layer(list(name = "com.somebody.else"))); assertNull(InlayTestRules.layer("")); assertNull(InlayTestRules.layer(InlayTestRules.TITLE))
        assertNull("not put out yet", InlayTestRules.layer(list("Invalid", "   0    0    0    0")))
        // painted by Android into a picture of the display's own height
        val painted = InlayTestRules.layer(list("Client"))!!; assertTrue(painted.byAndroid); assertEquals("1280 x 400", painted.picture(lower)); assertEquals("1920 x 360", painted.picture(Info(2, true, 1920, 360)))
        // the number is the one of the list it stands in
        assertEquals(1, InlayTestRules.layer(list(name = "com.somebody.else") + list(under = 1))!!.display); assertEquals(2, InlayTestRules.layer(list(under = 1, name = "x") + list())!!.display)
        assertEquals("cut to its line and the headings", 0, InlayTestRules.layer("Display 0 HWC layers:\n ${InlayTestRules.TITLE}#0\n  21010 |     Client |    0    0 1280  360 |    0.0")!!.display)
        assertNull(InlayTestRules.layer(" ${InlayTestRules.TITLE}#0\n  21010 |     Client |    0    0 1280  360 |    0.0")!!.display)
    }

    private val which = "   type=2, hwcId=2, layerStack=2, (1280x 400), ANativeWindow=0x7754531ba010 (8:8:8:8), orient= 0 (type=00000000), flips=3613, isSecure=1, powerMode=2, activeConfig=0, numLayers=0"
    @Test fun whichDisplayIsWhich() {
        assertEquals(2, InlayTestRules.stack(which)); assertEquals(1, InlayTestRules.stack(which.replace("layerStack=2", "layerStack=1")))
        assertNull(InlayTestRules.stack("")); assertNull(InlayTestRules.stack("(failed: no answer)")); assertNull("another one's line", InlayTestRules.stack(which.replace("hwcId=2", "hwcId=1")))
    }

    // ---- a test, step by step ----

    private inner class Fake : InlaySession.Io {
        var t = 1_000L; var car = Car(Gear.P, 0.0); var choice = InlayDisplay.Choice(Info(2, true, 1280, 400), null); var look = Look.NORMAL; var strip: Int? = 1
        var up = 0; var shown = 0; var most = 0; var refuses: String? = null; var alive = true; var silent = false
        var layers: () -> String = { list("Client") }; var numbers = which
        val commands = ArrayList<String>(); val reports = ArrayList<String>(); var server = "Uploaded: p123"; var disk: String? = null
        private val later = ArrayList<Pair<Long, () -> Unit>>()
        override fun now() = t
        override fun car() = car
        override fun look() = look
        override fun display() = choice
        override fun strip() = strip
        override fun show(d: Info): String? { refuses?.let { return it }; up++; shown++; most = maxOf(most, up); return null }
        override fun hide() { up-- }
        override fun alive() = alive
        override fun read(command: String, afterMs: Long, quick: Boolean, then: (String) -> Unit) {
            if (silent) return
            val go = { commands += command; then(when (command) { InlayTestRules.WHICH -> numbers; InlayTestRules.LAYERS, InlayTestRules.CARD_LAYER -> layers(); else -> "read: $command" }) }
            if (afterMs == 0L) go() else later += t + afterMs to go
        }
        fun due() { while (true) { val n = later.firstOrNull { it.first <= t } ?: return; later -= n; n.second() } }
        override fun upload(report: String, then: (String) -> Unit) { reports += report; then(server) }
        override fun saved() = disk
        override fun save(text: String?) { disk = text }
        override fun version() = "Driftwood 2.6.1"
        override fun clock() = "14:32"
        override fun stamp() = "01-05 14:32:%06.3f".format(java.util.Locale.ROOT, t / 1000.0)
        override fun log(line: String) {}
    }
    private val io = Fake()
    private var session = InlaySession(io) {}
    private val st get() = session.state
    /** [ms] go by, the page looking several times a second. */
    private fun pass(ms: Long) { val end = io.t + ms; while (io.t < end) { io.t = minOf(io.t + 200, end); io.due(); session.tick() } }
    private fun go() { session.tickBox(); session.start() }

    @Test fun oneCardForTwentySecondsAtMost() {
        go(); assertEquals(1, io.up); assertTrue(st.up); assertEquals(20, st.left)
        go(); go(); assertEquals("never a second one", 1, io.shown)
        pass(5_000); assertEquals(15, st.left)
        pass(14_800); assertEquals(1, io.up)
        pass(400); assertEquals(0, io.up); assertFalse(st.up); assertEquals(End.TIME.words, st.note); assertFalse(st.warn)
        session.stop(End.STOP); assertEquals("taken away once", 0, io.up)
        go(); assertEquals(2, io.shown); session.stop(End.STOP); assertEquals(End.STOP.words, st.note); assertEquals(1, io.most); assertEquals(0, io.up)
    }

    /** Before each go the driver says so anew. */
    @Test fun noGoWithoutTheTick() {
        session.start(); assertEquals(0, io.shown); assertTrue("Tick" in st.note!!)
        session.tickBox(); assertTrue(st.ticked); session.tickBox(); session.start(); assertEquals("taken back", 0, io.shown)
        go(); assertEquals(1, io.up); assertFalse(st.ticked); session.stop(End.STOP); session.start(); assertEquals("once only", 1, io.shown)
        session.tickBox(); io.car = Car(Gear.D, 0.0); session.tick(); assertFalse("the car drove", st.ticked); session.tickBox(); assertFalse(st.ticked)
        io.car = parked; session.tick(); session.start(); assertEquals(1, io.shown); session.tickBox(); session.opened(); assertFalse("the page was away", st.ticked)
    }

    @Test fun itGoesAtOnceWhenTheCarIsNoLongerParked() {
        for ((car, why) in listOf(Car(Gear.D, 0.0) to End.GEAR, Car(Gear.R, 0.0) to End.GEAR, Car(Gear.UNKNOWN, 0.0) to End.NO_GEAR, Car(null, 0.0) to End.NO_GEAR, Car(Gear.P, 0.3) to End.MOVES, Car(Gear.P, null) to End.NO_SPEED,
            Car(null, null, bridge = false) to End.NO_BRIDGE)) {
            io.car = parked; session.tick(); go(); assertEquals(1, io.up)
            io.car = car; session.tick()
            assertEquals("$car", 0, io.up); assertEquals(why.words, st.note); assertTrue(st.warn); assertNotNull(st.blocked)
            go(); assertEquals("$car: not again before", 0, io.up)
        }
        io.car = parked; session.tick(); go(); io.alive = false; session.tick(); assertEquals("its display went", 0, io.up)
        io.alive = true; go(); session.stop(End.PAGE); assertEquals("the page went", 0, io.up)
    }

    /** Android paints it into a picture of 400 lines in this car: that is said, and the card stays for its whole time. */
    @Test fun theSizeOnlyIsReported() {
        go(); pass(1_600); assertEquals("Android's picture there is 1280 x 400", st.picture)
        pass(18_000); assertEquals(1, io.up); pass(1_000); assertEquals(End.TIME.words, st.note)
        io.layers = { list(frame = "   0    0 1280  400") }; go(); pass(10_000); assertEquals("Android's picture there is 1280 x 400", st.picture); assertEquals(1, io.up); session.stop(End.STOP)
        // it is looked for under any number, and one that isn't found stays
        io.layers = { "" }; io.commands.clear(); go(); pass(2_000)
        assertEquals(1, io.up); assertTrue("doesn't say" in st.picture!!); assertEquals(listOf(InlayTestRules.LAYERS, InlayTestRules.CARD_LAYER), io.commands.filter { "HWC layers" in it })
    }

    /** The other display has the climate strip with the defrost on it. */
    @Test fun aCardOnAnotherDisplayGoesAtOnce() {
        var asked = 0; io.layers = { if (++asked == 1) "" else list("Client", under = 1) }
        go(); pass(1_600); assertEquals(0, io.up); assertEquals(End.DISPLAY.words, st.note); assertTrue(st.warn)
        // better still, it doesn't come up there at all
        io.numbers = which.replace("layerStack=2", "layerStack=1"); go(); assertEquals(1, io.shown); assertTrue(st.note!!, "mixed up" in st.note!!); assertTrue(st.warn)
        // Android says nothing: only with the climate strip where it belongs
        io.numbers = "(failed: no answer)"; io.strip = null; go(); assertEquals(1, io.shown); assertTrue("doesn't say" in st.note!!)
        io.strip = 1; io.layers = { list() }; go(); assertEquals(2, io.shown); session.stop(End.STOP)
        // an answer that takes too long is none, and what stops meanwhile stays stopped
        io.silent = true; go(); assertTrue(st.looking); assertEquals(2, io.shown); pass(5_800); assertEquals(2, io.shown); pass(400); assertFalse(st.looking); assertEquals(3, io.shown); session.stop(End.STOP)
        go(); session.stop(End.STOP); assertFalse(st.looking); pass(8_000); assertEquals(3, io.shown)
        go(); io.car = Car(Gear.D, 0.0); pass(7_000); assertEquals("not in Park any more", 3, io.shown); assertEquals("Put the car in Park first", st.note)
    }

    @Test fun eachLookHasItsOwnFields() {
        pass(200); assertEquals(Look.NORMAL, st.look); io.look = Look.CHARGING; pass(200); assertEquals("it shows what Driftwood knows", Look.CHARGING, st.look); io.look = Look.NORMAL
        session.tapped("A1"); assertTrue("nothing was up yet", st.seen.isEmpty())
        go(); assertEquals(Look.NORMAL, st.look); session.tapped("A1"); session.tapped("nonsense"); session.stop(End.STOP); session.tapped("B3"); session.clear(true)
        io.look = Look.TRIP; pass(1_000); assertEquals("while it is tapped it stays", Look.NORMAL, st.look); go(); assertEquals(Look.TRIP, st.look); session.nothing()
        // the driver knows better, for this go and the next one
        session.pick(Look.CHARGING); session.tapped("H2"); session.clear(false); session.stop(End.STOP); io.look = Look.NORMAL; go(); assertEquals(Look.CHARGING, st.look); session.stop(End.STOP); go(); assertEquals(Look.NORMAL, st.look)
        assertEquals(mapOf(Look.NORMAL to Seen(setOf("A1", "B3"), clear = true), Look.TRIP to Seen(none = true), Look.CHARGING to Seen(setOf("H2"), clear = false)), st.seen); assertEquals(4, st.goes)
    }

    /** Between the go in Park and the one on the charger the car sleeps, and Driftwood starts anew. */
    @Test fun whatWasTappedIsKeptUntilStartOver() {
        go(); pass(2_000); session.tapped("C2"); session.stop(End.STOP); pass(3_000); io.server = "Upload failed: UnknownHostException: no address"; session.send()
        assertFalse(st.done); assertEquals("Not sent: no internet. What you tapped is kept. Try again", st.sent); io.server = "Uploaded: ok"; session.send(); assertTrue(st.done); assertEquals("Sent at 14:32", st.sent)
        session = InlaySession(io) {}; assertEquals(Seen(setOf("C2")), st.seen[Look.NORMAL]); assertEquals(1, st.goes); assertTrue(st.begun); assertTrue("sent before", st.done)
        io.look = Look.CHARGING; go(); assertFalse("something new", st.done); pass(2_000); session.nothing(); session.stop(End.STOP); pass(3_000); session.send()
        val r = io.reports.last(); for (line in listOf("Shown 2 times: 1 Normal, 2 Charging", "Normal\nSeen: C2\n", "Charging\nSeen: none of it\n", "(go 1, card up,", "(go 2, card up,", "(go 2, the card gone,")) assertTrue(line, line in r)
        session.over(); assertTrue(st.seen.isEmpty()); assertEquals(0, st.goes); assertFalse(st.begun); assertNull(io.disk); session = InlaySession(io) {}; assertEquals(0, st.goes)
        assertTrue("(413)" in InlayTestRules.sent("Upload failed: HTTP 413 too large", "14:32")); assertTrue("too slow" in InlayTestRules.sent("Upload failed: SocketTimeoutException: x", "14:32"))
    }

    @Test fun whatIsSavedComesBack() {
        val k = Kept(listOf(Look.NORMAL, Look.CHARGING), mapOf(Look.NORMAL to Seen(setOf("A1", "H3"), clear = false), Look.TRIP to Seen(none = true)), "1280 x 400", "1280 x 360 at 0, 0, Client", listOf("a", "b \"c\""), listOf(Read(1, "card up", "14:32", "x | y", "line\nline")), sent = true)
        assertEquals(k, InlayTestRules.load(InlayTestRules.save(k))); assertEquals(Kept(), InlayTestRules.load(InlayTestRules.save(Kept())))
        for (bad in listOf(null, "", "{", "{}", "[]", InlayTestRules.save(k).replace("CHARGING", "MAP"))) assertEquals("$bad", Kept(), InlayTestRules.load(bad))
    }

    @Test fun theReportSaysWhatWasSeen() {
        session.clear(true); session.send(); assertTrue("nothing to say yet", io.reports.isEmpty() && st.seen.isEmpty())
        go(); pass(2_000); session.tapped("A1"); session.tapped("B3"); session.send(); assertTrue("not while the card is up", io.reports.isEmpty())
        session.stop(End.STOP); session.clear(false); session.send(); assertTrue("what is still to be read goes with it", io.reports.isEmpty() && st.sending); session.tapped("C1"); pass(2_000)
        val r = io.reports.single()
        for (line in listOf("Nova Car Probe report (driver display test)", "Driftwood 2.6.1", "Display 2: 1280 x 400", "The card: 1280 x 360 at 0, 0, Client. Android's picture there: 1280 x 400", "Shown 1 times: 1 Normal",
            "Normal\nSeen: A1 B3\nA1 -- -- -- -- -- -- --\n-- -- -- -- -- -- -- --\n-- B3 -- -- -- -- -- --\nSpeed, gear, lights and turn signals as clear as before: NO\n", "Charging\nSeen: not said\nSpeed, gear, lights and turn signals as clear as before: not answered",
            "go 1, Normal: card up on display 2 (1280 x 400)", "go 1: The card is gone", "listed under display 2", "$ ${InlayTestRules.WHICH}   (go 1, before the card, ", "$ ${InlayTestRules.DISPLAYS}   (go 1, card up, ",
            "$ ${InlayTestRules.ASKED}   (go 1, card up, ", "$ ${InlayTestRules.LAYERS}   (go 1, card up, ", "$ ${InlayTestRules.AFTER}   (go 1, the card gone, ")) assertTrue("$line\n----\n$r", line in r)
        assertEquals("nothing is taken out that is needed", r, CarProbe.redact(r))
        assertTrue(st.done); assertEquals("Sent at 14:32. Its number: p123", st.sent); session.send(); assertEquals("once", 1, io.reports.size)
        session.pick(Look.TRIP); assertTrue("only looked at", st.done); session.pick(Look.NORMAL); session.clear(true); assertFalse(st.done); session.send(); assertEquals("a change can go out again", 2, io.reports.size)
        assertTrue(st.seen.getValue(Look.NORMAL).clear == true)
    }

    /** Stop and Send right after the start: what was still to be read goes with it, and says that the card was gone by then. */
    @Test fun aHurriedOneIsReadToo() {
        go(); pass(200); session.stop(End.STOP); session.send(); pass(3_000)
        assertTrue("$ ${InlayTestRules.LAYERS}   (go 1, card gone by then, " in io.reports.single()); io.commands.clear(); pass(5_000); assertTrue("once", io.commands.isEmpty())
        // readings that never come back don't hold it up for good
        go(); io.silent = true; session.stop(End.STOP); session.clear(true); session.send(); pass(29_000); assertTrue(st.sending); assertEquals(1, io.reports.size); pass(1_200); assertEquals(2, io.reports.size); assertTrue(st.done)
    }

    /** No card at all is a result too: what Android says about its displays can be sent. */
    @Test fun aCardThatDoesNotComeUpCanBeReported() {
        io.choice = InlayDisplay.Choice(null, "Android has no display 2 in this car"); go()
        assertFalse(st.up); assertEquals("Android has no display 2 in this car", st.note); assertTrue(InlayTestRules.DISPLAYS in io.commands)
        session.send(); assertTrue("no card: Android has no display 2 in this car" in io.reports.single()); assertTrue("Shown 0 times" in io.reports.single())
        io.choice = InlayDisplay.Choice(Info(2, true, 1280, 400), null); io.refuses = "Android didn't take the card (X)"; go(); assertEquals(io.refuses, st.note); assertEquals(0, io.up)
        // but a car that isn't in Park is only told so
        val fresh = InlaySession(Fake().also { it.car = Car(Gear.D, 0.0) }) {}; fresh.tickBox(); fresh.start(); fresh.send(); assertEquals("Put the car in Park first", fresh.state.note); assertFalse(fresh.state.begun)
    }
}
