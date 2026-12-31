package org.oceanlive.nova.icc

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.icc.ClimateControl.Control
import org.oceanlive.nova.icc.ClimatePages.Readings
import org.oceanlive.nova.icc.StockStripPages.Act
import org.oceanlive.nova.ui.NovaLooks
import org.oceanlive.nova.ui.StripArt
import org.oceanlive.nova.ui.StripPic
import org.oceanlive.nova.ui.StripPictures
import org.oceanlive.nova.ui.Themes
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

/** Pictures of the Stock look's climate strip at the lower screen's own size, every view and state; and that it goes and comes with the look. */
class StockStripScreensTest {
    @get:Rule val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig(screenWidth = ClimatePages.Sizes.WIDTH, screenHeight = ClimatePages.Sizes.STRIP_H, xdpi = 118, ydpi = 118,
            orientation = com.android.resources.ScreenOrientation.LANDSCAPE, density = com.android.resources.Density.create(118)),
        theme = "android:Theme.Material.NoActionBar",
    )

    @After fun back() { ClimateOverlay.setForPreview(); VhalBridge.resetForTest(); ClimateActions.resetSeatsForTest(); StockClimate.setForPreview(null); Themes.setForPreview(NovaLooks.Ocean, night = false) }

    private val quiet = Control.entries.filter { it.toggle }.associateWith { false as Boolean? }
    private fun lit(vararg c: Control) = quiet + c.associateWith { true }
    /** As on the picture of the goal. */
    private val usual = Readings(driverT = 22.0, passengerT = 21.0, fan = 3, volume = 12, volumeMax = 40, toggles = lit(Control.FRONT_DEFROST, Control.AC), airflow = 2,
        seats = mapOf(true to 1, false to 2), power = true, sync = false)
    private val synced = usual.copy(driverT = 32.5, passengerT = 32.5, fan = 5, muted = true, toggles = lit(Control.REAR_DEFROST), sync = true)

    /** What [v] draws, pixel by pixel (Paparazzi's own pictures are smaller than this display); kept as a picture under [name]. */
    private fun drawn(v: View, name: String): Strip {
        v.measure(View.MeasureSpec.makeMeasureSpec(W, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(H, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, W, H)
        val b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        val px = IntArray(W * H).also { b.getPixels(it, 0, W, 0, 0, W, H) }
        File("build/reports/strip").apply { mkdirs() }.resolve("$name.png").writeBytes(png(px))
        return Strip(px)
    }
    private class Strip(val px: IntArray) { operator fun get(x: Int, y: Int) = px[y * W + x] }

    /** Written by hand: Java's own image classes aren't there for an Android test. */
    private fun png(px: IntArray): ByteArray {
        val rows = ByteArrayOutputStream()
        DeflaterOutputStream(rows).use { z -> for (y in 0 until H) { z.write(0); for (x in 0 until W) px[y * W + x].let { c -> z.write(c shr 16); z.write(c shr 8); z.write(c) } } }
        fun bytes(write: DataOutputStream.() -> Unit) = ByteArrayOutputStream().also { DataOutputStream(it).write() }.toByteArray()
        return bytes {
            write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
            for ((kind, data) in listOf("IHDR" to bytes { writeInt(W); writeInt(H); write(byteArrayOf(8, 2, 0, 0, 0)) }, "IDAT" to rows.toByteArray(), "IEND" to ByteArray(0))) {
                val body = kind.toByteArray() + data
                writeInt(data.size); write(body); writeInt(CRC32().apply { update(body) }.value.toInt())
            }
        }
    }

    /** The strip's own view with only its face in it, standing at [at]. */
    private class Alone(c: Context, private val s: StockStripFace.Shown, at: Float = 0f, var note: String? = null, adjust: Boolean = true) : View(c) {
        val acts = ArrayList<Act>()
        var takes = true
        var notesOff = 0
        val face = StockStripFace(this, { s }, { acts += it; takes }, { notesOff++ }, { throw it }, adjustEnabled = adjust).also { it.standAt(at) }
        override fun onDraw(cv: Canvas) = face.draw(cv, note)
    }

    private fun shot(name: String, r: Readings, at: Float = 0f, f: Boolean = true, rhd: Boolean = false, has: StockClimate.Offers = StockClimate.Offers.FIRST, note: String? = null): Strip =
        drawn(Alone(paparazzi.context, StockStripFace.Shown(r, f, rhd, has), at, note), name).also { s ->
            // the bar: whole, and nothing within two rows of it
            if (note == null) for (y in listOf(57, 58, 64, 65)) for (x in 515..765) assertEquals("$name: $x, $y", BLACK, s[x, y])
            for (x in 523..756) assertNotEquals("$name: the bar at $x", BLACK, s[x, 61])
            assertTrue(name, (520 until 760).count { s[it, 61] == THUMB } in 76..80)
        }

    @Test fun views() {
        shot("1-stock", usual); shot("1-sync-hi-muted", synced)
        shot("2-comfort", usual, 1f); shot("2-comfort-on", usual.copy(toggles = quiet.mapValues { true }, seats = mapOf(true to 3, false to 0), sync = true, airflow = 4), 1f)
        shot("2-comfort-no-sync", usual.copy(airflow = 1), 1f, has = StockClimate.Offers.FIRST.copy(sync = false)); shot("2-comfort-air", usual.copy(airflow = 5, seats = emptyMap()), 1f)
        shot("3-adjust", usual, 2f); shot("3-adjust-max-muted", usual.copy(maxAc = true, muted = true, driverT = 17.5, passengerT = 17.5, fan = 7), 2f)
    }

    @Test fun states() {
        val off = usual.copy(power = false, fan = 0, toggles = quiet)
        for ((i, n) in listOf("stock", "comfort", "adjust").withIndex()) {
            shot("${i + 1}-$n-celsius", usual.copy(driverT = 21.5, passengerT = 29.5, volume = 40, fan = 7, sync = true), i.toFloat(), f = false)
            shot("${i + 1}-$n-off", off, i.toFloat()); shot("${i + 1}-$n-nothing-read", Readings(), i.toFloat()); shot("${i + 1}-$n-rhd", usual.copy(seats = mapOf(true to 3, false to 1)), i.toFloat(), rhd = true)
        }
        shot("1-stock-hot-and-cold", usual.copy(driverT = 17.5, passengerT = 32.5, sync = true)); shot("1-stock-fan-off", usual.copy(fan = 0))
        shot("sliding", usual, .4f); shot("sliding-on", usual, 1.7f)
        shot("1-note", usual, note = "Fan 4 of 7"); shot("1-note-long", usual, note = "Speakers on/off: bridge not answering"); shot("3-note", usual, 2f, note = "Busy, tap again")
        shot("3-note-long", usual, 2f, note = "Driver temperature: already the warmest"); shot("2-note", usual, 1f, note = "Driver 73°")
        for (rhd in listOf(false, true)) shot("3-note-longest" + (if (rhd) "-rhd" else ""), usual, 2f, rhd = rhd, note = "MAX A/C: bridge not available; press again to finish putting the climate back")
        for ((page, x) in listOf(0 to 742f, 0 to 40f, 0 to 1200f, 1 to 80f, 1 to 400f, 2 to 200f, 2 to 922f, 2 to 562f)) {
            val v = Alone(paparazzi.context, StockStripFace.Shown(usual, true, false, StockClimate.Offers.FIRST), page.toFloat())
            v.tap(x); drawn(v, "${page + 1}-lit-${x.toInt()}")
        }
    }

    /** The strip on the car's window: today's on every other look, the car's own on Stock, by day and at night the same. */
    @Test fun goesAndComesWithTheLook() {
        Themes.setForPreview(NovaLooks.Stock, night = true)
        ClimateOverlay.setForPreview(usual)
        val v = ClimateOverlay.previewStrip(paparazzi.context)
        fun now(name: String): List<Int> = drawn(v, "look-$name").px.asList()
        val night = now("stock")
        assertEquals("a black ground", BLACK, night[33 * 1280 + 230])
        Themes.setForPreview(NovaLooks.Stock, night = false)
        assertEquals("black by day too", night, now("stock-day"))
        Themes.setForPreview(NovaLooks.Driftwood, night = true)
        val own = now("driftwood")
        assertNotEquals("its rounded bar", BLACK, own[33 * 1280 + 230])
        Themes.setForPreview(NovaLooks.Stock, night = true)
        assertEquals(night, now("stock-again"))
        // a note comes up on it as on every other look, in the middle
        ClimateOverlay.previewNote(v, "Busy, tap again")
        val note = now("note")
        assertNotEquals(night, note)
        for (x in listOf(20, 325, 950, 1250)) assertEquals("$x", (0 until H).map { night[it * W + x] }, (0 until H).map { note[it * W + x] })
    }

    /** Whatever goes wrong in it, the strip below it takes its place, with its touches, and stays. */
    @Test fun neverWithoutControls() {
        Themes.setForPreview(NovaLooks.Stock, night = true)
        for (where in listOf("made", "drawn", "touched")) {
            var gone = 0
            ClimateOverlay.setForPreview(usual) {
                if (where == "made") error("not made")
                object : StripFace {
                    override fun draw(cv: Canvas, note: String?) { cv.save(); cv.scale(3f, 3f); cv.drawColor(-1); if (where == "drawn") error("not drawn") }
                    override fun touch(e: MotionEvent) = error("not touched")
                    override fun gone() { gone++ }
                }
            }
            val v = ClimateOverlay.previewStrip(paparazzi.context)
            var s = drawn(v, "instead")
            if (where == "touched") { v.dispatchTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 640f, 30f, 0)); s = drawn(v, "instead") }
            assertEquals(where, BLACK, s[640, 1]); assertTrue("$where: the rounded bar", s[230, 33] != BLACK && s[230, 33] != -1)
            assertEquals(where, if (where == "made") 0 else 1, gone)
        }
    }

    /** Its pictures come later, and something is wrong with them: today's strip, and Driftwood goes on. */
    @Test fun picturesThatCannotBeUsed() {
        Themes.setForPreview(NovaLooks.Stock, night = true)
        for ((what, bad) in listOf("none" to null, "no font" to object : StripArt(emptyMap(), Typeface.DEFAULT) { override val face: Typeface get() = error("no font") })) {
            val later = Later(); ClimateOverlay.setForPreview(usual, later)
            val v = ClimateOverlay.previewStrip(paparazzi.context)
            assertEquals("$what: the Stock look's, still without its pictures", BLACK, drawn(v, "instead")[230, 33])
            later.cars!!(bad)
            assertNotEquals("$what: the rounded bar", BLACK, drawn(v, "instead")[230, 33])
        }
    }

    /** Ours at first, the car's when they come (those of the first view before the others), and the words keep their weight. */
    @Test fun picturesThatComeLater() {
        val whole = StripArt.now(paparazzi.context)!!
        val first = StripArt(StripPic.entries.take(StripPic.FIRST).associateWith { whole[it]!! }, whole.face)
        val want = shot("1-stock", usual).px.asList(); val second = shot("2-comfort", usual, 1f).px.asList()
        val later = Later(); var failed: Throwable? = null
        val v = object : View(paparazzi.context) {
            val face = StockStripFace(this, { StockStripFace.Shown(usual, true, false, StockClimate.Offers.FIRST) }, { true }, {}, { failed = it }, later, adjustEnabled = true)
            override fun onDraw(cv: Canvas) = face.draw(cv, null)
        }
        fun now(at: Float) = v.face.standAt(at).let { drawn(v, "later").px.asList() }
        assertNotEquals(want, now(0f)); assertNull("not yet", later.ours)
        pass(400); later.ours!!(whole); assertEquals(want, now(0f)); assertEquals(second, now(1f))
        later.cars!!(first); assertEquals(want, now(0f)); assertEquals("the rest is still ours", second, now(1f))
        later.cars!!(whole); assertEquals(want, now(0f)); assertEquals(second, now(1f))
        v.face.gone(); later.cars!!(null); assertNull(failed)
    }

    private fun Alone.e(action: Int, x: Float, y: Float = 30f) = face.touch(MotionEvent.obtain(0, 0, action, x, y, 0))
    private fun Alone.tap(x: Float) { e(MotionEvent.ACTION_DOWN, x); e(MotionEvent.ACTION_UP, x + 3) }

    @Test fun aFanHoldAlwaysRequestsAutoAndConsumesTheRelease() {
        for (speed in 0..7) {
            val v = Alone(paparazzi.context, StockStripFace.Shown(usual.copy(fan = speed, power = speed > 0),
                true, false, StockClimate.Offers.FIRST))
            drawn(v, "fan-hold")
            v.e(MotionEvent.ACTION_DOWN, 330f); pass(600); v.e(MotionEvent.ACTION_UP, 330f)
            assertEquals(listOf<Act>(Act.AutoOn), v.acts)
            v.acts.clear()
            v.tap(330f); pass(600)
            assertEquals(listOf<Act>(Act.Power), v.acts)
            v.acts.clear()
            v.e(MotionEvent.ACTION_DOWN, 330f); v.e(MotionEvent.ACTION_MOVE, 220f); pass(600)
            v.e(MotionEvent.ACTION_CANCEL, 220f)
            assertTrue(v.acts.isEmpty())
            v.face.gone()
        }
    }

    @Test fun mainScreenSelectionCancelsThePendingStripChoice() {
        up(usual.copy(airflow = 1))
        ClimateOverlay.previewAct(Act.Press(ClimatePages.Slot.Airflow(true)))
        ClimateActions.send(Control.AIRFLOW, 5)
        pass(450); settle()
        assertEquals(listOf("5"), sets(Control.AIRFLOW))
    }

    @Test fun airDirectionSendsOnlyTheLastChoiceAndDarkCancelsIt() {
        up(usual.copy(airflow = 1))
        val next = Act.Press(ClimatePages.Slot.Airflow(true))
        repeat(3) { ClimateOverlay.previewAct(next); goesBy(100); pass() }
        settle()
        assertTrue(sets(Control.AIRFLOW).isEmpty())
        pass(450); settle()
        assertEquals(listOf("4"), sets(Control.AIRFLOW))
        ClimateOverlay.previewAct(next); ClimateOverlay.previewDark(); pass(450); settle()
        assertEquals(listOf("4"), sets(Control.AIRFLOW))
    }

    @Test fun adjustIsOptInAndChangesWhileTheBarIsVisible() {
        val context = org.oceanlive.nova.ui.KeptSettings(paparazzi.context)
        val state = StockStripFace.Shown(usual, true, false, StockClimate.Offers.FIRST.copy(power = false, sync = false))
        assertFalse(ClimateOverlay.adjustPageEnabled(context))
        val v = Alone(context, state, adjust = ClimateOverlay.adjustPageEnabled(context))
        fun next() {
            v.e(MotionEvent.ACTION_DOWN, 800f)
            v.e(MotionEvent.ACTION_MOVE, 500f)
            v.e(MotionEvent.ACTION_UP, 500f)
        }
        val first = drawn(v, "default-climate")
        assertTrue((520 until 760).count { first[it, 61] == THUMB } in 116..120)
        v.tap(35f); v.tap(330f)
        assertTrue(v.acts.isEmpty())
        assertEquals(0, v.face.page)
        v.face.standAt(1f)
        next()
        assertEquals(1, v.face.page)
        assertTrue(v.contentDescription.contains("2 of 2"))
        ClimateOverlay.setAdjustPageEnabled(context, true)
        assertTrue(ClimateOverlay.adjustPageEnabled(context))
        v.face.setAdjustPage(true)
        next()
        assertEquals(2, v.face.page)
        assertTrue(v.contentDescription.contains("3 of 3"))
        v.face.setAdjustPage(false)
        assertEquals(0, v.face.page)
        assertTrue(v.contentDescription.contains("1 of 2"))
        v.face.setAdjustPage(true)
        v.tap(35f)
        assertEquals(2, v.face.page)
        ClimateOverlay.setAdjustPageEnabled(context, false)
        assertFalse(ClimateOverlay.adjustPageEnabled(context))
        v.face.gone()
    }

    @Test fun fingers() {
        val v = Alone(paparazzi.context, StockStripFace.Shown(usual, true, false, StockClimate.Offers.FIRST.copy(power = false, sync = false)))
        drawn(v, "fingers")
        v.tap(742f); assertEquals(listOf<Act>(Act.Press(ClimatePages.Slot.Toggle(Control.REAR_DEFROST))), v.acts); v.acts.clear()
        // a finger that slid and came back is no tap, and one that only wobbled is
        v.e(MotionEvent.ACTION_DOWN, 742f); v.e(MotionEvent.ACTION_MOVE, 700f); v.e(MotionEvent.ACTION_MOVE, 741f); v.e(MotionEvent.ACTION_UP, 741f)
        assertTrue(v.acts.isEmpty())
        // in a car without SYNC a temperature sends nothing: the strip slides
        v.e(MotionEvent.ACTION_CANCEL, 0f); v.face.standAt(0f); v.tap(40f); assertTrue(v.acts.isEmpty())
        // it slides now: a finger on it holds it, and presses nothing
        v.tap(40f); assertTrue(v.acts.toString(), v.acts.isEmpty())
        v.face.standAt(2f); v.e(MotionEvent.ACTION_CANCEL, 0f); v.tap(1270f); v.tap(562f)
        assertEquals(listOf(Act.Step(ClimatePages.Slot.Temp(false), 1), Act.Press(ClimatePages.Slot.MaxAc)), v.acts)
        v.acts.clear(); v.tap(116f); assertTrue("on the figure itself nothing", v.acts.isEmpty())
    }

    /** A finger that was on the strip before this one took its place (the look just changed) moves and presses nothing. */
    @Test fun aFingerFromBefore() {
        val v = Alone(paparazzi.context, StockStripFace.Shown(usual, true, false, StockClimate.Offers.FIRST))
        val still = drawn(v, "fingers").px.asList()
        v.e(MotionEvent.ACTION_MOVE, 400f); assertEquals(still, drawn(v, "fingers").px.asList())
        v.e(MotionEvent.ACTION_UP, 10f, 10f); assertTrue(v.acts.isEmpty()); assertEquals(0, v.face.page)
        v.tap(10f); assertEquals(listOf<Act>(Act.Sync), v.acts)
    }

    /** A note takes the taps on it: it goes away, and the control it stands over isn't pressed. A slide from there still works. */
    @Test fun aTapOnANote() {
        for (page in 0..2) for (rhd in listOf(false, true)) {
            val v = Alone(paparazzi.context, StockStripFace.Shown(usual, true, rhd, StockClimate.Offers.FIRST), page.toFloat(), "Busy, tap again")
            drawn(v, "fingers")
            for (x in listOf(640f, 560f, 715f)) v.tap(x)
            assertEquals("view $page", 3, v.notesOff); assertTrue("${v.acts}", v.acts.isEmpty())
            // where a sign is left out for it, too
            if (page == 2) { v.tap(485f); assertEquals(4, v.notesOff); assertTrue("${v.acts}", v.acts.isEmpty()) }
            // the places beside it work as ever
            v.tap(10f); assertEquals(1, v.acts.size)
            v.acts.clear(); v.note = null; drawn(v, "fingers"); v.tap(640f); assertEquals("view $page, without it", 1, v.acts.size)
        }
        val v = Alone(paparazzi.context, StockStripFace.Shown(usual, true, false, StockClimate.Offers.FIRST), 0f, "Busy, tap again")
        drawn(v, "fingers")
        v.e(MotionEvent.ACTION_DOWN, 640f); v.e(MotionEvent.ACTION_MOVE, 500f); v.e(MotionEvent.ACTION_UP, 500f)
        assertEquals(1, v.face.page); assertEquals(0, v.notesOff)
    }

    /** A tap that was taken lights up its place for a moment, and only that; one that wasn't doesn't. */
    @Test fun theSignOfATap() {
        val v = Alone(paparazzi.context, StockStripFace.Shown(usual, true, false, StockClimate.Offers.FIRST))
        val before = drawn(v, "fingers")
        v.takes = false; v.tap(742f); assertEquals(before.px.asList(), drawn(v, "fingers").px.asList())
        v.takes = true; v.tap(742f); val lit = drawn(v, "fingers")
        for (y in 0 until H) for (x in 0 until W) if (x !in 739..841 || y !in 2..56) assertEquals("$x, $y", before[x, y], lit[x, y])
        assertEquals(TRACK, lit[753, 50]); assertEquals(TRACK, lit[835, 10])
        pass(300); assertEquals(before.px.asList(), drawn(v, "fingers").px.asList())
    }

    /** It goes back to the first view, where the defrosts are, 20 s after the last touch or note, and never from under a finger; and as the screens go dark. */
    @Test fun backToTheFirstView() {
        fun swiped() = Alone(paparazzi.context, StockStripFace.Shown(usual, true, false, StockClimate.Offers.FIRST)).also { v ->
            drawn(v, "fingers"); v.e(MotionEvent.ACTION_DOWN, 900f); v.e(MotionEvent.ACTION_MOVE, 700f); v.e(MotionEvent.ACTION_UP, 700f); assertEquals(1, v.face.page)
        }
        var v = swiped(); pass(19_000); assertEquals(1, v.face.page); pass(20_500); assertEquals(0, v.face.page)
        // what stands there now isn't what a finger that was on its way meant
        v.tap(742f); assertTrue(v.acts.isEmpty())
        v.face.rest(); v.tap(742f); assertTrue(v.acts.isEmpty()); goesBy(800); v.tap(742f); assertEquals(1, v.acts.size)
        v = swiped(); v.e(MotionEvent.ACTION_DOWN, 640f); pass(60_000); assertEquals("a finger is on it", 1, v.face.page)
        v.e(MotionEvent.ACTION_UP, 640f); pass(20_500); assertEquals(0, v.face.page)
        v = swiped(); v.face.rest(); assertEquals(0, v.face.page); assertEquals(shot("1-stock", usual).px.asList(), drawn(v, "fingers").px.asList())
        v = swiped(); v.face.gone(); pass(60_000); assertEquals("not after it has gone", 1, v.face.page)
        assertTrue("a note is gone long before", StockStripPages.RETURN_MS > 2 * 3_500)
    }

    // ---- with the bridge ----

    private val sent = java.util.Collections.synchronizedList(ArrayList<String>())
    /** The strip on the climate display, on Stock, with [r] read and a bridge that answers with [reply]. */
    private fun up(r: Readings = usual, reply: (String) -> String? = { "OK" }): View {
        // a reading still on its way would ask the bridge while it is being changed, and keep the wrong answer
        stripHasRead()
        VhalBridge.resetForTest(); VhalBridge.ownerBuild = { true }; ClimateActions.resetSeatsForTest(); sent.clear()
        VhalBridge.transport = VhalBridge.Transport { l -> sent += l; reply(l) }
        assertTrue(VhalBridge.available())
        Themes.setForPreview(NovaLooks.Stock, night = true)
        val v = ClimateOverlay.previewStrip(paparazzi.context)
        ClimateOverlay.setForPreview(r, up = v); drawn(v, "fingers")
        return v
    }
    /** Until everything that was pressed has gone out and come back. */
    private fun settle() {
        val done = CountDownLatch(1); ClimateActions.run { done.countDown() }; assertTrue(done.await(5, TimeUnit.SECONDS)); pass()
    }
    private fun sets(c: Control) = VhalProps.byName.getValue(c.prop).id.let { id -> synchronized(sent) { sent.filter { it.startsWith("SETI $id ") } }.map { it.substringAfterLast(' ') } }

    /** With the car's own keys the figure itself changes at once, and no words cover the defrosts; on the second view, which has no figures, they do. */
    @Test fun aValueSentWithTheCarsKeys() {
        val v = up(); val before = drawn(v, "fingers").px.asList()
        ClimateOverlay.flash("Fan 4 of 7", refresh = false, sent = ClimatePages.Sent.Fan(4, off = false), asked = 1); pass()
        assertEquals(4, ClimateOverlay.previewReadings.fan)
        val now = drawn(v, "1-key-fan"); assertNotEquals(before, now.px.asList())
        // The fan and digit are centred as a group. The fan can move when the digit width changes.
        for (y in 0 until H) for (x in 0 until W) if (x !in 250..356) assertEquals("only the fan group: $x, $y", before[y * W + x], now[x, y])
        // a refusal is still said
        ClimateOverlay.flash("Fan 7 (the highest)"); pass(); assertNotEquals(now.px.asList(), drawn(v, "fingers").px.asList())
        val w = up(); fun e(a: Int, x: Float) = w.dispatchTouchEvent(MotionEvent.obtain(0, 0, a, x, 30f, 0))
        e(MotionEvent.ACTION_DOWN, 900f); e(MotionEvent.ACTION_MOVE, 700f); e(MotionEvent.ACTION_UP, 700f)
        val comfort = drawn(w, "fingers").px.asList()
        ClimateOverlay.flash("Fan 4 of 7", refresh = false, sent = ClimatePages.Sent.Fan(4, off = false), asked = 1); pass()
        assertNotEquals("the words, where there is no figure", comfort, drawn(w, "fingers").px.asList())
        // every other look says it in words and waits for the car's reading, as ever
        Themes.setForPreview(NovaLooks.Driftwood, night = true)
        ClimateOverlay.flash("Fan 5 of 7", refresh = false, sent = ClimatePages.Sent.Fan(5, off = false), asked = 1); pass()
        assertEquals(4, ClimateOverlay.previewReadings.fan)
    }

    /** The same all the way from a key: what goes out to the car is what the strip shows, and two quick steps on the strip end where the second one went. */
    @Test fun theStripShowsWhatWentOut() {
        val reads = mapOf(LiveCatalog.FAN to 3, AmpVolume.STATUS to 12, ClimateControl.Temp.DRIVER.status to 22, ClimateControl.Temp.PASSENGER.status to 21).mapKeys { VhalProps.byName.getValue(it.key).id }
        up { l -> if (l.startsWith("GETI") || l.startsWith("GETF")) reads.entries.firstOrNull { "${it.key}" in l }?.let { "OK ${it.value}" } ?: "ERR nothing" else "OK" }
        fun shows(what: String, want: (Readings) -> Boolean) {
            val end = System.nanoTime() + 5_000_000_000
            while (System.nanoTime() < end) { pass(); if (want(ClimateOverlay.previewReadings)) return; Thread.sleep(5) }
            throw AssertionError("$what: ${ClimateOverlay.previewReadings} after $sent")
        }
        val before = usual
        CarButtonsRunner.fan(+1); shows("the fan's key") { it.fan == 4 }; assertEquals(listOf("4"), sets(Control.FAN))
        CarButtonsRunner.volume(+1); shows("the volume's key") { it.volume == 13 }
        CarButtonsRunner.temp(true, +1); shows("the temperature's key") { (it.driverT ?: 0.0) > before.driverT!! }
        assertEquals("the other side stays", before.passengerT, ClimateOverlay.previewReadings.passengerT)
        val quiet = drawn(ClimateOverlay.previewStrip(paparazzi.context), "fingers").px.asList()
        repeat(2) { n ->
            // the clock stands at zero for a moment as it is set: not while the step before still looks at it
            val sentBy = System.nanoTime() + 5_000_000_000
            while (sets(Control.FAN).size <= n && System.nanoTime() < sentBy) Thread.sleep(1)
            goesBy(100); assertTrue(ClimateOverlay.previewAct(Act.Step(ClimatePages.Slot.Fan, 1)))
        }
        assertEquals("at once", 6, ClimateOverlay.previewReadings.fan)
        val end = System.nanoTime() + 5_000_000_000
        while (sets(Control.FAN).size < 3 && System.nanoTime() < end) { pass(); assertEquals("never back", 6, ClimateOverlay.previewReadings.fan); Thread.sleep(2) }
        assertEquals(listOf("4", "5", "6"), sets(Control.FAN)); Thread.sleep(50); pass(); assertEquals(6, ClimateOverlay.previewReadings.fan)
        assertNotEquals(quiet, drawn(ClimateOverlay.previewStrip(paparazzi.context), "1-steps").px.asList())
    }

    /** The roller turns, one change on its way and one waiting: a tap on the speaker isn't taken, and says so. */
    @Test fun aTapOnTheSpeakerWhileTheRollerTurns() {
        val busy = CountDownLatch(1); val go = CountDownLatch(1)
        val v = up { l -> if (l.startsWith("SETI 557843777 ")) { busy.countDown(); go.await(5, TimeUnit.SECONDS) }; if (l.startsWith("GETI")) "OK 12" else "OK" }
        ClimateOverlay.previewNote(v, "Busy, tap again"); val want = drawn(v, "fingers").px.asList()
        val w = ClimateOverlay.previewStrip(paparazzi.context); ClimateOverlay.setForPreview(usual, up = w); drawn(w, "fingers")
        try {
            assertTrue(CarButtonsRunner.volume(+1)); assertTrue(busy.await(5, TimeUnit.SECONDS)); assertTrue(CarButtonsRunner.volume(+1))
            assertFalse(ClimateOverlay.previewAct(Act.Mute)); pass(); assertEquals(want, drawn(w, "fingers").px.asList())
        } finally { go.countDown() }
        CarButtonsRunner.slideTo(paparazzi.context, 12); pass()       // waits until the two are done
    }

    /** Two quick taps on a seat are 3 and 2, not 3 twice: the second counts from the press that is still on its way. */
    @Test fun quickTapsOnASeat() {
        up()
        val seat = Act.Press(ClimatePages.Slot.Seat(true)); val code = { l: Int -> ClimateControl.commands(Control.DRIVER_SEAT_HEAT, l).last().substringAfterLast(' ') }
        ClimateOverlay.setForPreview(usual.copy(seats = emptyMap()), up = ClimateOverlay.previewStrip(paparazzi.context))
        repeat(2) { assertTrue(ClimateOverlay.previewAct(seat)) }; settle()
        repeat(3) { ClimateOverlay.previewAct(seat) }; settle()
        assertEquals(listOf(3, 2, 1, 0, 3).map(code), sets(Control.DRIVER_SEAT_HEAT))
        assertEquals(3, ClimateOverlay.previewReadings.seats[true])
    }

    /** The windshield defrost: a second tap within two seconds isn't taken, unless the first one didn't go out. */
    @Test fun theDefrostsSecondTap() {
        val front = Act.Press(ClimatePages.Slot.Toggle(Control.FRONT_DEFROST))
        up(); assertTrue(ClimateOverlay.previewAct(front)); assertFalse(ClimateOverlay.previewAct(front)); settle(); goesBy(1_900); assertFalse(ClimateOverlay.previewAct(front))
        assertEquals(1, sets(Control.FRONT_DEFROST).size)
        goesBy(200); assertTrue(ClimateOverlay.previewAct(front)); settle(); assertEquals(2, sets(Control.FRONT_DEFROST).size)
        up { l -> if (l.startsWith("SET")) "ERR busy" else "OK" }
        assertTrue(ClimateOverlay.previewAct(front)); settle(); assertTrue("the car refused it: once more", ClimateOverlay.previewAct(front)); settle()
    }

    /** Which way the fan switches the climate is never taken from a reading from before the screens went dark. */
    @Test fun nothingGoesByAnOldReading() {
        val power = VhalProps.byName.getValue(ClimateControl.StockControl.POWER.prop).id
        fun powers() = synchronized(sent) { sent.filter { it.startsWith("SETI $power ") } }
        up(usual.copy(toggles = quiet)); ClimateOverlay.previewDark()
        assertFalse(ClimateOverlay.previewAct(Act.Power)); settle(); assertEquals(emptyList<String>(), powers())
        up(usual.copy(toggles = quiet)); assertTrue(ClimateOverlay.previewAct(Act.Power)); settle(); assertEquals(listOf("SETI $power 2"), powers())
        assertFalse("without the bridge the speakers stay as they are, and so does the strip", up().let { VhalBridge.resetForTest(); ClimateOverlay.previewAct(Act.Mute) })
    }

    /** The clock stands still in these tests, but for this. */
    private fun goesBy(ms: Long) {
        val clock = Class.forName("com.android.internal.lang.System_Delegate")
        fun now() = clock.getMethod("nanoTime").invoke(null) as Long
        fun set(t: Long) = clock.getMethod("setNanosTime", Long::class.javaPrimitiveType).invoke(null, t)
        val was = now()
        // it counts from the time set before, on top of one of its own
        set(0); set(0); set(was + ms * 1_000_000 - now())
        assertEquals(ms, (now() - was) / 1_000_000)
    }

    /** Runs what was posted to the main thread, as if [ms] had gone by. */
    private fun pass(ms: Long = 0) {
        val run = Class.forName("android.os.Handler_Delegate").getMethod("executeCallbacks", Long::class.javaPrimitiveType)
        repeat(200) { run.invoke(null, (SystemClock.uptimeMillis() + ms) * 1_000_000 + 999_999) }
    }

    /** Pictures that come when a test says so. */
    private class Later : StripPictures {
        var cars: ((StripArt?) -> Unit)? = null
        var ours: ((StripArt?) -> Unit)? = null
        override fun now(context: Context): StripArt? = null
        override fun ours(context: Context, done: (StripArt?) -> Unit) { ours = done }
        override fun load(context: Context, done: (StripArt?) -> Unit) { cars = done }
    }

    private companion object {
        const val W = ClimatePages.Sizes.WIDTH
        const val H = ClimatePages.Sizes.STRIP_H
        const val BLACK = 0xFF000000.toInt()
        const val THUMB = 0xFFD6D7DC.toInt()
        const val TRACK = 0xFF434546.toInt()
    }
}
