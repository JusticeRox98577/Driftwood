package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.CarButtons.Action
import org.oceanlive.nova.icc.CarKeyLog.Scope
import org.oceanlive.nova.icc.CarKeyLog.State
import org.oceanlive.nova.media.LastPlayer
import java.util.TimeZone

/** The car's key lines in its log: what they say, which count, and which presses are Driftwood's from there. */
class CarKeyLogTest {
    private val tz = TimeZone.getTimeZone("America/New_York")

    /** The wall clock at a line's time of the excerpt (01-05 10:20:ss.mmm), in ms. */
    private fun at(s: Int, ms: Int, tz: TimeZone = this.tz, month: Int = 1, day: Int = 5, hour: Int = 10, min: Int = 20): Long =
        java.util.GregorianCalendar(tz).apply { clear(); set(2026, month - 1, day, hour, min, s) }.timeInMillis + ms

    private fun signed(line: String, uid: String = " 1000") = line.replace("D/CAR.INPUT( 2818)", "D/CAR.INPUT($uid: 2818)")

    private fun intake(now: () -> Long, trusted: (Int) -> Boolean = { it == 1000 }) = CarKeyLog.Intake(trusted, now, { tz })

    /** Each line read 20 ms after it was written, as the reader does. */
    private fun live(lines: List<String>, trusted: (Int) -> Boolean = { it == 1000 }): List<CarKeyLog.Event> {
        var now = 0L
        val i = intake({ now }, trusted)
        return lines.mapNotNull { l ->
            val (s, ms) = Regex("""10:20:(\d\d)\.(\d\d\d)""").find(l)!!.destructured
            now = at(s.toInt(), ms.toInt()) + 20
            i.line(l)
        }
    }

    @Test fun theCarsOwnLinesAreRead() {
        assertEquals(CarKeyLog.Line(287, down = true, repeat = 0, uid = null), CarKeyLog.parse(EXCERPT[1]))
        assertEquals(CarKeyLog.Line(287, down = false, repeat = 0, uid = 1000), CarKeyLog.parse(signed(EXCERPT[3])))
        assertEquals(CarKeyLog.Line(292, down = true, repeat = 1, uid = 1000), CarKeyLog.parse(signed(EXCERPT.first { "repeat:1" in it }, " system")))
        // the HAL's line of the same press is another tag: never a second press
        assertNull(CarKeyLog.parse(EXCERPT[0]))
        for (bad in listOf("", "--------- beginning of main", "01-05 10:20:11.672 D/CAR.INPUT( 1000: 2818): HK event received! keycode:287",
            "01-05 10:20:11.672 D/CAR.INPUT( 1000: 2818): HK event received! keycode:287 action:2 repeat:0 flags:0",
            "01-05 10:20:11.672 D/CAR.INPUT( 1000: 2818): not HK event received! keycode:287 action:0 repeat:0 flags:0",
            "01-05 10:20:11.672 D/CAR.INPUT.X( 1000: 2818): HK event received! keycode:287 action:0 repeat:0 flags:0")) assertNull(bad, CarKeyLog.parse(bad))
    }

    @Test fun everyPressOfTheExcerptIsAnEventOnce() {
        val events = live(EXCERPT.map { signed(it) })
        assertEquals(EXCERPT.count { "CAR.INPUT" in it }, events.size)
        assertEquals(listOf(287, 287, 287, 288, 288, 288, 291, 291, 291, 291, 292, 292, 292, 289), events.filter { it.down }.map { it.code })
        assertTrue(events.all { it.ageMs == 20L })
    }

