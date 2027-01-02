package org.oceanlive.nova.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import app.cash.paparazzi.Paparazzi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

/**
 * The Stock look's pictures: the car's own when it has them, each one ours when it hasn't, and none of the car's in the tree.
 * Most of it is about a build that brings backup drawings of its own ([Own] stands for them); [withoutBackup] is every other.
 */
class StockArtTest {
    @get:Rule val paparazzi = Paparazzi()
    @get:Rule val tmp = TemporaryFolder()
    /** What this very build brings; null in the public one. */
    private val was = BackupDrawings.own

    /** Has everything, and draws nothing of it. */
    private object Own : BackupDrawings {
        override fun DrawScope.picture(pic: StockPic, on: Boolean, c: StockColours, tint: Color?) = true
        override fun DrawScope.strip(pic: StripPic) = true
        override fun DrawScope.camera(turn: Float, ink: Color) = true
    }

    @Before fun fresh() { BackupDrawings.own = Own; StockArt.resetForTest() }
    @After fun back() { BackupDrawings.own = was; StockArt.resetForTest() }
    private fun withoutBackup() { BackupDrawings.own = null; StockArt.resetForTest() }

    private fun key(p: StockPic, w: Int = 100, h: Int = 100, on: Boolean = false, day: Boolean = false) = StockArt.Key(p, w, h, on, day)

    // ---- without the car's launcher ----

    @Test fun everyPictureIsOursWhereThereIsNoSuchLauncher() {
        for (p in StockPic.entries) for (on in listOf(false, true)) for (day in listOf(false, true)) {
            val got = StockArt.ready(paparazzi.context, key(p, on = on, day = day))
            // at once, without waiting for anything: only the car from above is a picture, our own
            if (p == StockPic.CAR_TOP) assertTrue(got is StockArt.Art) else assertSame("$p", StockArt.OURS, got)
        }
        assertNull(StockArt.heading); assertNull(StockArt.body)
    }

    @Test fun theCarFromAboveKeepsItsShape() {
        val a = StockArt.ready(paparazzi.context, key(StockPic.CAR_TOP, 110, 246)) as StockArt.Art
        assertTrue("${a.image.width} x ${a.image.height}", a.image.width <= 111 && a.image.height <= 247 && (a.image.width >= 109 || a.image.height >= 245))
        assertTrue(a.dx >= 0 && a.dy >= 0)
    }

    // ---- the table ----

    @Test fun noNameTwice() {
        val names = StockPic.entries.flatMap { p -> (p.night + p.day + p.nightOn + p.dayOn).distinct() }
        assertEquals(emptyList<String>(), names.groupBy { it }.filter { it.value.size > 1 }.keys.toList())
        assertTrue(names.all { Regex("[a-z0-9_]+").matches(it) })
        for (p in StockPic.entries) assertEquals(p.name, p in setOf(StockPic.CAR_TOP, StockPic.HOME, StockPic.PHONE, StockPic.CAR_FRONT, StockPic.PREV, StockPic.PLAY, StockPic.PAUSE, StockPic.NEXT, StockPic.WHEEL_HEAT), p.night.isEmpty())
        // the strip's wheel, recirculation and air are Driftwood's own icons, as large as the seats, in every build
        val ours = StripPic.entries.filter { it.car == null }
        assertEquals(listOf("WHEEL", "RECIRC", "AIR_FACE", "AIR_FACE_FLOOR", "AIR_FLOOR", "AIR_FLOOR_WINDOW", "AIR_WINDOW", "AIR_NONE"), ours.map { it.name })
        assertTrue(ours.all { it.w == 68 && it.h == 68 })
    }

    @Test fun theNamesForEachState() {
        assertEquals(listOf("menu_item_nav_selector", "menu_item_nav"), StockPic.NAV.names(on = true, day = false))
        assertEquals(listOf("menu_item_nav_selector_light", "menu_item_nav_light"), StockPic.NAV.names(on = false, day = true))
        assertEquals(listOf("menu_item_nav_selector_light", "menu_item_nav"), StockPic.NAV.names(on = true, day = true))
        assertEquals(listOf("fisker_hvac_icon_power_on"), StockPic.POWER.names(on = true, day = true))
        assertEquals(listOf("fisker_hvac_icon_power_off"), StockPic.POWER.names(on = false, day = false))
        assertEquals(listOf("dash_light"), StockPic.DASH.names(on = false, day = true))
        // a picture with a day drawing never falls back to its night one: white on white
        for (p in StockPic.entries) if (p.day.isNotEmpty()) assertTrue(p.name, p.names(false, true).none { it in p.night })
    }

    @Test fun everyPictureHasItsPlace() {
        for (p in StockPic.entries) stockPlace(p).let { s ->
            assertTrue(p.name, s.w > 0 && s.h > 0 && s.inkW in 1f..s.w && s.inkH in 1f..s.h)
            if (s.like != null) assertEquals(p.name, StockFit.INK, s.fit)
        }
    }

    // ---- where a picture goes ----

    private fun rect(p: StockPlace, w: Int, h: Int, ownW: Float, ownH: Float, ink: StockInk?, likeW: Float = ownW, likeH: Float = ownH) =
        stockRect(p, w, h, ownW, ownH, ink, likeW, likeH)?.map { Math.round(it) }

