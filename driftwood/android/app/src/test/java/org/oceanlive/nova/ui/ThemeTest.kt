package org.oceanlive.nova.ui

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import androidx.compose.ui.unit.sp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** The looks (Theme.kt): finding them by name, and every one legible on a car screen (WCAG contrast). */
class ThemeTest {
    @Test fun lookup() {
        assertSame(NovaLooks.Midnight, NovaLooks.byName("Midnight"))
        assertSame(NovaLooks.Aurora, NovaLooks.byName("aurora"))
        assertSame(NovaLooks.Graphite, NovaLooks.byName(" GRAPHITE "))
        assertEquals(listOf("Driftwood", "Stock", "Ocean", "Midnight", "Aurora", "Ember", "Forest", "Graphite",
            "Synthwave", "Terminal", "Arcade", "Night Sky", "Blossom", "Carbon", "Deep Sea"), NovaLooks.all.map { it.name })
        for (l in NovaLooks.all) assertSame(l, NovaLooks.byName(l.name))
        assertSame(NovaLooks.DeepSea, NovaLooks.byName("deep sea"))
        // names saved by earlier builds still find their look
        assertSame(NovaLooks.Synthwave, NovaLooks.byName("Neon Drive"))
        assertSame(NovaLooks.NightSky, NovaLooks.byName("starfield"))
    }

    /** The picker's rows: the eight classic looks first (Driftwood leading, then the car's own), then the seven fun ones; every look has its one-line description. */
    @Test fun groupsAndDescriptions() {
        assertEquals(8, NovaLooks.all.takeWhile { it.group == LookGroup.CLASSIC }.size)
        assertEquals(7, NovaLooks.all.dropWhile { it.group == LookGroup.CLASSIC }.count { it.group == LookGroup.FUN })
        for (l in NovaLooks.all) assertTrue("${l.name} has a description", l.description.isNotBlank() && '\n' !in l.description)
    }

    /** Only Night Sky follows the time of day, and its accent changes through the day: violet night, warm dawn, cyan noon, magenta dusk. */
    @Test fun starfieldFollowsTheSky() {
        for (l in NovaLooks.all) if (l !== NovaLooks.NightSky) assertSame(l, l.at(7f))
        val night = NovaLooks.starfieldAccent(0f); val dawn = NovaLooks.starfieldAccent(6f)
        val noon = NovaLooks.starfieldAccent(12f); val dusk = NovaLooks.starfieldAccent(18f)
        assertTrue("night is violet ${hue(night)}", hue(night) in 245.0..290.0)
        assertTrue("dawn is warm ${hue(dawn)}", hue(dawn) <= 20.0 || hue(dawn) >= 345.0)
        assertTrue("noon is cyan ${hue(noon)}", hue(noon) in 170.0..200.0)
        assertTrue("dusk is magenta ${hue(dusk)}", hue(dusk) in 285.0..330.0)
        assertEquals(NovaLooks.starfieldAccent(0f), NovaLooks.starfieldAccent(24f))
        // gently: never more than a small step from one quarter hour to the next
        for (q in 0 until 96) {
            val a = NovaLooks.starfieldAccent(q / 4f); val b = NovaLooks.starfieldAccent((q + 1) / 4f)
            assertTrue("step at ${q / 4f} h: dE ${deltaE(a, b)}", deltaE(a, b) < 6.0)
        }
    }

    /** Driftwood is the default: no look chosen yet, or one this build doesn't know. A saved "Ocean" stays Ocean. */
    @Test fun unknownIsDriftwood() {
        assertSame(NovaLooks.Driftwood, NovaLooks.byName(null))
        assertSame(NovaLooks.Driftwood, NovaLooks.byName(""))
        assertSame(NovaLooks.Driftwood, NovaLooks.byName("Sunset"))
        assertSame(NovaLooks.Ocean, NovaLooks.byName("Ocean"))
        assertSame(NovaLooks.Driftwood, NovaLooks.all.first())
    }