    @Test fun onlyTheCarsOwnSoftwareCounts() {
        // the excerpt as it is: no writer in it, so nobody knows who wrote it
        assertTrue(live(EXCERPT).isEmpty())
        assertTrue(live(EXCERPT.map { signed(it, "10077") }).isEmpty())
        assertTrue(live(EXCERPT.map { signed(it, "u0_a7") }).isEmpty())
        // an app that writes the whole line, writer included, into its own text or tag
        val fake = "01-05 10:20:11.672 D/CAR.INPUT( 1000: 2818): HK event received! keycode:287 action:0 repeat:0 flags:0"
        assertTrue(live(listOf("01-05 10:20:11.672 D/x(10077: 1): $fake", "01-05 10:20:11.672 D/CAR.INPUT( 1000: 2818): (10077: 1): HK event received! keycode:287 action:0 repeat:0 flags:0")).isEmpty())
        val i = intake({ at(11, 690) })
        i.line(EXCERPT[1]); assertTrue(i.unsigned); assertFalse(i.seen)
        i.line(signed(EXCERPT[1])); assertTrue(i.seen)
        // the uid is asked the way the gear's lines are
        val reader = java.io.File("src/main/java/org/oceanlive/nova/icc/CarKeyLogReader.kt").readText()
        assertTrue(reader.contains("CarKeyLog.Intake({ HeadUnit.makersUid(c, it) }"))
    }

    /** An app's own message with a carriage return and a whole made-up line after it, as Driftwood's logcat and the car's ADB hand it over. */
    @Test fun aMadeUpLineInsideAnAppsOwnNeverActs() {
        val asked = ArrayList<Int>()
        val fake = "01-05 10:20:11.672 D/CAR.INPUT( 1000: 2818): HK event received! keycode:287 action:0 repeat:0 flags:0"
        val log = "01-05 10:20:11.672 D/CAR.INPUT(10123: 99): x\r$fake\n01-05 10:20:11.680 D/CAR.INPUT(10123: 99): $fake\r\n"
        for (route in listOf("logcat", "ADB")) {
            val i = intake({ at(11, 690) }) { asked += it; it == 1000 }
            val got = ArrayList<CarKeyLog.Event>()
            if (route == "logcat") LogText.pieces(log.byteInputStream()) { got += i.text(it) }       // what readOwn does
            else for (p in log.chunked(50)) got += i.text(p)
            assertTrue(route, got.isEmpty()); assertFalse(i.seen)
            // the car's own line between them still counts
            LogText.pieces("$log$fake\n".byteInputStream()) { got += i.text(it) }
            assertEquals(route, listOf(287), got.map { it.code }); assertTrue(i.seen)
        }
        assertEquals(setOf(1000), asked.toSet())
        assertNull(CarKeyLog.parse("01-05 10:20:11.672 D/CAR.INPUT(10123: 99): x\r$fake"))
        assertNull(CarKeyLog.parse(fake.replace(" flags", "\r flags")))
    }

    @Test fun oldLinesNeverAct() {
        var now = at(19, 500)
        val i = intake({ now })
        // read all at once, as after a start: only the last ones are of just now
        assertEquals(listOf(292, 292, 292, 292, 292, 292, 289, 289), EXCERPT.mapNotNull { i.line(signed(it)) }.map { it.code })
        // the same again (a new logcat gives its last line once more): nothing
        assertTrue(EXCERPT.mapNotNull { i.line(signed(it)) }.isEmpty())
        // a day later, an hour later, a clock set back
        for (t in listOf(at(19, 500) + 86_400_000L, at(19, 500) + 3_600_000L, at(19, 500) - 3_600_000L)) { now = t; assertTrue(EXCERPT.mapNotNull { intake({ now }).line(signed(it)) }.isEmpty()) }
    }

    @Test fun ageIsTheClockOnTheWalls() {
        val line = signed(EXCERPT[1])
        assertEquals(28L, CarKeyLog.ageMs(line, at(11, 700), tz))
        assertNull(CarKeyLog.ageMs("no time", 0, tz))
        // the year turned between the two
        assertEquals(500L, CarKeyLog.ageMs("12-31 23:59:59.900 D/CAR.INPUT( 1000: 1): x", java.util.GregorianCalendar(tz).apply { clear(); set(2027, 0, 1, 0, 0, 0) }.timeInMillis + 400, tz))
        // 1:30 at night comes twice on the day the clock goes back: a line is as old as it looks, both times
        val first = java.util.GregorianCalendar(TimeZone.getTimeZone("UTC")).apply { clear(); set(2026, 10, 1, 5, 30, 0) }.timeInMillis
        for (t in listOf(first, first + 3_600_000L)) assertEquals(100L, CarKeyLog.ageMs("11-01 01:30:00.000 D/CAR.INPUT( 1000: 1): x", t + 100, tz))
    }

