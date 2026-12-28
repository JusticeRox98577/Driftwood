package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalInspectionMode
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.cluster.Area
import org.oceanlive.nova.cluster.CameraStatus
import org.oceanlive.nova.cluster.ClusterCharge
import org.oceanlive.nova.cluster.ClusterDemo
import org.oceanlive.nova.cluster.ClusterLayout
import org.oceanlive.nova.cluster.ClusterModel
import org.oceanlive.nova.cluster.ClusterPlaces
import org.oceanlive.nova.cluster.ClusterSettings
import org.oceanlive.nova.cluster.ClusterTrip
import org.oceanlive.nova.cluster.ClusterView
import org.oceanlive.nova.cluster.DemoReverseCamera
import org.oceanlive.nova.cluster.InlayPart
import org.oceanlive.nova.cluster.ReverseCameraSource
import org.oceanlive.nova.cluster.StateWords
import org.oceanlive.nova.cluster.Telltale
import org.oceanlive.nova.cluster.TelltaleColor
import org.oceanlive.nova.cluster.Telltales
import org.oceanlive.nova.cluster.TripStats
import org.oceanlive.nova.cluster.Units
import org.oceanlive.nova.cluster.WarningWords
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.PowerState
import org.oceanlive.nova.link.Status
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.link.Why
import org.oceanlive.nova.media.NowPlaying
import org.oceanlive.nova.nav.Turn
import kotlin.math.abs

/**
 * Pictures of the driver display's layouts in OV Oops by day and at night, at the size of the car's own (1920 x 360,
 * ui/ClusterThirds.kt): quiet, driving, guiding, playing, two warnings, nothing read, the wheel on the right, charging; and
 * at taller ones (ui/ClusterBoard.kt). Every picture is looked at as well: each lit light shows in its place in its own
 * colour, each dark one is dark, and nothing but the figures is where the speed stands.
 */
class ClusterBoardScreensTest {
    private val look = Looked()

    private fun screen(w: Int, h: Int) = DeviceConfig(screenWidth = w, screenHeight = h, xdpi = 240, ydpi = 240, orientation = ScreenOrientation.LANDSCAPE, density = Density.HIGH)

    @get:Rule val paparazzi = Paparazzi(deviceConfig = screen(1920, 360), theme = "android:Theme.Material.NoActionBar", useDeviceResolution = true, snapshotHandler = look.handler)

    @Before fun still() = Motion.setForPreview(false)
    @After fun back() = Themes.setForPreview(NovaLooks.Ocean, night = false)

    /** Every light read, and off. */
    private val dark = Telltales.NEEDED.associateWith { 0.0 }
    private val battery = dark + mapOf(CarKeys.SOC to 78.0, CarKeys.RANGE_KM to 344.0, CarKeys.OUTSIDE_C to 12.0, CarKeys.ODOMETER_KM to 19_860.0)
    private val used = TripStats(recentWhPerKm = 176.0, tripWhPerKm = 188.0, tripKm = 42.3)
    private val song = NowPlaying("Midnight Coastline", "Harbor Lights", "Spotify", "", true, 84_000, 0, 0f, 221_000, null)
    private val trip = ClusterTrip(Turn.RIGHT, "0.3 mi", "Pacific Coast Hwy", "55", PREVIEW_NOW.time + 38 * 60_000L, "38 min", "24 mi", 61)

    private fun car(gear: Gear, kmh: Double, ignition: Boolean = true) = NovaState(linkUp = true, supervisorVersion = 1,
        status = Status(PowerState.RUN, true, Why.NONE, 12_640, 0x6F), vehicle = Vehicle(gear, (kmh * 100).toInt(), ignition))

    private fun view(state: NovaState, signals: Map<String, Double>, units: Units = Units.MI) = ClusterModel.view(state, signals, null, ClusterSettings(units), used)

    private class NoFeed : ReverseCameraSource {
        private val inner = DemoReverseCamera()
        var composed = false
        override val status = MutableStateFlow(CameraStatus.LIVE)
        @Composable override fun Feed(modifier: Modifier) { composed = true; inner.Feed(modifier) }
    }

