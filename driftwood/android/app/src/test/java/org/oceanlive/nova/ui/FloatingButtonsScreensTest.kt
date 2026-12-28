package org.oceanlive.nova.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.viewinterop.AndroidView
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Platform
import org.oceanlive.nova.R
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.icc.ButtonHints
import org.oceanlive.nova.icc.ButtonHintsView
import org.oceanlive.nova.icc.FloatingGroup
import org.oceanlive.nova.icc.FloatingSign
import org.oceanlive.nova.icc.FloatingGroup.Anchor
import org.oceanlive.nova.icc.FloatingGroup.Side
import org.oceanlive.nova.icc.IDLE_ALPHA
import org.oceanlive.nova.icc.LookDrawables
import org.oceanlive.nova.icc.MicDrawable
import org.oceanlive.nova.icc.SwapIcon
import org.oceanlive.nova.icc.styleFloatingButton
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.media.Media
import org.oceanlive.nova.media.NowPlaying

/** Pictures of the floating buttons, the swap button's icons on every kind of look, and of the words beside them. */
class FloatingButtonsScreensTest {
    private fun screen(w: Int, h: Int, dpi: Int = 128) = DeviceConfig(screenWidth = w, screenHeight = h, xdpi = dpi, ydpi = dpi,
        orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT, density = Density.create(dpi))

    @get:Rule val paparazzi = Paparazzi(deviceConfig = screen(1080, 1804), theme = "android:Theme.Material.NoActionBar", useDeviceResolution = true)

    private val cached = Platform::class.java.getDeclaredField("cached").apply { isAccessible = true }
    private var was: Any? = null
    private val context by lazy { KeptSettings(paparazzi.context) }

    @Before fun onTheCar() {
        was = cached.get(null); cached.set(null, Platform.ICC)
        Motion.setForPreview(false)
        (Tour.flow(paparazzi.context) as MutableStateFlow<Boolean?>).value = false
        OpenTab.flow.value = null; coastPlaySeen = "com.coastplay"
        Hub.setState(NovaState(linkUp = true, vehicle = Vehicle(Gear.P, 0, true)))
        Hub.setSignals(mapOf(CarKeys.SOC to 78.0, CarKeys.RANGE_KM to 344.0, CarKeys.OUTSIDE_C to 5.0, CarKeys.LOCKED to 0.0))
        Media.setForPreview(NowPlaying("Midnight Coastline", "Harbor Lights", "Spotify", "com.spotify.music", true, 84_000, 0, 1f, 221_000, null))
    }

    @After fun back() {
        cached.set(null, was); OpenTab.flow.value = null; coastPlaySeen = null
        Themes.setForPreview(NovaLooks.Ocean, night = false)
        Hub.setState(NovaState()); Hub.setSignals(emptyMap()); Media.setForPreview(null, allowed = false)
    }

    /** An icon as CoastPlay's is (its layers: the pictures' Android can't put an adaptive icon together): a light drawing without a ground of its own. */
    private class Wave : Drawable() {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun draw(canvas: Canvas) {
            val s = bounds.width() / 108f
            fun at(v: Float) = bounds.left + v * s
            p.color = 0xFF7FD6CB.toInt(); p.style = Paint.Style.STROKE; p.strokeWidth = 7 * s; p.strokeCap = Paint.Cap.ROUND
            for (y in listOf(46f, 62f)) canvas.drawPath(android.graphics.Path().apply { moveTo(at(32f), at(y)); cubicTo(at(42f), at(y - 14), at(48f), at(y + 14), at(76f), at(y - 4)) }, p)
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
    private fun coastPlay(): List<Drawable> = listOf(ColorDrawable(0), Wave())
    private fun grounded(): List<Drawable> = listOf(R.drawable.ic_launcher_background, R.drawable.ic_launcher_foreground).map { paparazzi.resources.getDrawable(it, null) }
    /** Driftwood's own: its round mark, without the light ground. */
    private fun driftwood(): List<Drawable> = grounded().drop(1)

