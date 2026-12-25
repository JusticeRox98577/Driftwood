package org.oceanlive.nova.ui

import android.graphics.Canvas
import android.os.SystemClock
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.icc.FiskerLauncher
import org.oceanlive.nova.icc.VhalBridge
import org.oceanlive.nova.media.CarSound
import org.oceanlive.nova.media.SoundRules
import org.oceanlive.nova.media.SoundRules.Place
import org.oceanlive.nova.media.SoundRules.Tone
import org.oceanlive.nova.media.SoundRules.Tones
import kotlin.coroutines.ContinuationInterceptor

/** Fingers on the sound page's own controls: what they say, and that a swipe over them only moves the page under them. */
class SoundTouchTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = DeviceConfig(screenWidth = 800, screenHeight = 1000, xdpi = 160, ydpi = 160, orientation = ScreenOrientation.PORTRAIT, density = Density.create(160)),
        theme = "android:Theme.Material.NoActionBar", useDeviceResolution = true)
    @After fun back() { Themes.setForPreview(NovaLooks.Ocean, night = false); CarSound.forgetForTest(); VhalBridge.resetForTest(); OwnerPreview.setNewControlsForTest(false) }

    private val said = mutableListOf<String>()
    private val boxes = arrayOf(Rect.Zero, Rect.Zero, Rect.Zero)
    private val finger by lazy { Fingers(paparazzi) }
    private fun frames(name: String, vararg steps: () -> Unit, content: @Composable () -> Unit) {
        Themes.setForPreview(NovaLooks.Stock, night = true)
        finger.frames(name, *steps) { CompositionLocalProvider(LocalMotion provides false, LocalInspectionMode provides true) { NovaTheme { content() } } }
    }
    private fun touch(action: Int, one: Offset, two: Offset? = null, ids: List<Int> = if (two == null) listOf(0) else listOf(0, 1)) = finger.touch(action, one, two, ids)
    private fun part(name: String): Rect = finger.part(name)
    private var tones by mutableStateOf(Tones(bass = 4)); private var place by mutableStateOf(Place()); private var flat by mutableStateOf(false)

    private fun at(part: Int, x: Float, y: Float) = boxes[part].let { Offset(it.left + it.width * x, it.top + it.height * y) }

    /** A finger down on [part] at the first of [at] (of the way across and down it), over the others, and up again, or taken away ([end]): what was said. */
    private fun drag(part: Int, vararg at: Pair<Float, Float>, end: Int = MotionEvent.ACTION_UP): List<String> {
        said.clear()
        touch(MotionEvent.ACTION_DOWN, at(part, at[0].first, at[0].second))
        for (p in at.drop(1)) touch(MotionEvent.ACTION_MOVE, at(part, p.first, p.second))
        touch(end, at(part, at.last().first, at.last().second))
        return said.toList()
    }

    /** The three controls under one another, in a page that is longer than the screen; [scrolls] false: it is all there. */
    @Composable
    private fun Controls(scroll: ScrollState, scrolls: Boolean = true, five: Boolean = true) {
        fun box(i: Int) = Modifier.width(700.dp).onGloballyPositioned { boxes[i] = it.boundsInWindow() }
        Column(Modifier.verticalScroll(scroll, enabled = scrolls)) {
            ToneSliders(SoundRules.sliders(five), tones, 320.dp, box(0), onMove = { t, l -> said += "$t $l"; tones = tones.with(t, l) }, onEnd = { t, l -> said += "$t $l end"; tones = tones.with(t, l) })
            SoundPlace(place, rhd = false, box(1).height(400.dp), onMove = { said += "${it.side} ${it.front}"; place = it }, onEnd = { said += "${it.side} ${it.front} end"; place = it })
            HoldKey("Hold to hear it flat", "Flat now", flat, box(2)) { said += "$it"; flat = it }
            Spacer(Modifier.height(900.dp))
        }
    }
    // the sliders stand side by side from the scale on, and 14 and 50 dp below the top of the panel
    private val step = (700f - 52 - 14) / 700 / 5
    private fun x(t: Tone) = 52f / 700 + step * (t.ordinal + .5f)
    private fun down(level: Int) = (14 + 50 + 18 + 284 * SoundRules.wayDown(level)) / boxes[0].height

    @Test fun fingers() {
        val scroll = ScrollState(0)
        frames("sound-touched", { sliders() }, { point() }, { }, { }, { pointTaken() }, { key() }) { Controls(scroll) }
        assertEquals("the page didn't move", 0, scroll.value)
        assertEquals(Tones(sub = 6, bass = 4, mid = -10, high = 5), tones); assertEquals(Place(10, -10), place); assertFalse(flat)
    }

    private fun sliders() {
        assertTrue("wide enough for a finger", step * 700 >= 76)
        assertEquals("a tap", listOf("SUB 6 end"), drag(0, x(Tone.SUB) to down(6)))
        assertEquals("a tap on the thumb changes nothing", emptyList<String>(), drag(0, x(Tone.BASS) to down(4)))
        assertEquals("nor one on the number or the name", emptyList<String>(), drag(0, x(Tone.TREBLE) to .05f) + drag(0, x(Tone.TREBLE) to .97f))
        assertEquals("dragged beyond the end", listOf("MID -3", "MID -10", "MID -10 end"), drag(0, x(Tone.MID) to down(0), x(Tone.MID) to down(-3), x(Tone.MID) to 1.2f))
        assertEquals("it stays on its slider, and one that is taken away ends too", listOf("HIGH 5", "HIGH 5 end"), drag(0, x(Tone.HIGH) to down(0), x(Tone.TREBLE) to down(5), end = MotionEvent.ACTION_CANCEL))
    }

    private fun point() {
        assertEquals("a tap on it changes nothing", emptyList<String>(), drag(1, .5f to .56f))
        assertEquals("beside the seats it goes to the nearest", listOf("-10 10 end"), drag(1, .1f to .1f))
    }
    private fun pointTaken() = assertEquals("taken from the driver's seat to the back", "10 -10 end", drag(1, .4f to .38f, .95f to .95f).last())

    private fun key() {
        assertEquals("also when the finger slid off it", listOf("true", "false"), drag(2, .5f to .5f, .6f to .5f, .6f to 3f))
        assertEquals(listOf("true", "false"), drag(2, .5f to .5f, end = MotionEvent.ACTION_CANCEL))
    }

    /** A thumb on the glass that swipes the page away under it: only one that takes a slider's own thumb changes the sound. */
    @Test fun aSwipeOnlyScrolls() {
        val scroll = ScrollState(0); val was = tones
        fun swipe(part: Int, x: Float, y: Float): Array<() -> Unit> {
            var from = Offset.Zero
            return arrayOf({ said.clear(); from = at(part, x, y); touch(MotionEvent.ACTION_DOWN, from) }, { touch(MotionEvent.ACTION_MOVE, from - Offset(2f, 30f)) },
                { touch(MotionEvent.ACTION_MOVE, from - Offset(4f, 60f)) }, { touch(MotionEvent.ACTION_UP, from - Offset(4f, 60f)) }, { assertEquals("$part $x $y", emptyList<String>(), said) })
        }
        frames("sound-swiped", {}, *swipe(0, 52f / 700 + step / 2, .75f), *swipe(0, 52f / 700 + 3.5f * step, .3f), *swipe(1, .3f, .8f)) { Controls(scroll) }
        assertTrue("the page moved: ${scroll.value}", scroll.value > 60); assertEquals(was, tones); assertEquals(Place(), place)
    }

    /** Where nothing scrolls the thumb comes to the finger that pulls beside it. */
    @Test fun aPullWhereNothingScrolls() {
        frames("sound-pulled", { }, {
            assertEquals(listOf("MID -3", "MID -6", "MID -6 end"), drag(0, x(Tone.MID) to down(-7), x(Tone.MID) to down(-3), x(Tone.MID) to down(-6)))
            assertEquals("5 0 end", drag(1, .8f to .5675f, .55f to .5675f, at(5)).last())
        }) { Controls(ScrollState(0), scrolls = false) }
    }
    /** Where the place [side] steps to the passenger's side stands in the drawing, which is as high as its box and 360 of its 400 wide. */
    private fun at(side: Int): Pair<Float, Float> = .5f + ((108f + 144f * SoundRules.across(Place(side, 0), false)) - 180f) / 700f to .5675f

    /** The page goes away with a finger still on it: what was heard last is kept. */
    @Test fun aPageThatGoes() {
        var there by mutableStateOf(true)
        frames("sound-gone", { }, { touch(MotionEvent.ACTION_DOWN, at(0, x(Tone.MID), down(0))); touch(MotionEvent.ACTION_MOVE, at(0, x(Tone.MID), down(-3))) }, { there = false }, { }, { }, { assertEquals("not only when the screen closes", 2, said.size) }) { if (there) Controls(ScrollState(0)) }
        assertEquals(listOf("MID -3", "MID -3 end"), said)
    }

    /** The amplifier's reading comes while a finger holds Bass: five sliders now, and it still holds Bass. */
    @Test fun fiveWhileAFingerHoldsOne() {
        var five by mutableStateOf(false); var from = Offset.Zero
        frames("sound-became-five", { }, { from = at(0, 52f / 700 + (700f - 66) / 700 / 6, down(4)); touch(MotionEvent.ACTION_DOWN, from); touch(MotionEvent.ACTION_MOVE, from - Offset(0f, 284 / 24f)) }, { five = true }, { }, { assertTrue(said.size == 1) },
            { touch(MotionEvent.ACTION_MOVE, from - Offset(0f, 2 * 284 / 24f)); touch(MotionEvent.ACTION_UP, from - Offset(0f, 2 * 284 / 24f)) }) { Controls(ScrollState(0), five = five) }
        assertEquals(listOf("BASS 5", "BASS 6", "BASS 6 end"), said)
    }

    // ---- the page itself, with the car's sound behind it ----

    private val kept by lazy { KeptSettings(paparazzi.context) }
    @Composable private fun Page() = CompositionLocalProvider(LocalContext provides kept) { Column { SoundSettings() } }
    private fun car(s: SoundRules.Settings) {
        VhalBridge.resetForTest(); CarSound.forgetForTest(); VhalBridge.ownerBuild = { true }; VhalBridge.transport = VhalBridge.Transport { "OK 0" }
        CarSound.launcher = { FiskerLauncher.State.REMOVED }; OwnerPreview.setNewControlsForTest(true)
        CarSound.make = { object : CarSound.Effects { override fun level(band: Int, level: Int) {}; override fun balance(value: Int) {}; override fun fade(value: Int) {} } }
        CarSound.setForPreview(CarSound.State(s, here = true, five = true))
    }

    /** Both hands: two sliders in the same touch, lifted one right after the other, before the page is drawn again. */
    @Test fun twoFingers() {
        assumeTrue(OwnerPreview.untriedCommands); car(SoundRules.Settings(Tones(0, 0, 0, 0, 0)))
        frames("sound-two-fingers", { }, {
            fun knob(name: String, up: Float) = part(name).let { Offset(it.center.x, it.top + 50 + 150 - up) }
            touch(MotionEvent.ACTION_DOWN, knob("Bass", 0f)); touch(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), knob("Bass", 0f), knob("Treble", 0f))
            for (l in 1..6) { val y = 264 * (.5f - SoundRules.wayDown(l)); touch(MotionEvent.ACTION_MOVE, knob("Bass", y), knob("Treble", y)) }
            val y = 264 * (.5f - SoundRules.wayDown(6))
            touch(MotionEvent.ACTION_POINTER_UP, knob("Bass", y), knob("Treble", y)); touch(MotionEvent.ACTION_UP, knob("Treble", y), ids = listOf(1))
        }) { Page() }
        CarSound.settleForTest(); val both = Tones(0, 6, 0, 6, 0)
        assertEquals(both, CarSound.flow.value.settings.tones); assertEquals(both, SoundRules.decode(kept.getSharedPreferences("nova", 0).getString(CarSound.KEY, null))!!.tones)
    }

    /** The key that is held keeps its width, so Reset stays where it is. */
    @Test fun nothingMovesWhileItIsHeld() {
        val s = CarSound.State(SoundRules.Settings(Tones(3, 6, 0, 2, 1)), here = true, five = true); CarSound.setForPreview(s); var was = Rect.Zero
        frames("sound-hold", { }, { was = part("Reset"); CarSound.setForPreview(s.copy(flat = true)) }, { }, { }, { part("Flat now"); assertEquals(was, part("Reset")) }) { Page() }
    }
}