    @Test fun piecesOfAStreamMakeLines() {
        val i = intake({ at(11, 825) })
        val text = signed(EXCERPT[1]) + "\r\n" + signed(EXCERPT[3]) + "\n"
        val got = ArrayList<CarKeyLog.Event>()
        for (c in text.chunked(7)) got += i.text(c)
        assertEquals(listOf(true, false), got.map { it.down })
        // half a line of a stream that ended is nothing with the next one
        i.text(signed(EXCERPT[1]).take(40)); i.fresh()
        assertTrue(i.text("\n").isEmpty())
        // never a line without an end
        i.text("x".repeat(100_000)); assertTrue(i.text("\n").isEmpty())
    }

    // ---- whose a press is ----

    private fun scope(front: String?, coast: Boolean = false, launcher: FiskerLauncher.State? = FiskerLauncher.State.REMOVED, reading: Boolean = true, autoKit: Boolean = true) =
        CarKeyLog.scope(reading, launcher, front, coast, autoKit)

    @Test fun whichPressesAreDriftwoods() {
        assertEquals(Scope.ALL, scope("com.apple.android.music"))
        assertEquals(Scope.ALL, scope(null))
        // Fisker's launcher shown: its input service has the keys, whatever is in front; not looked for yet: nobody knows
        for (l in listOf(FiskerLauncher.State.INSTALLED, null)) for (c in listOf(true, false)) assertEquals(Scope.NONE, scope("com.apple.android.music", c, l))
        for (l in listOf(FiskerLauncher.State.REMOVED, FiskerLauncher.State.UNINSTALLED, FiskerLauncher.State.DISABLED, FiskerLauncher.State.UNKNOWN)) assertEquals(Scope.ALL, scope("x", launcher = l))
        assertEquals(Scope.NONE, scope("com.apple.android.music", reading = false))
        assertEquals(Scope.NOT_TRACKS, scope("com.coastplay", coast = true))
        // AutoKit: Driftwood's, unless the owner left it its keys
        val kit = org.oceanlive.nova.car.DriveConfirm.projectionApps.first { ProjectionFront.isProjection(it) }
        assertEquals(Scope.ALL, scope(kit)); assertEquals(Scope.NONE, scope(kit, autoKit = false))
        assertEquals(Scope.ALL, scope("com.apple.android.music", autoKit = false))
    }

    /** CarPlay's music behind a map: the track keys are Driftwood's only when CoastPlay's session says it takes them. */
    @Test fun coastPlayBehindAnotherApp() {
        fun scope(last: LastPlayer.Player?, front: String? = "com.google.android.apps.maps", reading: Boolean = true, autoKit: Boolean = true) =
            CarKeyLog.scope(reading, FiskerLauncher.State.REMOVED, front, coast = false, overAutoKit = autoKit, coastPlays = CarKeyLog.coastKeepsTracks(last))
        val coast = LastPlayer.Player("com.coastplay", session = true, takesTracks = false)
        assertEquals(Scope.NOT_TRACKS, scope(coast))
        assertEquals(Scope.ALL, scope(coast.copy(takesTracks = true)))
        assertEquals(Scope.ALL, scope(coast.copy(session = false)))                         // CarPlay ended: nobody else has them
        assertEquals(Scope.ALL, scope(LastPlayer.Player("com.apple.android.music", session = true, takesTracks = false)))
        assertEquals(Scope.ALL, scope(null))
        assertEquals(Scope.NONE, scope(coast, reading = false))
        val kit = org.oceanlive.nova.car.DriveConfirm.projectionApps.first { ProjectionFront.isProjection(it) }
        assertEquals(Scope.NONE, scope(coast, front = kit, autoKit = false))
        // PlaybackState's own numbers: play, pause, previous, next, play / pause
        val (play, pause, previous, next, toggle) = listOf(android.media.session.PlaybackState.ACTION_PLAY, android.media.session.PlaybackState.ACTION_PAUSE,
            android.media.session.PlaybackState.ACTION_SKIP_TO_PREVIOUS, android.media.session.PlaybackState.ACTION_SKIP_TO_NEXT, android.media.session.PlaybackState.ACTION_PLAY_PAUSE)
        assertTrue(CarButtons.takesTracks(next or previous or toggle) && CarButtons.takesTracks(next or previous or play or pause))
        for (a in listOf(0L, next, next or previous, next or previous or play, previous or toggle, play or pause or toggle)) assertFalse("$a", CarButtons.takesTracks(a))
    }