    private val density get() = paparazzi.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    /** The buttons as the service makes them, standing at [a], with the words over the page or without. */
    private fun buttons(c: Context, a: Anchor, w: Int, h: Int, toDriftwood: Boolean, mic: Boolean, words: Boolean): View {
        val tags = FloatingGroup.ORDER.filter { mic || it != "mic_" }
        val size = dp(64); val step = dp(80)
        val area = FloatingGroup.Area(w, h, bottom = if (w > h) 0 else dp(44), margin = dp(12))
        val (x, y) = FloatingGroup.anchorSpot(a, area, size, FloatingGroup.groupHeight(tags.size, size, step))
        val spots = FloatingGroup.buttonSpots(x, y, tags.size, step)
        return FrameLayout(c).apply {
            if (words) addView(ButtonHintsView(c, spots.map { (bx, by) -> FloatingGroup.Rect(bx, by, size, size) }, tags.map { ButtonHints.word(it, toDriftwood)!! }, ButtonHints.holds(tags, fisker = true), area))
            tags.zip(spots) { tag, (bx, by) ->
                addView(FloatingSign(c).apply {
                    gravity = Gravity.CENTER
                    when (tag) {
                        "mic_" -> foreground = MicDrawable(density)
                        "" -> { text = "‹"; textSize = 34f }
                        "home_" -> { text = "⌂"; textSize = 28f }
                        else -> foreground = SwapIcon.face(c.resources, SwapIcon.draw(if (toDriftwood) driftwood() else coastPlay(), true, Themes.current, size, density)!!)
                    }
                    styleFloatingButton(this, size)
                    if (tag == "swap_") background = null
                }, FrameLayout.LayoutParams(size, size).apply { leftMargin = bx; topMargin = by })
            }
        }
    }

    private fun shot(name: String, a: Anchor = Anchor(Side.LEFT, FloatingGroup.MIDDLE), w: Int = 1080, h: Int = 1804, look: NovaLook = NovaLooks.Driftwood, night: Boolean = true,
                     toDriftwood: Boolean = false, mic: Boolean = true, words: Boolean = true, under: @Composable () -> Unit = { NovaApp(start = Tab.HOME, hardware = false) }) {
        paparazzi.unsafeUpdateConfig(screen(w, h))
        OpenTab.flow.value = null
        Themes.setForPreview(look, hour = 20f, night = night)
        paparazzi.snapshot(name) {
            CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides true, LocalContext provides context,
                LocalRoadPreview provides RadarPreview.highway().scene) {
                NovaTheme {
                    Box(Modifier.fillMaxSize()) {
                        under()
                        AndroidView({ buttons(it, a, w, h, toDriftwood, mic, words) }, Modifier.fillMaxSize())
                    }
                }
            }
        }
    }