    /** Driftwood's brand colours (docs/brand-driftwood.md): Shell ground and Ink text by day, the night palette after dark. */
    @Test fun driftwoodKeepsTheBrand() {
        val day = NovaLooks.Driftwood.palette
        assertEquals(Color(0xFFFBF4E6), day.deep); assertEquals(Color(0xFF0E2A36), day.ink); assertEquals(Color(0xFFFFFFFF), day.glass)
        assertEquals(Color(0xFF0B4F6C), day.primary)
        assertTrue(day.light)
        val night = NovaLooks.Driftwood.after(true).palette
        assertEquals(Color(0xFF062A3A), night.deep); assertEquals(Color(0xFF0D3B4F), night.navy); assertEquals(Color(0xFFEAF6F5), night.ink)
        assertEquals(Color(0xFFFFC861), night.warn)   // Sunshine stays the same at night
        assertTrue(!night.light)
        assertSame(Sora, NovaLooks.Driftwood.heading); assertSame(NunitoSans, NovaLooks.Driftwood.body)
        // only Driftwood and Stock change after dark; the name stays (Settings shows one of each)
        for (l in listOf(NovaLooks.Driftwood, NovaLooks.Stock)) {
            assertEquals(l.name, l.after(true).name); assertTrue(l.palette.light && !l.after(true).palette.light)
            assertSame(l, l.after(false))
        }
        for (l in NovaLooks.all) if (l !== NovaLooks.Driftwood && l !== NovaLooks.Stock) assertSame(l, l.after(true))
    }

    /** The greeting card's panel over the beach scene, at its brightest (the sun) and darkest (the deep wave): Ink reads at 7:1. */
    @Test fun greetingPanelIsLegible() {
        for (bg in listOf(Color(0xFFFFC861), Color(0xFF8FD6EE), Color(0xFF0B4F6C), Color(0xFF2C8FA6))) {
            val panel = GREETING_PANEL_DAY.over(bg)
            val p = NovaLooks.Driftwood.palette
            assertTrue("Ink on the panel over $bg ${ratio(p.ink, panel)}", ratio(p.ink, panel) >= 7.0)
            assertTrue("Muted on the panel over $bg ${ratio(p.muted, panel)}", ratio(p.muted, panel) >= 4.5)
        }
        val n = NovaLooks.Driftwood.after(true).palette
        for (bg in listOf(Color(0xFFF3EBD8), Color(0xFF3B6D78), Color(0xFF0A3347))) {
            val panel = n.glassDark.over(bg)
            assertTrue("night Ink on the panel over $bg ${ratio(n.ink, panel)}", ratio(n.ink, panel) >= 7.0)
        }
        assertEquals("Good morning", greeting(7)); assertEquals("Good afternoon", greeting(13)); assertEquals("Good evening", greeting(21))
        assertEquals("Good evening", greeting(2))
    }

    /** Ocean is the oceanlive.org look: its brand colours stay. (Muted, Dim, Good and Bad were raised for legibility.) */
    @Test fun oceanKeepsItsColours() {
        val p = NovaLooks.Ocean.palette
        assertEquals(Color(0xFF050F22), p.deep); assertEquals(Color(0xFF0B2545), p.navy); assertEquals(Color(0xFF0F2D52), p.panel)
        assertEquals(Color(0x940E284A), p.glass); assertEquals(Color(0xC7050F22), p.glassDark); assertEquals(Color(0x1FEAF4FF), p.edge)
        assertEquals(Color(0xFF5CE1E6), p.accent); assertEquals(Color(0x295CE1E6), p.accentSoft); assertEquals(Color(0xFF04223A), p.onAccent)
        assertEquals(Color(0xFFEAF4FF), p.ink); assertEquals(Color(0xFFF6C977), p.warn)
        assertEquals(1f, NovaLooks.Ocean.cornerScale)
    }