    @Test fun whatIsVisibleGetsTheMeasuredSize() {
        val icon = StockPlace(110f, 140f, inkW = 50f, inkH = 50f)
        // an icon with a clear edge all round, and the same one cut out without it: the same on the screen
        assertEquals(listOf(5, 20, 105, 120), rect(icon, 110, 140, 100f, 100f, StockInk(.25f, .25f, .75f, .75f)))
        assertEquals(listOf(30, 45, 80, 95), rect(icon, 110, 140, 64f, 64f, StockInk(0f, 0f, 1f, 1f)))
        // drawn off its own middle: the visible part still lies in the middle
        assertEquals(listOf(30, 45, 130, 145), rect(icon, 110, 140, 100f, 100f, StockInk(0f, 0f, .5f, .5f)))
        // a smaller key: everything smaller
        assertEquals(listOf(15, 23, 40, 48), rect(icon, 55, 70, 64f, 64f, StockInk(0f, 0f, 1f, 1f)))
        assertNull("nothing to see", rect(icon, 110, 140, 100f, 100f, null))
        assertNull("no size of its own", rect(icon, 110, 140, 0f, 0f, StockInk(0f, 0f, 1f, 1f)))
    }

    @Test fun aFamilyKeepsOneSize() {
        val wifi = StockPlace(50f, 40f, like = "all arcs")
        // one with fewer arcs is as big as the one with all of them, not blown up to fill the place
        assertEquals(rect(wifi, 50, 40, 50f, 40f, StockInk(0f, 0f, 1f, 1f)), rect(wifi, 50, 40, 50f, 40f, StockInk(0f, 0f, 1f, 1f), 50f, 40f))
        // a wider one (dots at its sides) reaches over the edge on both sides alike
        assertEquals(listOf(-10, 0, 34, 38), rect(StockPlace(24f, 38f, like = "x"), 24, 38, 44f, 38f, StockInk(0f, 0f, 1f, 1f), 24f, 38f))
    }

    @Test fun wholeAndFilled() {
        val ink = StockInk(0f, 0f, 1f, 1f)
        assertEquals(listOf(0, 25, 100, 75), rect(StockPlace(1f, 1f, StockFit.WHOLE), 100, 100, 200f, 100f, ink))
        assertEquals(listOf(0, 0, 100, 100), rect(StockPlace(1f, 1f, StockFit.FILL), 100, 100, 200f, 100f, ink))
        assertEquals("a plain shape has no size", listOf(0, 0, 100, 100), rect(StockPlace(1f, 1f, StockFit.FILL), 100, 100, 0f, 0f, null))
    }

    @Test fun visibleOnly() {
        val px = IntArray(12)                                                   // 4 x 3
        assertNull(StockInk.of(px, 4))
        px[5] = 0xFFFFFFFF.toInt(); px[6] = 0x20FFFFFF; px[0] = 0x05FFFFFF      // the last one can't be seen
        val i = StockInk.of(px, 4)!!
        assertEquals(listOf(.25f, 1 / 3f, .75f, 2 / 3f), listOf(i.left, i.top, i.right, i.bottom))
        assertTrue(i.light); assertFalse("white alone can't be seen by day", i.dark)
        StockInk.of(intArrayOf(0xFF000000.toInt()), 1)!!.let { assertTrue(it.dark); assertFalse(it.light) }
        StockInk.of(intArrayOf(0xFF808285.toInt()), 1)!!.let { assertTrue(it.dark && it.light) }      // the stock grey: on both
    }

    @Test fun bigPicturesAreReadSmaller() {
        assertEquals(1, stockSample(836, 269, 836)); assertEquals(1, stockSample(1600, 500, 836))
        assertEquals(2, stockSample(1700, 500, 836)); assertEquals(4, stockSample(4000, 100, 836))
    }

    // ---- with pictures in a folder (in place of the car's launcher) ----

    /** A clear picture with a white box in it, written by hand: Java's own image classes aren't there for an Android test. */
    private fun png(name: String, w: Int, h: Int, x0: Int, y0: Int, x1: Int, y1: Int) {
        val rows = ByteArrayOutputStream()
        DeflaterOutputStream(rows).use { z ->
            for (y in 0 until h) { z.write(0); for (x in 0 until w) repeat(4) { z.write(if (x in x0 until x1 && y in y0 until y1) 0xFF else 0) } }
        }
        fun bytes(write: DataOutputStream.() -> Unit) = ByteArrayOutputStream().also { DataOutputStream(it).write() }.toByteArray()
        File(tmp.root, "$name.png").writeBytes(bytes {
            write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
            // 8 bits each of red, green, blue and alpha
            for ((kind, data) in listOf("IHDR" to bytes { writeInt(w); writeInt(h); write(byteArrayOf(8, 6, 0, 0, 0)) }, "IDAT" to rows.toByteArray(), "IEND" to ByteArray(0))) {
                val body = kind.toByteArray() + data
                writeInt(data.size); write(body); writeInt(CRC32().apply { update(body) }.value.toInt())
            }
        })
    }
    private fun folder(dir: File = tmp.root) { StockArt.resetForTest(); StockArt.readFromForTest(Folder(dir)) }

    /** Pictures and fonts from a folder, named as the launcher's. */
    private class Folder(private val dir: File) : StockArt.Source {
        override fun has(name: String) = File(dir, "$name.png").isFile
        override fun open(name: String, on: Boolean, day: Boolean, want: Int): StockArt.Raw? =
            if (!has(name)) null else StockArt.decode(want) { o -> BitmapFactory.decodeFile(File(dir, "$name.png").path, o) }
        override fun font(name: String): Typeface? = File(dir, "$name.ttf").takeIf { it.isFile }?.let { Typeface.createFromFile(it) }
    }