/** Fingers on something that is drawn, for the picture tests. */
internal class Fingers(private val paparazzi: Paparazzi) {
    private lateinit var on: ComposeView

    /** [content] drawn a few times over, and one of [steps] after each time: what a step changes is there two steps later. */
    fun frames(name: String, vararg steps: () -> Unit, content: @Composable () -> Unit) {
        // a test before this one may have ended while something waited for its next frame, which never came: asked for anew
        (AndroidUiDispatcher.Main[ContinuationInterceptor] as AndroidUiDispatcher).let { d ->
            for (f in listOf("scheduledFrameDispatch", "scheduledTrampolineDispatch")) AndroidUiDispatcher::class.java.getDeclaredField(f).apply { isAccessible = true }.setBoolean(d, false)
        }
        on = ComposeView(paparazzi.context).apply { setContent(content) }
        var went = 0; var failed: Throwable? = null
        val finger = object : View(paparazzi.context) {
            override fun onDraw(cv: Canvas) {
                if (went < steps.size && failed == null) { failed = runCatching { steps[went]() }.exceptionOrNull(); went++; Snapshot.sendApplyNotifications() }
                // a frame is only counted, and the page built anew, when somebody waits for it
                Choreographer.getInstance().postFrameCallback { }; postInvalidateOnAnimation()
            }
        }
        paparazzi.gif(FrameLayout(paparazzi.context).apply { addView(on); addView(finger) }, name, 0, 100L * (steps.size + 2), 10)
        failed?.let { throw it }; assertEquals("every step had its turn", steps.size, went)
    }

    /** The finger is at [one], and a second one at [two]; [ids]: which of them are there. */
    fun touch(action: Int, one: Offset, two: Offset? = null, ids: List<Int> = if (two == null) listOf(0) else listOf(0, 1)) {
        val at = listOfNotNull(one, two)
        val p = Array(at.size) { MotionEvent.PointerProperties().apply { id = ids[it]; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val c = Array(at.size) { MotionEvent.PointerCoords().apply { x = at[it].x; y = at[it].y; pressure = 1f; size = 1f } }
        on.dispatchTouchEvent(MotionEvent.obtain(0, SystemClock.uptimeMillis(), action, at.size, p, c, 0, 0, 1f, 1f, 0, 0, 0x1002, 0))
    }
    /** Where what is called [name] stands, by the words it has for who can't see it. */
    fun part(name: String): Rect = (on.getChildAt(0) as RootForTest).semanticsOwner.getAllSemanticsNodes(mergingEnabled = true, skipDeactivatedNodes = true)
        .first { n -> name in n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() || n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == name } }.boundsInWindow
}