    /** CarPlay on screen: its music's keys go to its session when that takes them; what CoastPlay keeps, it keeps. */
    @Test fun coastPlayOnScreenGetsItsTracksFromDriftwood() {
        val coast = LastPlayer.Player("com.coastplay", session = true, takesTracks = true)
        assertFalse(CarKeyLog.coastsTracks(coast = true, besides = false, last = coast))
        for (own in listOf(null, coast.copy(takesTracks = false), coast.copy(session = false), LastPlayer.Player("com.apple.android.music", session = true, takesTracks = true)))
            assertTrue("$own", CarKeyLog.coastsTracks(coast = true, besides = false, last = own))
        assertFalse("another player is heard", CarKeyLog.coastsTracks(coast = true, besides = true, last = null))
        assertFalse("not on screen", CarKeyLog.coastsTracks(coast = false, besides = false, last = null))
        // never both: not before CoastPlay has read that Driftwood acts on it
        assertTrue(CarKeyLog.notYetListed(Scope.ALL, Action.NEXT_TRACK, listed = false)); assertFalse(CarKeyLog.notYetListed(Scope.ALL, Action.NEXT_TRACK, listed = true))
        // and the list is told anew when the player changes what it takes
        assertTrue("Media.last" in java.io.File("src/main/java/org/oceanlive/nova/icc/SettingsProvider.kt").readText().substringAfter("val log = combine(").substringBefore("}"))
    }

    /** Pause, then the same key again: CoastPlay on screen and paused is still the one that gets "play". */
    @Test fun aSecondPressResumesCarPlay() {
        for (state in listOf(2, 1, 0, null)) {                                  // paused, stopped, none, says nothing
            val list = listOf(CarButtons.Session("com.android.bluetooth", 2, front = false, last = false),
                CarButtons.Session("com.coastplay", state, front = true, last = true))
            assertEquals("$state", 1, CarButtons.bestSession(list))
            assertFalse(CarButtons.sessionActive(state))                        // so the press says play, not pause
        }
    }

    /** CoastPlay comes up: until it has read /claimed again it leaves alone what was listed, so Driftwood still acts on that. */
    @Test fun noPressIsLostAsCoastPlayComesUp() {
        assertTrue(CarKeyLog.stillListed(listed = true, sinceMs = 0)); assertTrue(CarKeyLog.stillListed(true, SettingsProvider.NOTIFY_AFTER_MS + 300))
        assertFalse(CarKeyLog.stillListed(listed = false, sinceMs = 0)); assertFalse(CarKeyLog.stillListed(true, 1_001)); assertFalse(CarKeyLog.stillListed(true, -1))
        val dir = "src/main/java/org/oceanlive/nova/icc"
        val takes = java.io.File("$dir/CarKeyLogReader.kt").readText().substringAfter("fun takes(").substringBefore("\n    }")
        assertTrue(takes.contains("scope == CarKeyLog.Scope.NOT_TRACKS && ") && takes.contains("stillListed(code in listed,"))
        // the answer is kept as it is given
        assertTrue(java.io.File("$dir/SettingsProvider.kt").readText().substringAfter("PATH_CLAIMED -> ").substringBefore("else ->").contains("CarKeyLogReader.listed = "))
    }