    @Test fun colorsFollowTheLook() {
        try {
            Themes.setForPreview(NovaLooks.Ember)
            assertEquals(NovaLooks.Ember.palette.accent, NovaColors.Cyan)
            assertEquals(NovaLooks.Ember.palette.ink.copy(alpha = 0x0D / 255f), NovaColors.haze(0x0D))
            Themes.setForPreview(NovaLooks.Ocean)
            assertEquals(Color(0xFF5CE1E6), NovaColors.Cyan)
            assertEquals(Color(0x0DEAF4FF), NovaColors.haze(0x0D))   // the old literal, exactly
            // Driftwood at night: the colours follow day and night
            Themes.setForPreview(NovaLooks.Driftwood, night = true)
            assertEquals(Color(0xFF062A3A), NovaColors.Deep)
            Themes.setForPreview(NovaLooks.Driftwood, night = false)
            assertEquals(Color(0xFFFBF4E6), NovaColors.Deep)
            assertSame(NunitoSans, Body)
        } finally { Themes.setForPreview(NovaLooks.Ocean) }
    }

    /** Every look, and Night Sky at every quarter hour of the day (its accent follows the sky). */
    private val looks: List<NovaLook> get() = NovaLooks.all + NovaLooks.Galaxy + NovaLooks.Driftwood.after(true).copy(name = "Driftwood night") + NovaLooks.Stock.after(true).copy(name = "Stock night") + (0 until 96).map { NovaLooks.NightSky.at(it / 4f).let { l -> l.copy(name = "Night Sky ${it / 4f} h") } }

    private val funLooks get() = looks.filter { it.group == LookGroup.FUN }

    @Test fun everyLookIsLegible() {
        for (l in looks) {
            val p = l.palette
            for ((bg, name) in listOf(p.deep to "Deep", p.navy to "Navy", p.panel to "Panel")) {
                assertTrue("${l.name}: Ink on $name ${ratio(p.ink, bg)}", ratio(p.ink, bg) >= 7.0)
                assertTrue("${l.name}: Muted on $name ${ratio(p.muted, bg)}", ratio(p.muted, bg) >= 4.5)
                for ((c, n) in listOf(p.good to "Good", p.warn to "Warn", p.bad to "Bad", p.accent to "Accent"))
                    assertTrue("${l.name}: $n on $name ${ratio(c, bg)}", ratio(c, bg) >= 4.5)
            }
            assertTrue("${l.name}: accent text on OnAccent ${ratio(p.accent, p.onAccent)}", ratio(p.accent, p.onAccent) >= 4.5)
            // the backgrounds are dark (it's a car screen), but for Driftwood and Stock by day: a light ground (dark at night)
            if (p.light) assertTrue("${l.name}: Deep is light", luminance(p.deep) > .8)
            // (.021: Driftwood's night ground, the brand's #062A3A, sits right at the old line)
            else assertTrue("${l.name}: Deep is dark", luminance(p.deep) < .021)
        }
    }

    /**
     * Text sits on cards, not only on the opaque backgrounds: a card (Glass) over the background's glow, the faint
     * haze tiles on a card, and lit ("on") fills. Every text colour, Dim included, reads at 4.5:1 or more on all of them.
     */
    @Test fun textIsLegibleOnCards() {
        for (l in looks) {
            val p = l.palette
            val card = p.glass.over(p.glowA.over(p.deep))
            val surfaces = listOf(p.deep to "Deep", p.navy to "Navy", p.panel to "Panel", card to "a card",
                p.ink.copy(alpha = 0x12 / 255f).over(card) to "a haze tile")
            for ((bg, name) in surfaces)
                for ((c, n) in listOf(p.ink to "Ink", p.muted to "Muted", p.dim to "Dim", p.good to "Good", p.warn to "Warn", p.bad to "Bad"))
                    assertTrue("${l.name}: $n on $name ${ratio(c, bg)}", ratio(c, bg) >= 4.5)
            val lit = p.accentSoft.over(p.panel)
            for ((c, n) in listOf(p.ink to "Ink", p.muted to "Muted", p.good to "Good", p.warn to "Warn", p.bad to "Bad"))
                assertTrue("${l.name}: $n on a lit fill ${ratio(c, lit)}", ratio(c, lit) >= 4.5)
            // the hierarchy stays: Muted is clearly brighter than Dim
            assertTrue("${l.name}: Muted vs Dim ${ratio(p.muted, p.dim)}", ratio(p.muted, p.dim) >= 1.5)
        }
    }

