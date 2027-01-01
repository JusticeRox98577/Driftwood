package org.oceanlive.nova.ui

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.DeviceFontFamilyName
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.oceanlive.nova.R

/**
 * Nova's looks. "Ocean" is the oceanlive.org look: deep navy with a blueprint grid, a glowing cyan light bar,
 * frosted rounded glass, Space Grotesk headings and Inter text (the same font files as the website, res/font).
 * The others are whole looks of their own (background, cards, corners, light bar, dock, heading font and
 * colours), chosen in Settings, Theme. All dark: it's a car screen, and legibility at a glance comes first
 * (ThemeTest checks the contrast of every look).
 */

/** The colours of a look. The names follow [NovaColors]: [accent] is what the app calls Cyan. */
data class NovaPalette(
    val deep: Color,
    val navy: Color,
    val panel: Color,
    val glass: Color,
    val glassDark: Color,
    val edge: Color,
    val accent: Color,
    val accentSoft: Color,
    val onAccent: Color,
    val ink: Color,
    val muted: Color,
    val dim: Color,
    val good: Color,
    val warn: Color,
    val bad: Color,
    /** The brighter top of a card's hairline edge. */
    val edgeHi: Color = ink.copy(alpha = .2f),
    /** The dock's fill (glass looks) and the toast's. */
    val dock: Color = navy.copy(alpha = .7f),
    val toast: Color = deep.copy(alpha = .92f),
    /** The background's two pools of light and its lines (grid, contours, texture). */
    val glowA: Color = accent.copy(alpha = .3f),
    val glowB: Color = accent.copy(alpha = .2f),
    val line: Color = ink,
    /** The drawn map placeholder on Home (no live map yet). */
    val mapTop: Color = navy,
    val mapBottom: Color = deep,
    val coastA: Color = panel,
    val coastB: Color = navy,
    /** The live map's tint (LiveMap): what the map's dark lines and labels light up toward. */
    val mapTint: Color = androidx.compose.ui.graphics.lerp(panel, ink, .4f),
    /** The Apps grid's tile colours, cycled (pairs: dark, light): the look's own colours, darkened toward Deep. */
    val tiles: List<Pair<Color, Color>> = listOf(accent, good, warn, bad, muted, line)
        .map { androidx.compose.ui.graphics.lerp(it, deep, .62f) to it },
    /** Filled buttons (Material's primary): the accent, except where the brand has its own (Driftwood: Deep sea). */
    val primary: Color = accent,
    val onPrimary: Color = onAccent,
) {
    /** A light ground (Driftwood by day): dark text on light cards, the map tiles in their own colours. */
    val light: Boolean get() = deep.luminance() > .5f
}

/** How the background of every screen is drawn (Backdrop). */
enum class BackgroundStyle {
    BLUEPRINT, MIDNIGHT, AURORA, EMBER, TOPO, DOTS,
    /** Driftwood: the plain sand-and-shell ground with a calm swell along the bottom (the beach scene is on Home's card). */
    SHORE,
    /** Stock: the ground's own colour and nothing else (black at night, white by day). */
    PLAIN,
    /** A theme of the driver's own (ui/MyLook.kt): their picture ([Wallpaper]) under a veil of the ground's colour. */
    PICTURE,
    // the fun looks
    NEON_GRID, SCANLINES, PIXEL_STARS, STARFIELD, BLOSSOM, CARBON, DEEP_SEA,
    /** Galaxy (ui/Galaxy.kt): a nebula and a ringed planet drawn once, a few drifting star layers over it. */
    GALAXY,
}

/** How cards are drawn: frosted glass (a translucent gradient), solid (opaque panel) or outlined (a line, no fill). */
enum class SurfaceStyle { FROSTED, SOLID, OUTLINED }

/** Cards: [glow] is an accent halo around them (0 = none). */
data class Surfaces(val style: SurfaceStyle, val border: Dp = 1.dp, val glow: Float = 0f)

/** The accent light under the Home clock and on the driver display. */
enum class LightBarStyle { BAR, UNDERLINE, NONE, NEON, DASHED, PIXEL, CHECKER, WAVE,
    /** Galaxy: a glowing energy stroke (a white-hot core in the accent's glow) with its two sister colours either side. */
    BLADE,
}

/** Corners: rounded, or stepped like 8-bit pixels (Arcade). */
enum class CornerStyle { ROUND, PIXEL }

/** The picker's two rows. */
enum class LookGroup { CLASSIC, FUN }

/** The dock: a glass pill, a solid bar with square-ish keys, or a dark pill floating on an accent halo. */
enum class DockStyle { GLASS_PILL, SOLID_BAR, FLOATING }

/**
 * A look's text sizes for running text and labels (headings and big figures keep their own sizes). Every screen takes
 * its sizes from here ([NovaType]) instead of writing them, so a look can make all of them readable at once.
 * Driftwood is the car's scale (docs/brand-driftwood.md, Readability): what the driver reads at 18 sp or more,
 * supporting text at 16, labels at 14, nothing under 13. The other looks keep the sizes they were drawn with.
 */
data class TypeScale(
    /** An emphasised line: a row's or card's title in running text. */
    val lead: TextUnit,
    /** Running text: what the driver reads (descriptions, settings rows, messages, values). */
    val body: TextUnit,
    /** Supporting text under body text: subtitles, hints, explanations in a quieter colour. */
    val secondary: TextUnit,
    /** Labels: chips, small buttons, units, captions under icons. */
    val label: TextUnit,
    /** The smallest text: fine print such as axis ticks and tiny tags. */
    val caption: TextUnit,
) {
    /** The scale with nothing smaller than the one below it (lead >= body >= secondary >= label >= caption). */
    val ordered: Boolean get() = lead.value >= body.value && body.value >= secondary.value && secondary.value >= label.value && label.value >= caption.value

    companion object {
        /** The sizes the classic and fun looks were drawn with. */
        val Classic = TypeScale(lead = 17.sp, body = 16.sp, secondary = 15.sp, label = 14.sp, caption = 13.sp)
        /** Driftwood on the car: body 18 sp, supporting 16, labels 14, nothing under 13. */
        val Car = TypeScale(lead = 20.sp, body = 18.sp, secondary = 16.sp, label = 14.sp, caption = 13.sp)
        /** Stock: larger than the other looks ([StockType]), nothing under 18 sp. */
        val Stock = TypeScale(lead = 22.5.sp, body = 22.5.sp, secondary = 18.sp, label = 18.sp, caption = 18.sp)
        /** A step over [Car], for a theme of the driver's own (ui/MyLook.kt). */
        val Larger = TypeScale(lead = 22.sp, body = 20.sp, secondary = 18.sp, label = 16.sp, caption = 15.sp)
    }
}

/** The current look's text sizes ([TypeScale]), read like [NovaColors] so a change of look resizes everything at once. */
object NovaType {
    private val t get() = Themes.current.type
    val Lead: TextUnit get() = t.lead
    val Body: TextUnit get() = t.body
    val Secondary: TextUnit get() = t.secondary
    val Label: TextUnit get() = t.label
    val Caption: TextUnit get() = t.caption
}

/** How the climate bar is filled: brighter in the middle, one colour, or black with only its lit places coloured. */
enum class StripFill { FADE, SOLID, BLACK }

/**
 * The climate bar under the screen in a theme of the driver's own (icc/ClimateColours.kt makes it readable). A colour that is
 * null follows the look, or the [design] if that has one. [corners]: 0 square, 1 round as ever; [rim]: a line of light round it in the
 * highlight's colour. [ink] is the icons' and [text] the words'; [font] null: the design's, or Android's own; [size]: 1 as ever.
 */
data class StripStyle(val bar: Color? = null, val lit: Color? = null, val ink: Color? = null, val fill: StripFill = StripFill.FADE, val corners: Float = 1f, val rim: Boolean = false,
    val design: org.oceanlive.nova.icc.StripDesign = org.oceanlive.nova.icc.StripDesign.STANDARD,
    val text: Color? = null, val font: MyFont? = null, val size: Float = 1f) {
    /** Whether icc/StripDesigns.kt draws it: the usual bar has one colour, Android's font and one size. */
    val drawn: Boolean get() = design != org.oceanlive.nova.icc.StripDesign.STANDARD || font != null || size != 1f || text != ink
}

