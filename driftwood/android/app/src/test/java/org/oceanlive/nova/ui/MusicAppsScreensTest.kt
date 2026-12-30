package org.oceanlive.nova.ui

import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Platform
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.media.Media
import org.oceanlive.nova.media.NowPlaying

/** Media's music apps in the Stock look and another: as they are, being arranged, the apps to add, none at all; and fingers on them. */
class MusicAppsScreensTest {
    private fun screen(w: Int, h: Int, dpi: Int = 128) = DeviceConfig(screenWidth = w, screenHeight = h, xdpi = dpi, ydpi = dpi,
        orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT, density = Density.create(dpi))

    private val looked = Looked()
    @get:Rule val paparazzi = Paparazzi(deviceConfig = screen(1080, 1920), theme = "android:Theme.Material.NoActionBar", snapshotHandler = looked.handler, useDeviceResolution = true)

    private val cached = Platform::class.java.getDeclaredField("cached").apply { isAccessible = true }
    private var was: Any? = null
    private val context by lazy { KeptSettings(paparazzi.context) }
    private val finger by lazy { Fingers(paparazzi) }
    private val music = listOf("Apple Music", "Podcasts", "Spotify", "TuneIn", "YouTube Music")
    private val names = listOf("Apple Music", "Audiobooks", "Browser", "Calendar", "CoastPlay", "Files", "Google Maps", "NewPipe", "Notes", "Podcasts", "Settings", "Spotify", "TuneIn", "Waze", "Weather", "YouTube Music")
    private fun pkg(name: String) = if (name == "CoastPlay") "com.coastplay" else "app.${name.lowercase().replace(" ", "")}"
    private val apps = names.map { n -> AppsList.Entry(ResolveInfo().apply { activityInfo = ActivityInfo().apply { packageName = pkg(n); name = "Main" } }, n) }
    private val spotify = pkg("Spotify"); private val apple = pkg("Apple Music"); private val podcasts = pkg("Podcasts"); private val tune = pkg("TuneIn"); private val tube = pkg("YouTube Music")

    /** A picture for each app: its letter on a color of its own. */
    private fun drawn() = names.withIndex().associate { (i, n) ->
        val b = Bitmap.createBitmap(144, 144, Bitmap.Config.ARGB_8888)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = android.graphics.Color.HSVToColor(floatArrayOf(i * 67f % 360, .62f, .78f)); Canvas(b).drawRoundRect(4f, 4f, 140f, 140f, 34f, 34f, p)
        p.color = -1; p.textSize = 84f; p.textAlign = Paint.Align.CENTER; Canvas(b).drawText(n.take(1), 72f, 102f, p)
        pkg(n) to b.asImageBitmap()
    }

    @Before fun onTheCar() {
        was = cached.get(null); cached.set(null, Platform.ICC)
        Motion.setForPreview(false)
        (Tour.flow(paparazzi.context) as MutableStateFlow<Boolean?>).value = false
        gear(Gear.P)
        Media.setForPreview(NowPlaying("Midnight Coastline", "Harbor Lights", "Spotify", "com.spotify.music", true, 84_000, 0, 1f, 221_000, null))
        AppsList.setForPreview(apps, drawn()); MusicFound.setForPreview(music.map(::pkg).toSet())
        own(null)
    }

    @After fun back() {
        cached.set(null, was); OpenTab.flow.value = null
        own(null); AppsList.setForPreview(null); MusicFound.setForPreview(null)
        Media.setForPreview(null, allowed = false); Themes.setForPreview(NovaLooks.Ocean, night = false); Hub.setState(NovaState())
    }

    private fun gear(g: Gear) = Hub.setState(NovaState(linkUp = true, vehicle = Vehicle(g, 0, true)))
    private fun own(row: List<String>?) = MusicRowKept.save(context, row)
    private fun own() = MusicRowKept.flow(context).value

    @Composable private fun Set(edit: MusicEdit, motion: Boolean = false, content: @Composable () -> Unit) =
        CompositionLocalProvider(LocalMotion provides motion, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides true, LocalContext provides context, LocalMusicEdit provides edit) { NovaTheme { content() } }

