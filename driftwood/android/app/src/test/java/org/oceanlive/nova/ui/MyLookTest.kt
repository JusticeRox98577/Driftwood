package org.oceanlive.nova.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The driver's own themes (MyLook.kt): whatever is picked, the screen can be read; and what was saved is what comes back. */
class MyLookTest {
    private val bases = NovaLooks.all.filter { !it.stock }

    /** All round the colour wheel, pale to strong, dark to bright, and the greys. */
    private val colours: List<Int> = (0 until 360 step 30).flatMap { h -> listOf(.35f, 1f).flatMap { s -> listOf(.15f, .5f, 1f).map { v -> Hsv(h.toFloat(), s, v).rgb() } } } +
        listOf(0x000000, 0x404040, 0x808080, 0xB0B0B0, 0xFFFFFF)

    private fun mine(base: String = "Ocean") = MyLook("abc1", "Mine", base)

    /** Every colour of words on everything it can stand on: the grounds, a card over the artwork, a lit card, the artwork itself. */
    private fun check(what: String, l: NovaLook) {
        val p = l.palette
        val words = listOf(p.ink to "Ink", p.muted to "Muted", p.dim to "Dim", p.accent to "Accent", p.good to "Good", p.warn to "Warn", p.bad to "Bad")
        val picture = l.background == BackgroundStyle.PICTURE
        val bare: List<Color>; val under: List<Color>
        if (picture) { bare = listOf(Color.White, Color.Black).map { p.deep.copy(alpha = l.dim).over(it) }; under = bare }
        else backdropLights(l).let { b -> bare = b.bare.map { it.second }; under = b.anywhere.map { (_, c) -> b.moving?.invoke(c) ?: c } }
        fun reads(c: Color, on: Color, min: Double, say: () -> String) { val r = contrast(c, on); assertTrue("$what: ${say()} $r", r >= min) }
        for (g in listOf(p.deep, p.navy, p.panel)) { reads(p.ink, g, 7.0) { "Ink on the ground" }; for ((c, n) in words) reads(c, g, 4.5) { "$n on the ground" } }
        for (b in under) { val card = p.glass.over(b); for ((c, n) in words) reads(c, card, 4.5) { "$n on a card" }
            val lit = p.accentSoft.over(card); for ((c, n) in words) if (n != "Dim" && n != "Accent") reads(c, lit, 4.5) { "$n on a lit card" } }
        for (b in bare) for ((c, n) in words) if (!picture || n == "Ink" || n == "Muted") reads(c, b, 4.5) { "$n on the background" }
        reads(p.onAccent, p.accent, 4.5) { "words on the accent" }; reads(p.onPrimary, p.primary, 4.5) { "words on a button" }
        assertTrue("$what: the ground is dark or light, not in between", if (p.light) p.deep.luminance() > .8f else p.deep.luminance() < .025f)
        // a frosted card lets the picture through, so every word has to be read on that
        if (picture && l.surfaces.style == SurfaceStyle.FROSTED) for (b in bare) for ((c, n) in words) reads(c, p.ink.copy(alpha = 0x0D / 255f).over(b), 4.5) { "$n on a frosted card" }
        assertTrue("$what: ${l.background} on a light ground", !p.light || MyArt.of(l.background)!!.onLight)
    }

    @Test fun anyAccentReadsInEveryLook() {
        for (b in bases) for (c in colours) mine(b.name).copy(accent = c).look().let { l ->
            check("${b.name} ${hex(c)}", l); if (l.nightPalette != null) check("${b.name} ${hex(c)} at night", l.after(true)) }
    }

    @Test fun anyGroundAndAccentReadOnEveryArtwork() {
        for (art in MyArt.entries) for (g in colours) for (a in colours.filterIndexed { i, _ -> i % 5 == 0 } + 0xFFFFFF + 0x000000)
            check("$art ${hex(g)} ${hex(a)}", mine().copy(ground = g, accent = a, art = art, picture = "a-b.jpg", dim = 0f).look())
    }

    @Test fun everyArtworkReadsWithTheLooksOwnColours() {
        for (b in bases) for (art in MyArt.entries) for (cards in SurfaceStyle.entries) mine(b.name).copy(art = art, cards = cards, picture = "a-b.jpg", dim = 0f).look().let { l ->
            check("${b.name} $art $cards", l); if (l.nightPalette != null) check("${b.name} $art $cards at night", l.after(true)) }
    }

    /** What is filled has the picked accent itself, never a lighter or darker one; and frosted cards stay frosted on a picture. */
    @Test fun theAccentIsTheOneThatWasPicked() {
        for (b in bases) for (c in colours) mine(b.name).copy(accent = c).look().let { l -> assertEquals(c, l.palette.primary.rgb()); l.nightPalette?.let { assertEquals(c, it.primary.rgb()) } }
        assertEquals(SurfaceStyle.FROSTED, mine().copy(cards = SurfaceStyle.FROSTED, art = MyArt.PICTURE, picture = "a-b.jpg").look().surfaces.style)
    }

