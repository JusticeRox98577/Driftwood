package org.oceanlive.nova.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.cash.paparazzi.Paparazzi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.R
import org.oceanlive.nova.bb.CAR_PAINT_SWATCH
import org.oceanlive.nova.icc.OpenParts.Part
import kotlin.math.abs

private val PAINTS = listOf("#f5f6f5", "#171717", "#535661", "#23496f", "#354963", "#b2b9c0", "#115399", "#a58e87", "#e34d00", "#203e52", "#232739", "#c0c2cb", "#344449", "#c51619", "#ffffff", "#000000")

/** The car from above: only its body takes the paint, with its light and shade, and each door and the trunk open on their own. */
class CarPaintTest {
    @get:Rule val paparazzi = Paparazzi()
    @After fun back() { CarPaint.resetForTest(); CarTop.resetForTest(); StockArt.resetForTest() }

    private fun pixels(b: Bitmap) = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
    private fun car(colour: String?, open: Int = 0) = CarTop.picture(paparazzi.context, CarTop.Key(colour?.let { CarPaint.parse(it)!! }, open))
    private fun Int.light() = (shr(16) and 0xFF) + (shr(8) and 0xFF) + (this and 0xFF)
    private fun Int.red() = (this shr 16 and 0xFF) > 1.5f * (this and 0xFF) && (this shr 16 and 0xFF) > 60

    @Test fun onlyAWholeColourCounts() {
        assertEquals(0xFF115399.toInt(), CarPaint.parse("#115399")); assertEquals(0xFFC0C2CB.toInt(), CarPaint.parse("#C0C2CB"))
        for (t in listOf(null, "", "115399", "#11539", "#1153990", "#11539g", "blue")) assertNull(t, CarPaint.parse(t))
    }

    @Test fun onlyTheBodyIsPainted() {
        val was = car(null); val red = car("#c51619")
        assertEquals(CarTop.W, red.width); assertEquals(CarTop.H, red.height)
        // the hood, both front fenders, a door on each side, the tail
        for ((x, y) in listOf(249 to 162, 47 to 199, 452 to 199, 51 to 523, 449 to 523, 58 to 939)) assertTrue("$x, $y: ${Integer.toHexString(red.getPixel(x, y))}", red.getPixel(x, y).red())
        // the windshield, both parts of the solar roof, the glass of a door
        for ((x, y) in listOf(249 to 343, 249 to 596, 181 to 812, 87 to 523)) assertEquals("$x, $y", was.getPixel(x, y), red.getPixel(x, y))
        val a = pixels(was); val b = pixels(red)
        for (i in a.indices) assertEquals("its outline", a[i] ushr 24, b[i] ushr 24)
        val painted = a.indices.count { a[it] != b[it] } / a.count { it ushr 24 > 0 }.toFloat()
        assertTrue("$painted", painted in .3f..<.55f)
    }

    /** The hood is the colour itself, for every paint, and none is one flat colour: the light on it goes with the paint. */
    @Test fun everyPaintReadsAsItsColour() {
        val mask = BitmapFactory.decodeResource(paparazzi.context.resources, R.drawable.car_top_paint, BitmapFactory.Options().apply { inScaled = false }).let { pixels(it) }
        for (c in PAINTS) {
            val asked = CarPaint.parse(c)!!; val got = car(c).getPixel(249, 162)
            for (sh in listOf(16, 8, 0)) assertTrue("$c: ${Integer.toHexString(got)}", abs((got shr sh and 0xFF) - (asked shr sh and 0xFF)) <= 18)
            val body = pixels(car(c)).filterIndexed { i, _ -> mask[i] and 0xFF == 255 }.map { it.light() / 3 }.sorted()
            val low = body[body.size / 50]; val high = body[body.size * 49 / 50]
            assertTrue("$c: $low to $high", high - low >= asked.light() / 3 / 12)
        }
    }

    @Test fun withoutAPaintItIsAsItWas() {
        val c = paparazzi.context
        fun key(paint: Int?) = StockArt.Key(StockPic.CAR_TOP, 110, 246, on = false, day = false, paint = paint)
        val was = StockArt.ready(c, key(null)) as StockArt.Art
        val blue = StockArt.ready(c, key(0xFF115399.toInt())) as StockArt.Art
        assertSame("made once", blue, StockArt.ready(c, key(0xFF115399.toInt())))
        assertSame("and kept beside it", was, StockArt.ready(c, key(null)))
        assertEquals(was.image.width, blue.image.width); assertEquals(was.image.height, blue.image.height)
        assertSame("its big picture too", car("#115399"), car("#115399"))
        assertFalse(car("#115399").isRecycled)
    }

