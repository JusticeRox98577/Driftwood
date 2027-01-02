package org.oceanlive.nova.icc

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import org.oceanlive.nova.ui.DEEP_SEA
import org.oceanlive.nova.ui.MyPalette
import org.oceanlive.nova.ui.NovaLook
import org.oceanlive.nova.ui.SEA_FOAM
import org.oceanlive.nova.ui.StripFill
import org.oceanlive.nova.ui.StripStyle
import org.oceanlive.nova.ui.contrast
import org.oceanlive.nova.ui.over
import org.oceanlive.nova.ui.readableFill

/**
 * The colours of the climate strip (icc/ClimateOverlay.kt) and of the full climate screen's panel (ui/ClimatePanel.kt),
 * from the look on screen, so both match the rest of Driftwood (the owner's wish, 2026-12-23: teal, not the royal blue
 * they had before). Driftwood itself: Deep sea at the ends and a deepened Lagoon in the middle, a step darker at night,
 * with Sea foam for what is on. Stock: the greys of the car's own launcher. Every other look: its own accent, darkened
 * until white reads on it.
 *
 * White text and icons go on [end], [mid] and everything between, [onFill]'s text is [onText] (ClimateColoursTest checks
 * the contrast of every look).
 */
class ClimateColours(
    /** The bar's gradient: its two ends, and its brighter middle. */
    val end: Color, val mid: Color,
    /** What is on: the panel's lit tiles, the glow behind the strip's lit icons. */
    val onFill: Color, val onText: Color,
    /** The ground of the strip's note pill. */
    val note: Color,
    /** The strip's words and icons: white, but in a theme of the driver's own. */
    val ink: Color = Color.White,
    /** In a design of its own (icc/StripDesigns.kt): the icons of what is off (null: [ink], fainter), and the light on the ground behind what is on. */
    val quiet: Color? = null,
    val light: Color = onFill,
    /** The icons, where they have a colour of their own. */
    val icon: Color = ink,
) {
    companion object {
        private val WHITE = Color.White
        private val NIGHT_SEA = Color(0xFF083D54)
        private val DAY_LAGOON = Color(0xFF1A6D80)
        private val NIGHT_LAGOON = Color(0xFF125A6C)
        private val FOAM_INK = Color(0xFF062A3A)
        private val STOCK = ClimateColours(Color(0xFF232426), Color(0xFF2F3033), Color(0xFFA4ABD6), Color(0xFF000000), Color(0xFF434546))

        /** Pure. */
        fun of(look: NovaLook): ClimateColours {
            val p = look.palette
            // the car's own strip is dark by day too
            if (look.stock) return look.stockColours?.let { c ->
                own(look, StripStyle(if (c.day) org.oceanlive.nova.ui.Stock.Night.body else c.body, c.on))
            } ?: STOCK
            if (look.mine != null && !(look.scenery && look.strip == StripStyle())) return own(look, look.strip ?: StripStyle())
            if (look.scenery) {
                val end = if (p.light) DEEP_SEA else NIGHT_SEA
                return ClimateColours(end, if (p.light) DAY_LAGOON else NIGHT_LAGOON, SEA_FOAM, FOAM_INK, FOAM_INK)
            }
            // the accent toward the look's own ground (black where that is too light to help), until white reads on it
            val mid = readableFill(lerp(p.accent.copy(alpha = 1f), p.deep, .45f), WHITE, Color.Black, MIN_WHITE)
            return ClimateColours(lerp(mid, p.deep, .5f), mid, p.accent, p.onAccent, lerp(p.deep, Color.Black, .3f))
        }

        /**
         * A theme of the driver's own (ui/MyLook.kt), whatever its colours: the bar is dark also where the screen is light, as
         * the words on the panel are white. It is made darker until those read on it with a lit place's glow behind them too.
         */
        private fun own(look: NovaLook, s: StripStyle): ClimateColours {
            val p = look.palette
            val ground = if (p.light) Color.Black else p.deep
            val d = s.design
            val asked = if (s.fill == StripFill.BLACK) Color.Black else s.bar ?: d.bar?.let(::solid) ?: if (look.scenery) (if (p.light) DAY_LAGOON else NIGHT_LAGOON) else mix(p.accent, ground, .45f)
            val picked = s.lit ?: p.accent
            // where the words themselves are lit, they have to be read in that colour
            val apart = if (d == StripDesign.INDEX || d == StripDesign.NOCTURNE) 4.5 else LIT_APART
            var mid = asked; var end = asked; var lit = picked
            // the picked highlight stays what it is as long as a darker bar sets it apart; one that is as dark as black is made lighter
            val exact = contrast(picked, Color.Black) >= apart
            for (k in 0..20) {
                mid = mix(asked, Color.Black, k / 20f)
                end = if (s.fill == StripFill.FADE) mix(mid, Color.Black, .45f) else mid
                if (exact && k < 20 && contrast(picked, mid) < apart) continue
                lit = (0..20).map { mix(picked, Color.White, it / 20f) }.first { contrast(it, mid) >= apart || it == Color.White }
                val glow = lit.copy(alpha = GLOW_ALPHA / 255f).over(mid)
                if (contrast(WHITE, mid) >= MIN_WHITE && contrast(WHITE, glow) >= WHITE_ON_GLOW) break
            }
            val glow = lit.copy(alpha = GLOW_ALPHA / 255f).over(mid)
            // light behind what is on, no brighter than white can stand on
            val light = (0..20).map { mix(lit, Color.Black, it / 20f) }.first { contrast(WHITE, it.copy(alpha = LIGHT_ALPHA).over(mid)) >= WHITE_ON_GLOW || it == Color.Black }
            val shine = light.copy(alpha = LIGHT_ALPHA).over(mid)
            fun read(c: Color?) = (c ?: d.ink?.let(::solid))?.let { from ->
                (0..20).map { mix(from, Color.White, it / 20f) }.first { (contrast(it, mid) >= 4.5 && contrast(it, glow) >= 3.0 && (d == StripDesign.STANDARD || contrast(it, shine) >= 3.0)) || it == Color.White }
            } ?: WHITE
            val ink = read(s.text); val icon = read(s.ink)
            // what is off: the design's own grey, or the driver's color fainter. Where there are only words, that is theirs
            val own = if (d == StripDesign.INDEX) s.text else s.ink
            return ClimateColours(end, mid, lit, if (contrast(Color.Black, lit) >= contrast(WHITE, lit)) Color.Black else WHITE, mix(mid, Color.Black, .7f), ink,
                quiet = if (d == StripDesign.STANDARD) null else (if (own == null) solid(d.quiet!!) else mix(read(own), mid, .35f)).let { c -> (0..20).map { mix(c, Color.White, it / 20f) }.first { contrast(it, mid) >= 4.5 || it == Color.White } },
                light = light, icon = icon)
        }

        private fun mix(a: Color, b: Color, t: Float) = MyPalette.mix(a, b, t)
        private fun solid(rgb: Int) = Color(0xFF000000 or rgb.toLong())
        /** How much of [light] is left where the icons are. */
        const val LIGHT_ALPHA = .75f
        private const val LIT_APART = 2.2
        private const val WHITE_ON_GLOW = 4.0

        /** White on the bar: at least this contrast, before its faint sheen. */
        const val MIN_WHITE = 5.5

        /** The strip's glow of [onFill] behind a lit icon (0..255): faint enough for the white icon and words on it. */
        const val GLOW_ALPHA = 65
    }
}