    @Test fun aColourForTheDayLeavesTheNight() {
        val m = mine("Driftwood")
        // the report of 2026-12-31: with a background of one's own the look no longer turned dark
        val day = m.withGround(false, 0xF4E9D8)
        assertEquals(m.start().nightPalette!!.deep, day.look().after(true).palette.deep); assertNotEquals(day.look().palette.deep, day.look().after(true).palette.deep)
        // a theme from before keeps its background at night until that is changed
        val old = m.copy(ground = 0x050F22).withGround(false, 0xF4E9D8)
        assertEquals(0x050F22, old.nightGround); assertEquals(0xF4E9D8, old.ground)
        assertEquals(m.start().nightPalette!!.deep, old.withGround(true, null).look().after(true).palette.deep)
        // night alone, and all put back
        val night = m.withAccent(true, 0xFF4343)
        assertNull(night.accent); assertEquals(0xFF4343, night.look().after(true).palette.primary.rgb())
        assertEquals(m, night.withAccent(true, null)); assertEquals(m, day.withGround(false, null))
        assertEquals(day, MyLook.fromJson(day.toJson()))
    }

    @Test fun nightHasItsOwnColours() {
        val m = mine().copy(ground = 0xFFFFFF, accent = 0x1D6F86, night = true, nightGround = 0x000000, nightAccent = 0xFF4343)
        val l = m.look()
        assertTrue(l.palette.light && !l.after(true).palette.light)
        check("day", l); check("night", l.after(true))
        // without one's own the picked ground stays, and an untouched ground goes on turning dark with the look
        assertNull(m.copy(night = false).look().nightPalette)
        assertNotNull(mine("Driftwood").copy(accent = 0xFF4343).look().nightPalette)
        // neon isn't drawn on white, also when only the day is light
        assertEquals(BackgroundStyle.PLAIN, m.copy(art = MyArt.NEON).look().background)
    }

    /** A new theme looks as the one it was made from until something is changed; Night Sky's accent and the beach stay with it. */
    @Test fun aNewOneIsTheLookItCameFrom() {
        for (b in bases) {
            val l = mine(b.name).look()
            assertEquals(b.palette, l.palette); assertEquals(b.nightPalette, l.nightPalette); assertEquals(b.background, l.background)
            assertEquals(b.surfaces, l.surfaces); assertEquals(b.cornerScale, l.cornerScale); assertEquals(b.scenery, l.scenery); assertEquals(b.timeOfDay, l.timeOfDay)
            assertEquals("mine:abc1", l.name); assertEquals("abc1", l.mine); assertFalse(l.stock)
        }
        // OV Oops is no theme to change
        assertFalse(mine("Stock").look().stock); assertEquals("Driftwood", mine("Stock").start().name)
    }

    @Test fun theStatusColoursKeepTheirMeaning() {
        for (g in colours) for (a in listOf(0x5CE1E6, 0xFF4343, 0xFFFFFF)) {
            val p = mine().copy(ground = g, accent = a).look().palette
            val good = Hsv.of(p.good.rgb()).h; val warn = Hsv.of(p.warn.rgb()).h; val bad = Hsv.of(p.bad.rgb()).h
            assertTrue("${hex(g)}: good $good", good in 85f..170f); assertTrue("${hex(g)}: warn $warn", warn in 25f..60f); assertTrue("${hex(g)}: bad $bad", bad >= 335f || bad <= 20f)
        }
        assertEquals("a fault", MyPalette.mistaken(mine().copy(accent = 0xFF8A7A).look().palette))
        assertNull(MyPalette.mistaken(mine().look().palette))
    }

    @Test fun whatWasSavedComesBack() {
        val m = MyLook("k3x", "Night red", "Carbon", 0xFF4343, 0x0A0B0C, true, 0x5CE1E6, 0x000000, MyArt.PICTURE, "k3x-9z.jpg", .75f, SurfaceStyle.OUTLINED, .25f, 1.25f, true, false,
            DockStyle.FLOATING, MyFont.MONO, MyFont.INTER, MyText.LARGE,
            0x7A1414, 0x5CE1E6, StripFill.SOLID, .5f, true, org.oceanlive.nova.icc.StripDesign.RIDGE, 0xFFFFFF, MyFont.SERIF, BarText.LARGE)
        assertEquals(m, MyLook.fromJson(JSONObject(m.toJson().toString()))); assertEquals(mine(), MyLook.fromJson(JSONObject(mine().toJson().toString())))
        assertEquals(listOf(m, mine()), MyLooks.read(MyLooks.write(listOf(m, mine()))))
    }

    /** Another climate bar comes as it is meant to be; tapped again, it keeps what was changed in it. */
    @Test fun aBarDesignBringsItsOwn() {
        val changed = mine().copy(strip = 0x7A1414, stripInk = 0x5CE1E6, stripRim = true)
        val beam = changed.withStrip(org.oceanlive.nova.icc.StripDesign.BEAM)
        assertEquals(StripStyle(fill = StripFill.SOLID, corners = 0f, design = org.oceanlive.nova.icc.StripDesign.BEAM), beam.look().strip)
        val own = beam.copy(stripInk = 0xF2C14E, stripCorners = 1f)
        assertEquals(own, own.withStrip(org.oceanlive.nova.icc.StripDesign.BEAM))
        assertEquals(mine(), own.withStrip(org.oceanlive.nova.icc.StripDesign.STANDARD))
    }