    @Test fun theDriversDoorIsWhereTheWheelIs() {
        assertEquals(CarTop.FL, CarTop.open(listOf(Part.DRIVER_DOOR), rhd = false)); assertEquals(CarTop.FR, CarTop.open(listOf(Part.DRIVER_DOOR), rhd = true))
        assertEquals(CarTop.FR, CarTop.open(listOf(Part.PASSENGER_DOOR), rhd = false)); assertEquals(CarTop.FL, CarTop.open(listOf(Part.PASSENGER_DOOR), rhd = true))
        for (rhd in listOf(true, false)) {
            assertEquals(CarTop.RL or CarTop.TRUNK, CarTop.open(listOf(Part.REAR_LEFT_DOOR, Part.TRUNK, Part.ROOF, Part.REAR_LEFT), rhd))
            assertEquals(31, CarTop.open(Part.entries, rhd)); assertEquals(0, CarTop.open(emptyList(), rhd))
        }
    }

    /** Each part changes its own place alone, in the body's colour, and none has a line drawn round it; all of them together are the sum. */
    @Test fun eachPartOpensOnItsOwn() {
        val closed = IntArray(CarTop.GROUND_W * CarTop.GROUND_H)
        pixels(car("#c51619")).let { p -> for (y in 0 until CarTop.H) p.copyInto(closed, y * CarTop.GROUND_W + CarTop.LEFT, y * CarTop.W, (y + 1) * CarTop.W) }
        fun changed(open: Int) = pixels(car("#c51619", open)).let { p -> p.indices.filter { p[it] != closed[it] }.toSet() to p }
        val middle = CarTop.LEFT + CarTop.W / 2
        val places = mapOf(CarTop.FL to (0..<middle to 270..690), CarTop.FR to (middle..<CarTop.GROUND_W to 270..690), CarTop.RL to (0..<middle to 380..860),
            CarTop.RR to (middle..<CarTop.GROUND_W to 380..860), CarTop.TRUNK to (288..652 to 940..1198))
        for ((part, at) in places) {
            val (where, px) = changed(part)
            assertTrue("$part", where.size > 3_000)
            for (i in where) assertTrue("$part at ${i % CarTop.GROUND_W}, ${i / CarTop.GROUND_W}", i % CarTop.GROUND_W in at.first && i / CarTop.GROUND_W in at.second)
            assertTrue("$part has no line round it", where.none { i -> val v = px[i]; (v and 0xFF) > (v shr 16 and 0xFF) + 40 && (v and 0xFF) > 150 })
            assertTrue("$part is painted", where.count { px[it].red() } > 1_000)
        }
        assertEquals(places.keys.flatMap { changed(it).first }.toSet().size.toFloat(), changed(31).first.size.toFloat(), 200f)
    }

    /** The dashboard's own colour goes first, but only one that was picked; CoastPlay's last one is there before it is asked. */
    @Test fun aColourPickedHereGoesFirst() {
        val c = KeptSettings(paparazzi.context)
        fun now(): Int? { CarPaint.look(c); return CarPaint.colour(c).value }
        assertNull("the dashboard's default is no choice", now())
        c.getSharedPreferences("car_paint", Context.MODE_PRIVATE).edit().putString("coastplay", "#115399").commit()
        assertEquals(0xFF115399.toInt(), now())
        c.getSharedPreferences("bb_prefs", Context.MODE_PRIVATE).edit().putInt("carPaint", 8).commit()
        assertEquals(CAR_PAINT_SWATCH[8], now()); assertNotEquals(0xFF115399.toInt(), now())
        c.getSharedPreferences("bb_prefs", Context.MODE_PRIVATE).edit().putInt("carPaint", 99).commit()
        assertEquals("one that isn't there", 0xFF115399.toInt(), now())
    }

    /** One dark pane from the windshield to the tailgate, in every paint and with everything open; the rest of the car stays as it is. */
    @Test fun aGlassRoofIsOneDarkPane() {
        fun glass(colour: Int?, open: Int) = CarTop.picture(paparazzi.context, CarTop.Key(colour, open, glass = true))
        for (colour in listOf(null, 0xFFC51619.toInt())) for (open in listOf(0, CarTop.FL, CarTop.TRUNK, 31)) {
            val was = CarTop.picture(paparazzi.context, CarTop.Key(colour, open)); val now = glass(colour, open)
            val left = if (open == 0) 0 else CarTop.LEFT
            assertEquals(was.width, now.width); assertEquals(was.height, now.height)
            // no line, cell or gap: a step from one pixel to the next is never seen
            for (x in 130..370) for (y in 498..935) {
                val at = now.getPixel(left + x, y)
                assertTrue("$open at $x, $y: ${Integer.toHexString(at)}", at.light() in 20..100 && at ushr 24 == 255)
                assertTrue("a line at $x, $y", abs(at.light() - now.getPixel(left + x, y + 1).light()) <= 6 && abs(at.light() - now.getPixel(left + x + 1, y).light()) <= 6)
            }
            for (y in 0 until now.height) for (x in 0 until now.width)
                if (x - left !in 120..380 || y !in 488..945) assertEquals("$open at $x, $y", was.getPixel(x, y), now.getPixel(x, y))
        }
    }