/** A whole look: what Settings, Theme switches between. */
data class NovaLook(
    /** What it is saved as: never changed, or a car would lose its look. Shown is [title]. */
    val name: String,
    val palette: NovaPalette,
    val background: BackgroundStyle,
    val surfaces: Surfaces,
    /** Corner radii are written for Ocean (cards 30 dp); each look scales them (Graphite: nearly square). */
    val cornerScale: Float,
    /** Pills, chips and the dock: round ends, or this look's rounded rectangle when false. */
    val roundPills: Boolean,
    val lightBar: LightBarStyle,
    val dock: DockStyle,
    val heading: FontFamily,
    val corners: CornerStyle = CornerStyle.ROUND,
    /** A block cursor after section titles (Terminal); it blinks only with Motion effects on. */
    val titleCursor: Boolean = false,
    /** The accent follows the time of day (Night Sky): see [at]. */
    val timeOfDay: Boolean = false,
    /** The name drivers see. */
    val title: String = name,
    /** One line under the miniature in Settings, Theme. */
    val description: String = "",
    val group: LookGroup = LookGroup.CLASSIC,
    /** Running text and labels. */
    val body: FontFamily = Inter,
    /**
     * The colours after dark, for a look that follows day and night (Driftwood): the same sun-based Auto / Day / Night
     * as the Navigate map (nav/map/MapTheme.kt, Settings, Map). Null: one palette at every hour. Stock has one too.
     */
    val nightPalette: NovaPalette? = null,
    /** Home's greeting card shows the beach scene ([BeachScene]); body text is a size up for the car (18 sp). */
    val scenery: Boolean = false,
    /** Running text and label sizes ([NovaType]). */
    val type: TypeScale = TypeScale.Classic,
    /**
     * Decorative glow colours beyond the accent (Galaxy's blue, green and red energy strokes): the light bar, the tab
     * change streak and the May 4 card. Never used for text or status. Empty: just the accent.
     */
    val accents: List<Color> = emptyList(),
    /** The ICC's climate strip gets a thin glowing rim in this colour over the look's own (icc/ClimateColours.kt); null: no rim. */
    val stripAccent: Color? = null,
    /**
     * The car's own launcher (NovaLooks.Stock): its frame, menu, climate page, settings page and controls (ui/Stock*.kt)
     * stand in for Driftwood's own, and nothing of them runs while another look is chosen.
     */
    val stock: Boolean = false,
    /** A theme of the driver's own: its id ([MyLook.id]). */
    val mine: String? = null,
    /** Stock in the driver's own accent and background (ui/MyColors.kt); null: in the car's greys. */
    val stockColours: StockColours? = null,
    /** BackgroundStyle.PICTURE: the picture's file, and how much of the ground lies over it (0..1). */
    val picture: String? = null,
    val dim: Float = 0f,
    val strip: StripStyle? = null,
    /** How the menu bar is drawn in a theme of the driver's own (ui/Rail.kt); null: as in every other look. */
    val ownDock: DockStyle? = null,
) {
    fun corner(dp: Dp): Dp = dp * cornerScale

    /**
     * Small controls (round buttons, switches, progress and EQ bars, halos) in the look's own corners instead of
     * circles: the fun looks with square pills (Terminal, Arcade, Carbon). The classic looks keep their circles.
     */
    val squareControls: Boolean get() = group == LookGroup.FUN && !roundPills

    /** A corner written for Ocean, in this look's corners (rounded or pixel steps). */
    fun shape(dp: Dp): Shape = if (corners == CornerStyle.PIXEL) PixelShape(corner(dp)) else RoundedCornerShape(corner(dp))

    /**
     * A lit control's fill strength and label colour (Home's drive-mode thumb: a .3 halo, then this fill of [color]),
     * so the label reads at 4.5:1. The classic looks keep their .55 fill and Ink label. The fun looks step the fill
     * down (to .3) while Ink still reads; for a colour too bright for that, the label turns Deep on a stronger fill.
     */
    fun thumb(color: Color): Pair<Float, Color> {
        val p = palette
        if (group != LookGroup.FUN && !p.light) return .55f to p.ink
        val under = color.copy(alpha = .3f).over(p.glass.over(p.deep))
        for (k in 11 downTo 6) if (contrast(p.ink, color.copy(alpha = k / 20f).over(under)) >= 4.5) return k / 20f to p.ink
        for (k in 11..18) if (contrast(p.deep, color.copy(alpha = k / 20f).over(under)) >= 4.5) return k / 20f to p.deep
        return .9f to p.deep
    }

    /** This look at [hour] (0..24, local time): only Night Sky changes, its accent following the sky. */
    fun at(hour: Float): NovaLook = if (timeOfDay) copy(palette = NovaLooks.starfieldPalette(hour)) else this

    /** This look by day or at [night]: only a look with a [nightPalette] (Driftwood) changes. */
    fun after(night: Boolean): NovaLook = if (night && nightPalette != null) copy(palette = nightPalette) else this
}

/**
 * Stair-stepped "pixel" corners (Arcade): each corner is cut in [steps] square steps instead of a curve, like a
 * rounded rectangle drawn on an 8-bit screen.
 */
class PixelShape(val corner: Dp, val steps: Int = 3) : Shape {
    override fun createOutline(size: androidx.compose.ui.geometry.Size, layoutDirection: androidx.compose.ui.unit.LayoutDirection,
                               density: androidx.compose.ui.unit.Density): androidx.compose.ui.graphics.Outline {
        val r = with(density) { corner.toPx() }.coerceAtMost(minOf(size.width, size.height) / 2)
        if (r < 1f) return androidx.compose.ui.graphics.Outline.Rectangle(size.toRect())
        return androidx.compose.ui.graphics.Outline.Generic(path(0f, 0f, size.width, size.height, r))
    }

    /**
     * The stepped outline of the box ([l], [t]) to ([r_], [b]) with corner [r] px: also used inset by half a line to
     * draw the border as a plain stroked path (Modifier.border would rasterise a generic outline into a bitmap).
     */
    fun path(l: Float, t: Float, r_: Float, b: Float, r: Float): androidx.compose.ui.graphics.Path {
        val p = androidx.compose.ui.graphics.Path()
        if (r < 1f) { p.addRect(androidx.compose.ui.geometry.Rect(l, t, r_, b)); return p }
        val s = r / steps
        // clockwise from the top edge, stepping down round each corner
        p.moveTo(l + r, t); p.lineTo(r_ - r, t)
        for (i in 0 until steps) { p.lineTo(r_ - r + (i + 1) * s, t + i * s); p.lineTo(r_ - r + (i + 1) * s, t + (i + 1) * s) }
        p.lineTo(r_, b - r)
        for (i in 0 until steps) { p.lineTo(r_ - i * s, b - r + (i + 1) * s); p.lineTo(r_ - (i + 1) * s, b - r + (i + 1) * s) }
        p.lineTo(l + r, b)
        for (i in 0 until steps) { p.lineTo(l + r - (i + 1) * s, b - i * s); p.lineTo(l + r - (i + 1) * s, b - (i + 1) * s) }
        p.lineTo(l, t + r)
        for (i in 0 until steps) { p.lineTo(l + i * s, t + r - (i + 1) * s); p.lineTo(l + (i + 1) * s, t + r - (i + 1) * s) }
        p.close()
        return p
    }
    override fun equals(other: Any?) = other is PixelShape && other.corner == corner && other.steps == steps
    override fun hashCode() = corner.hashCode() * 31 + steps
}

/** [this] (translucent) laid over the opaque [bg]: the colour the eye sees. */
fun Color.over(bg: Color): Color = Color(
    red * alpha + bg.red * (1 - alpha), green * alpha + bg.green * (1 - alpha), blue * alpha + bg.blue * (1 - alpha), 1f)

/** WCAG contrast ratio between two opaque colours (1..21). */
fun contrast(a: Color, b: Color): Double {
    fun lin(c: Float): Double = if (c <= .04045f) c / 12.92 else Math.pow((c + .055) / 1.055, 2.4)
    fun lum(c: Color) = .2126 * lin(c.red) + .7152 * lin(c.green) + .0722 * lin(c.blue)
    val x = lum(a); val y = lum(b)
    return (maxOf(x, y) + .05) / (minOf(x, y) + .05)
}

private fun androidx.compose.ui.geometry.Size.toRect() = androidx.compose.ui.geometry.Rect(0f, 0f, width, height)

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private fun variable(id: Int, w: Int, as_: Int = w) =
    Font(id, FontWeight(as_), variationSettings = FontVariation.Settings(FontVariation.weight(w)))

/** Space Grotesk: headings, numbers and labels on Ocean, Aurora and Midnight. */
val SpaceGrotesk = FontFamily(
    variable(R.font.space_grotesk, 300), variable(R.font.space_grotesk, 400),
    variable(R.font.space_grotesk, 500), variable(R.font.space_grotesk, 600),
)

/** Space Grotesk a step lighter at every weight (Ember's headings). */
val SpaceGroteskLight = FontFamily(
    variable(R.font.space_grotesk, 300, 300), variable(R.font.space_grotesk, 300, 400),
    variable(R.font.space_grotesk, 400, 500), variable(R.font.space_grotesk, 500, 600),
)

/** Inter: running text on every look but Driftwood (and Graphite's and Forest's headings). */
val Inter = FontFamily(
    variable(R.font.inter, 400), variable(R.font.inter, 500), variable(R.font.inter, 600),
)

/** Inter a step thinner at every weight (Night Sky's headings). */
val InterThin = FontFamily(
    variable(R.font.inter, 200, 300), variable(R.font.inter, 250, 400),
    variable(R.font.inter, 300, 500), variable(R.font.inter, 350, 600),
)

/** Running text and labels: the font chosen for every look (ui/AppFonts.kt), else the current look's own ([ownBody]). */
val Body: FontFamily get() = AppFonts.body(Themes.current)

/** Nunito Sans on Driftwood, Inter on the others; on Stock the car's own font when it is there. */
internal val NovaLook.ownBody: FontFamily get() = if (stock) StockArt.body ?: body else body
/** The look's heading font; on Stock the car's own when it is there. */
internal val NovaLook.ownHeading: FontFamily get() = if (stock) StockArt.heading ?: heading else heading
/** The current look's own fonts whatever is chosen: the driver display keeps them. */
internal val LookBody: FontFamily get() = Themes.current.ownBody
internal val LookDisplay: FontFamily @Composable get() = LocalNovaLook.current.ownHeading

/**
 * Sora (Driftwood's headings, OFL, res/font): bundled as two static weights, 600 and 700. The brand's headings are
 * 700, so the app's Medium and SemiBold headings come out bold; its Light and Normal (the clock) take the 600.
 */
val Sora = FontFamily(
    Font(R.font.sora_semibold, FontWeight.Light), Font(R.font.sora_semibold, FontWeight.Normal),
    Font(R.font.sora_bold, FontWeight.Medium), Font(R.font.sora_bold, FontWeight.SemiBold), Font(R.font.sora_bold, FontWeight.Bold),
)

/** Nunito Sans (Driftwood's text and labels, OFL, res/font): static 400, 600 and 700; Medium reads as 600. */
val NunitoSans = FontFamily(
    Font(R.font.nunito_sans_regular, FontWeight.Light), Font(R.font.nunito_sans_regular, FontWeight.Normal),
    Font(R.font.nunito_sans_semibold, FontWeight.Medium), Font(R.font.nunito_sans_semibold, FontWeight.SemiBold),
    Font(R.font.nunito_sans_bold, FontWeight.Bold),
)

/** One of the system's own font families (all on Android 8.1 and in the screenshot tests), at the app's weights. */
private fun system(name: String, style: FontStyle = FontStyle.Normal, vararg weights: FontWeight = arrayOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold)) =
    FontFamily(weights.map { Font(DeviceFontFamilyName(name), it, style) })