    /** Saved before the words had a color of their own: they keep the one they had with the icons. The usual bar is drawn as ever until its words are changed. */
    @Test fun theBarsWords() {
        val old = MyLooks.read("""[{"id":"a","title":"T","base":"Ocean","stripInk":"#FF9A52"}]""").single()
        assertEquals(0xFF9A52, old.stripInk); assertEquals(0xFF9A52, old.stripText); assertFalse(old.look().strip!!.drawn)
        val white = old.copy(stripText = null); assertEquals(white, MyLook.fromJson(JSONObject(white.toJson().toString()))); assertTrue(white.look().strip!!.drawn)
        assertFalse(mine().look().strip!!.drawn); assertTrue(mine().copy(stripFont = MyFont.SERIF).look().strip!!.drawn); assertTrue(mine().copy(stripSize = BarText.LARGE).look().strip!!.drawn)
        assertNull(MyLooks.read("""[{"id":"a","title":"T","base":"Ocean","stripFont":"RACE"}]""").single().stripFont)
    }

    /** What can't be read never keeps Driftwood from starting. */
    @Test fun whatIsBrokenIsLeftOut() {
        for (s in listOf(null, "", "x", "{}", "[1,null,{}]", """[{"id":"../x"}]""")) assertEquals("$s", emptyList<MyLook>(), MyLooks.read(s))
        val odd = MyLooks.read("""[{"id":"a","base":"Nowhere","accent":"red","art":"SMOKE","corners":99,"glow":-3,"picture":"../../x.jpg","text":7}]""").single()
        assertEquals(MyLook("a", "My theme", "Driftwood", corners = MyLook.MAX_CORNERS, glow = 0f), odd)
        odd.look()
        // a picture that is gone, or a start after crashes: the plain ground
        assertEquals(BackgroundStyle.PLAIN, mine().copy(art = MyArt.PICTURE).look().background)
        assertEquals(BackgroundStyle.PLAIN, mine().copy(art = MyArt.PICTURE, picture = "a-b.jpg").look(pictures = false).background)
    }

    @Test fun coloursAndCodes() {
        for (c in colours) { assertEquals(c, Hsv.of(c).rgb()); assertEquals(c, rgb(c).rgb()); assertEquals(c, parseHex(hex(c))) }
        assertEquals(0x1A2B3C, parseHex("1a2b3c")); assertNull(parseHex("#12345")); assertNull(parseHex("blue")); assertEquals("#0A0B0C", hex(0x0A0B0C))
    }

    /** The page shows which one is on for everything the looks come with. */
    @Test fun everyLooksPartsHaveAName() {
        for (b in bases) { assertNotNull(b.name, MyArt.of(b.background)); assertNotNull(b.name, MyText.of(b.type)); assertTrue(b.name, MyFont.of(b.body)?.forText == true) }
    }

    /** Several themes can be told apart, copies too. */
    @Test fun everyNewOneHasANameOfItsOwn() {
        var all = emptyList<MyLook>()
        repeat(MyLooks.MAX) { all = all + mine().copy(id = "n$it", title = MyLooks.newTitle(all)) }
        assertEquals(MyLooks.MAX, all.distinctBy { it.title }.size); assertEquals(listOf("My theme", "My theme 2", "My theme 3"), all.take(3).map { it.title })
        assertEquals("My theme 2", MyLooks.newTitle(all.take(1) + all.drop(2)))
        assertEquals("Night red 2", MyLooks.newTitle(listOf(mine().copy(title = "Night red")), "Night red"))
        assertEquals("Night red 3", MyLooks.newTitle(listOf("Night red", "Night red 2").map { mine().copy(title = it) }, "Night red 2"))
        var long = listOf(mine().copy(title = "x".repeat(MyLook.MAX_TITLE)))
        repeat(MyLooks.MAX - 1) { long = long + mine().copy(title = MyLooks.newTitle(long, long.first().title)) }
        assertEquals(MyLooks.MAX, long.distinctBy { it.title }.size); for (l in long) assertEquals(l.title, MyLook.title(l.title))
    }

    /** The menu bar takes the style that is picked, and no other look's is changed by it. */
    @Test fun theDockIsTheOneThatWasPicked() {
        for (b in NovaLooks.all) assertNull(b.name, b.ownDock)
        assertNull(mine().look().ownDock)
        for (d in DockStyle.entries) { assertEquals(d, mine().copy(dock = d).look().ownDock); assertEquals(d, mine().copy(dock = d, accent = 0xFF4343, night = true).look().ownDock) }
        // one saved with a light line, which a theme had for a day
        assertEquals(mine().copy(id = "a", title = "T"), MyLooks.read("""[{"id":"a","title":"T","base":"${mine().base}","bar":"WAVE"}]""").single())
    }
}