    private fun shot(name: String, look: NovaLook, night: Boolean, edit: MusicEdit = MusicEdit()) {
        Themes.setForPreview(look, hour = 20f, night = night)
        OpenTab.flow.value = null
        paparazzi.snapshot("musicapps-$name-${look.name}${if (night) "" else "-day"}") { Set(edit) { NovaApp(start = Tab.MEDIA, hardware = false) } }
    }

    private fun all(look: NovaLook, night: Boolean, size: String) {
        own(null); shot("row$size", look, night)
        shot("edit$size", look, night, MusicEdit(on = true))
        shot("add$size", look, night, MusicEdit(on = true, adding = true))
        own(emptyList()); shot("empty$size", look, night)
    }

    @Test fun stock() { for (night in listOf(true, false)) all(NovaLooks.Stock, night, "") }
    @Test fun ocean() { for (night in listOf(true, false)) all(NovaLooks.Ocean, night, "") }
    @Test fun driftwood() = all(NovaLooks.Driftwood, night = false, size = "")
    @Test fun small() {
        paparazzi.unsafeUpdateConfig(screen(800, 480, 160))
        for (look in listOf(NovaLooks.Stock, NovaLooks.Ocean)) for (night in listOf(true, false)) all(look, night, "-small")
    }
    @Test fun turned() {
        paparazzi.unsafeUpdateConfig(screen(1920, 1080))
        for (look in listOf(NovaLooks.Stock, NovaLooks.Ocean)) { own(null); shot("edit-turned", look, true, MusicEdit(on = true)) }
    }
    @Test fun driving() { gear(Gear.D); shot("driving", NovaLooks.Stock, true, MusicEdit(on = true, adding = true)); own(emptyList()); shot("driving-empty", NovaLooks.Stock, true) }

    // --- fingers

    private var at = Offset.Zero
    private fun down(o: Offset) { at = o; finger.touch(MotionEvent.ACTION_DOWN, at) }
    private fun move(o: Offset) { at = o; finger.touch(MotionEvent.ACTION_MOVE, at) }
    private fun up() = finger.touch(MotionEvent.ACTION_UP, at)
    private fun tile(name: String): Rect = finger.part(name)
    private fun there(name: String) = runCatching { finger.part(name) }.isSuccess
    private val wait = Array(9) { { } }

    private fun frames(name: String, edit: MusicEdit, scroll: ScrollState, look: NovaLook, vararg steps: () -> Unit, motion: Boolean = look != NovaLooks.Stock) {
        Themes.setForPreview(look, hour = 20f, night = true)
        finger.frames(name, *steps) { Set(edit, motion) { MusicAppsPage { m -> Column(m.verticalScroll(scroll)) { MusicAppsRow(); Spacer(Modifier.height(3000.dp)) } } } }
    }

    /** Held, and in the same go dragged on; then another one; then an X; then "Done"; the second time with Motion effects on. */
    @Test fun heldAndDragged() {
        for (look in listOf(NovaLooks.Stock, NovaLooks.Ocean)) {
            own(null)
            val edit = MusicEdit(); val scroll = ScrollState(0)
            var one = Offset.Zero; var two = Offset.Zero
            frames("musicapps-held-${look.name}", edit, scroll, look, {}, { one = tile("Apple Music").center; two = tile("Spotify").center; assertFalse(there("Remove")); assertTrue(there("Add an app")); down(one) }, *wait,
                { assertTrue("held: arranging", edit.on); assertNull("nothing is changed yet", own()) },
                { move(one + (two - one) * .5f) }, { move(two) }, { assertNull(own()) }, { up() }, {}, {},
                { assertEquals(listOf(podcasts, spotify, apple, tune, tube), own()) },
                // on from there, without holding; a small way changes nothing
                { down(tile("Podcasts").center) }, { move(at + Offset(30f, 0f)) }, { up() }, {}, { assertEquals(listOf(podcasts, spotify, apple, tune, tube), own()) },
                { down(tile("Podcasts").center) }, { move(at + Offset(20f, 60f)) }, { move(tile("Spotify").center + Offset(4f, 0f)) }, { up() }, {}, { assertEquals(listOf(spotify, podcasts, apple, tune, tube), own()) },
                // the X of the first one, a tap
                { down(tile("Remove").center) }, { up() }, {}, { assertEquals(4, own()!!.size); assertTrue(edit.on) },
                { down(tile("Done").center) }, { up() }, {}, {}, { assertFalse(edit.on); assertFalse(there("Remove")) })
            assertEquals("the page stayed where it was", 0, scroll.value)
        }
    }