    /**
     * At a glance, the accent (normal state) must not be mistaken for a status (charging, low battery, a fault), and
     * accent text must differ from body text: CIELAB distance at least 40 from Good, Warn and Bad, 30 from Ink.
     */
    @Test fun accentStandsApart() {
        for (l in looks) {
            val p = l.palette
            for ((c, n) in listOf(p.good to "Good", p.warn to "Warn", p.bad to "Bad"))
                assertTrue("${l.name}: accent vs $n dE ${deltaE(p.accent, c)}", deltaE(p.accent, c) >= 40.0)
            assertTrue("${l.name}: accent vs Ink dE ${deltaE(p.accent, p.ink)}", deltaE(p.accent, p.ink) >= 30.0)
        }
    }

    /**
     * A status must not read as ordinary text: Good, Warn and Bad are at least 20 apart (CIELAB) from Ink and Muted,
     * so "On" in Good is seen as a status, not as body text in a slightly different tint.
     */
    @Test fun statusStandsApartFromText() {
        for (l in looks) {
            val p = l.palette
            for ((c, n) in listOf(p.good to "Good", p.warn to "Warn", p.bad to "Bad"))
                for ((t, tn) in listOf(p.ink to "Ink", p.muted to "Muted"))
                    assertTrue("${l.name}: $n vs $tn dE ${deltaE(c, t)}", deltaE(c, t) >= 20.0)
        }
    }

    /**
     * The fun looks' artwork, at its brightest (FunBackdrops' backdropLights: Synthwave's sun and horizon, Blossom's
     * sky and petals, Deep Sea's rays and bubbles, ...), modelled the way the screens draw over it:
     *  - bare text (the clock, the driver display's speed, the tour): Ink 7:1, every other text colour 4.5:1 on the
     *    still artwork; Ink and Muted 4.5:1 where something small moves past (a petal, a bubble);
     *  - a card (Glass) over the brightest artwork with its brightest moving element: every text colour, the accent
     *    included, 4.5:1;
     *  - a lit fill (LitFill: the accent veil over the card): Ink, Muted and the status colours 4.5:1.
     */
    @Test fun textIsLegibleOverTheArtwork() {
        for (l in funLooks) {
            val p = l.palette
            val lights = backdropLights(l)
            val all = listOf(p.ink to "Ink", p.muted to "Muted", p.dim to "Dim", p.accent to "Accent", p.good to "Good", p.warn to "Warn", p.bad to "Bad")
            for ((where, bg) in lights.bare) {
                for ((c, n) in all) {
                    val need = if (c == p.ink) 7.0 else 4.5
                    assertTrue("${l.name}: bare $n on $where ${ratio(c, bg)}", ratio(c, bg) >= need)
                }
                lights.moving?.invoke(bg)?.let { m ->
                    assertTrue("${l.name}: bare Ink on $where with what moves ${ratio(p.ink, m)}", ratio(p.ink, m) >= 4.5)
                    assertTrue("${l.name}: bare Muted on $where with what moves ${ratio(p.muted, m)}", ratio(p.muted, m) >= 4.5)
                }
            }
            for ((where, bg0) in lights.anywhere) {
                val bg = lights.moving?.invoke(bg0) ?: bg0
                val card = p.glass.over(bg)
                for ((c, n) in all) assertTrue("${l.name}: $n on a card over $where ${ratio(c, card)}", ratio(c, card) >= 4.5)
                val lit = p.accentSoft.over(card)
                for ((c, n) in listOf(p.ink to "Ink", p.muted to "Muted", p.good to "Good", p.warn to "Warn", p.bad to "Bad"))
                    assertTrue("${l.name}: $n on a lit fill over $where ${ratio(c, lit)}", ratio(c, lit) >= 4.5)
            }
        }
    }