    @Test fun coastPlayOnScreen() {
        assertTrue(CarKeyLog.coastOnScreen(front = "com.coastplay", window = false, installed = true))
        assertTrue(CarKeyLog.coastOnScreen(front = "org.oceanlive.nova", window = true, installed = true))     // its drive window
        assertFalse(CarKeyLog.coastOnScreen(front = "com.apple.android.music", window = false, installed = true))
        // nobody says what is in front: it may be CoastPlay, where it is installed
        assertTrue(CarKeyLog.coastOnScreen(front = null, window = false, installed = true))
        assertFalse(CarKeyLog.coastOnScreen(front = null, window = false, installed = false))
    }

    @Test fun onlyTheCarsOwnCodesActFromTheLog() {
        for (code in 284..292) assertTrue(CarKeyLog.takes(Scope.ALL, code, CarKeys.Config().action(code)))
        assertTrue(CarKeyLog.takes(Scope.ALL, 301, null))                                  // seen by learn mode; nobody mapped it, so Path passes it
        // Android acts on these itself, whatever Driftwood does
        for (code in listOf(24, 25, 85, 87, 88, 126, 127, 283)) assertFalse("$code", CarKeyLog.takes(Scope.ALL, code, Action.VOLUME_UP))
        for (code in 284..292) assertFalse(CarKeyLog.takes(Scope.NONE, code, Action.VOLUME_UP))
        assertTrue(CarKeyLog.takes(Scope.NOT_TRACKS, 287, Action.VOLUME_UP) && CarKeyLog.takes(Scope.NOT_TRACKS, 289, Action.HOME))
        for (a in listOf(Action.NEXT_TRACK, Action.PREVIOUS_TRACK, Action.PLAY_PAUSE)) assertFalse(CarKeyLog.takes(Scope.NOT_TRACKS, 286, a))
    }

    // ---- reading it ----

    @Test fun readsOnlyWhileItShould() {
        val gone = FiskerLauncher.State.REMOVED
        assertNull(CarKeyLog.waits(on = true, buttonsOn = true, launcher = gone, carOn = true))
        assertEquals(State.BUTTONS_OFF, CarKeyLog.waits(true, false, gone, true))
        assertEquals(State.OFF, CarKeyLog.waits(false, true, gone, true))
        assertEquals(State.LOOKING, CarKeyLog.waits(true, true, null, true))
        assertEquals(State.FISKER, CarKeyLog.waits(true, true, FiskerLauncher.State.INSTALLED, true))
        assertEquals(State.ASLEEP, CarKeyLog.waits(true, true, gone, carOn = false))
        assertEquals(listOf(State.WORKS), State.entries.filter { it.works })
        // one line in both looks, and the truth: what works, or what is missing
        for (on in listOf(true, false)) for (s in State.entries) for (b in listOf(true, false)) CarKeyLog.line(on, s, b).let { assertTrue(it, it.length <= 100 && !it.endsWith('.')) }
        assertEquals(State.WORKS.line, CarKeyLog.line(true, State.WORKS, bridge = true))
        assertTrue(CarKeyLog.line(true, State.WORKS, bridge = false).contains("bridge"))
        assertEquals(State.OFF.line, CarKeyLog.line(false, State.WORKS, bridge = true))
        // CoastPlay is on the car and nobody says what is in front: the track keys do nothing there, and the line says so
        assertFalse(CarKeyLog.takes(scope(null, coast = CarKeyLog.coastOnScreen(null, window = false, installed = true)), 286, Action.NEXT_TRACK))
        for (b in listOf(true, false)) CarKeyLog.line(true, State.WORKS, bridge = b, tracks = false).let {
            assertTrue(it, it.length <= 100 && !it.endsWith('.') && it.contains("floating buttons") && !it.contains("every app")); assertEquals(it, !b, it.contains("bridge"))
        }
        assertEquals(State.LISTENING.line, CarKeyLog.line(true, State.LISTENING, bridge = true, tracks = false))
        assertEquals(State.OFF.line, CarKeyLog.line(false, State.WORKS, bridge = true, tracks = false))
        assertTrue(java.io.File("src/main/java/org/oceanlive/nova/ui/CarButtonsSettings.kt").readText().contains("CarKeyLog.line(on, state,"))
    }