    private val words = mutableListOf<Written>()
    /** What a driver's own data may be too long for: a title, an artist or a street ends in dots; nothing of ours does. */
    private val theirs = setOf(LONG, TITLE, "Paused · ")
    /** The letters that belong to a light's drawing. */
    private val drawn = setOf("ABS", "ESC", "OFF", "AEB", "HOLD", "A")

    /** On the car's flat display and in a rectangle of it: nothing of ours is cut, nothing smaller than 24 but the map's credit and the sign's one word, one typeface. */
    private fun read(name: String, gauges: Boolean = false) {
        assertTrue("$name: words were read", words.isNotEmpty() || gauges)
        for (w in words.filter { it.text !in drawn && it.text.isNotBlank() }) {
            if (theirs.none { it in w.text }) assertTrue("$name: '${w.text}' is cut", !w.cut)
            if (gauges) continue
            val least = when (w.text) { "Demo map" -> 18f; "LIMIT" -> 20f; else -> 24f }
            assertTrue("$name: '${w.text}' is written ${w.size}", w.size >= least - .01f)
            assertEquals("$name: the typeface of '${w.text}'", NunitoSans, w.font)
        }
    }

    private fun shot(name: String, v: ClusterView, x: ClusterExtras, night: Boolean, w: Int = 1920, h: Int = 360, l: NovaLook = NovaLooks.Stock, camera: Boolean = false, demo: Boolean = false) {
        if (l.nightPalette != null) Themes.setForPreview(l, hour = 20f, night = night) else Themes.setForPreview(l)
        paparazzi.unsafeUpdateConfig(screen(w, h))
        val feed = NoFeed()
        paparazzi.snapshot("$name${if (night) "" else "-day"}") {
            CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides true) {
                NovaTheme { Reading(words) { ClusterScreen(v, feed, demo = demo, x = x.copy(drawnMap = true)) } }
            }
        }
        if (ClusterPlaces.isFlat(w.toFloat(), h.toFloat()) && !camera) read(name, x.layout == ClusterLayout.GAUGES)
        assertEquals("$name: the camera's picture only in reverse", camera, feed.composed)
        check(name, v, x, w, h, l.after(night), numbers = !camera)
    }

    private fun near(p: Int, c: Int, by: Int = 40) = (0..16 step 8).all { abs((p shr it and 0xFF) - (c shr it and 0xFF)) <= by }

    /** The picture against the places: what must be seen is there, and nothing else is. */
    private fun check(name: String, v: ClusterView, x: ClusterExtras, w: Int, h: Int, l: NovaLook, numbers: Boolean) {
        val s = look.last!!
        assertEquals("$name: drawn pixel for pixel", w to h, s.w to s.h)
        val charging = x.charge != null && v.charging && v.gear == Gear.P && !x.back
        val p = ClusterPlaces.of(if (x.back) ClusterLayout.CALM else x.layout, w.toFloat(), h.toFloat(), x.rhd, x.trip != null && !x.back, charging)
        val u = p.frame.unit
        // a dark light: its own black ground; on the flat display, where a light brings its ground with it, the look's ground
        val ground = if (p.flat) BoardInk.of(l).ground.toArgb() else TelltaleColor.GROUND
        fun pixels(a: Area) = sequence { for (yy in (a.y * u).toInt() + 1 until (a.bottom * u).toInt() - 1) for (xx in (a.x * u).toInt() + 1 until (a.right * u).toInt() - 1) yield(s[xx, yy]) }
        val lit = v.lights.toSet() + listOfNotNull(Telltale.TURN_LEFT.takeIf { v.turnLeft }, Telltale.TURN_RIGHT.takeIf { v.turnRight })
        for ((t, a) in p.lamps + (Telltale.TURN_LEFT to p.left) + (Telltale.TURN_RIGHT to p.right)) {
            val all = pixels(a).toList()
            if (x.check || t in lit) {
                val n = all.count { near(it, t.color.argb) }
                assertTrue("$name: ${t.id} lit in its place and colour ($n of ${all.size})", n > all.size / 25)
                // FMVSS 108, S9.5.1: as much blue light as a circle of 3/16 in, 17.8 mm2 of a glass 9.8 in across
                if (t == Telltale.HIGH_BEAM && w == 1920 && h == 360) assertTrue("$name: the high beam lights $n pixels", n >= 1_097)
            } else if (t in v.unread) {
                val dash = if (p.flat && BoardInk.of(l).light) BoardInk.of(l).quiet.toArgb() else 0xFFB5B6BD.toInt()
                assertTrue("$name: ${t.id} says it isn't read", all.any { near(it, dash, 20) } && all.none { near(it, t.color.argb, 20) })
            // a dark one isn't there at all, an arrow as little as any other; on a taller display a neighbour's soft glow may reach in
            } else assertTrue("$name: ${t.id} is dark", all.all { near(it, ground, 44) })
        }
        if (!numbers) return
        // figures in the look's ink on its plain ground, and every pixel between them a mix of the two
        val ink = BoardInk.of(l); val b = ink.ground.toArgb()
        for ((what, area, color) in listOf(Triple("speed", p.speed, ink.ink), Triple("unit", p.unit, if (p.flat) ink.unit else ink.ink))) {
            val a = color.toArgb()
            val all = pixels(area).toList()
            assertTrue("$name: the $what is written", all.count { near(it, a, 12) } > if (v.speed == null || what == "unit") 40 else all.size / 60)
            fun mixed(q: Int): Boolean {
                fun ch(c: Int, i: Int) = (c shr i and 0xFF).toDouble()
                val i = (0..16 step 8).maxByOrNull { abs(ch(a, it) - ch(b, it)) }!!
                val t = (ch(q, i) - ch(b, i)) / (ch(a, i) - ch(b, i))
                return (0..16 step 8).all { abs(ch(q, it) - (ch(b, it) + t * (ch(a, it) - ch(b, it)))) < 14 }
            }
            assertEquals("$name: nothing but the $what there", 0, all.count { !mixed(it) })
        }
    }

    private fun all(layout: ClusterLayout) {
        for (night in listOf(true, false)) {
            fun one(what: String, v: ClusterView, x: ClusterExtras) = shot("${layout.id}-$what", v, x.copy(layout = layout), night)
            one("quiet", view(car(Gear.P, 0.0), battery), ClusterExtras())
            one("driving", view(car(Gear.D, 96.0), battery + mapOf(CarKeys.POWER_KW to -21.0, CarKeys.TT_HIGH_BEAM to 1.0, CarKeys.TT_TURN_LEFT to 1.0,
                CarKeys.CRUISE_STATE to 2.0, CarKeys.CRUISE_SET_KMH to 96.6, CarKeys.CRUISE_GAP to 3.0)), ClusterExtras())
            one("guiding", view(car(Gear.D, 72.0), battery + mapOf(CarKeys.POWER_KW to -14.0, CarKeys.TT_AUTO_HIGH_BEAM to 1.0, CarKeys.TT_LANE_KEEP to 1.0)), ClusterExtras(trip = trip, song = song))
            one("paused", view(car(Gear.D, 31.0), battery + (CarKeys.POWER_KW to 6.0)), ClusterExtras(song = song.copy(playing = false, title = "Song title", artist = "Artist")))
            one("playing", view(car(Gear.D, 52.0), battery + (CarKeys.POWER_KW to 18.0)), ClusterExtras(song = song))
            one("warnings", view(car(Gear.D, 88.0), battery + mapOf(CarKeys.POWER_KW to -30.0, CarKeys.TT_BRAKE to 1.0, CarKeys.TT_TPMS to 1.0)), ClusterExtras(trip = trip, song = song))
            one("missing", view(NovaState(linkUp = true), emptyMap()), ClusterExtras())
            one("right-hand", view(car(Gear.D, 108.0), battery + (CarKeys.POWER_KW to -26.0), Units.KM), ClusterExtras(trip = trip.copy(distance = "450 m", street = "Harbour Road", limit = "110", far = "39 km"), song = song, rhd = true))
        }
    }

    @Test fun thirds() = all(ClusterLayout.THIRDS)
    @Test fun calm() = all(ClusterLayout.CALM)
    @Test fun music() = all(ClusterLayout.MUSIC)

    /** The chosen layout with everything on it. */
    @Test fun drawing() {
        val v = view(car(Gear.D, 99.8), battery + mapOf(CarKeys.RANGE_KM to 379.8, CarKeys.OUTSIDE_C to 14.4, CarKeys.TT_AUTO_HIGH_BEAM to 1.0, CarKeys.TT_TURN_RIGHT to 1.0, CarKeys.POWER_KW to -21.0))
        shot("drawing", v, ClusterExtras(ClusterLayout.THIRDS, trip.copy(distance = "0.4 mi", street = "Harbor Blvd", limit = "65", far = "12 mi", left = "14 min", arrivalMs = PREVIEW_NOW.time + 14 * 60_000L), song.copy(title = "Song title", artist = "Artist", art = cover)), night = true)
    }

    /** What is there without a map, without a song, without either, with another app's turn, and once the position is lost. */
    @Test fun missingParts() {
        val v = view(car(Gear.D, 72.0), battery + (CarKeys.POWER_KW to -14.0))
        for (night in listOf(true, false)) {
            fun one(what: String, x: ClusterExtras) = shot("thirds-$what", v, x.copy(layout = ClusterLayout.THIRDS), night)
            one("no-map", ClusterExtras(trip = trip, song = song, noMap = true))
            one("no-map-no-song", ClusterExtras(trip = trip, noMap = true))
            one("no-song", ClusterExtras(trip = trip.copy(arrivalPct = 7, low = true, street = LONG, distance = "1,200 ft")))
            one("other-app", ClusterExtras(trip = ClusterTrip(Turn.SLIGHT_LEFT, "350 ft", "", app = "Waze")))
            one("no-position", ClusterExtras(trip = ClusterTrip.LOST, song = song))
        }
    }

    /** The quiet line under the speed in the states the other pictures don't have, the car's fault of the tire warning, and the Demo in Park. */
    @Test fun otherStates() {
        val cruise = battery + mapOf(CarKeys.CRUISE_STATE to 1.0, CarKeys.CRUISE_SET_KMH to 110.0, CarKeys.CRUISE_GAP to 3.0, CarKeys.TT_CRUISE to 1.0, CarKeys.TT_LANE_KEEP to 1.0)
        for (night in listOf(true, false)) {
            shot("cruise-ready-km", view(car(Gear.D, 104.0), cruise, Units.KM), ClusterExtras(ClusterLayout.THIRDS, trip.copy(limit = "110", far = "39 km", distance = "450 m"), song), night)
            shot("demo-park", ClusterModel.view(ClusterDemo.frame(90.0).state, ClusterDemo.frame(90.0).signals, null, ClusterSettings(Units.MI), used), ClusterExtras(ClusterLayout.THIRDS, song = song), night, demo = true)
        }
        shot("tire-fault", view(car(Gear.D, 60.0), battery + (CarKeys.TT_TPMS to 2.0)), ClusterExtras(ClusterLayout.THIRDS, trip, song), night = true)
        shot("one-unread", view(car(Gear.D, 60.0), battery + (CarKeys.TT_BRAKE to 1.0) - CarKeys.TT_AEB), ClusterExtras(ClusterLayout.THIRDS, trip, song), night = true)
        // nothing plays: Music shows the map, by itself and while charging
        shot("music-no-song", view(car(Gear.D, 72.0), battery + (CarKeys.POWER_KW to -14.0)), ClusterExtras(ClusterLayout.MUSIC, trip), night = true)
    }

    /**
     * The warnings' line for every pair of them, for three, with a count and with lights that can't be read: what is chosen is
     * laid out whole and as wide as its place at most. And every quiet word that can stand under the speed fits its 208.
     */
    @Test fun everyWarningAndEveryStateFits() {
        val said = Telltale.entries.filter { it.words != null }
        val lines = buildList {
            for (i in said.indices) { add(listOf(said[i])); for (j in i + 1 until said.size) { add(listOf(said[i], said[j])); add(listOf(said[i], said[j], said[(j + 1) % said.size]).distinct()) } }
            add(Telltale.entries.toList())
        }.flatMap { lit -> listOf(emptyList(), listOf(Telltale.AEB_FAULT), listOf(Telltale.TURN_LEFT, Telltale.REAR_FOG)).map { WarningWords.ways(lit, it) } } + Telltale.entries.filter { it.mandatory }.map { WarningWords.ways(emptyList(), listOf(it)) }
        val room = ClusterPlaces.of(ClusterLayout.THIRDS, 1920f, 360f).words.w
        val got = HashMap<Int, Float>(); var two = 0
        val states = buildSet {
            val off = car(Gear.P, 0.0, ignition = false)
            for (u in Units.entries) for (demo in listOf(false, true)) for (charging in listOf(false, true)) {
                for (st in listOf(NovaState(), NovaState(linkUp = true), off, car(Gear.P, 0.0), car(Gear.UNKNOWN, 0.0), car(Gear.D, 50.0), car(Gear.R, 3.0)))
                    for (kw in listOf(null, 0.0, 80.0, -240.0)) for (code in listOf(null, 1.0, 2.0, 3.0, 4.0)) for (set in listOf(null, 40.0, 200.0)) for (plug in listOf(0.0, 1.0)) {
                        val sig = battery + listOfNotNull(kw?.let { CarKeys.POWER_KW to it }, code?.let { CarKeys.CRUISE_STATE to it }, set?.let { CarKeys.CRUISE_SET_KMH to it }, CarKeys.CHARGING to plug)
                        val v = view(st, sig, u)
                        if (!charging || v.gear == Gear.P) add(StateWords.of(v, demo, charging) to (v.gear != null))
                    }
            }
        }
        val wide = HashMap<Pair<String, Boolean>, Float>()
        paparazzi.unsafeUpdateConfig(screen(1920, 360))
        paparazzi.snapshot("words-that-fit") {
            NovaTheme { CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f, 1f)) { Reading(words) {
                Box(Modifier) {
                    val ink = BoardInk.of(NovaLooks.Stock)
                    lines.forEachIndexed { i, ways -> WordsThatFit(ways, room, ink) { l, w -> got[i] = w; if (l.words.size == 2) two++ } }
                    for (s in states) Box(Modifier.wrapContentSize(unbounded = true).onSizeChanged { wide[s] = it.width.toFloat() }) { Say(s.first, ink.quiet, 24f, line = 30f) }
                }
            } } }
        }
        assertEquals(emptyList<String>(), lines.indices.filter { it !in got }.map { lines[it].last().text })
        for ((i, w) in got) assertTrue("${lines[i].first().text}: $w of $room", w <= room)
        assertTrue("most pairs are both said: $two", two > lines.size / 3)
        for (w in words) assertTrue("'${w.text}' is cut", !w.cut)
        val p = ClusterPlaces.of(ClusterLayout.THIRDS, 1920f, 360f)
        assertTrue("$states", states.size > 15); assertEquals(states, wide.keys)
        for ((s, w) in wide) assertTrue("'${s.first}' is $w wide", w <= p.state(icons = false, gearRead = s.second).w)
    }

    /** Charging in Park: everything known, a trip to go on with, nothing known but the percent; and the same signals out of Park. */
    @Test fun charging() {
        val on = battery + mapOf(CarKeys.SOC to 64.0, CarKeys.RANGE_KM to 282.0, CarKeys.CHARGING to 1.0, CarKeys.POWER_KW to 48.0, CarKeys.TT_CHARGE_PORT to 1.0)
        val c = ClusterCharge(48.0, 12.4, 80, PREVIEW_NOW.time + 25 * 60_000L)
        val p = view(car(Gear.P, 0.0, ignition = false), on)
        for (night in listOf(true, false)) {
            shot("charging", p, ClusterExtras(ClusterLayout.THIRDS, song = song, charge = c), night)
            shot("charging-trip", p, ClusterExtras(ClusterLayout.THIRDS, song = song, charge = c.copy(planned = true)), night)
            shot("charging-little-known", view(car(Gear.P, 0.0, ignition = false), on - CarKeys.POWER_KW - CarKeys.RANGE_KM + (CarKeys.TT_LOW_SOC to 1.0) + (CarKeys.SOC to 7.0)), ClusterExtras(ClusterLayout.MUSIC, charge = ClusterCharge()), night)
            shot("charging-full", view(car(Gear.P, 0.0, ignition = false), on + (CarKeys.SOC to 100.0) + (CarKeys.POWER_KW to 2.4), Units.KM), ClusterExtras(ClusterLayout.CALM, song = song, charge = c.copy(kw = 2.4, limitPct = 100, doneMs = null)), night)
        }
        shot("charging-left-park", view(car(Gear.D, 5.0), on - CarKeys.POWER_KW), ClusterExtras(ClusterLayout.THIRDS, song = song, charge = c), night = true)
        shot("charging-tall", p, ClusterExtras(ClusterLayout.CALM, song = song, charge = c), night = true, w = 1920, h = 720)
    }

    /** Every light lit at once (the check after switching on), the road given back, charging, reverse. */
    @Test fun therest() {
        for (night in listOf(true, false)) {
            shot("check", view(car(Gear.P, 0.0), battery), ClusterExtras(ClusterLayout.THIRDS, check = true), night)
            // every light at once, for real: all in their places, the words for as many as fit
            shot("all", view(car(Gear.D, 188.0), Telltale.entries.associate { it.key to 1.0 } + battery.filterKeys { k -> Telltale.entries.none { it.key == k } }, Units.KM), ClusterExtras(ClusterLayout.THIRDS, trip.copy(limit = "110"), song), night)
            shot("back", view(car(Gear.D, 40.0), battery - CarKeys.TT_AIRBAG - CarKeys.TT_ABS), ClusterExtras(ClusterLayout.THIRDS, trip = trip, song = song, back = true), night)
            shot("reverse", view(car(Gear.R, 3.0), battery + (CarKeys.TT_BRAKE to 1.0)), ClusterExtras(ClusterLayout.THIRDS, trip = trip, song = song), night, camera = true)
            shot("reverse-tall", view(car(Gear.R, 3.0), battery + (CarKeys.TT_BRAKE to 1.0)), ClusterExtras(ClusterLayout.THIRDS, trip = trip), night, h = 720, camera = true)
        }
    }

    private companion object {
        const val LONG = "Exit 42B toward San Bernardino and Riverside"
        const val TITLE = "A song with a much longer name than any place has room for"
    }

    /** A song with its cover, by day and at night, and paused. */
    private val cover by lazy {
        android.graphics.Bitmap.createBitmap(300, 300, android.graphics.Bitmap.Config.ARGB_8888).apply {
            val c = android.graphics.Canvas(this); val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            c.drawColor(0xFF123A5C.toInt()); p.color = 0xFFFF8A5C.toInt(); c.drawCircle(150f, 150f, 80f, p); p.color = 0xFF0A2238.toInt(); c.drawRect(0f, 170f, 300f, 300f, p)
        }
    }

    @Test fun cover() {
        val art = cover
        val v = view(car(Gear.D, 52.0), battery + (CarKeys.POWER_KW to -12.0))
        shot("cover", v, ClusterExtras(ClusterLayout.MUSIC, song = song.copy(art = art)), night = true)
        shot("cover", v, ClusterExtras(ClusterLayout.MUSIC, trip, song.copy(art = art, playing = false, title = TITLE)), night = false)
        shot("cover-thirds", v, ClusterExtras(ClusterLayout.THIRDS, trip, song.copy(art = art, playing = false, title = TITLE)), night = false)
    }

    /** Other sizes: as flat ones first, then taller ones, whose places are others. */
    @Test fun sizes() {
        val v = view(car(Gear.D, 188.0), battery + mapOf(CarKeys.POWER_KW to -30.0, CarKeys.TT_SEAT_BELT to 1.0, CarKeys.TT_ABS to 1.0), Units.KM)
        for ((w, h) in listOf(1280 to 240, 1920 to 400, 1920 to 720, 1280 to 480, 1920 to 1080, 1024 to 600)) for (l in ClusterLayout.offered(stock = true))
            shot("size-${l.id}-${w}x$h", v, ClusterExtras(l, trip, song), night = true, w = w, h = h)
    }

    /** The layouts in other looks, dark and light. */
    @Test fun otherLooks() {
        val v = view(car(Gear.D, 88.0), battery + mapOf(CarKeys.POWER_KW to -30.0, CarKeys.TT_BRAKE to 1.0, CarKeys.TT_TPMS to 1.0))
        for ((l, night) in listOf(NovaLooks.Ocean to true, NovaLooks.Driftwood to false, NovaLooks.Synthwave to true)) for (h in listOf(360, 720))
            shot("look-${l.name}-$h", v, ClusterExtras(ClusterLayout.THIRDS, trip, song), night, l = l, h = h)
        // their own layout: on the car's display it has the same middle as the others
        for ((l, night) in listOf(NovaLooks.Ocean to true, NovaLooks.Driftwood to false)) {
            shot("look-${l.name}-gauges", v, ClusterExtras(ClusterLayout.GAUGES, trip, song), night, l = l)
            shot("look-${l.name}-gauges-park", view(car(Gear.P, 0.0), battery), ClusterExtras(ClusterLayout.GAUGES, song = song), night, l = l)
        }
    }

    /**
     * Inside the car's own display, 1920 x 360: the left third, the left two thirds, a place in the middle whose top is the
     * car's, a low one and a small one; nothing of ours outside the rectangle or in its free top, no speed, no lights.
     */
    @Test fun inlay() {
        val v = view(car(Gear.D, 72.0), battery)
        val x = ClusterExtras(trip = trip, song = song, drawnMap = true)
        val on = view(car(Gear.P, 0.0, ignition = false), battery + mapOf(CarKeys.SOC to 64.0, CarKeys.RANGE_KM to 282.0, CarKeys.CHARGING to 1.0, CarKeys.POWER_KW to 48.0))
        val c = ClusterCharge(48.0, 12.4, 80, PREVIEW_NOW.time + 25 * 60_000L)
        class Case(val what: String, val v: ClusterView, val x: ClusterExtras)
        val cases = listOf(Case("", v, x), Case("-no-trip", v, x.copy(trip = null)), Case("-quiet", v, x.copy(trip = null, song = null)), Case("-no-map", v, x.copy(noMap = true)), Case("-charging", on, x.copy(trip = null, charge = c)),
            Case("-charging-no-song", on, x.copy(trip = null, song = null, charge = c)))
        for (night in listOf(true, false)) for ((name, place, free) in listOf(Triple("third", InlayRect(0, 0, 640, 360), 0), Triple("two-thirds", InlayRect(0, 0, 1280, 360), 0),
            Triple("middle", InlayRect(435, 0, 1050, 360), 100), Triple("low", InlayRect(460, 200, 1000, 150), 0), Triple("small", InlayRect(600, 270, 720, 80), 0)))
            for (k in cases) {
                Themes.setForPreview(NovaLooks.Stock, hour = 20f, night = night)
                paparazzi.unsafeUpdateConfig(screen(1920, 360))
                paparazzi.snapshot("inlay-$name${k.what}${if (night) "" else "-day"}") {
                    CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides true) {
                        NovaTheme { Reading(words) { ClusterInlay(k.v, k.x, place, 360, freeTop = free) } }
                    }
                }
                if (words.isNotEmpty()) read("inlay-$name${k.what}")
                val s = look.last!!
                val outside = s[1919, 0]
                for (yy in 0 until s.h step 7) for (xx in 0 until s.w step 7)
                    if (xx !in place.x - 1..place.x + place.width + 1 || yy !in place.y - 1..place.y + place.height + 1) assertEquals("$name at $xx,$yy", outside, s[xx, yy])
                val ground = BoardInk.of(NovaLooks.Stock.after(night)).ground.toArgb()
                for (yy in 0 until free - 1 step 5) for (xx in place.x + 1 until place.x + place.width step 9) assertEquals("$name: the car's own top at $xx,$yy", ground, s[xx, yy])
            }
        assertTrue(InlayPart.entries.none { it.name in setOf("SPEED", "LIGHTS") })
    }
}