/** Synthwave: heavy, like an 80s title (Roboto Black at every weight). */
val SansBlack = system("sans-serif", FontStyle.Normal, FontWeight.Black)
/** Arcade: blocky small capitals. */
val SmallCaps = system("sans-serif-smallcaps")
/** Carbon: condensed and bold at every weight, like a race number. */
val CondensedBold = system("sans-serif-condensed", FontStyle.Normal, FontWeight.Bold)
/** Deep Sea: narrow and airy (Roboto Condensed at the app's own weights; Carbon's is bold throughout). */
val Condensed = system("sans-serif-condensed")

/** Headings, numbers and labels: the font chosen for every look (ui/AppFonts.kt), else the current look's own ([ownHeading]). */
val Display: FontFamily @Composable get() = AppFonts.heading(LocalNovaLook.current)

object NovaLooks {
    /**
     * The sky's accent through the day, in CIELAB lightness, chroma and hue (degrees), interpolated in LCh so it
     * keeps its colour between the key hours: night violet (0 h), dawn warm peach (6 h), noon cyan (12 h), dusk
     * magenta (18 h). The hue path goes round the cool side (pink, violet, blue), never through amber, red or green,
     * which are Warn, Bad and Good.
     */
    private val SKY = floatArrayOf(
        0f, 72f, 50f, 300f,
        6f, 81f, 40f, 387f,
        12f, 78f, 42f, 215f,
        18f, 72f, 60f, 330f,
        24f, 72f, 50f, 300f,
    )

    /** Stock's app tiles, greys and periwinkles by day and night. (Before the looks: they are built in this order.) */
    private val STOCK_TILES = listOf(0xFF434546 to 0xFFFFFFFF, 0xFF5A5D8A to 0xFFBEC3E2, 0xFF2F3033 to 0xFF999B9E, 0xFF464769 to 0xFFA4ABD6, 0xFF535658 to 0xFFD6D7DC)
        .map { (a, b) -> Color(a) to Color(b) }

    /**
     * Driftwood (docs/brand-driftwood.md), the default: sunny beach by day, the deep sea at night. By day a Shell ground,
     * white cards, Ink text and a Lagoon accent deepened so it reads as text (Deep sea fills the buttons); at night the
     * brand's night palette, Sea foam and Sunshine unchanged. Sora headings, Nunito Sans text a size up, rounded cards,
     * pill buttons and a wave for a light bar; Home's greeting card is the beach scene. Day or night follows the sun
     * like the Navigate map (Settings, Map: Auto, Day or Night). Muted and Dim are a step darker (by day) or lighter (at
     * night) than the spec's secondary inks, so every small label reads at 4.5:1 on every card (ThemeTest).
     */
    val Driftwood = NovaLook(
        "Driftwood",
        NovaPalette(
            deep = Color(0xFFFBF4E6),         // Shell
            navy = Color(0xFFFFFFFF), panel = Color(0xFFEEF5F3),
            glass = Color(0xFFFFFFFF),        // white cards on Shell
            glassDark = Color(0xEBFBF4E6),    // a 92 % Shell panel: text over the map, pictures and the beach
            edge = Color(0x240E2A36), edgeHi = Color(0x380E2A36),
            accent = Color(0xFF1D6F86),       // Lagoon, deepened to 5:1 on Shell
            accentSoft = Color(0x1F2C8FA6), onAccent = Color(0xFFFFFFFF),
            ink = Color(0xFF0E2A36), muted = Color(0xFF2E4A55), dim = Color(0xFF4B6B77),
            good = Color(0xFF1E7343), warn = Color(0xFF8A5300), bad = Color(0xFFB3261E),
            dock = Color(0xFFFFFFFF), toast = Color(0xF2FFFFFF),
            glowA = Color(0x00000000), glowB = Color(0x00000000), line = Color(0xFF2C8FA6),
            mapTop = Color(0xFFD8EEF2), mapBottom = Color(0xFFE9F4EC), coastA = Color(0xFF9FD8E6), coastB = Color(0xFFBFE6EE),
            mapTint = Color(0xFF2C8FA6),
            tiles = listOf(
                0xFF0B4F6C to 0xFF2C8FA6, 0xFF2C8FA6 to 0xFF7FD6CB, 0xFFC98A1C to 0xFFFFC861, 0xFFD9573A to 0xFFFF7A59,
                0xFF145068 to 0xFF5CB8C9, 0xFF0B4F6C to 0xFF7FD6CB, 0xFFB8935A to 0xFFF3DCB0, 0xFF1D6F86 to 0xFF5CB8C9,
            ).map { (a, b) -> Color(a) to Color(b) },
            primary = Color(0xFF0B4F6C), onPrimary = Color(0xFFFBF4E6),   // Deep sea buttons
        ),
        BackgroundStyle.SHORE, Surfaces(SurfaceStyle.SOLID), cornerScale = .8f, roundPills = true,
        lightBar = LightBarStyle.WAVE, dock = DockStyle.GLASS_PILL, heading = Sora,
        description = "Sunny beach by day, the deep sea at night",
        body = NunitoSans, scenery = true, type = TypeScale.Car,
        nightPalette = NovaPalette(
            deep = Color(0xFF062A3A), navy = Color(0xFF0D3B4F), panel = Color(0xFF0F4257),
            glass = Color(0xFF0D3B4F),        // the night cards
            glassDark = Color(0xEB062A3A), edge = Color(0x2EEAF6F5), edgeHi = Color(0x47EAF6F5),
            accent = Color(0xFF7CD5CA),       // Sea foam
            accentSoft = Color(0x1A7FD6CB), onAccent = Color(0xFF062A3A),
            ink = Color(0xFFEAF6F5), muted = Color(0xFFCDE6E8), dim = Color(0xFF95BAC0),
            good = Color(0xFFB8E986), warn = Color(0xFFFFC861), bad = Color(0xFFFFA48C),
            dock = Color(0xFF0D3B4F), toast = Color(0xF20D3B4F),
            glowA = Color(0x00000000), glowB = Color(0x00000000), line = Color(0xFF7FD6CB),
            mapTop = Color(0xFF0D3B4F), mapBottom = Color(0xFF062A3A), coastA = Color(0xFF145068), coastB = Color(0xFF0F4257),
            mapTint = Color(0xFF5CB8C9),
            tiles = listOf(
                0xFF0B4F6C to 0xFF2C8FA6, 0xFF145068 to 0xFF7FD6CB, 0xFF7A5A14 to 0xFFFFC861, 0xFF7A2E1F to 0xFFFF7A59,
                0xFF145068 to 0xFF5CB8C9, 0xFF0B4F6C to 0xFF7FD6CB, 0xFF6A5638 to 0xFFF3DCB0, 0xFF0D3B4F to 0xFF5CB8C9,
            ).map { (a, b) -> Color(a) to Color(b) },
            primary = Color(0xFF7CD5CA), onPrimary = Color(0xFF062A3A),
        ),
    )

    /**
     * Stock: the launcher the car came with, in its layout (ui/StockFrame.kt), its menu and its colours
     * (ui/StockLook.kt [Stock]); black at night, light by day like its own light theme,
     * by the same sun as Driftwood. The large shapes, every pill and bubble among them, have [Stock.colours]. Where one of
     * those is too faint for small words, a lighter shade of it stands in here (by day a darker one), and Material's own small
     * buttons are a touch darker than the pills, so that white words on them read.
     * Sora and Inter stand in for its font when that can't be read from the car (ui/StockArt.kt).
     */
    val Stock = NovaLook(
        "Stock",
        NovaPalette(
            deep = Color(0xFFFFFFFF), navy = Color(0xFFEAEAEE), panel = Color(0xFFD6D7DC),
            glass = Color(0xFFD6D7DC), glassDark = Color(0xE6FFFFFF),
            edge = Color(0xFFB5B6BD), edgeHi = Color(0xFF999B9E),
            accent = Color(0xFF464769), accentSoft = Color(0x1A8187BF), onAccent = Color(0xFFFFFFFF),
            ink = Color(0xFF000000), muted = Color(0xFF2F3033), dim = Color(0xFF505356),
            good = Color(0xFF09592E), warn = Color(0xFF694811), bad = Color(0xFF912E25),
            dock = Color(0xFFFFFFFF), toast = Color(0xF2D6D7DC),
            glowA = Color(0x00000000), glowB = Color(0x00000000), line = Color(0xFF808285),
            mapTop = Color(0xFFEAEAEE), mapBottom = Color(0xFFD6D7DC), coastA = Color(0xFFB5B6BD), coastB = Color(0xFFD6D7DC),
            mapTint = Color(0xFF808285),
            tiles = STOCK_TILES,
            primary = Color(0xFF6F72A4), onPrimary = Color(0xFFFFFFFF),
        ),
        // solid cards without a line round them; its 20 dp corners (30 written for Ocean)
        BackgroundStyle.PLAIN, Surfaces(SurfaceStyle.SOLID, border = 0.dp), cornerScale = .67f, roundPills = true,
        lightBar = LightBarStyle.NONE, dock = DockStyle.SOLID_BAR, heading = Sora,
        title = "OV Oops", description = "Laid out like the screen you know from the car",
        body = Inter, type = TypeScale.Stock, stock = true,
        nightPalette = NovaPalette(
            deep = Color(0xFF000000), navy = Color(0xFF232426), panel = Color(0xFF2F3033),
            glass = Color(0xFF2F3033), glassDark = Color(0xE6000000),
            edge = Color(0xFF434546), edgeHi = Color(0xFF535658),
            accent = Color(0xFFA4ABD6), accentSoft = Color(0x297174A7), onAccent = Color(0xFF000000),
            ink = Color(0xFFFFFFFF), muted = Color(0xFFD6D7DC), dim = Color(0xFFABAFB3),
            good = Color(0xFF61E29D), warn = Color(0xFFF7B84F), bad = Color(0xFFF69B93),
            dock = Color(0xFF000000), toast = Color(0xF2434546),
            glowA = Color(0x00000000), glowB = Color(0x00000000), line = Color(0xFF808285),
            mapTop = Color(0xFF161816), mapBottom = Color(0xFF0F0F0F), coastA = Color(0xFF232426), coastB = Color(0xFF1B1C1E),
            mapTint = Color(0xFF808285),
            tiles = STOCK_TILES,
            primary = Color(0xFF6F72A4), onPrimary = Color(0xFFFFFFFF),
        ),
    )