    @Test fun thePicturesThatAreThereAndTheRestOurs() {
        png("fisker_icon_profile", 80, 80, 20, 20, 60, 60)
        File(tmp.root, "menu_item_nav.png").writeText("not a picture")
        folder()
        val a = StockArt.ready(paparazzi.context, key(StockPic.PROFILE, 40, 40)) as StockArt.Art
        // 40 x 40 of white, and a clear pixel or two round it
        assertTrue("${a.image.width} x ${a.image.height}", a.image.width in 40..44 && a.image.height in 40..44)
        assertEquals(-1f, a.dx, 1f); assertEquals(-1f, a.dy, 1f)
        val px = IntArray(1); a.image.readPixels(px, a.image.width / 2, a.image.height / 2, 1, 1)
        assertEquals(0xFFFFFFFF.toInt(), px[0])
        assertSame("the same one the next time", a, StockArt.ready(paparazzi.context, key(StockPic.PROFILE, 40, 40)))
        // the launcher has no light one of this: white lines on the day's white are no use, so by day it is ours
        assertSame(StockArt.OURS, StockArt.ready(paparazzi.context, key(StockPic.PROFILE, 40, 40, day = true)))
        assertTrue("lit it stands on a colour", StockArt.ready(paparazzi.context, key(StockPic.PROFILE, 40, 40, on = true, day = true)) is StockArt.Art)
        // a broken file is ours alone, a missing one too
        assertSame(StockArt.OURS, StockArt.ready(paparazzi.context, key(StockPic.NAV)))
        assertSame(StockArt.OURS, StockArt.ready(paparazzi.context, key(StockPic.MUSIC)))
    }