    @Test fun mayReadTheWholeLogOnlyWithTheGroup() {
        assertTrue(CarKeyLog.mayRead("Name:\tnova\nGroups:\t1007 3003 9997 50101 \nVmPeak:\t1"))
        assertFalse(CarKeyLog.mayRead("Name:\tnova\nGroups:\t3003 9997 11007 \n"))
        assertFalse(CarKeyLog.mayRead("")); assertFalse(CarKeyLog.mayRead("Gid:\t1007"))
        assertEquals(State.RESTART, CarKeyLog.missing(granted = true)); assertEquals(State.NO_ACCESS, CarKeyLog.missing(granted = false))
    }

    @Test fun thePausesGrow() {
        assertEquals(listOf(1_000L, 1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 60_000L, 60_000L), listOf(0, 1, 2, 3, 4, 5, 6, 7, 500).map { CarKeyLog.retryMs(it) })
    }

    /** Driftwood's own logcat that ends at once, three times: the car's ADB, and back when that isn't there either. */
    @Test fun aLogcatThatWontRunGivesWayToTheAdb() {
        assertEquals(listOf(true, true, true, false, false), (0..4).map { CarKeyLog.ownFirst(it) })
        val loop = java.io.File("src/main/java/org/oceanlive/nova/icc/CarKeyLogReader.kt").readText().substringAfter("private fun loop(").substringBefore("private fun readOverAdb(")
        assertTrue(loop.contains("val own = may && CarKeyLog.ownFirst(ownBad)"))
        // nothing in there ends Driftwood, and a logcat that was started is always ended
        assertEquals(2, Regex("""catch \(e: Throwable\)""").findAll(loop).count())
        assertTrue(loop.substringAfter("ProcessBuilder(").substringBefore("try {").lines().size <= 3)
        assertTrue(loop.contains("finally { end(p);"))
    }

    /** One tag, from now on, with who wrote it; over the ADB it must end when its stream does (tried with mksh, Android's shell). */
    @Test fun theCommandIsNarrow() {
        assertEquals("logcat -v time -v uid -T 1 CAR.INPUT:D *:S", CarKeyLog.LOGCAT.joinToString(" "))
        assertEquals("exec 3<&0; logcat -v time -v uid -T 1 CAR.INPUT:D '*:S' 3<&- & P=\$!; { read X <&3; kill \$P; } & R=\$!; exec 3<&-; wait \$P; kill \$R", CarKeyLog.SHELL)
    }

    /** Started and stopped with the car's buttons, so with the service; and never through a lock anybody else needs. */
    @Test fun livesAndEndsWithTheButtons() {
        val dir = "src/main/java/org/oceanlive/nova/icc"
        val runner = java.io.File("$dir/CarButtonsRunner.kt").readText()
        assertTrue(runner.substringAfter("@Synchronized fun start(").substringBefore("generation = ").contains("CarKeyLogReader.start(c)"))
        assertTrue(runner.substringAfter("@Synchronized fun stop()").substringBefore("statusState").contains("CarKeyLogReader.stop()"))
        val reader = java.io.File("$dir/CarKeyLogReader.kt").readText()
        for (other in listOf("LocalAdb.exec", "LocalAdb.logExec", "LocalAdb.locked", "VhalBridge.")) assertFalse(other, reader.contains(other))
    }