    val Ocean = NovaLook(
        "Ocean",
        NovaPalette(
            deep = Color(0xFF050F22), navy = Color(0xFF0B2545), panel = Color(0xFF0F2D52),
            glass = Color(0x940E284A),        // rgba(14, 40, 74, .58)
            glassDark = Color(0xC7050F22),    // overlays on pictures
            edge = Color(0x1FEAF4FF),         // hairline borders
            accent = Color(0xFF5CE1E6), accentSoft = Color(0x295CE1E6), onAccent = Color(0xFF04223A),
            ink = Color(0xFFEAF4FF), muted = Color(0xFFB6CEE8), dim = Color(0xFF8AA6C4),
            good = Color(0xFF86E28E), warn = Color(0xFFF6C977), bad = Color(0xFFFF988A),
            edgeHi = Color(0x33EAF4FF), dock = Color(0xB30A1E3A), toast = Color(0xEB050F22),
            glowA = Color(0x661D6FA8), glowB = Color(0x552A5FB0), line = Color(0xFFADD8FF),
            mapTop = Color(0xFF0B2342), mapBottom = Color(0xFF071A33), coastA = Color(0xFF0E3A66), coastB = Color(0xFF0A2C52),
            mapTint = Color(0xFF5A76AF),   // the map's navy, as before themes
            tiles = listOf(
                0xFF1D6FA8 to 0xFF5CE1E6, 0xFF2A3F8F to 0xFF6E8BFF, 0xFF127A4A to 0xFF7EE0B5, 0xFF5B2A8F to 0xFFB48CFF,
                0xFF8A5A12 to 0xFFF6C977, 0xFF8F2A4E to 0xFFFF8A7A, 0xFF0E6E8A to 0xFF5CE1E6, 0xFF3A4A60 to 0xFF8FA3BC,
            ).map { (a, b) -> Color(a) to Color(b) },   // the oceanlive.org app tiles
        ),
        BackgroundStyle.BLUEPRINT, Surfaces(SurfaceStyle.FROSTED), cornerScale = 1f, roundPills = true,
        lightBar = LightBarStyle.BAR, dock = DockStyle.GLASS_PILL, heading = SpaceGrotesk,
        description = "Deep navy, blueprint grid, frosted glass",
    )

    /** True black for night driving: the calmest look, nothing moves. */
    val Midnight = NovaLook(
        "Midnight",
        NovaPalette(
            deep = Color(0xFF000000), navy = Color(0xFF0A0B0D), panel = Color(0xFF131518),
            glass = Color(0xCC0A0B0D), glassDark = Color(0xD9000000), edge = Color(0x29F2F6F8),
            accent = Color(0xFF5CE1E6), accentSoft = Color(0x245CE1E6), onAccent = Color(0xFF002428),
            ink = Color(0xFFF2F6F8), muted = Color(0xFFA9B5BE), dim = Color(0xFF7E8993),
            good = Color(0xFF86E28E), warn = Color(0xFFF6C977), bad = Color(0xFFFF8A7A),
            edgeHi = Color(0x3DF2F6F8), dock = Color(0xF2000000),
            glowA = Color(0x335CE1E6), glowB = Color(0x00000000),
            mapTop = Color(0xFF0C0E11), mapBottom = Color(0xFF050607), coastA = Color(0xFF161A1E), coastB = Color(0xFF101316),
        ),
        BackgroundStyle.MIDNIGHT, Surfaces(SurfaceStyle.OUTLINED, border = 1.5.dp), cornerScale = .6f, roundPills = true,
        lightBar = LightBarStyle.UNDERLINE, dock = DockStyle.FLOATING, heading = SpaceGrotesk,
        description = "True black, the calmest for night driving",
    )

    /** Deep violet with slow teal and violet ribbons of light. */
    val Aurora = NovaLook(
        "Aurora",
        NovaPalette(
            deep = Color(0xFF0E0820), navy = Color(0xFF1A1036), panel = Color(0xFF241748),
            glass = Color(0x94201442), glassDark = Color(0xC70E0820), edge = Color(0x24F3EEFF),
            accent = Color(0xFF5EEAD4), accentSoft = Color(0x295EEAD4), onAccent = Color(0xFF062A24),
            ink = Color(0xFFF3EEFF), muted = Color(0xFFC4B8E6), dim = Color(0xFFA193C7),
            good = Color(0xFFA0EA7A), warn = Color(0xFFF6C977), bad = Color(0xFFFF8FA0),
            dock = Color(0xB3160D2E),
            glowA = Color(0x335EEAD4), glowB = Color(0x389B6BFF), line = Color(0xFFC9B8FF),
            mapTop = Color(0xFF1A1038), mapBottom = Color(0xFF110A26), coastA = Color(0xFF2A1B57), coastB = Color(0xFF201444),
        ),
        BackgroundStyle.AURORA, Surfaces(SurfaceStyle.FROSTED, glow = .16f), cornerScale = 1.1f, roundPills = true,
        lightBar = LightBarStyle.BAR, dock = DockStyle.GLASS_PILL, heading = SpaceGrotesk,
        description = "Violet night with slow ribbons of light",
    )

    /** Warm charcoal with a copper-orange accent, a low glow and a fine diagonal weave. (Not amber: amber is Warn.) */
    val Ember = NovaLook(
        "Ember",
        NovaPalette(
            deep = Color(0xFF151210), navy = Color(0xFF1F1B18), panel = Color(0xFF2A2420),
            glass = Color(0xE6211C19), glassDark = Color(0xD9151210), edge = Color(0x24FBF3EC),
            accent = Color(0xFFFF9A52), accentSoft = Color(0x29FF9A52), onAccent = Color(0xFF2B1300),
            ink = Color(0xFFFBF3EC), muted = Color(0xFFD4C2B2), dim = Color(0xFFA59281),
            good = Color(0xFF8EDBA0), warn = Color(0xFFF5E05C), bad = Color(0xFFFF7F9A),
            dock = Color(0xF21B1715),
            glowA = Color(0x40FF8A3D), glowB = Color(0x26FF9A52), line = Color(0xFFFFE2C4),
            mapTop = Color(0xFF221D1A), mapBottom = Color(0xFF181412), coastA = Color(0xFF33291F), coastB = Color(0xFF2A221B),
        ),
        BackgroundStyle.EMBER, Surfaces(SurfaceStyle.SOLID, glow = .08f), cornerScale = .8f, roundPills = true,
        lightBar = LightBarStyle.UNDERLINE, dock = DockStyle.FLOATING, heading = SpaceGroteskLight,
        description = "Warm charcoal with a copper glow",
    )

    /** Deep green with a mint accent and faint contour lines, like a topographic map. */
    val Forest = NovaLook(
        "Forest",
        NovaPalette(
            deep = Color(0xFF07140F), navy = Color(0xFF0D2119), panel = Color(0xFF142D23),
            glass = Color(0xE60F251C), glassDark = Color(0xD907140F), edge = Color(0x29ECFFF6),
            accent = Color(0xFF7FF0C2), accentSoft = Color(0x297FF0C2), onAccent = Color(0xFF04281B),
            ink = Color(0xFFECFFF6), muted = Color(0xFFAACDBE), dim = Color(0xFF7EA293),
            good = Color(0xFFADEA6A), warn = Color(0xFFF6C977), bad = Color(0xFFFF9586),
            dock = Color(0xF20D2119),
            glowA = Color(0x337FF0C2), glowB = Color(0x00000000), line = Color(0xFFB8F5DA),
            mapTop = Color(0xFF10271E), mapBottom = Color(0xFF0A1A14), coastA = Color(0xFF173A2C), coastB = Color(0xFF122F24),
        ),
        BackgroundStyle.TOPO, Surfaces(SurfaceStyle.SOLID, border = 1.5.dp), cornerScale = .47f, roundPills = true,
        lightBar = LightBarStyle.UNDERLINE, dock = DockStyle.SOLID_BAR, heading = Inter,
        description = "Deep green with topographic contours",
    )

    /** Neutral greys, a cool blue accent (white would be the same as the text), flat matte cards with sharp corners and a fine dot grid. */
    val Graphite = NovaLook(
        "Graphite",
        NovaPalette(
            deep = Color(0xFF111213), navy = Color(0xFF1A1B1D), panel = Color(0xFF242528),
            glass = Color(0xF21A1B1D), glassDark = Color(0xD9111213), edge = Color(0x24FFFFFF),
            accent = Color(0xFF8AB4F8), accentSoft = Color(0x2E8AB4F8), onAccent = Color(0xFF0B1A33),
            ink = Color(0xFFF4F4F5), muted = Color(0xFFB5B7BB), dim = Color(0xFF8E9195),
            good = Color(0xFF7EE0B5), warn = Color(0xFFF6C977), bad = Color(0xFFFF8A7A),
            edgeHi = Color(0x24FFFFFF), dock = Color(0xFF1A1B1D),
            glowA = Color(0x00000000), glowB = Color(0x00000000), line = Color(0xFFFFFFFF),
            mapTop = Color(0xFF1C1D20), mapBottom = Color(0xFF141517), coastA = Color(0xFF2A2B2F), coastB = Color(0xFF222326),
        ),
        BackgroundStyle.DOTS, Surfaces(SurfaceStyle.SOLID), cornerScale = .2f, roundPills = false,
        lightBar = LightBarStyle.NONE, dock = DockStyle.SOLID_BAR, heading = Inter,
        description = "Neutral greys, flat and sharp",
    )