    /** Nobody's picture changes by itself: the solar roof until glass was chosen here, or in CoastPlay and nothing here. */
    @Test fun theRoofIsSolarUntilSomebodySaysGlass() {
        assertFalse(CarPaint.glass(null, null)); assertFalse(CarPaint.glass("tin", "")); assertFalse(CarPaint.glass("solarsky", "bigsky"))
        assertTrue(CarPaint.glass("bigsky", "solarsky")); assertTrue(CarPaint.glass(null, "bigsky"))
        val c = KeptSettings(paparazzi.context)
        fun now(): Boolean { CarPaint.look(c); return CarPaint.glass(c).value }
        assertFalse(now())
        c.getSharedPreferences("car_paint", Context.MODE_PRIVATE).edit().putString("coastplay_roof", "bigsky").commit()
        assertTrue(now())
        CarPaint.setGlass(c, false); assertFalse(now())
        CarPaint.setGlass(c, true); assertTrue(now())
        assertNull("the colour is another choice", CarPaint.colour(c).value)
    }

    @Test fun coastPlaySaysTheRoofBesideThePaint() {
        val old = arrayOf("paint", "paint_name", "paint_color")
        fun said(columns: Array<String>, vararg row: String?) = CarPaint.said(android.database.MatrixCursor(columns).apply { if (row.isNotEmpty()) addRow(row) })
        val blue = 0xFF115399.toInt()
        assertEquals(CarPaint.Said(blue, null), said(old, "blue", "Blue", "#115399"))
        assertEquals(CarPaint.Said(blue, "bigsky"), said(old + "roof", "blue", "Blue", "#115399", "bigsky"))
        assertEquals(CarPaint.Said(blue, "solarsky"), said(old + "roof", "blue", "Blue", "#115399", "solarsky"))
        for (r in listOf(null, "", "tin")) assertEquals(CarPaint.Said(blue, null), said(old + "roof", "blue", "Blue", "#115399", r))
        assertEquals(CarPaint.Said(null, null), said(old + "roof"))
    }

    /** The roof opens in the picture alone, so a pane that can't open ([theSunroofSlidesBack]) has nothing drawn over it either; a window beside it still is. */
    @Test fun nothingIsDrawnOverTheRoof() {
        fun drawn(vararg open: Part) = Bitmap.createBitmap(CarTop.W, CarTop.H, Bitmap.Config.ARGB_8888).also {
            OpenShapes.draw(android.graphics.Canvas(it), 0f, 0f, CarTop.W.toFloat(), CarTop.H.toFloat(), open.toList(), emptyList(), rhd = false, day = false)
        }.let { b -> pixels(b).count { it != 0 } }
        assertEquals(0, drawn(Part.ROOF, Part.DRIVER_DOOR, Part.TRUNK))
        assertTrue(drawn(Part.FRONT_LEFT) > 1_000); assertEquals(drawn(Part.FRONT_LEFT), drawn(Part.FRONT_LEFT, Part.ROOF))
    }

    /** The sunroof's panel goes back as far as it is open; only the roof changes, and what is under it isn't the paint's. */
    @Test fun theSunroofSlidesBack() {
        val roof = listOf(Part.ROOF)
        assertEquals(0, CarTop.tenths(emptyList(), mapOf(Part.ROOF to 1f))); assertEquals(1, CarTop.tenths(roof, mapOf(Part.ROOF to .01f)))
        assertEquals(4, CarTop.tenths(roof, mapOf(Part.ROOF to .4f))); assertEquals(10, CarTop.tenths(roof, emptyMap()))
        fun at(tenths: Int, open: Int = 0, glass: Boolean = false) = CarTop.picture(paparazzi.context, CarTop.Key(0xFFC51619.toInt(), open, glass = glass, roof = tenths))
        val shut = pixels(at(0))
        var last = 0
        for (n in listOf(1, 4, 10)) {
            val now = pixels(at(n)); val where = shut.indices.filter { shut[it] != now[it] }
            for (i in where) assertTrue("$n at ${i % CarTop.W}, ${i / CarTop.W}", i % CarTop.W in 123..<378 && i / CarTop.W in 491..<920)
            // the light seats are seen where the panel was
            val seats = where.count { i -> i / CarTop.W < 491 + CarTop.TRAVEL * n / 10 && now[i].light() > 200 }
            assertTrue("$n: $seats", seats > last); last = seats
        }
        assertTrue("open doors too", pixels(at(10, CarTop.FL)).toList() != pixels(at(0, CarTop.FL)).toList())
        assertTrue("a pane stays", pixels(at(10, glass = true)).contentEquals(pixels(at(0, glass = true))))
    }

    /** A BigSky roof can't open: its reading isn't in the lists, the ones beside it are. */
    @Test fun aGlassRoofHasNoReading() {
        fun value(raw: String) = org.oceanlive.nova.icc.LiveCarData.Value(raw, raw.toDouble(), raw, 0)
        val live = mapOf(Part.ROOF.prop to value("35"), Part.TRUNK.prop to value("0"))
        fun shown(roof: Boolean) = org.oceanlive.nova.icc.LiveCatalog.present(org.oceanlive.nova.icc.LiveCatalog.Group.BODY, live, roof).map { it.first.label }
        assertEquals(listOf("Trunk", "Roof"), shown(true)); assertEquals(listOf("Trunk"), shown(false))
    }
}