    /**
     * The knob of a vent in the car: a disc of a fixed size with the fan in the middle of the whole. Once the
     * fan sat at the disc's lower right edge, cut off (2.5.0): each part was laid out anew for every size asked for.
     */
    @Test fun aPictureOfPartsStaysTogetherAtEverySize() {
        val disc = 0xFF808285.toInt(); val fan = 0xFFFF0000.toInt()
        fun knob() = LayerDrawable(arrayOf(oval(disc), GradientDrawable().apply { setColor(fan) })).apply {
            setLayerSize(0, 80, 80)
            setLayerSize(1, 36, 36); setLayerGravity(1, Gravity.CENTER)
        }
        StockArt.resetForTest(); StockArt.readFromForTest(object : StockArt.Source {
            override fun open(name: String, on: Boolean, day: Boolean, want: Int) = StockArt.Drawn(knob())
            override fun has(name: String) = true
            override fun font(name: String): Typeface? = null
        })
        for (size in listOf(29, 80, 100, 240)) {
            val a = StockArt.ready(paparazzi.context, key(StockPic.KNOB, size, size)) as StockArt.Art
            val w = a.image.width; val h = a.image.height
            val px = IntArray(w * h).also { a.image.readPixels(it) }
            fun where(colour: Int): List<Float> {
                val at = px.indices.filter { px[it] == colour }
                return listOf(a.dx + at.minOf { it % w }, a.dy + at.minOf { it / w }, a.dx + at.maxOf { it % w } + 1, a.dy + at.maxOf { it / w } + 1).map { it / size }
            }
            val d = where(disc); val f = where(fan); val near = 2.5f / size
            for ((want, got) in listOf(0f, 0f, 1f, 1f).zip(d)) assertEquals("the disc fills its place of $size: $d", want, got, near)
            for ((want, got) in listOf(.275f, .275f, .725f, .725f).zip(f)) assertEquals("the fan is in the middle of $size: $f", want, got, near)
        }
    }
    private fun oval(colour: Int) = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(colour) }

    /** Thin lines had steps on Android 8. Whatever draws without soft edges comes out with them. */
    @Test fun linesAreSmooth() {
        StockArt.resetForTest(); StockArt.readFromForTest(object : StockArt.Source {
            override fun open(name: String, on: Boolean, day: Boolean, want: Int) = object : StockArt.Raw(50f, 50f) {
                override fun draw(c: android.graphics.Canvas, to: android.graphics.RectF, stretch: Boolean) =
                    c.drawLine(to.left, to.top + .3f * to.height(), to.right, to.top + .7f * to.height(), android.graphics.Paint().apply { isAntiAlias = false; color = -1; strokeWidth = 3f })
            }
            override fun has(name: String) = true
            override fun font(name: String): Typeface? = null
        })
        val a = StockArt.ready(paparazzi.context, key(StockPic.MUSIC, 110, 140)) as StockArt.Art
        val px = IntArray(a.image.width * a.image.height).also { a.image.readPixels(it) }.map { it ushr 24 }
        assertTrue("its middle is whole", px.any { it > 245 })
        // drawn straight onto its pixels it would have none between clear and white
        assertTrue("soft edges: ${px.toSet().size} shades", px.filter { it in 1..254 }.toSet().size >= 6)
        assertEquals(listOf(4, 4, 2, 2, 1), listOf(stockFine(40, 40), stockFine(256, 100), stockFine(257, 100), stockFine(836, 269), stockFine(1500, 700)))
    }

    // ---- sharp at every size ----

    /** The car's launcher, as [open] has it. */
    private fun launcher(open: (String) -> android.graphics.drawable.Drawable) {
        StockArt.resetForTest(); StockArt.readFromForTest(object : StockArt.Source {
            override fun open(name: String, on: Boolean, day: Boolean, want: Int) = StockArt.Drawn(open(name).apply { state = if (on) intArrayOf(android.R.attr.state_selected) else intArrayOf() })
            override fun has(name: String) = true
            override fun font(name: String): Typeface? = null
        })
    }
    private fun bitmap(px: Int) = BitmapDrawable(paparazzi.context.resources, Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888).apply {
        eraseColor(android.graphics.Color.WHITE); density = paparazzi.context.resources.displayMetrics.densityDpi          // [px] is its size, whatever density another test left
    })
    private fun states(on: android.graphics.drawable.Drawable, off: android.graphics.drawable.Drawable) =
        StateListDrawable().apply { addState(intArrayOf(android.R.attr.state_selected), on); addState(intArrayOf(), off) }
    private fun ours(p: StockPic, size: Int, on: Boolean = false) = StockArt.ready(paparazzi.context, key(p, size, size, on)) === StockArt.OURS

    /** A bare picture file: 30 pixels for a place of 100 are too few, 90 will do; and the same small one is fine in a small place. */
    @Test fun aSmallPictureFileIsOurs() {
        png("fisker_icon_profile", 30, 30, 0, 0, 30, 30); png("ic_rear_lock_climate", 90, 90, 0, 0, 90, 90); png("menu_item_apps", 200, 200, 80, 80, 120, 120)
        folder()
        assertTrue(ours(StockPic.PROFILE, 100)); assertFalse("the same file in a place it fills", ours(StockPic.PROFILE, 30)); assertTrue("and still not in the large one", ours(StockPic.PROFILE, 100))
        assertFalse(ours(StockPic.REAR_LOCK, 100)); assertTrue(ours(StockPic.REAR_LOCK, 110))
        // mostly its own clear edge: what counts is how large the visible part gets (40 of its pixels on 45)
        assertFalse(StockArt.ready(paparazzi.context, key(StockPic.APPS, 110, 140)) === StockArt.OURS); assertTrue(StockArt.ready(paparazzi.context, key(StockPic.APPS, 220, 280)) === StockArt.OURS)
    }

    /** Read smaller than it is for speed, and most of it clear: it is read again whole, not taken for a small one. */
    @Test fun aLargePictureWithALittleInIt() {
        png("menu_item_apps", 1200, 1200, 550, 550, 650, 650)
        folder()
        val a = StockArt.ready(paparazzi.context, key(StockPic.APPS, 110, 140)) as StockArt.Art
        assertTrue("${a.image.width}", a.image.width in 44..49)
    }

    @Test fun aSmallBitmapInsideAStateListOrALayerList() {
        launcher { n -> when (n) {
            "menu_item_nav_selector", "menu_item_nav" -> states(on = bitmap(20), off = bitmap(400))
            "menu_item_music_selector", "menu_item_music" -> LayerDrawable(arrayOf(oval(0xFF808285.toInt()), InsetDrawable(bitmap(20), 4))).apply { setLayerSize(0, 60, 60) }
            else -> LayerDrawable(arrayOf(oval(0xFF808285.toInt()), states(on = bitmap(400), off = bitmap(400))))
        } }
        for (on in listOf(false, true)) { assertTrue("the lit one is small, or one in a layer, in an inset", ours(StockPic.NAV, 200, on)); assertTrue(ours(StockPic.MUSIC, 200, on)); assertTrue("its neighbour with enough", ours(StockPic.CAR, 200, on)) }
        for (on in listOf(false, true)) assertFalse("no key of the menu's", ours(StockPic.POWER, 200, on))
        // each of the two alone does it
        for (small in listOf("menu_item_nav", "menu_item_music")) {
            launcher { n -> if (small !in n) bitmap(400) else if ("nav" in n) states(on = bitmap(20), off = bitmap(400)) else LayerDrawable(arrayOf(oval(0xFF808285.toInt()), InsetDrawable(bitmap(20), 4))).apply { setLayerSize(0, 60, 60) } }
            assertTrue(small, ours(StockPic.SETTINGS, 200))
        }
        // drawn at its own size in the middle of a larger part, as a sign on its disc
        launcher { LayerDrawable(arrayOf(oval(0xFF808285.toInt()), bitmap(18).apply { gravity = Gravity.CENTER })).apply { setLayerSize(0, 40, 40) } }
        assertFalse(ours(StockPic.KNOB, 40)); assertTrue(ours(StockPic.KNOB, 100))
    }

    /** Pictures that stand side by side, or take each other's place, are all the car's or all ours: two kinds of lines never mix. */
    @Test fun aSetIsNeverHalfAndHalf() {
        val menu = StockKey.entries.map { it.pic }.filter { it != StockPic.HOME && it != StockPic.PHONE && it != StockPic.CAR_FRONT }
        assertEquals("every key of the menu but our own two", menu.toSet(), stockSet(StockPic.NAV).toSet())
        for (p in StockPic.entries) { assertTrue(p.name, p in stockSet(p)); for (o in stockSet(p)) { assertEquals(p.name, stockSet(p), stockSet(o)); assertTrue("${o.name}: a set is looked at whole", stockPlace(o).sharp || stockSet(o).size == 1) } }
        // each of them the only small one, lit or not: then none is the car's, whichever is asked for first
        for (one in menu) for (lit in listOf(false, true)) {
            val names = one.names(lit, day = false)
            launcher { n -> if (n !in names) bitmap(400) else if (lit) states(on = bitmap(20), off = bitmap(400)) else states(on = bitmap(400), off = bitmap(20)) }
            for (p in menu.reversed()) for (on in listOf(true, false)) assertTrue("$one $lit: $p $on", StockArt.ready(paparazzi.context, key(p, 110, 140, on)) === StockArt.OURS)
        }
        // the seats, which change with the heat, and a sign with a picture of its own for on
        launcher { n -> bitmap(if (n == "fisker_hvac_heated_seat_left_2" || n == "fisker_hvac_icon_power_on") 10 else 400) }
        for (p in stockSet(StockPic.SEAT_RIGHT_0)) assertTrue(p.name, ours(p, 60)); for (on in listOf(true, false)) assertTrue(ours(StockPic.POWER, 60, on))
        assertFalse("a set of its own", ours(StockPic.PROFILE, 60)); assertFalse(ours(StockPic.NAV, 60))
        // one that can't be had is ours alone, as ever: that says nothing about the others
        png("menu_item_nav", 200, 200, 20, 20, 180, 180); png("menu_item_car", 200, 200, 20, 20, 180, 180); folder()
        assertFalse(ours(StockPic.NAV, 100)); assertTrue(ours(StockPic.MUSIC, 100)); assertFalse(ours(StockPic.CAR, 100))
    }

    // ---- in a build without backup drawings ----

    /** Every picture is the car's own as long as it can be enlarged, however its set is mixed; one of next to no pixels isn't. */
    @Test fun withoutBackupDrawingsASmallPictureIsEnlarged() {
        withoutBackup()
        png("fisker_icon_profile", 34, 34, 0, 0, 34, 34); png("menu_item_nav", 20, 20, 0, 0, 20, 20); png("menu_item_car", 400, 400, 0, 0, 400, 400); png("ic_rear_lock_climate", 5, 5, 0, 0, 5, 5)
        StockArt.readFromForTest(Folder(tmp.root))
        assertFalse(ours(StockPic.PROFILE, 100)); assertFalse(ours(StockPic.NAV, 110)); assertFalse(ours(StockPic.CAR, 110))
        assertTrue("5 pixels on 100", ours(StockPic.REAR_LOCK, 100))
        val a = StockArt.ready(paparazzi.context, key(StockPic.PROFILE, 100, 100)) as StockArt.Art
        assertTrue("${a.image.width} x ${a.image.height}", a.image.width in 100..104 && a.image.height in 100..104)
        val px = IntArray(1); a.image.readPixels(px, a.image.width / 2, a.image.height / 2, 1, 1); assertEquals(0xFFFFFFFF.toInt(), px[0])
        // bitmaps in a drawable's states and layers too; what has lines or shapes in it is drawn as ever
        for (b in listOf(true, false)) {
            StockArt.resetForTest(); StockArt.readFromForTest(object : StockArt.Source {
                override fun open(name: String, on: Boolean, day: Boolean, want: Int) = StockArt.Drawn(states(on = bitmap(40), off = if (b) LayerDrawable(arrayOf(bitmap(40), InsetDrawable(bitmap(40), 4))) else LayerDrawable(arrayOf(oval(-1), bitmap(40)))))
                override fun has(name: String) = true
                override fun font(name: String): Typeface? = null
            })
            for (p in stockSet(StockPic.NAV)) assertFalse("$p", ours(p, 110))
        }
        assertEquals(SHARP_FROM, stockEnough(own = true), 0f); assertEquals(ENLARGE_FROM, stockEnough(own = false), 0f); assertTrue(ENLARGE_FROM < SHARP_FROM)
    }

    /** White lines the launcher has for both, or black ones: in the look's own ink where they stand on the page, as they are on a lit key. */
    @Test fun withoutBackupDrawingsLinesTakeTheLooksInk() {
        withoutBackup()
        png("fisker_hvac_icon_air_circulation", 88, 60, 10, 10, 78, 50)
        StockArt.readFromForTest(Folder(tmp.root))
        fun middle(on: Boolean, day: Boolean) = (StockArt.ready(paparazzi.context, key(StockPic.RECIRC, 44, 30, on, day)) as StockArt.Art).let { a -> IntArray(1).also { a.image.readPixels(it, a.image.width / 2, a.image.height / 2, 1, 1) }[0] }
        assertEquals(0xFFFFFFFF.toInt(), middle(on = false, day = false)); assertEquals(0xFF000000.toInt(), middle(on = false, day = true))
        assertEquals(0xFFFFFFFF.toInt(), middle(on = true, day = true))
    }

    /** Enlarged, a slanting line keeps soft edges and its strength, and stands where it stood. */
    @Test fun enlargingIsSmooth() {
        val n = 12
        // a soft slanting line, black where nothing is seen: that black must not come out in the edge
        val px = IntArray(n * n) { i -> val d = Math.abs(i % n - i / n).toFloat(); val a = ((1.5f - d).coerceIn(0f, 1f) * 255).toInt(); if (a == 0) 0 else (a shl 24) or 0xFFFFFF }
        val out = stockEnlarge(px, n, n, floatArrayOf(2f, 2f, 38f, 38f), 40, 40)
        val alpha = out.map { it ushr 24 }
        assertTrue("whole in the middle", (8..31).all { alpha[it * 40 + it] > 235 })
        assertEquals("nothing beside it", 0, alpha[5 * 40 + 34]); assertEquals(0, alpha[34 * 40 + 5])
        assertTrue("no steps: ${alpha.toSet().size} shades", alpha.toSet().size > 12)
        assertTrue("white to its edge", out.filter { it ushr 24 > 8 }.all { (it and 0xFF) > 250 })
        // each pixel of it beside the line is as far on from the last as the last from the one before, give or take: no stairs
        val across = (12..27).map { y -> (0 until 40).sumOf { alpha[y * 40 + it] } }
        assertTrue("$across", across.max() - across.min() < .22f * across.max())
        // as large as it is, it stays what it is
        assertEquals(px.toList(), stockEnlarge(px, n, n, floatArrayOf(0f, 0f, 12f, 12f), n, n).toList())
    }

    /** What stands in where there is no launcher and no backup drawing: something in every place, in the middle of it, about as large as the picture, and never cut off. */
    @Test fun noPlaceStaysEmpty() {
        for (own in listOf(null, was).distinct()) {
            BackupDrawings.own = own
            for (p in StockPic.entries) for (on in listOf(false, true)) for (c in listOf(Stock.Night, Stock.Day)) {
                val s = stockPlace(p); val room = 12; val what = "$p, lit $on, day ${c === Stock.Day}, a build's own ${own != null}"
                val w = s.w.toInt(); val h = s.h.toInt()
                val px = drawn(w, h, room) { stockFallback(p, on, c, Color(0xFFFF6914)) }
                // the climate page's dashboard and seats have no stand-in: its controls are on the plain ground; and only a lit key has a field
                if (own == null && (p == StockPic.DASH || p == StockPic.SEATS) || p == StockPic.MENU_KEY && !on) { assertTrue(what, px.all { it == 0 }); continue }
                val ground = (if (on && p != StockPic.POWER) c.on else c.ground).toArgb()                      // lit, the others stand on a lit key
                val seen = px.indices.filter { px[it] ushr 24 > 60 && apart(px[it], ground) }
                assertTrue("$what: ${seen.size} points", seen.size > 60)
                if (s.fit == StockFit.FILL || own != null) continue
                val W = w + 2 * room
                val l = seen.minOf { it % W } - room; val r = seen.maxOf { it % W } - room; val t = seen.minOf { it / W } - room; val b = seen.maxOf { it / W } - room
                // the air to the windshield stands over the head, and has the room there (StripPic.above)
                val over = if (p == StockPic.AIR_FLOOR_WINDOW || p == StockPic.AIR_WINDOW) 8 else 1
                assertTrue("$what: $l to $r of $w, $t to $b of $h", l >= -1 && r <= w && t >= -over && b <= h)
                if (s.fit == StockFit.INK) {
                    assertTrue("$what is ${r - l + 1} x ${b - t + 1} and not ${s.inkW} x ${s.inkH}", (r - l + 1) > .75f * s.inkW || (b - t + 1) > .75f * s.inkH)
                    assertEquals("$what: its middle", w / 2f, (l + r + 1) / 2f, .13f * w); assertEquals("$what: its middle", h / 2f, (t + b + 1) / 2f, .13f * h)
                }
            }
            for (p in StripPic.entries) assertTrue("$p", drawn(p.w, p.h, 12) { stripDrawing(p) }.count { it ushr 24 > 128 } > 60)
            for (turn in listOf(45f, -45f)) assertTrue(drawn(50, 50, 0) { cameraSign(turn, Color.White) }.count { it ushr 24 > 128 } > 150)
        }
    }

    /** The clouds of air: soft (no edge in them, none at the end of their picture), and never empty. */
    @Test fun cloudsAreSoft() {
        for (own in listOf(null, was).distinct()) {
            BackupDrawings.own = own
            for (cloud in AirCloud.entries) {
                val s = stockPlace(cloud.pic); val room = 12; val w = s.w.toInt(); val h = s.h.toInt(); val W = w + 2 * room
                val a = drawn(w, h, room) { stockFallback(cloud.pic, false, Stock.Night, Color(0xFFFF6914)) }.map { it ushr 24 }
                val what = "$cloud, a build's own ${own != null}"
                assertTrue("$what: ${a.max()}", a.max() in 80..200)
                assertTrue("$what: seen in a good part of it", a.count { it > 25 } > a.size / 5)
                for (y in 0 until h + 2 * room) for (x in 0 until W) {
                    val i = y * W + x
                    if (x > 0) assertTrue("$what at $x, $y", Math.abs(a[i] - a[i - 1]) < 8)
                    if (y > 0) assertTrue("$what at $x, $y", Math.abs(a[i] - a[i - W]) < 8)
                    if (x < room || y < room || x >= w + room || y >= h + room) assertTrue("$what is cut at $x, $y: ${a[i]}", a[i] < 12)
                }
            }
        }
    }
    private fun apart(a: Int, b: Int): Boolean = (0..16 step 8).any { Math.abs((a shr it and 255) - (b shr it and 255)) > 8 }
    /** What [draw] leaves on a clear field of [w] x [h] with [room] round it. */
    private fun drawn(w: Int, h: Int, room: Int, draw: DrawScope.() -> Unit): IntArray {
        val b = Bitmap.createBitmap(w + 2 * room, h + 2 * room, Bitmap.Config.ARGB_8888)
        val c = androidx.compose.ui.graphics.Canvas(b.asImageBitmap()).apply { translate(room.toFloat(), room.toFloat()) }
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, c, Size(w.toFloat(), h.toFloat()), draw)
        return IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
    }

    /** One set for one build: iccFast may bring one from outside the tree, every other build has none, and the tree has none either. */
    @Test fun aBuildsOwnDrawingsComeFromOutside() {
        val none = File("src/noBackup").walkTopDown().filter { it.isFile }.toList()
        assertTrue("internal val backupDrawings: BackupDrawings? = null" in none.single().readText())
        val gradle = File("build.gradle.kts").readText()
        assertTrue("""java.srcDir(ownDrawings?.takeIf { type.name == "iccFast" } ?: "src/noBackup/java")""" in gradle)
        assertTrue("""findProperty("driftwoodBackupDrawings")""" in gradle)
        val brings = File("src").walkTopDown().filter { it.extension == "kt" && it.name != "StockArtTest.kt" && Regex(""":\s*BackupDrawings\s*\{""").containsMatchIn(it.readText()) }
        assertEquals(emptyList<String>(), brings.map { it.path }.toList())
        if (!org.oceanlive.nova.BuildConfig.NOVA_ICC_TEST) assertNull("only the owner's build can have some", was)
    }

    // ---- both ----

    /** The first name is too small and the second does: the car's own picture, now and after another look. */
    @Test fun theSecondNameCounts() {
        png("menu_item_nav_selector", 20, 20, 0, 0, 20, 20); png("menu_item_nav", 300, 300, 0, 0, 300, 300); folder()
        val first = StockArt.ready(paparazzi.context, key(StockPic.NAV, 110, 140)) as StockArt.Art
        StockArt.drop()
        val again = StockArt.ready(paparazzi.context, key(StockPic.NAV, 110, 140)) as StockArt.Art
        assertNotSame(first, again); assertEquals(first.image.width, again.image.width)
    }

    /** Lines and shapes are drawn anew at every size: they stay the car's own however small they say they are. */
    @Test fun aVectorStays() {
        fun vector() = paparazzi.context.getDrawable(org.oceanlive.nova.R.drawable.ic_nova)!!.mutate()
        assertTrue("${vector().intrinsicWidth}", vector().intrinsicWidth in 1..200)
        launcher { n -> if ("music" in n) states(on = vector(), off = LayerDrawable(arrayOf(oval(0xFF808285.toInt()), vector()))) else vector() }
        for (size in listOf(12, 100, 800)) for (on in listOf(false, true)) { assertFalse("$size", ours(StockPic.NAV, size, on)); assertFalse("$size", ours(StockPic.MUSIC, size, on)) }
        launcher { states(on = oval(0xFFFFFFFF.toInt()).apply { setSize(10, 10) }, off = LayerDrawable(arrayOf(oval(0xFFFFFFFF.toInt()).apply { setSize(10, 10) }))) }
        for (on in listOf(false, true)) assertFalse(ours(StockPic.NAV, 400, on))
    }

    /** The soft glows, and the grounds that are stretched or that something stands on, may be small. */
    @Test fun glowsAndGroundsMayBeSmall() {
        val soft = setOf(StockPic.HOME_SEATS, StockPic.MENU_KEY, StockPic.SEATS, StockPic.DASH, StockPic.GLOW_WINDOW, StockPic.GLOW_LEFT, StockPic.GLOW_RIGHT, StockPic.HOME_GLOW_LEFT, StockPic.HOME_GLOW_RIGHT)
        assertEquals(soft, StockPic.entries.filterNot { stockPlace(it).sharp }.toSet())
        launcher { bitmap(40) }
        for (p in StockPic.entries) if (p.night.isNotEmpty()) assertEquals(p.name, p !in soft, ours(p, 300))
        assertEquals("none of the names is given up for it: a smaller place asks again", false, ours(StockPic.NAV, 20))
        // one line, no names
        val code = File("src/main/java/org/oceanlive/nova/ui/StockArt.kt").readText()
        assertEquals(1, Regex("""too few pixels in some[^"$]*"""").findAll(code).count()); assertTrue("if (coarseSaid) return" in code)
    }

    @Test fun anotherLookLetsThemGo() {
        png("fisker_icon_profile", 80, 80, 20, 20, 60, 60)
        folder()
        val k = key(StockPic.PROFILE, 40, 40)
        val a = StockArt.ready(paparazzi.context, k)
        StockArt.drop()
        val b = StockArt.ready(paparazzi.context, k)
        assertTrue(b is StockArt.Art); assertNotSame(a, b)
        StockArt.readFromForTest(null)
        assertSame(StockArt.OURS, StockArt.ready(paparazzi.context, k))
    }

    /** The menu's Home key is Driftwood's own mark, lit or not, by day and at night, whatever the launcher has for it. */
    @Test fun theHomeKeyIsAlwaysOurMark() {
        for (on in listOf(false, true)) for (day in listOf(false, true)) assertEquals(emptyList<String>(), StockPic.HOME.names(on, day))
        for (n in listOf("menu_item_home", "menu_item_home_selector", "menu_item_home_light", "menu_item_home_selector_light", "home")) png(n, 80, 80, 20, 20, 60, 60)
        png("menu_item_nav", 80, 80, 20, 20, 60, 60)
        folder()
        for (on in listOf(false, true)) for (day in listOf(false, true)) assertSame(StockArt.OURS, StockArt.ready(paparazzi.context, key(StockPic.HOME, on = on, day = day)))
        assertTrue("its neighbour is the car's own", StockArt.ready(paparazzi.context, key(StockPic.NAV)) is StockArt.Art)
        assertEquals(StockPic.HOME, StockKey.HOME.pic)
    }

    /** Both weights or none: a bold that is made up from the regular one isn't the car's font. */
    @Test fun theFontOnlyWithBothWeights() {
        val inter = File("src/main/res/font").listFiles().orEmpty().filter { it.extension == "ttf" }.sorted()
        org.junit.Assume.assumeTrue(inter.size >= 2)
        inter[0].copyTo(File(tmp.root, "${StockArt.FONT_REGULAR[0]}.ttf"))
        folder(); StockArt.ready(paparazzi.context, key(StockPic.PROFILE))
        assertNull(StockArt.body)
        inter[1].copyTo(File(tmp.root, "${StockArt.FONT_BOLD[0]}.ttf"))
        folder(); StockArt.ready(paparazzi.context, key(StockPic.PROFILE))
        assertTrue(StockArt.body != null); assertSame(StockArt.body, StockArt.heading)
        // the strip's weight comes with the two, and never without them
        assertNull(StockArt.medium)
        inter[0].copyTo(File(tmp.root, "${StockArt.FONT_MEDIUM[0]}.ttf"))
        folder(); StockArt.ready(paparazzi.context, key(StockPic.PROFILE)); assertTrue(StockArt.medium != null)
        StockArt.drop(); assertNull(StockArt.heading); assertNull(StockArt.medium)
        // another folder, not one file less: Windows keeps a font that was loaded
        val two = tmp.newFolder(); for (n in listOf(StockArt.FONT_REGULAR[0], StockArt.FONT_MEDIUM[0])) inter[0].copyTo(File(two, "$n.ttf"))
        folder(two); StockArt.ready(paparazzi.context, key(StockPic.PROFILE)); assertNull(StockArt.medium)
    }

    /** The lower screen's strip: a picture keeps the clear edge that puts it in its place, one with nothing in it is ours, and all are there whatever is missing. */
    @Test fun theStripsPictures() {
        png("ic_fan_on", 68, 68, 13, 13, 55, 55); png("ic_defroster_front", 68, 68, 0, 0, 0, 0); png("ic_sync", 48, 68, 7, 26, 41, 42)
        folder(); BackupDrawings.own = was
        val fan = StockArt.ready(paparazzi.context, key(StockPic.STRIP_FAN, 68, 68, on = true)) as StockArt.Art
        assertEquals(12f, fan.dx, 1f); assertEquals(12f, fan.dy, 1f); assertTrue("${fan.image.width}", fan.image.width in 42..46)
        assertSame(StockArt.OURS, StockArt.ready(paparazzi.context, key(StockPic.STRIP_FRONT, 68, 68)))
        val all = StripArt.now(paparazzi.context)!!
        assertTrue(all.whole); assertEquals(fan.dx, all[StripPic.FAN]!!.dx, 0f); assertEquals(25f, all[StripPic.LINK]!!.dy, 1f)
        for (p in StripPic.entries) assertTrue(p.name, all[p]!!.let { it.image.width in 1..p.w + 4 && it.image.height in 1..p.h + 2 + p.above })
        for (p in StripPic.entries) if (p.car != null) assertTrue(p.name, p.car!!.names(p.on, day = false).isNotEmpty())
    }

    /** Ours are whole: no ink on the outermost line of any, where it would be cut off. */
    @Test fun nothingIsCutOffTheStripsOwnPictures() {
        for (own in listOf(null, was).distinct()) for (p in StripPic.entries) {
            BackupDrawings.own = own
            val all = StripArt.now(paparazzi.context)!!
            val b = all[p]!!.image; val w = b.width; val h = b.height
            val px = IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) }
            assertTrue(p.name, px.count { it ushr 24 > 128 } > 60)
            for (i in px.indices) if (i % w == 0 || i % w == w - 1 || i < w || i >= w * (h - 1)) assertEquals("${p.name}: ${i % w}, ${i / w}", 0, px[i] ushr 24)
        }
        // the ones the first view needs come first
        assertEquals(setOf(StripPic.FAN, StripPic.FAN_OFF, StripPic.FRONT, StripPic.REAR, StripPic.SPEAKER, StripPic.MUTED, StripPic.LINK), StripPic.entries.take(StripPic.FIRST).toSet())
    }

    /** In the car the strip's pictures come off the main thread: ours for a start, the car's one at a time with the page's own in between, those of the first view first; and none for a strip that has gone. */
    @Test fun theStripsPicturesOffTheMainThread() {
        val context = paparazzi.context; val got = java.util.Collections.synchronizedList(ArrayList<Pair<StripArt?, Boolean>>())
        val run = Class.forName("android.os.Handler_Delegate").getMethod("executeCallbacks", Long::class.javaPrimitiveType)
        val here = Thread.currentThread()
        fun came(n: Int) {
            val end = System.nanoTime() + 20_000_000_000
            while (got.size < n && System.nanoTime() < end) { repeat(20) { run.invoke(null, android.os.SystemClock.uptimeMillis() * 1_000_000 + 999_999) }; Thread.sleep(5) }
            assertEquals(n, got.size)
        }
        val take = { a: StripArt? -> got += a to (Thread.currentThread() === here); Unit }
        BackupDrawings.own = was
        Themes.setForPreview(NovaLooks.Stock, night = true)
        try {
            StripArt.ours(context, take); assertTrue("not at once", got.isEmpty()); came(1); assertTrue(got[0].first!!.whole && got[0].second)
            got.clear(); StripArt.load(context, take); came(2)
            assertTrue(got.all { it.second })
            for (p in StripPic.entries) assertEquals(p.name, p.ordinal < StripPic.FIRST, got[0].first!![p] != null)
            assertFalse(got[0].first!!.whole); assertTrue(got[1].first!!.whole); assertSame("the same font", got[0].first!!.face, got[1].first!!.face)
            // what is asked for while they are read comes after the first of them; here that is another look, and no more are read
            got.clear()
            val go = java.util.concurrent.CountDownLatch(1); val end = java.util.concurrent.CountDownLatch(1)
            StockArt.later { go.await() }; StripArt.load(context, take)
            StockArt.later { Themes.setForPreview(NovaLooks.Ocean, night = true); StockArt.later { end.countDown() } }
            go.countDown(); assertTrue(end.await(10, java.util.concurrent.TimeUnit.SECONDS))
            repeat(20) { run.invoke(null, android.os.SystemClock.uptimeMillis() * 1_000_000 + 999_999) }
            assertTrue(got.isEmpty())
        } finally { Themes.setForPreview(NovaLooks.Ocean, night = false) }
    }

    // ---- nothing of the car's in the tree ----

    @Test fun noFileOfTheLaunchersIsHere() {
        val names = StockPic.entries.flatMap { it.night + it.day + it.nightOn + it.dayOn }.toSet() + StockArt.FONT_REGULAR + StockArt.FONT_MEDIUM + StockArt.FONT_BOLD
        val here = File("src").walkTopDown().filter { it.isFile }.toList()
        assertTrue(here.size > 300)
        assertEquals(emptyList<String>(), here.filter { it.name.substringBefore('.') in names }.map { it.path })
        // and the app takes them from the launcher alone: no folder, no property
        val code = File("src/main/java/org/oceanlive/nova/ui/StockArt.kt").readText()
        for (w in listOf("getProperty", "decodeFile", "createFromFile")) assertFalse(w, w in code)
    }
}