    // ---- The fun looks (Settings, Theme, second row). Original artwork, all drawn in code. ----

    /**
     * 80s synthwave: a dusky sliced sun over a neon grid floor; hot pink and electric blue on purple-black. The sun is
     * drawn in deep, dark colours so bare text over it stays legible (ThemeTest checks the brightest backdrop colours).
     */
    val Synthwave = NovaLook(
        "Synthwave",
        NovaPalette(
            deep = Color(0xFF0D0618), navy = Color(0xFF170B2B), panel = Color(0xFF22103D),
            glass = Color(0xD9150A28), glassDark = Color(0xD90D0618), edge = Color(0x3366D9FF),
            accent = Color(0xFFFF5FD7), accentSoft = Color(0x29FF5FD7), onAccent = Color(0xFF2A0024),
            ink = Color(0xFFFBF0FF), muted = Color(0xFFD6C0F0), dim = Color(0xFFAE97D0),
            good = Color(0xFF6FF0A0), warn = Color(0xFFFFC15C), bad = Color(0xFFFF6B5E),
            edgeHi = Color(0xB3FF5FD7), dock = Color(0xF2120824),
            glowA = Color(0x1AFF3FD0), glowB = Color(0x5533B5FF), line = Color(0xFF33B5FF),
            mapTop = Color(0xFF1A0C30), mapBottom = Color(0xFF0F0720), coastA = Color(0xFF2E1450), coastB = Color(0xFF220E3E),
            mapTint = Color(0xFF8A5BD6),
            tiles = listOf(
                0xFF7A1F68 to 0xFFFF5FD7, 0xFF184F7A to 0xFF33B5FF, 0xFF5A2A8F to 0xFFB98CFF, 0xFF7A3A14 to 0xFFFFA35C,
                0xFF1F6A5A to 0xFF5CF0D0, 0xFF7A1F3A to 0xFFFF6B8E, 0xFF2A2A7A to 0xFF7A8CFF, 0xFF3A2050 to 0xFFC9A8F0,
            ).map { (a, b) -> Color(a) to Color(b) },
        ),
        BackgroundStyle.NEON_GRID, Surfaces(SurfaceStyle.OUTLINED, border = 1.5.dp, glow = .3f), cornerScale = .7f, roundPills = true,
        lightBar = LightBarStyle.NEON, dock = DockStyle.FLOATING, heading = SansBlack,
        description = "Synthwave sunset over a neon grid", group = LookGroup.FUN,
    )

    /** A retro green-screen computer: black, scanlines, phosphor green, square boxes, monospace and a block cursor. */
    val Terminal = NovaLook(
        "Terminal",
        NovaPalette(
            deep = Color(0xFF000000), navy = Color(0xFF050A06), panel = Color(0xFF0A140C),
            glass = Color(0xF2030804), glassDark = Color(0xE6000000), edge = Color(0x4D39FF6A),
            accent = Color(0xFF39FF6A), accentSoft = Color(0x2439FF6A), onAccent = Color(0xFF002B0C),
            ink = Color(0xFFE3FFE6), muted = Color(0xFFA6D8AD), dim = Color(0xFF7FAE87),
            // Good is a sea green: well apart from the phosphor accent, and from the pale body text (Ink, Muted)
            good = Color(0xFF48E0A8), warn = Color(0xFFFFC857), bad = Color(0xFFFF7A70),
            edgeHi = Color(0x9939FF6A), dock = Color(0xFF030804), toast = Color(0xF2000000),
            glowA = Color(0x2033FF66), glowB = Color(0x00000000), line = Color(0xFF39FF6A),
            mapTop = Color(0xFF041008), mapBottom = Color(0xFF020804), coastA = Color(0xFF0A2412), coastB = Color(0xFF061A0C),
            mapTint = Color(0xFF2F9E4F),
            tiles = listOf(0xFF39FF6A, 0xFF48E0A8, 0xFFFFC857, 0xFF7FD9FF, 0xFFA6D8AD, 0xFFE3FFE6)
                .map { androidx.compose.ui.graphics.lerp(Color(it), Color.Black, .72f) to Color(it) },
        ),
        BackgroundStyle.SCANLINES, Surfaces(SurfaceStyle.OUTLINED), cornerScale = 0f, roundPills = false,
        lightBar = LightBarStyle.DASHED, dock = DockStyle.SOLID_BAR, heading = FontFamily.Monospace, titleCursor = true,
        description = "Green-screen computer with a blinking cursor", group = LookGroup.FUN,
    )

    /** 8-bit: dark navy, a twinkling pixel-star field, bright primary colours and stair-stepped pixel corners. */
    val Arcade = NovaLook(
        "Arcade",
        NovaPalette(
            deep = Color(0xFF080B24), navy = Color(0xFF0F1433), panel = Color(0xFF161C45),
            glass = Color(0xF20F1433), glassDark = Color(0xE6080B24), edge = Color(0x404DB2FF),
            accent = Color(0xFF4DB2FF), accentSoft = Color(0x294DB2FF), onAccent = Color(0xFF001B33),
            ink = Color(0xFFFFFFFF), muted = Color(0xFFC3C8EE), dim = Color(0xFF979DCB),
            good = Color(0xFF5CF08A), warn = Color(0xFFFFD23F), bad = Color(0xFFFF7272),
            edgeHi = Color(0x804DB2FF), dock = Color(0xFF0F1433),
            glowA = Color(0x00000000), glowB = Color(0x00000000), line = Color(0xFFFFFFFF),
            mapTop = Color(0xFF10163A), mapBottom = Color(0xFF0A0E2A), coastA = Color(0xFF1C2460), coastB = Color(0xFF151C4C),
            mapTint = Color(0xFF5A6FD0),
            tiles = listOf(
                0xFF8A1F1F to 0xFFFF4D4D, 0xFF1F4A8A to 0xFF4DB2FF, 0xFF8A6E0A to 0xFFFFD23F, 0xFF1F7A3A to 0xFF5CF08A,
                0xFF6A1F8A to 0xFFC77DFF, 0xFF8A4A0A to 0xFFFF9A3F, 0xFF0A6E7A to 0xFF3FE6FF, 0xFF8A1F5A to 0xFFFF6FC0,
            ).map { (a, b) -> Color(a) to Color(b) },
        ),
        BackgroundStyle.PIXEL_STARS, Surfaces(SurfaceStyle.SOLID, border = 2.dp), cornerScale = .5f, roundPills = false,
        lightBar = LightBarStyle.PIXEL, dock = DockStyle.SOLID_BAR, heading = SmallCaps, corners = CornerStyle.PIXEL,
        description = "8-bit pixel stars and stepped corners", group = LookGroup.FUN,
    )

    /**
     * Deep space: layered stars and a faint nebula. The accent follows the sky through the day (night violet,
     * dawn warm peach, noon cyan, dusk magenta); every hour passes the same contrast rules (ThemeTest).
     */
    val NightSky = NovaLook(
        "Night Sky", starfieldPalette(20f),
        BackgroundStyle.STARFIELD, Surfaces(SurfaceStyle.FROSTED, glow = .1f), cornerScale = .9f, roundPills = true,
        lightBar = LightBarStyle.BAR, dock = DockStyle.GLASS_PILL, heading = InterThin, timeOfDay = true,
        description = "Drifting stars; the accent follows the sky", group = LookGroup.FUN,
    )

    /** Spring dusk: a pink-violet sky, cherry petals drifting down, soft round cards and a pink accent. */
    val Blossom = NovaLook(
        "Blossom",
        NovaPalette(
            deep = Color(0xFF1A1024), navy = Color(0xFF261733), panel = Color(0xFF321E42),
            glass = Color(0xDC2C1A3C), glassDark = Color(0xD91A1024), edge = Color(0x29FFF2F8),
            accent = Color(0xFFFF8FD0), accentSoft = Color(0x29FF8FD0), onAccent = Color(0xFF3A0626),
            ink = Color(0xFFFFF2F8), muted = Color(0xFFE3C6DC), dim = Color(0xFFBC9CBB),
            good = Color(0xFF9BE59A), warn = Color(0xFFF7C56E), bad = Color(0xFFFF8A70),
            edgeHi = Color(0x40FFF2F8), dock = Color(0xB3241530),
            glowA = Color(0x1FFF8FC6), glowB = Color(0x33B48CFF), line = Color(0xFFFFC6E2),
            mapTop = Color(0xFF2A1838), mapBottom = Color(0xFF1C1028), coastA = Color(0xFF3E2450), coastB = Color(0xFF301C40),
            mapTint = Color(0xFFA67AB8),
            tiles = listOf(
                0xFF7A2A5A to 0xFFFF8FD0, 0xFF4A2A7A to 0xFFC4A0FF, 0xFF2A6A4A to 0xFF9BE59A, 0xFF7A5A2A to 0xFFF7C56E,
                0xFF7A2A3A to 0xFFFF9AB0, 0xFF2A4A7A to 0xFF9CC4FF, 0xFF5A2A6A to 0xFFE0A8F0, 0xFF4A3A50 to 0xFFE3C6DC,
            ).map { (a, b) -> Color(a) to Color(b) },
        ),
        BackgroundStyle.BLOSSOM, Surfaces(SurfaceStyle.FROSTED), cornerScale = 1.25f, roundPills = true,
        lightBar = LightBarStyle.UNDERLINE, dock = DockStyle.GLASS_PILL, heading = FontFamily.Serif,
        description = "Pink spring dusk with drifting petals", group = LookGroup.FUN,
    )