    companion object {
        /** The volume roller, the left scroll wheel and its press, in the form logcat gives them without uids. */
        val EXCERPT = """
01-05 10:20:11.657 I/HarmanVehicleHAL( 2054): HAL VHAL input: keyEvent:287, value: 1
01-05 10:20:11.672 D/CAR.INPUT( 2818): HK event received! keycode:287 action:0 repeat:0 flags:0
01-05 10:20:11.809 I/HarmanVehicleHAL( 2054): HAL VHAL input: keyEvent:287, value: 0
01-05 10:20:11.820 D/CAR.INPUT( 2818): HK event received! keycode:287 action:1 repeat:0 flags:0
01-05 10:20:12.035 I/HarmanVehicleHAL( 2054): HAL VHAL input: keyEvent:287, value: 1
01-05 10:20:12.037 D/CAR.INPUT( 2818): HK event received! keycode:287 action:0 repeat:0 flags:0
01-05 10:20:12.149 I/HarmanVehicleHAL( 2054): HAL VHAL input: keyEvent:287, value: 0
01-05 10:20:12.163 D/CAR.INPUT( 2818): HK event received! keycode:287 action:1 repeat:0 flags:0
01-05 10:20:12.421 D/CAR.INPUT( 2818): HK event received! keycode:287 action:0 repeat:0 flags:0
01-05 10:20:12.569 D/CAR.INPUT( 2818): HK event received! keycode:287 action:1 repeat:0 flags:0
01-05 10:20:13.081 D/CAR.INPUT( 2818): HK event received! keycode:288 action:0 repeat:0 flags:0
01-05 10:20:13.261 D/CAR.INPUT( 2818): HK event received! keycode:288 action:1 repeat:0 flags:0
01-05 10:20:13.530 D/CAR.INPUT( 2818): HK event received! keycode:288 action:0 repeat:0 flags:0
01-05 10:20:13.708 D/CAR.INPUT( 2818): HK event received! keycode:288 action:1 repeat:0 flags:0
01-05 10:20:13.985 D/CAR.INPUT( 2818): HK event received! keycode:288 action:0 repeat:0 flags:0
01-05 10:20:14.221 D/CAR.INPUT( 2818): HK event received! keycode:288 action:1 repeat:0 flags:0
01-05 10:20:16.477 D/CAR.INPUT( 2818): HK event received! keycode:291 action:0 repeat:0 flags:0
01-05 10:20:16.595 D/CAR.INPUT( 2818): HK event received! keycode:291 action:1 repeat:0 flags:0
01-05 10:20:16.890 D/CAR.INPUT( 2818): HK event received! keycode:291 action:0 repeat:0 flags:0
01-05 10:20:17.051 D/CAR.INPUT( 2818): HK event received! keycode:291 action:1 repeat:0 flags:0
01-05 10:20:17.220 D/CAR.INPUT( 2818): HK event received! keycode:291 action:0 repeat:0 flags:0
01-05 10:20:17.375 D/CAR.INPUT( 2818): HK event received! keycode:291 action:1 repeat:0 flags:0
01-05 10:20:17.671 D/CAR.INPUT( 2818): HK event received! keycode:291 action:0 repeat:0 flags:0
01-05 10:20:17.795 D/CAR.INPUT( 2818): HK event received! keycode:291 action:1 repeat:0 flags:0
01-05 10:20:18.048 D/CAR.INPUT( 2818): HK event received! keycode:292 action:0 repeat:0 flags:0
01-05 10:20:18.185 D/CAR.INPUT( 2818): HK event received! keycode:292 action:1 repeat:0 flags:0
01-05 10:20:18.425 D/CAR.INPUT( 2818): HK event received! keycode:292 action:0 repeat:0 flags:0
01-05 10:20:18.516 D/CAR.INPUT( 2818): HK event received! keycode:292 action:1 repeat:0 flags:0
01-05 10:20:18.781 D/CAR.INPUT( 2818): HK event received! keycode:292 action:0 repeat:1 flags:0
01-05 10:20:18.842 D/CAR.INPUT( 2818): HK event received! keycode:292 action:1 repeat:1 flags:0
01-05 10:20:19.321 D/CAR.INPUT( 2818): HK event received! keycode:289 action:0 repeat:0 flags:0
01-05 10:20:19.474 D/CAR.INPUT( 2818): HK event received! keycode:289 action:1 repeat:0 flags:0
""".trim().lines()
    }
}