    /**
     * Home's drive-mode thumb: a .3 halo and a fill of the mode's colour (Good, the accent, Bad) under its label. On
     * the fun looks NovaLook.thumb picks the fill and label colour so the label reads at 4.5:1 and the thumb shows.
     */
    @Test fun driveModeLabelIsLegible() {
        for (l in funLooks + looks.filter { it.palette.light }) {
            val p = l.palette
            val under = p.glass.over(p.deep)
            for ((c, n) in listOf(p.good to "Earth (Good)", p.accent to "Fun (accent)", p.bad to "Hyper (Bad)")) {
                val (a, label) = l.thumb(c)
                val thumb = c.copy(alpha = a).over(c.copy(alpha = .3f).over(under))
                assertTrue("${l.name}: $n thumb fill $a", a >= .3f)
                assertTrue("${l.name}: label on the $n thumb ${ratio(label, thumb)}", ratio(label, thumb) >= 4.5)
            }
        }
        for (l in NovaLooks.all) if (l.group == LookGroup.CLASSIC && !l.palette.light) assertEquals(.55f to l.palette.ink, l.thumb(l.palette.good))
    }

    @Test fun statusColoursKeepTheirMeaning() {
        for (l in looks) {
            val p = l.palette
            val good = hue(p.good); val warn = hue(p.warn); val bad = hue(p.bad)
            assertTrue("${l.name}: Good is green ($good)", good in 85.0..170.0)
            assertTrue("${l.name}: Warn is amber ($warn)", warn in 30.0..55.0)
            assertTrue("${l.name}: Bad is red ($bad)", bad >= 340.0 || bad <= 15.0)
        }
    }

    private fun lin(c: Float): Double = if (c <= .04045f) c / 12.92 else ((c + .055) / 1.055).pow(2.4)
    private fun luminance(c: Color) = .2126 * lin(c.red) + .7152 * lin(c.green) + .0722 * lin(c.blue)
    private fun ratio(a: Color, b: Color): Double {
        val x = luminance(a); val y = luminance(b)
        return (max(x, y) + .05) / (min(x, y) + .05)
    }
    private fun lab(c: Color): DoubleArray {
        val r = lin(c.red); val g = lin(c.green); val b = lin(c.blue)
        val x = (.4124 * r + .3576 * g + .1805 * b) / .95047; val y = .2126 * r + .7152 * g + .0722 * b
        val z = (.0193 * r + .1192 * g + .9505 * b) / 1.08883
        fun f(t: Double) = if (t > .008856) Math.cbrt(t) else 7.787 * t + 16.0 / 116
        return doubleArrayOf(116 * f(y) - 16, 500 * (f(x) - f(y)), 200 * (f(y) - f(z)))
    }
    private fun deltaE(a: Color, b: Color): Double {
        val x = lab(a); val y = lab(b)
        return kotlin.math.sqrt((x[0] - y[0]).pow(2) + (x[1] - y[1]).pow(2) + (x[2] - y[2]).pow(2))
    }
    private fun hue(c: Color): Double {
        val r = c.red.toDouble(); val g = c.green.toDouble(); val b = c.blue.toDouble()
        val mx = maxOf(r, g, b); val mn = minOf(r, g, b); val d = mx - mn
        if (d == 0.0) return 0.0
        val h = when (mx) { r -> ((g - b) / d).mod(6.0); g -> (b - r) / d + 2; else -> (r - g) / d + 4 } * 60
        return (h + 360) % 360
    }