    /** Race car: a carbon-fibre weave, red accent, sharp corners with a red glow, a checkered light bar, condensed bold headings. */
    val Carbon = NovaLook(
        "Carbon",
        NovaPalette(
            deep = Color(0xFF0C0C0D), navy = Color(0xFF151517), panel = Color(0xFF1E1E21),
            glass = Color(0xF2161618), glassDark = Color(0xE60C0C0D), edge = Color(0x2EFFFFFF),
            accent = Color(0xFFFF4343), accentSoft = Color(0x2EFF4343), onAccent = Color(0xFF1F0000),
            ink = Color(0xFFF5F5F6), muted = Color(0xFFBDBEC2), dim = Color(0xFF96979C),
            // Bad is a coral orange-red: the racing red is the accent, and the two must not be mistaken
            good = Color(0xFF7EE0A0), warn = Color(0xFFFFC85A), bad = Color(0xFFFF9B82),
            edgeHi = Color(0x38FFFFFF), dock = Color(0xFF141416),
            glowA = Color(0x14FF3B30), glowB = Color(0x00000000), line = Color(0xFFFFFFFF),
            mapTop = Color(0xFF1A1A1C), mapBottom = Color(0xFF111113), coastA = Color(0xFF29292D), coastB = Color(0xFF202023),
            mapTint = Color(0xFF8A8C94),
            tiles = listOf(
                0xFF7A1414 to 0xFFFF4343, 0xFF3A3A40 to 0xFFDADBE0, 0xFF1F5A3A to 0xFF7EE0A0, 0xFF7A5A14 to 0xFFFFC85A,
                0xFF1F3A7A to 0xFF7AA8FF, 0xFF5A2A1F to 0xFFFF9B82, 0xFF2A2A2E to 0xFFBDBEC2, 0xFF7A2A14 to 0xFFFF8A4D,
            ).map { (a, b) -> Color(a) to Color(b) },
        ),
        BackgroundStyle.CARBON, Surfaces(SurfaceStyle.SOLID, border = 1.5.dp, glow = .14f), cornerScale = .12f, roundPills = false,
        lightBar = LightBarStyle.CHECKER, dock = DockStyle.FLOATING, heading = CondensedBold,
        description = "Carbon-fibre weave, racing red", group = LookGroup.FUN,
    )

    /**
     * Under the ocean: a blue-green depth gradient, soft light rays from above, rising bubbles and a bioluminescent teal.
     * Its own build: glowing outlined cards with pebble-round corners, a floating dock, a wave for a light bar and
     * narrow, airy condensed headings.
     */
    val DeepSea = NovaLook(
        "Deep Sea",
        NovaPalette(
            deep = Color(0xFF02111A), navy = Color(0xFF061C27), panel = Color(0xFF0A2733),
            glass = Color(0xD9082430), glassDark = Color(0xD902111A), edge = Color(0x24E8FBFF),
            accent = Color(0xFF3DF2D2), accentSoft = Color(0x1F3DF2D2), onAccent = Color(0xFF00261F),
            ink = Color(0xFFE8FBFF), muted = Color(0xFFA8D4DE), dim = Color(0xFF7FAAB6),
            good = Color(0xFFB6EB72), warn = Color(0xFFF6C977), bad = Color(0xFFFF8E86),
            edgeHi = Color(0x803DF2D2), dock = Color(0xF2041822),
            glowA = Color(0x3326E8D0), glowB = Color(0x1A3A9EC8), line = Color(0xFFBFF6FF),
            mapTop = Color(0xFF07202C), mapBottom = Color(0xFF03141D), coastA = Color(0xFF0C3444), coastB = Color(0xFF092A37),
            mapTint = Color(0xFF3F8FA0),
            tiles = listOf(
                0xFF0E6A5E to 0xFF3DF2D2, 0xFF14507A to 0xFF6EC8FF, 0xFF3E6A14 to 0xFFB6EB72, 0xFF4A2A7A to 0xFFB49CFF,
                0xFF7A5A14 to 0xFFF6C977, 0xFF7A2A3A to 0xFFFF8E86, 0xFF0A5A6A to 0xFF7FE6F0, 0xFF2A4A55 to 0xFFA8D4DE,
            ).map { (a, b) -> Color(a) to Color(b) },
        ),
        BackgroundStyle.DEEP_SEA, Surfaces(SurfaceStyle.OUTLINED, border = 1.5.dp, glow = .18f), cornerScale = 1.4f, roundPills = true,
        lightBar = LightBarStyle.WAVE, dock = DockStyle.FLOATING, heading = Condensed,
        description = "Light rays, bubbles and a glowing teal", group = LookGroup.FUN,
    )

    /**
     * Galaxy: an original space-opera look (ui/Galaxy.kt). Deep space in near-black blues and purples, ice-white text,
     * glassy cards with a cold rim light, and three glowing energy colours: blue (the accent: focus, sliders, the lit
     * tab, the climate strip's rim), green and red (Good and Bad, which also glow in the light bar and the streak).
     * Not in the picker ([all]): Settings, Theme, Galaxy theme turns it on, or May 4 does (GalaxySchedule), over the
     * owner's own look, which stays saved and comes back by itself.
     */
    val Galaxy = NovaLook(
        "Galaxy",
        NovaPalette(
            deep = Color(0xFF05060F), navy = Color(0xFF0A0C1E), panel = Color(0xFF121530),
            glass = Color(0xD90D1027), glassDark = Color(0xE605060F), edge = Color(0x2EDDEBFF),
            accent = Color(0xFF4DA3FF), accentSoft = Color(0x244DA3FF), onAccent = Color(0xFF021630),
            ink = Color(0xFFF2F7FF), muted = Color(0xFFC4D2EA), dim = Color(0xFF94A3C2),
            // Bad as text is a shade lighter than the red energy stroke (#FF4D5E) so it reads at 4.5:1 on every card
            good = Color(0xFF5CFF8A), warn = Color(0xFFFFC65A), bad = Color(0xFFFF6472),
            // the rim light: a cold white along each card's top edge
            edgeHi = Color(0x99CFE4FF), dock = Color(0xE60A0C1E),
            glowA = Color(0x244DA3FF), glowB = Color(0x248A4DFF), line = Color(0xFFDDEBFF),
            mapTop = Color(0xFF0C0F24), mapBottom = Color(0xFF06081A), coastA = Color(0xFF181C3C), coastB = Color(0xFF11142E),
            mapTint = Color(0xFF6F86C8),
            tiles = listOf(
                0xFF143A7A to 0xFF4DA3FF, 0xFF14603A to 0xFF5CFF8A, 0xFF7A1A2A to 0xFFFF4D5E, 0xFF3A2A7A to 0xFFA88BFF,
                0xFF7A5A14 to 0xFFFFC65A, 0xFF0F5A6A to 0xFF6FE3F5, 0xFF5A2A6A to 0xFFE08BFF, 0xFF2A3350 to 0xFFC4D2EA,
            ).map { (a, b) -> Color(a) to Color(b) },
        ),
        BackgroundStyle.GALAXY, Surfaces(SurfaceStyle.FROSTED, glow = .16f), cornerScale = 1.15f, roundPills = true,
        lightBar = LightBarStyle.BLADE, dock = DockStyle.FLOATING, heading = SpaceGrotesk,
        description = "Deep space, drifting stars and glowing energy accents", group = LookGroup.FUN,
        accents = listOf(Color(0xFF4DA3FF), Color(0xFF5CFF8A), Color(0xFFFF4D5E)),
        stripAccent = Color(0xFF4DA3FF),
    )

    /** Night Sky's colours at [hour] (0..24 local time): everything fixed but the accent, which follows the sky. */
    fun starfieldPalette(hour: Float): NovaPalette {
        val a = starfieldAccent(hour)
        return NovaPalette(
            deep = Color(0xFF05060F), navy = Color(0xFF0C0E1F), panel = Color(0xFF13162C),
            glass = Color(0x9411142A), glassDark = Color(0xD905060F), edge = Color(0x24F0F2FF),
            accent = a, accentSoft = a.copy(alpha = 0x1F / 255f), onAccent = Color(0xFF0A0A1E),
            ink = Color(0xFFF0F2FF), muted = Color(0xFFBDC2E6), dim = Color(0xFF9298C2),
            good = Color(0xFF7FE6A0), warn = Color(0xFFFFC85A), bad = Color(0xFFFF6A4D),
            dock = Color(0xB30A0C1C),
            glowA = Color(0x338A7CFF), glowB = a.copy(alpha = .14f), line = Color(0xFFDDE2FF),
            mapTop = Color(0xFF0E1124), mapBottom = Color(0xFF080A18), coastA = Color(0xFF1A1E3A), coastB = Color(0xFF13162E),
            mapTint = Color(0xFF6A72B0),
            tiles = listOf(a, Color(0xFF8A7CFF), Color(0xFF7FE6A0), Color(0xFFFFC85A), Color(0xFF6EC8FF), Color(0xFFBDC2E6))
                .map { androidx.compose.ui.graphics.lerp(it, Color(0xFF05060F), .62f) to it },
        )
    }

    fun starfieldAccent(hour: Float): Color {
        val h = ((hour % 24f) + 24f) % 24f
        var k = 0
        while (k < 3 && h > SKY[(k + 1) * 4]) k++
        val i = k * 4; val j = i + 4
        val t = (h - SKY[i]) / (SKY[j] - SKY[i])
        val l = SKY[i + 1] + (SKY[j + 1] - SKY[i + 1]) * t
        val c = SKY[i + 2] + (SKY[j + 2] - SKY[i + 2]) * t
        val hue = Math.toRadians((SKY[i + 3] + (SKY[j + 3] - SKY[i + 3]) * t).toDouble())
        return labColor(l.toDouble(), c * kotlin.math.cos(hue), c * kotlin.math.sin(hue))
    }

    /** CIELAB (D65) to an sRGB colour, clipped into the screen's gamut. */
    private fun labColor(l: Double, a: Double, b: Double): Color {
        val fy = (l + 16) / 116; val fx = fy + a / 500; val fz = fy - b / 200
        fun inv(t: Double) = if (t * t * t > .008856) t * t * t else (t - 16.0 / 116) / 7.787
        val x = inv(fx) * .95047; val y = inv(fy); val z = inv(fz) * 1.08883
        fun enc(v: Double) = (if (v <= .0031308) 12.92 * v else 1.055 * Math.pow(v, 1 / 2.4) - .055).coerceIn(0.0, 1.0)
        val r = enc(3.2406 * x - 1.5372 * y - .4986 * z)
        val g = enc(-.9689 * x + 1.8758 * y + .0415 * z)
        val bl = enc(.0557 * x - .2040 * y + 1.0570 * z)
        return Color((r * 255).roundToIntCompat(), (g * 255).roundToIntCompat(), (bl * 255).roundToIntCompat())
    }