    /** Something like CarPlay: its own tiles on black. */
    @Composable private fun Projection() = androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
        drawRect(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(androidx.compose.ui.graphics.Color(0xFF10233F), androidx.compose.ui.graphics.Color(0xFF3A1D4D))))
        val u = size.width / 6
        for (r in 0 until 4) for (c in 0 until 4) drawRoundRect(androidx.compose.ui.graphics.Color.hsv((r * 4 + c) * 22f, .6f, .85f),
            androidx.compose.ui.geometry.Offset(u * (1.2f + c), size.height * .1f + u * 1.25f * r), androidx.compose.ui.geometry.Size(u * .68f, u * .68f), androidx.compose.ui.geometry.CornerRadius(u * .16f))
    }

    @Test fun words() {
        shot("buttons-words-left"); shot("buttons-words-right", Anchor(Side.RIGHT, FloatingGroup.MIDDLE))
        shot("buttons-words-day", night = false)
        shot("buttons-words-no-voice-foot", Anchor(Side.LEFT, 4), mic = false); shot("buttons-words-top-right", Anchor(Side.RIGHT, 0), look = NovaLooks.Carbon)
        shot("buttons-words-turned", w = 1920, h = 964); shot("buttons-words-turned-right", Anchor(Side.RIGHT, FloatingGroup.MIDDLE), w = 1920, h = 964, look = NovaLooks.Ocean)
    }

    @Test fun swapIcon() {
        shot("buttons-swap-to-coastplay", words = false); shot("buttons-swap-to-coastplay-day", night = false, words = false)
        shot("buttons-swap-to-driftwood", toDriftwood = true, words = false, under = { Projection() })
        shot("buttons-swap-to-driftwood-day", toDriftwood = true, night = false, words = false, under = { Projection() })
        for (l in listOf(NovaLooks.Graphite, NovaLooks.Terminal, NovaLooks.Arcade, NovaLooks.Blossom)) shot("buttons-swap-${l.name.lowercase()}", look = l, words = false)
    }

    /** One pixel of the picture for one of the button, as large as the others' circle and nothing around it, and none at all of an empty one. */
    @Test fun iconAtItsSize() {
        val size = 51; val side = SwapIcon.side(size, .8f); val edge = (size - side) / 2
        fun solid(b: android.graphics.Bitmap) = (0 until size * size).filter { b.getPixel(it % size, it / size) ushr 24 > 200 }
        for (l in NovaLooks.all) {
            val coast = SwapIcon.draw(coastPlay(), true, l, size, .8f)!!; val own = SwapIcon.draw(driftwood(), true, l, size, .8f)!!
            val whole = SwapIcon.draw(grounded(), true, l, size, .8f)!!
            for (b in listOf(coast, own, whole)) {
                assertEquals(size, b.width); assertEquals(size, b.height)
                val x = solid(b).map { it % size }
                assertTrue("${l.name}: ${x.min()}..${x.max()}", x.min() in edge..edge + 1 && x.max() in size - edge - 2 until size - edge)
                assertTrue("${l.name}: no more than a shadow around it", (0 until size).all { b.getPixel(it, 0) ushr 24 < 60 && b.getPixel(0, it) ushr 24 < 60 })
            }
            assertEquals("${l.name}: its own ground", 0xFFFBF4E6.toInt(), whole.getPixel(size / 2, edge + 1))
            assertEquals("${l.name}: no ring around Driftwood's mark", 0xFF0B4F6C.toInt(), own.getPixel(size / 2, edge + 1))
            assertEquals("${l.name}: no ground", 0, coast.getPixel(size / 2, edge + 1) ushr 24)
            // also where bitmaps are made for another density than the screen's
            coast.density = 320
            assertEquals(l.name, size, SwapIcon.face(paparazzi.resources, coast).intrinsicWidth)
        }
        val old = SwapIcon.draw(ColorDrawable(0xFF336699.toInt()), NovaLooks.Ocean, size, .8f)
        assertNotNull(old); assertEquals(0xFF336699.toInt(), old!!.getPixel(size / 2, size / 2)); assertEquals("its corners stay", 0xFF336699.toInt(), old.getPixel(edge, edge))
        assertNull(SwapIcon.draw(ColorDrawable(0), NovaLooks.Ocean, size, .8f))
    }

    /** Every look's buttons are clear inside, and their signs and line are read on black and on white, faded too. */
    @Test fun seenThroughAndRead() {
        val size = 51
        for (l in NovaLooks.all) for (night in listOf(false, true)) for (sign in listOf("mic_", "home_")) for (faded in listOf(false, true)) {
            Themes.setForPreview(l, night = night)
            fun over(ground: Int): Pair<Double, Double> {
                val v = FloatingSign(paparazzi.context).apply { gravity = Gravity.CENTER; styleFloatingButton(this, size); if (sign == "mic_") foreground = MicDrawable(.8f) else { text = "⌂"; textSize = 28f } }
                v.measure(View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)); v.layout(0, 0, size, size)
                val b = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
                val c = Canvas(b); c.drawColor(ground)
                if (faded) c.saveLayerAlpha(0f, 0f, 51f, 51f, (IDLE_ALPHA * 255).toInt()) else c.save()
                v.draw(c); c.restore()
                assertEquals("${l.name}: nothing inside", ground, b.getPixel(size / 2, 9))
                val all = (0 until size * size).map { LookDrawables.light(b.getPixel(it % size, it / size)) }
                return all.min() to all.max()
            }
            val (_, onBlack) = over(0xFF000000.toInt()); val (darkest, _) = over(0xFFFFFFFF.toInt())
            assertTrue("${l.name} $sign on black: $onBlack", onBlack > .5)
            assertTrue("${l.name} $sign on white: $darkest", darkest < .5)
        }
    }

    /** It takes every touch, and says so as the finger goes up. */
    @Test fun anyTouchEndsIt() {
        var ended = 0
        val v = ButtonHintsView(context, listOf(FloatingGroup.Rect(9, 500, 51, 51)), listOf("Back"), ButtonHints.holds(listOf(""), true), FloatingGroup.Area(1080, 1804, margin = 9), touched = { ended++ })
        fun touch(action: Int): Boolean { val e = MotionEvent.obtain(0, 0, action, 700f, 900f, 0); return v.dispatchTouchEvent(e).also { e.recycle() } }
        assertTrue(touch(MotionEvent.ACTION_DOWN)); assertTrue(touch(MotionEvent.ACTION_MOVE)); assertEquals(0, ended)
        assertTrue(touch(MotionEvent.ACTION_UP)); assertEquals(1, ended)
        assertEquals("Back. Hold any of them for Fisker's screen. Tap to close", v.contentDescription)
    }
}