    /**
     * Every Material 3 role comes from the look's palette (Theme.kt, materialColors): each text role reads on its
     * fill at 4.5:1, in every look and Driftwood day and night, so no Material default (lavender containers) is left.
     */
    @Test fun materialRolesAreReadable() {
        for (l in looks) {
            val m = materialColors(l.palette)
            val pairs = listOf(
                "onPrimary/primary" to (m.onPrimary to m.primary), "onSecondary/secondary" to (m.onSecondary to m.secondary),
                "onTertiary/tertiary" to (m.onTertiary to m.tertiary), "onError/error" to (m.onError to m.error),
                "onPrimaryContainer" to (m.onPrimaryContainer to m.primaryContainer),
                "onSecondaryContainer" to (m.onSecondaryContainer to m.secondaryContainer),
                "onTertiaryContainer" to (m.onTertiaryContainer to m.tertiaryContainer),
                "onErrorContainer" to (m.onErrorContainer to m.errorContainer),
                "onBackground" to (m.onBackground to m.background), "onSurface" to (m.onSurface to m.surface),
                "onSurfaceVariant" to (m.onSurfaceVariant to m.surfaceVariant),
                "inverseOnSurface" to (m.inverseOnSurface to m.inverseSurface), "inversePrimary" to (m.inversePrimary to m.inverseSurface),
                "onSurface/bright" to (m.onSurface to m.surfaceBright), "onSurface/dim" to (m.onSurface to m.surfaceDim),
                "onSurface/lowest" to (m.onSurface to m.surfaceContainerLowest), "onSurface/low" to (m.onSurface to m.surfaceContainerLow),
                "onSurface/container" to (m.onSurface to m.surfaceContainer), "onSurface/high" to (m.onSurface to m.surfaceContainerHigh),
                "onSurface/highest" to (m.onSurface to m.surfaceContainerHighest),
                "onSurfaceVariant/highest" to (m.onSurfaceVariant to m.surfaceContainerHighest),
            )
            for ((name, pair) in pairs) {
                val (fg, bg) = pair
                assertTrue("${l.name}: $name is opaque", bg.alpha == 1f)
                assertTrue("${l.name}: $name ${ratio(fg, bg)}", ratio(fg, bg) >= 4.5)
            }
        }
    }

    /** Driftwood's Material roles are the brand's: Deep sea buttons, Shell and white by day, the night cards after dark; none of Material's own. */
    @Test fun driftwoodMaterialRolesAreTheBrands() {
        val day = materialColors(NovaLooks.Driftwood.palette)
        assertEquals(Color(0xFF0B4F6C), day.primary); assertEquals(Color(0xFFFBF4E6), day.background)
        assertEquals(Color(0xFFFFFFFF), day.surfaceContainerLowest); assertEquals(Color(0xFF0E2A36), day.onSurface)
        val night = materialColors(NovaLooks.Driftwood.after(true).palette)
        assertEquals(Color(0xFF062A3A), night.background); assertEquals(Color(0xFF0D3B4F), night.surface)
        val defaults = androidx.compose.material3.lightColorScheme() to androidx.compose.material3.darkColorScheme()
        for ((name, m) in listOf("day" to day, "night" to night)) for (d in listOf(defaults.first, defaults.second)) {
            for ((role, mine, theirs) in listOf(
                Triple("surfaceContainer", m.surfaceContainer, d.surfaceContainer), Triple("surfaceContainerHigh", m.surfaceContainerHigh, d.surfaceContainerHigh),
                Triple("surfaceContainerHighest", m.surfaceContainerHighest, d.surfaceContainerHighest), Triple("surfaceContainerLow", m.surfaceContainerLow, d.surfaceContainerLow),
                Triple("primaryContainer", m.primaryContainer, d.primaryContainer), Triple("tertiary", m.tertiary, d.tertiary),
                Triple("tertiaryContainer", m.tertiaryContainer, d.tertiaryContainer), Triple("errorContainer", m.errorContainer, d.errorContainer),
                Triple("inversePrimary", m.inversePrimary, d.inversePrimary), Triple("surfaceTint", m.surfaceTint, d.surfaceTint),
            )) assertTrue("Driftwood $name: $role is Material's default", mine != theirs)
        }
    }