    private fun Double.roundToIntCompat() = kotlin.math.round(this).toInt()

    /** In the order Settings shows them; Driftwood first (the default), then the car's own. The classic looks, then the fun ones. */
    val all = listOf(Driftwood, Stock, Ocean, Midnight, Aurora, Ember, Forest, Graphite, Synthwave, Terminal, Arcade, NightSky, Blossom, Carbon, DeepSea)

    /** Names the looks had before (saved in prefs by earlier builds), and the look each is now. */
    private val renamed = mapOf("neon drive" to "Synthwave", "starfield" to "Night Sky")

    /** The look with this name (any case, or an earlier name), or Driftwood for anything unknown (and when none was chosen). */
    fun byName(name: String?): NovaLook {
        val n = name?.trim().orEmpty()
        val now = renamed[n.lowercase()] ?: n
        return all.firstOrNull { it.name.equals(now, ignoreCase = true) } ?: Driftwood
    }
}

/**
 * The chosen look, in Compose state: changing it redraws the whole app at once, no restart. Saved in prefs "nova", "theme";
 * Stock beside it, in [STOCK_KEY].
 */
object Themes {
    const val KEY = "theme"
    /**
     * Whether the driver uses Stock in this car. [KEY] keeps the look they had before it: that one belongs to the driver's
     * profile and goes to the Ocean Live account (profile/Profiles.kt), so another car never turns to Stock by itself, and
     * one with an older Driftwood, which doesn't know the name, keeps its look.
     */
    const val STOCK_KEY = "themeStock"
    /**
     * The id of the driver's own theme that is on (ui/MyLooks.kt), or not there. [KEY] has the look it was made from: that one goes
     * to the account, so another car, which doesn't have the theme, shows something that comes close.
     */
    const val MINE_KEY = "themeMine"
    /** Every car was put on Stock once ([everyoneOnce]); whoever picks another look after that keeps it. */
    const val EVERYONE_KEY = "themeStockForAll"
    /** Whether this is the Ocean's own screen, which Stock is drawn for (replaceable in tests). */
    internal var ocean: (android.content.Context) -> Boolean = { org.oceanlive.nova.Platform.get(it) == org.oceanlive.nova.Platform.ICC }
    /**
     * The chosen look, at the current [hour] (only Night Sky changes with the hour) and by day or [night] (only
     * Driftwood and Stock change). Changed only through [show].
     */
    var current: NovaLook by mutableStateOf(NovaLooks.Driftwood)
        private set
    /** The look as chosen (before the hour and day or night are applied). */
    private var chosen: NovaLook = NovaLooks.Driftwood
    private var loaded = false

    /** The owner's own look's name (Settings, Theme marks it), also while Galaxy shows over it. */
    val chosenName: String get() = chosen.name
    /** The same as it is shown. */
    val chosenTitle: String get() = chosen.title
    /** The driver's own theme that is chosen ([MyLook.id]), or null. */
    val chosenMine: String? get() = chosen.mine

    /** Whether it is night for the looks that follow day and night (the sun, as the Navigate map decides: [followSun]). */
    var night: Boolean by mutableStateOf(false)
        private set
    private var nightPinned = false

    /**
     * The local time of day the looks are drawn for (0..24, in quarter hours), or the fixed hour set for previews.
     * Compose state, so what is drawn from it (Settings' Night Sky miniature) follows the clock too.
     */
    var hour: Float by mutableStateOf(clockHour())
        private set
    private var pinned = false

    private fun clockHour(): Float {
        val c = java.util.Calendar.getInstance()
        return c.get(java.util.Calendar.HOUR_OF_DAY) + (c.get(java.util.Calendar.MINUTE) / 15) / 4f
    }

    /**
     * The one way [current] changes in the app: the plain-view overlays (the ICC's climate strip, the back buttons)
     * read the look only when they build their views, so every change restyles them as well.
     */
    private fun show(look: NovaLook) {
        if (look == current) return
        current = look
        // another look: the pictures and fonts read from the car's own launcher go (nothing to drop before Stock was used)
        if (!look.stock) StockArt.drop()
        org.oceanlive.nova.icc.ClimateOverlay.restyle()
        org.oceanlive.nova.icc.BackButtonService.restyle()
    }

    /** Follows the clock (called once a minute while a time-of-day look is in use): redraws only when the quarter hour changes. */
    fun tick() {
        if (pinned) return
        val h = clockHour()
        if (h != hour) { hour = h; if (chosen.timeOfDay) show(resolved()) }
    }

    /**
     * Galaxy (ui/Galaxy.kt) is showing over the chosen look: May 4, or turned on in Settings, Theme. The chosen look
     * stays saved under [KEY], so when Galaxy ends (May 5, or the owner turns it off) the owner's own look comes back.
     */
    var galaxy: Boolean = false
        private set
    /** Set by the previews: the date no longer decides (the screenshot tests run on any day). */
    private var galaxyPinned = false

    private fun resolved(): NovaLook = if (galaxy) NovaLooks.Galaxy else chosen.at(hour).after(night).let { if (it.stock) MyColors.on(it) else it }

    /** The chosen look was changed (a theme of the driver's own, or Stock's colours): drawn again, with no new choice made. Galaxy stays over it. */
    internal fun changed(look: NovaLook = chosen) { chosen = look; show(resolved()) }

    /** Galaxy started or ended (GalaxyTheme decides: the date and the owner's setting). */
    fun galaxyChanged(on: Boolean) {
        if (galaxyPinned || on == galaxy) return
        galaxy = on
        show(resolved())
    }

    /** Day or night changed (Driftwood and Stock redraw in their night colours, every other look stays as it is). */
    fun nightChanged(n: Boolean) {
        if (nightPinned || n == night) return
        night = n
        if (chosen.nightPalette != null) show(resolved())
    }

    /**
     * Day or night from the sun at the car (or the owner's Day / Night choice in Settings, Map): the same decision as the
     * Navigate map's ([org.oceanlive.nova.nav.map.MapTheme.nightNow]), so the screen and the map turn dark together.
     * Reads prefs and the last position: call off the main thread where it can wait, then [nightChanged].
     */
    fun nightNow(context: android.content.Context): Boolean? =
        runCatching { org.oceanlive.nova.nav.map.MapTheme.nightNow(context) }.getOrNull()

    private fun prefs(c: android.content.Context) = c.getSharedPreferences("nova", android.content.Context.MODE_PRIVATE)

    /**
     * Stock is the look Driftwood comes with: the first start of a version that has this puts it on, in a new car and in one
     * with another look. Once: [KEY] keeps the look they had. Not in a safe start, where Stock would be given up at once.
     */
    private fun everyoneOnce(context: android.content.Context, p: android.content.SharedPreferences) {
        if (p.getBoolean(EVERYONE_KEY, false) || org.oceanlive.nova.SafeStart.paused || !ocean(context)) return
        p.edit().putBoolean(STOCK_KEY, true).putBoolean(EVERYONE_KEY, true).commit()
    }

    /** Reads the saved look (once per process). Call before the first frame. */
    fun load(context: android.content.Context) {
        if (loaded) return
        loaded = true
        AppFonts.load(context)
        if (!pinned) hour = clockHour()
        val p = prefs(context)
        everyoneOnce(context, p)
        MyLooks.load(context)
        MyColors.load(context)
        // a theme of the driver's own; one that can't be drawn is left for the look it came from. After crashes it does without its picture.
        val mine = MyLooks.find(p.getString(MINE_KEY, null))?.let { runCatching { it.look(pictures = !org.oceanlive.nova.SafeStart.paused) }.getOrNull() }
        chosen = if (p.getBoolean(STOCK_KEY, false)) NovaLooks.Stock
            else if (mine != null) mine
            // the name alone (from an account) isn't a choice made in this car
            else NovaLooks.byName(p.getString(KEY, null)).let { if (it.stock) NovaLooks.Driftwood else it }
        // it couldn't start, again and again: back to the Driftwood look, saved, so that nothing brings it back by itself
        if (chosen.stock && org.oceanlive.nova.StockTrial.giveUp(context)) {
            chosen = NovaLooks.Driftwood
            p.edit().remove(STOCK_KEY).putString(KEY, chosen.name).commit()
        }
        if (!galaxyPinned) galaxy = runCatching { GalaxyTheme.activeNow(context) }.getOrDefault(false)
        // the first frame already in the right colours (Driftwood at night): the sun is checked once here, then each minute
        if (chosen.nightPalette != null && !nightPinned) nightNow(context)?.let { night = it }
        show(resolved())
    }

    /** Reads the saved look again (a driver profile was just put in place, profile/Profiles.kt). */
    fun reload(context: android.content.Context) {
        loaded = false
        load(context)
    }

    fun set(context: android.content.Context, look: NovaLook) {
        prefs(context).edit().putBoolean(STOCK_KEY, look.stock).putBoolean(EVERYONE_KEY, true).also {
            if (!look.stock) it.putString(KEY, if (look.mine == null) look.name else MyLooks.find(look.mine)?.start()?.name ?: NovaLooks.Driftwood.name)
            if (look.mine == null) it.remove(MINE_KEY) else it.putString(MINE_KEY, look.mine)
        }.apply()
        org.oceanlive.nova.StockTrial.seen(context, stock = look.stock)
        // picking a look while Galaxy shows means "my look now": Galaxy steps aside (for today, or for good if it was On)
        if (galaxy) { GalaxyTheme.ownerPickedLook(context); galaxy = false }
        loaded = true
        // the hour is only kept fresh while a time-of-day look is up: read the clock now, not an hour from hours ago
        if (!pinned) hour = clockHour()
        chosen = look
        show(resolved())
    }