    /** Whether the picture changes from one frame to the next, over three of them; the places to touch never do. */
    private fun moves(says: String, want: Boolean): Array<() -> Unit> {
        var before: Looked.Shot? = null; var x: Rect? = null; var changed = false
        fun look() {
            val now = looked.last!!
            before?.let { b -> if ((0 until now.h / 4 step 2).any { v -> (0 until now.w step 2).any { u -> now[u, v] != b[u, v] } }) changed = true }
            before = now
            if (there("Remove")) tile("Remove").let { r -> x?.let { assertEquals("$says: the X's place", it, r) }; x = r }
        }
        return arrayOf({ look() }, { look() }, { look() }, { look() }, { assertEquals(says, want, changed) })
    }

    /** They wiggle while they are arranged, with Motion effects on; else nothing moves. */
    @Test fun wigglesOnlyWhileArranged() {
        // the tiles come in, a pressed one springs back, one slides to its place
        val settle = Array(14) { { } }
        for (look in listOf(NovaLooks.Stock, NovaLooks.Ocean)) {
            gear(Gear.P)
            val edit = MusicEdit()
            frames("musicapps-wiggle-${look.name}", edit, ScrollState(0), look, *settle, *moves("as they stand", false),
                { edit.on = true }, *settle, *moves("arranged", true), { down(tile("Done").center) }, { up() }, *settle, *moves("done", false),
                { edit.on = true }, *settle, *moves("arranged again", true), { gear(Gear.D) }, *settle, *moves("out of Park", false), motion = true)
            gear(Gear.P); edit.on = true
            frames("musicapps-still-${look.name}", edit, ScrollState(0), look, *settle, { assertTrue(there("Remove")) }, *moves("Motion effects off", false), motion = false)
        }
    }

    @Test fun aSwipeScrollsAndATapDoesNotArrange() {
        val edit = MusicEdit(); val scroll = ScrollState(0)
        frames("musicapps-swiped", edit, scroll, NovaLooks.Stock, {}, { down(tile("Spotify").center) }, { move(at - Offset(0f, 40f)) }, { move(at - Offset(0f, 60f)) }, { up() }, {}, { assertFalse(edit.on); assertNull(own()) })
        assertTrue("${scroll.value}", scroll.value > 40)
    }

    @Test fun plusAddsAtTheEnd() {
        val edit = MusicEdit()
        frames("musicapps-plus", edit, ScrollState(0), NovaLooks.Stock, {}, { down(tile("Add an app").center) }, { up() }, {}, {}, { assertTrue(edit.adding); assertFalse("it is there already", there("Spotify")) },
            { down(tile("CoastPlay").center) }, { up() }, {}, {}, { assertEquals(listOf(apple, podcasts, spotify, tune, tube, "com.coastplay"), own()); assertTrue("to be dragged into place", edit.on); assertFalse(edit.adding) })
    }

    @Test fun onlyInPark() {
        gear(Gear.D)
        val edit = MusicEdit()
        frames("musicapps-moving", edit, ScrollState(0), NovaLooks.Stock, {}, { assertFalse(there("Add an app")); down(tile("Spotify").center) }, *wait, { up() }, {}, { assertFalse(edit.on) },
            { gear(Gear.P); edit.on = true }, {}, {}, { assertTrue(there("Remove")); gear(Gear.D) }, {}, {}, { assertFalse(there("Remove")); assertFalse("leaving Park ends it", edit.on) })
    }
}