    /** The type scale (docs/brand-driftwood.md, Readability): Driftwood reads at 18 sp, supporting text 16, labels 14, nothing under 13. */
    @Test fun typeScale() {
        val car = NovaLooks.Driftwood.type
        assertTrue(car.body.value >= 18f); assertTrue(car.lead.value >= car.body.value)
        assertTrue(car.secondary.value >= 16f); assertTrue(car.label.value >= 14f); assertTrue(car.caption.value >= 13f)
        assertSame(car, NovaLooks.Driftwood.after(true).type)   // the same sizes at night
        // OV Oops: no size smaller than Driftwood's, and nothing under 18 sp
        val own = NovaLooks.Stock.type
        assertSame(own, NovaLooks.Stock.after(true).type)
        for ((a, b) in listOf(own.lead to car.lead, own.body to car.body, own.secondary to car.secondary, own.label to car.label, own.caption to car.caption))
            assertTrue(a.value >= b.value && a.value >= StockType.Small.value)
        for (l in NovaLooks.all) {
            assertTrue("${l.name}: scale in order", l.type.ordered)
            assertTrue("${l.name}: nothing under 13 sp", l.type.caption.value >= 13f)
        }
        // the other looks keep the sizes they were drawn with
        assertEquals(TypeScale(17f.sp, 16f.sp, 15f.sp, 14f.sp, 13f.sp), NovaLooks.Ocean.type)
        try {
            Themes.setForPreview(NovaLooks.Driftwood)
            assertEquals(18f, NovaType.Body.value); assertEquals(16f, NovaType.Secondary.value)
            Themes.setForPreview(NovaLooks.Ocean)
            assertEquals(16f, NovaType.Body.value)
        } finally { Themes.setForPreview(NovaLooks.Ocean) }
    }

    /**
     * The car screen's text sizes come from the scale: no running text or label written at 13-17 sp by hand, and nothing
     * under 13 sp, in ui/, nav/ui and handover. (The driver display, ClusterScreen.kt, sizes itself to its own screen.)
     */
    @Test fun screensUseTheTypeScale() {
        val root = java.io.File("src/main/java/org/oceanlive/nova")
        val files = listOf("ui", "nav/ui", "handover").flatMap { java.io.File(root, it).walkTopDown().filter { f -> f.extension == "kt" }.toList() }
            .filter { it.name != "Theme.kt" && it.name != "ClusterScreen.kt" }
        assertTrue(files.size > 30)
        val bad = mutableListOf<String>()
        val written = Regex("""fontSize = (?:if \([^)]*\) )?(\d+(?:\.\d+)?)\.sp""")
        val small = Regex("""(?<![\w.])(\d+(?:\.\d+)?)\.sp""")
        for (f in files) f.readLines().forEachIndexed { i, line ->
            for (m in written.findAll(line)) if (m.groupValues[1].toDouble() in 13.0..17.0) bad += "${f.name}:${i + 1}: ${line.trim()}"
            if ("fontSize" in line && "letterSpacing" !in line && "lineHeight" !in line)
                for (m in small.findAll(line)) if (m.groupValues[1].toDouble() < 13.0) bad += "${f.name}:${i + 1}: under 13 sp: ${line.trim()}"
        }
        assertTrue("hand-written text sizes:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    /** Watch's initials: white on the source's colour darkened enough (4.5:1), for every colour on that screen and the brand's. */
    @Test fun badgesReadInWhite() {
        val colors = listOf(0xFFFF5A5A, 0xFFFF8A7A, 0xFFA06BFF, 0xFF3AA8FF, 0xFFE50914, 0xFF2E6BFF, 0xFF5B4BFF, 0xFFF6C977,
            0xFFFFA24C, 0xFF8B5CF6, 0xFFFF8800, 0xFF7EE0B5, 0xFFFFC861, 0xFF7FD6CB, 0xFFFFFFFF).map { Color(it) }
        for (c in colors) assertTrue("white on the badge for $c ${ratio(Color.White, badgeFill(c))}", ratio(Color.White, badgeFill(c)) >= 4.5)
        // a colour already dark enough stays itself
        assertEquals(Color(0xFF0B4F6C), badgeFill(Color(0xFF0B4F6C)))
    }
}