    /**
     * For tests and previews; [hour] fixes the time of day (Night Sky's accent) and [night] day or night (Driftwood)
     * until changed again. No overlays.
     */
    fun setForPreview(look: NovaLook, hour: Float? = null, night: Boolean? = null) {
        if (hour != null) { this.hour = hour; pinned = true }
        if (night != null) { this.night = night; nightPinned = true }
        chosen = look
        galaxy = false
        galaxyPinned = true
        current = resolved()
    }

    /** For tests and previews: Galaxy over the chosen look, or not (no overlays). */
    internal fun setGalaxyForPreview(on: Boolean) {
        galaxy = on
        galaxyPinned = true
        current = resolved()
    }

    /** Paints an activity's window in the current look (what shows before Compose's first frame and between screens). */
    fun paint(window: android.view.Window) {
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(current.palette.deep.toArgb()))
    }
}

/** Keeps [window]'s background in the current look, also after a change of look in Settings. */
@Composable
fun WindowFollowsLook(window: android.view.Window) {
    val look = Themes.current
    androidx.compose.runtime.LaunchedEffect(look) { Themes.paint(window) }
}

/** The current look, for everything that draws: Backdrop, cards, the dock, the light bar, shapes and fonts. */
val LocalNovaLook = staticCompositionLocalOf { NovaLooks.Ocean }

/**
 * The current look's colours. Same names as always (Cyan is the accent, whatever its colour), read from
 * [Themes.current], so everything that uses them follows a change of look straight away.
 */
object NovaColors {
    private val p get() = Themes.current.palette
    val Deep get() = p.deep
    val Navy get() = p.navy
    val Panel get() = p.panel
    val Glass get() = p.glass
    val GlassDark get() = p.glassDark
    val Edge get() = p.edge
    val EdgeHi get() = p.edgeHi
    val Cyan get() = p.accent
    val CyanSoft get() = p.accentSoft
    val OnCyan get() = p.onAccent
    /** What is filled in the accent, and words on it: in a theme of the driver's own the very color that was picked. */
    val Fill get() = if (Themes.current.mine != null) p.primary else p.accent
    val OnFill get() = if (Themes.current.mine != null) p.onPrimary else p.onAccent
    val Ink get() = p.ink
    val Muted get() = p.muted
    val Dim get() = p.dim
    val Good get() = p.good
    val Warn get() = p.warn
    val Bad get() = p.bad
    val Dock get() = p.dock
    val Toast get() = p.toast
    val Tiles get() = p.tiles

    /** The text colour at a low opacity (0..255): the faint fills and tracks (was Color(0xNNEAF4FF)). */
    fun haze(alpha: Int) = p.ink.copy(alpha = alpha / 255f)
}

/**
 * [c] moved toward [away] in small steps until [text] reads on it at [min]:1 (unchanged when it already does): a fill
 * for text, kept as close to its own colour as the contrast allows.
 */
fun readableFill(c: Color, text: Color, away: Color, min: Double = 4.5): Color {
    val solid = c.copy(alpha = 1f)
    for (k in 0..20) {
        val x = androidx.compose.ui.graphics.lerp(solid, away, k / 20f)
        if (contrast(text, x) >= min) return x
    }
    return away
}

/**
 * A badge for white text in the colour [c] (Watch's initials, tiles): [c] darkened toward [Ink][0xFF0E2A36] until white
 * reads on it at 4.5:1, on a light ground and a dark one alike.
 */
fun badgeFill(c: Color): Color = readableFill(c, Color.White, Color(0xFF0E2A36))

/**
 * Every Material 3 colour role from the look's palette, so no Material default (the lavender containers, the purple
 * tertiary, the pinkish error container) shows anywhere: Driftwood by day and at night and every other look. Text
 * roles are the look's Ink or its ground ([NovaPalette.deep]), whichever reads better; a fill too pale or too dark for
 * it steps toward the other one until it reads at 4.5:1 (ThemeTest checks every pair).
 */
fun materialColors(p: NovaPalette): androidx.compose.material3.ColorScheme {
    val base = p.glass.over(p.deep)                       // a card, opaque
    fun on(bg: Color) = if (contrast(p.ink, bg) >= contrast(p.deep, bg)) p.ink else p.deep
    fun other(text: Color) = if (text == p.ink) p.deep else p.ink
    fun fill(c: Color): Pair<Color, Color> { val t = on(c.copy(alpha = 1f)); return readableFill(c, t, other(t)) to t }
    fun tint(c: Color) = c.copy(alpha = .16f).over(base)  // a container in a colour, under Ink text
    fun toward(k: Float) = androidx.compose.ui.graphics.lerp(base, p.ink, k)
    val (tertiary, onTertiary) = fill(p.line)
    val (error, onError) = fill(p.bad)
    val inversePrimary = readableFill(p.accent, p.ink, p.deep)
    // every role is given, so lightColorScheme's defaults (the only difference from darkColorScheme) never apply
    return lightColorScheme(
        primary = p.primary, onPrimary = p.onPrimary,
        primaryContainer = p.accentSoft.over(base), onPrimaryContainer = p.ink,
        inversePrimary = inversePrimary,
        secondary = p.accent, onSecondary = p.onAccent,
        secondaryContainer = p.panel.over(base), onSecondaryContainer = p.ink,
        tertiary = tertiary, onTertiary = onTertiary,
        tertiaryContainer = tint(p.line), onTertiaryContainer = p.ink,
        background = p.deep, onBackground = p.ink,
        surface = p.navy.over(p.deep), onSurface = p.ink,
        surfaceVariant = p.panel.over(base), onSurfaceVariant = p.muted,
        surfaceTint = p.primary,
        inverseSurface = p.ink, inverseOnSurface = p.deep,
        error = error, onError = onError,
        errorContainer = tint(p.bad), onErrorContainer = p.ink,
        outline = (if (p.light) p.edgeHi else p.edge).over(base), outlineVariant = p.edge.over(base),
        scrim = Color.Black,
        surfaceBright = if (p.light) base else toward(.08f),
        surfaceContainer = toward(.04f),
        surfaceContainerHigh = toward(.07f),
        surfaceContainerHighest = toward(.10f),
        surfaceContainerLow = toward(.02f),
        surfaceContainerLowest = if (p.light) base else p.deep,
        surfaceDim = if (p.light) toward(.06f) else p.deep,
    )
}

/** A rounded corner written for Ocean, scaled to the current look (Graphite nearly square, Aurora rounder). */
@Composable
fun rounded(dp: Dp): Shape = LocalNovaLook.current.shape(dp)

/** Pills, chips and toggles: round ends, or a rounded rectangle on looks with square corners. */
val PillShape: Shape @Composable get() = LocalNovaLook.current.let { if (it.roundPills) CircleShape else it.shape(30.dp) }

/** [ownFonts]: the look's own fonts whatever is chosen (the driver display). */
@Composable
fun NovaTheme(ownFonts: Boolean = false, content: @Composable () -> Unit) {
    val look = Themes.current
    if (look.timeOfDay) androidx.compose.runtime.LaunchedEffect(look.name) {
        // the accent follows the sky: look at the clock once a minute (not an animation: a redraw every quarter hour)
        while (true) { Themes.tick(); kotlinx.coroutines.delay(60_000) }
    }
    if (!androidx.compose.ui.platform.LocalInspectionMode.current) {
        // Galaxy on May 4 and off again on May 5 (and a Settings change): one date check a minute, no drawing
        val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
        androidx.compose.runtime.LaunchedEffect(Unit) {
            while (true) { Themes.galaxyChanged(GalaxyTheme.activeNow(context)); kotlinx.coroutines.delay(60_000) }
        }
    }
    if (!androidx.compose.ui.platform.LocalInspectionMode.current) {
        // the picture of a theme of the driver's own, read off the main thread; another look lets go of it
        val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
        androidx.compose.runtime.LaunchedEffect(look.picture) { Wallpaper.follow(context, look.picture) }
    }
    if (look.nightPalette != null && !androidx.compose.ui.platform.LocalInspectionMode.current) {
        // Driftwood by day or at night: the sun at the car, checked once a minute and at once when Settings, Map changes
        val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
        androidx.compose.runtime.LaunchedEffect(look.name) {
            suspend fun check() {
                val n = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Themes.nightNow(context) }
                if (n != null) Themes.nightChanged(n)
            }
            launch { org.oceanlive.nova.nav.map.MapTheme.mode.collect { check() } }
            while (true) { kotlinx.coroutines.delay(60_000); check() }
        }
    }
    val c = look.palette
    val base = Typography()
    val bodyFont = if (ownFonts) LookBody else Body
    // Driftwood and Stock: the car's body text at 18 sp and nothing under 13 sp (docs/brand-driftwood.md)
    val big = look.scenery || look.stock || (look.mine != null && look.type != TypeScale.Classic)
    fun TextStyle.body(size: Int) = copy(fontFamily = bodyFont).let { if (big) it.copy(fontSize = size.sp, lineHeight = (size * 1.35f).sp) else it }
    val display = if (ownFonts) look.ownHeading else AppFonts.heading(look)
    // laid out from the left in every language and car; the pages to read turn by themselves (ui/Reading.kt)
    CompositionLocalProvider(LocalNovaLook provides look, androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
        MaterialTheme(
            colorScheme = materialColors(c),
            typography = Typography(
                bodyLarge = base.bodyLarge.body(18), bodyMedium = base.bodyMedium.body(18), bodySmall = base.bodySmall.body(16),
                labelLarge = base.labelLarge.body(18), labelMedium = base.labelMedium.body(16), labelSmall = base.labelSmall.body(14),
                titleLarge = base.titleLarge.copy(fontFamily = display), titleMedium = base.titleMedium.copy(fontFamily = display),
                headlineLarge = base.headlineLarge.copy(fontFamily = display), headlineMedium = base.headlineMedium.copy(fontFamily = display),
            ),
            // No Surface wraps Nova's screens, so text without its own colour would be Compose's default black:
            // give it the look's text colour instead.
            content = { CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides c.ink, content = content) },
        )
    }
}
