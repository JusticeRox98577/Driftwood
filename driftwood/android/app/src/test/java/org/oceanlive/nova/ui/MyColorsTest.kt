package org.oceanlive.nova.ui

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.ClimateColours

/** OV Oops in the driver's own accent and background (ui/MyColors.kt). */
class MyColorsTest {
    private val stocks = listOf(NovaLooks.Stock, NovaLooks.Stock.after(true))
    private val colours = (0 until 360 step 40).flatMap { h -> listOf(.3f, 1f).flatMap { s -> listOf(.2f, .6f, 1f).map { Hsv(h.toFloat(), s, it).rgb() } } } + listOf(0x000000, 0x808080, 0xFFFFFF)

    @Test fun offItIsTheCarsOwn() {
        MyColors.setForPreview()
        for (l in stocks) for (n in listOf(false, true)) { assertSame(l, MyColors.on(l, n)); assertNull(l.stockColours) }
    }

    /** The accent is the picked one wherever it fills something; every word reads, on every ground there is. */
    @Test fun anyColoursRead() {
        for (l in stocks) for (a in colours + listOf(null)) for (g in listOf(null, 0x000000, 0xFFFFFF, 0x050F22, 0x7A1414, 0xFBF4E6)) {
            if (a == null && g == null) continue
            val x = MyColors.paint(l, a, g); val c = x.stockColours!!; val p = x.palette; val what = "${a?.let(::hex)} ${g?.let(::hex)}"
            if (a != null) { assertEquals(a, c.on.rgb()); assertEquals(a, c.key.rgb()); assertEquals(a, p.primary.rgb()) } else assertEquals(Stock.colours(p.light).on, c.on)
            assertTrue(what, contrast(c.onKey, c.on) >= if (a == null) 3.0 else 4.5)
            // a control is the lightest of the greys: 4.5:1, as every word is asked for
            for (on in listOf(c.ground, c.card, c.body, c.footer, c.control)) assertTrue("$what: words ${contrast(c.ink, on)}", contrast(c.ink, on) >= if (on == c.control) 4.5 else 7.0)
            if (g != null) for (on in listOf(c.ground, c.card, c.body)) assertTrue("$what: quiet words", contrast(c.quiet, on) >= 4.5)
            assertEquals(what, p.light, c.day); assertEquals(x.name, l.name); assertTrue(x.stock)
            val strip = ClimateColours.of(x); for (b in listOf(strip.end, strip.mid)) assertTrue("$what: the climate bar", contrast(Color.White, b) >= 5.4)
        }
    }

    /** The car's own pictures of what is lit are purple: with an accent they give way to it. */
    @Test fun litPicturesFollowTheAccent() {
        for (l in stocks) {
            val car = Stock.colours(l); val c = MyColors.paint(l, 0x5CE1E6, null).stockColours!!
            for (p in StockPic.entries) { assertEquals(StockLit.AS_IS, stockLit(p, true, car)); assertEquals(StockLit.AS_IS, stockLit(p, false, c)) }
            for (p in listOf(StockPic.MENU_KEY, StockPic.POWER)) assertEquals(StockLit.OURS, stockLit(p, true, c))
            for (k in StockKey.entries) assertEquals(k.name, StockLit.WORD, stockLit(k.pic, true, c))
            assertEquals("a background alone", StockLit.AS_IS, stockLit(StockPic.MENU_KEY, true, MyColors.paint(l, null, 0x050F22).stockColours!!))
            assertEquals("heat stays orange", StockLit.AS_IS, stockLit(StockPic.WHEEL_HEAT, true, c))
        }
    }

    /** With an accent alone the car's greys stay as they are. */
    @Test fun anAccentAloneLeavesTheGreys() {
        for (l in stocks) { val was = Stock.colours(l); val c = MyColors.paint(l, 0xFF4343, null).stockColours!!
            assertEquals(was.copy(on = c.on, homeOn = c.homeOn, key = c.key, onKey = c.onKey), c) }
    }

    @Test fun dayAndNightEachHaveTheirOwn() {
        val day = NovaLooks.Stock; val night = day.after(true)
        try {
            // a background for the day: the screen still turns dark, in the theme's own night
            MyColors.setForPreview(ground = 0xF4E9D8, nightGround = null)
            assertNotNull(MyColors.on(day, false).stockColours); assertSame(night, MyColors.on(night, true))
            // an accent of the day is there at night too, until night has one
            MyColors.setForPreview(accent = 0xFF4343)
            assertEquals(0xFF4343, MyColors.on(night, true).palette.primary.rgb())
            MyColors.setForPreview(accent = 0xFF4343, nightAccent = 0x5CE1E6)
            assertEquals(0xFF4343, MyColors.on(day, false).palette.primary.rgb()); assertEquals(0x5CE1E6, MyColors.on(night, true).palette.primary.rgb())
        } finally { MyColors.setForPreview() }
    }
}
