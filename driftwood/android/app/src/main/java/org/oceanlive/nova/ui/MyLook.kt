package org.oceanlive.nova.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontFamily
import org.json.JSONObject
import org.oceanlive.nova.icc.StripDesign

/*
 * Themes the driver makes (Settings, Theme, "Make your own theme"): one of Driftwood's looks to start from and what is
 * changed in it. A field that is null is as that look has it. All pure, so it is tested without Android; where they are
 * kept is ui/MyLooks.kt, the page to change them is ui/MyLookEditor.kt.
 *
 * Any colour can be picked, and the screen can still be read at a glance: the ground is taken dark or light enough, and
 * every text colour is moved toward the ink until it reads at 4.5:1 on all it can stand on ([MyPalette]; MyLookTest).
 */

/** The backgrounds to choose from. [onLight]: it is drawn in the look's own colours only, so it goes with a light ground too. */
enum class MyArt(val label: String, val style: BackgroundStyle, val onLight: Boolean = false) {
    PLAIN("Plain", BackgroundStyle.PLAIN, true), GRID("Grid", BackgroundStyle.BLUEPRINT, true), LINE("One line", BackgroundStyle.MIDNIGHT, true),
    RIBBONS("Ribbons", BackgroundStyle.AURORA, true), GLOW("Glow", BackgroundStyle.EMBER, true), CONTOURS("Contours", BackgroundStyle.TOPO, true),
    DOTS("Dots", BackgroundStyle.DOTS, true), WAVES("Waves", BackgroundStyle.SHORE, true),
    NEON("Neon grid", BackgroundStyle.NEON_GRID), SCANLINES("Scanlines", BackgroundStyle.SCANLINES), PIXELS("Pixel stars", BackgroundStyle.PIXEL_STARS),
    STARS("Stars", BackgroundStyle.STARFIELD), PETALS("Petals", BackgroundStyle.BLOSSOM), CARBON("Carbon fiber", BackgroundStyle.CARBON),
    SEA("Deep sea", BackgroundStyle.DEEP_SEA), PICTURE("My picture", BackgroundStyle.PICTURE, true);

    companion object { fun of(s: BackgroundStyle): MyArt? = entries.firstOrNull { it.style == s } }
}

/** The fonts to choose from, all in the app or in Android already. */
enum class MyFont(val label: String, val family: FontFamily, val forText: Boolean = true) {
    GROTESK("Space Grotesk", SpaceGrotesk), INTER("Inter", Inter), SORA("Sora", Sora, false), NUNITO("Nunito Sans", NunitoSans),
    SERIF("Serif", FontFamily.Serif), MONO("Monospace", FontFamily.Monospace), CONDENSED("Condensed", Condensed),
    RACE("Race number", CondensedBold, false), HEAVY("Heavy", SansBlack, false), CAPS("Small capitals", SmallCaps, false);

    /** On the climate bar all are bold, so the race number is the condensed one again. */
    val forBar: Boolean get() = this != RACE

    companion object { fun of(f: FontFamily): MyFont? = entries.firstOrNull { it.family === f } }
}

enum class MyText(val label: String, val scale: TypeScale) {
    REGULAR("Regular", TypeScale.Classic), LARGE("Large", TypeScale.Car), LARGEST("Largest", TypeScale.Larger);

    companion object { fun of(t: TypeScale): MyText? = entries.firstOrNull { it.scale == t } }
}

/** How large the climate bar's words and numbers are. They get smaller by themselves where a place has no room for them. */
enum class BarText(val label: String, val scale: Float) { SMALL("Small", .85f), REGULAR("Regular", 1f), LARGE("Large", 1.15f), LARGEST("Largest", 1.3f) }

/** The names the page has for what the looks are made of. */
val SurfaceStyle.label: String get() = when (this) { SurfaceStyle.FROSTED -> "Frosted"; SurfaceStyle.SOLID -> "Solid"; SurfaceStyle.OUTLINED -> "Outlined" }
val DockStyle.label: String get() = when (this) { DockStyle.GLASS_PILL -> "Pill"; DockStyle.SOLID_BAR -> "Bar"; DockStyle.FLOATING -> "Floating" }

val StripFill.label: String get() = when (this) { StripFill.FADE -> "Bright middle"; StripFill.SOLID -> "One color"; StripFill.BLACK -> "Black" }

/** One theme of the driver's. Colours are 0xRRGGBB. */
data class MyLook(
    val id: String,
    val title: String,
    /** The look it starts from ([NovaLook.name]). An older Driftwood, or another car of the driver's, shows that one. */
    val base: String,
    val accent: Int? = null,
    val ground: Int? = null,
    /** Other colours after dark, by the same sun as the map (Settings, Map). */
    val night: Boolean = false,
    val nightAccent: Int? = null,
    val nightGround: Int? = null,
    val art: MyArt? = null,
    /** The picture's file in the app's own folder, and how much of the ground lies over it (0..1). */
    val picture: String? = null,
    val dim: Float = DIM,
    val cards: SurfaceStyle? = null,
    val glow: Float? = null,
    val corners: Float? = null,
    val pixel: Boolean? = null,
    val pills: Boolean? = null,
    val dock: DockStyle? = null,
    val heading: MyFont? = null,
    val body: MyFont? = null,
    val text: MyText? = null,
    /** The climate bar under the screen: its color, and that of the icons. Null: as the theme has them. What is on has the accent. */
    val strip: Int? = null,
    val stripInk: Int? = null,
    val stripFill: StripFill = StripFill.FADE,
    val stripCorners: Float = 1f,
    val stripRim: Boolean = false,
    /** How the climate bar is drawn. */
    val stripDesign: StripDesign = StripDesign.STANDARD,
    /** Its words and numbers: their color, their font (null: as the design has them) and how large they are. */
    val stripText: Int? = null,
    val stripFont: MyFont? = null,
    val stripSize: BarText = BarText.REGULAR,
) {
    /** With another climate bar, as it is meant to be: its own colours and shape in place of those picked before. The same one stays as it is. */
    fun withStrip(d: StripDesign): MyLook = if (d == stripDesign) this else (d == StripDesign.STANDARD).let { usual ->
        copy(stripDesign = d, strip = null, stripInk = null, stripText = null, stripFont = null, stripFill = if (usual) StripFill.FADE else StripFill.SOLID, stripCorners = if (usual) 1f else 0f, stripRim = false)
    }

    /** The look it starts from. OV Oops is a screen of its own and not a theme to change: Driftwood stands in for it. */
    fun start(): NovaLook = NovaLooks.byName(base).let { if (it.stock) NovaLooks.Driftwood else it }

    /**
     * With [colour] as the accent, by day or at [atNight] alone (null: as the look has it). An accent picked by day is there at night too
     * until night has one of its own.
     */
    fun withAccent(atNight: Boolean, colour: Int?): MyLook = (if (atNight) split().copy(nightAccent = colour) else copy(accent = colour)).tidy()

    /** The same for the background. The other half keeps the one it has, so the screen still turns dark, or doesn't, as before. */
    fun withGround(atNight: Boolean, colour: Int?): MyLook = split().let { if (atNight) it.copy(nightGround = colour) else it.copy(ground = colour) }.tidy()

    /** Day and night each with their own from now on. Until then one background was there at every hour, and it stays at night until that is changed. */
    private fun split(): MyLook = if (night) this else copy(night = true, nightGround = ground)
    /** Nothing of night's own, and no background by day that night could take over: as before the first pick. */
    private fun tidy(): MyLook = if (night && nightAccent == null && nightGround == null && ground == null) copy(night = false) else this

    /** Only the colours or what lies behind them make the palette be worked out again. */
    private val repaint: Boolean get() = accent != null || ground != null || night || art != null || cards != null

    /** The whole look, for [Themes]. [pictures] off: a start after crashes does without the picture. */
    fun look(pictures: Boolean = true): NovaLook {
        val b = start()
        val withPicture = art == MyArt.PICTURE && picture != null && pictures
        val asked = when {
            art == null -> b.background
            art == MyArt.PICTURE && !withPicture -> BackgroundStyle.PLAIN
            else -> art.style
        }
        val style = cards ?: b.surfaces.style
        val shaped = b.copy(
            name = NAME + id, title = title, description = "Yours, from ${b.title}", mine = id,
            // the group decides how lit things are filled: the fun looks' way is worked out from the colours, whatever they are
            group = LookGroup.FUN,
            background = asked,
            strip = StripStyle(strip?.let(::rgb), accent?.let(::rgb), stripInk?.let(::rgb), stripFill, stripCorners, stripRim, stripDesign, stripText?.let(::rgb), stripFont, stripSize.scale),
            picture = picture.takeIf { withPicture }, dim = 0f,
            surfaces = b.surfaces.copy(style = style, glow = glow ?: b.surfaces.glow),
            cornerScale = corners ?: b.cornerScale,
            corners = pixel?.let { if (it) CornerStyle.PIXEL else CornerStyle.ROUND } ?: b.corners,
            roundPills = pills ?: b.roundPills,
            dock = dock ?: b.dock, ownDock = dock,
            heading = heading?.family ?: b.heading, body = body?.family ?: b.body, type = text?.scale ?: b.type,
            // the beach is painted in Driftwood's own colours, and Night Sky's accent goes with the hour: only as long as those are kept
            scenery = b.scenery && !repaint, timeOfDay = b.timeOfDay && !repaint,
        )
        if (!repaint) return shaped
        // which of the backgrounds can be drawn goes by the lighter of day and night, and what the words have to be read on by that
        val first = painted(shaped, b)
        if (MyArt.of(shaped.background)?.onLight != false || (!first.palette.light && first.nightPalette?.light != true)) return first
        return painted(shaped.copy(background = BackgroundStyle.PLAIN), b)
    }

    /** [shaped] in the picked colours, by day and after dark. */
    private fun painted(shaped: NovaLook, b: NovaLook): NovaLook {
        val day = paint(shaped, b.palette, accent, ground)
        val dark = when {
            night -> paint(shaped, b.nightPalette ?: b.palette, nightAccent ?: accent, nightGround ?: ground.takeIf { b.nightPalette == null })
            // a ground of one's own is there at every hour; without one the look turns dark as it always did
            ground != null -> null
            else -> b.nightPalette?.let { paint(shaped, it, accent, null) }
        }
        return shaped.copy(palette = day, nightPalette = dark,
            dim = if (shaped.background == BackgroundStyle.PICTURE) maxOf(dim, MyPalette.leastDim(day), dark?.let(MyPalette::leastDim) ?: 0f) else 0f)
    }

    private fun paint(l: NovaLook, p: NovaPalette, accent: Int?, ground: Int?) = MyPalette.of(l, p, accent?.let(::rgb), ground?.let(::rgb))

    fun toJson(): JSONObject = JSONObject().put("id", id).put("title", title).put("base", base).apply {
        accent?.let { put("accent", hex(it)) }; ground?.let { put("ground", hex(it)) }
        if (night) put("night", true); nightAccent?.let { put("nightAccent", hex(it)) }; nightGround?.let { put("nightGround", hex(it)) }
        art?.let { put("art", it.name) }; picture?.let { put("picture", it) }; put("dim", dim.toDouble())
        cards?.let { put("cards", it.name) }; glow?.let { put("glow", it.toDouble()) }
        corners?.let { put("corners", it.toDouble()) }; pixel?.let { put("pixel", it) }; pills?.let { put("pills", it) }
        dock?.let { put("dock", it.name) }
        heading?.let { put("heading", it.name) }; body?.let { put("body", it.name) }; text?.let { put("text", it.name) }
        strip?.let { put("strip", hex(it)) }; stripInk?.let { put("stripInk", hex(it)) }
        put("stripFill", stripFill.name); put("stripCorners", stripCorners.toDouble()); put("stripRim", stripRim); put("stripDesign", stripDesign.name)
        put("stripText", stripText?.let { hex(it) } ?: ""); stripFont?.let { put("stripFont", it.name) }; put("stripSize", stripSize.name)
    }

    companion object {
        /** What a look's name begins with when it is one of these: no look of Driftwood's own is called that. */
        const val NAME = "mine:"
        const val MAX_TITLE = 24
        const val DIM = .7f
        const val MAX_CORNERS = 1.5f
        const val MAX_GLOW = .4f

        fun title(s: String): String = s.filter { !it.isISOControl() }.take(MAX_TITLE)

        fun validId(s: String?): Boolean = s != null && Regex("[a-z0-9]{1,24}").matches(s)
        /** A file name and nothing else: never a way out of the pictures' folder. */
        fun validPicture(s: String?): Boolean = s != null && Regex("[a-z0-9]{1,24}-[a-z0-9]{1,24}\\.jpg").matches(s)

        private inline fun <reified T : Enum<T>> JSONObject.one(key: String): T? = optString(key).let { n -> enumValues<T>().firstOrNull { it.name == n } }
        private fun JSONObject.colour(key: String): Int? = parseHex(optString(key))
        private fun JSONObject.share(key: String, most: Float): Float? = if (has(key)) optDouble(key).takeIf { !it.isNaN() }?.toFloat()?.coerceIn(0f, most) else null
        private fun JSONObject.yes(key: String): Boolean? = if (has(key)) optBoolean(key) else null

        /** What was saved; anything it doesn't know is left as the base look has it. Null: not a theme at all. */
        fun fromJson(o: JSONObject): MyLook? {
            val id = o.optString("id").takeIf(::validId) ?: return null
            return MyLook(
                id, title(o.optString("title")).ifBlank { "My theme" }, NovaLooks.byName(o.optString("base")).name,
                o.colour("accent"), o.colour("ground"), o.optBoolean("night"), o.colour("nightAccent"), o.colour("nightGround"),
                o.one<MyArt>("art"), o.optString("picture").takeIf(::validPicture), o.share("dim", 1f) ?: DIM,
                o.one<SurfaceStyle>("cards"), o.share("glow", MAX_GLOW), o.share("corners", MAX_CORNERS), o.yes("pixel"), o.yes("pills"),
                o.one<DockStyle>("dock"), o.one<MyFont>("heading"), o.one<MyFont>("body"), o.one<MyText>("text"),
                o.colour("strip"), o.colour("stripInk"), o.one<StripFill>("stripFill") ?: StripFill.FADE, o.share("stripCorners", 1f) ?: 1f, o.optBoolean("stripRim"), o.one<StripDesign>("stripDesign") ?: StripDesign.STANDARD,
                // a theme from before the words had a color of their own: that of the icons was for both
                o.colour(if (o.has("stripText")) "stripText" else "stripInk"), o.one<MyFont>("stripFont")?.takeIf { it.forBar }, o.one<BarText>("stripSize") ?: BarText.REGULAR,
            )
        }
    }
}

/** 0xRRGGBB as a colour, and back. */
internal fun rgb(c: Int): Color = Color((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF)
internal fun Color.rgb(): Int {
    fun b(x: Float) = (x * 255 + .5f).toInt().coerceIn(0, 255)
    return (b(red) shl 16) or (b(green) shl 8) or b(blue)
}
internal fun hex(c: Int): String = "#%06X".format(c and 0xFFFFFF)
/** "#1A2B3C" or "1a2b3c"; null for anything else. */
internal fun parseHex(s: String): Int? = s.trim().removePrefix("#").takeIf { Regex("[0-9A-Fa-f]{6}").matches(it) }?.toInt(16)

/** A colour by hue (0..360), strength and brightness (0..1), as the sliders have it. */
data class Hsv(val h: Float, val s: Float, val v: Float) {
    fun rgb(): Int {
        val c = v * s; val x = c * (1 - kotlin.math.abs((h / 60f) % 2 - 1)); val m = v - c
        val (r, g, b) = when ((h / 60f).toInt() % 6) {
            0 -> Triple(c, x, 0f); 1 -> Triple(x, c, 0f); 2 -> Triple(0f, c, x); 3 -> Triple(0f, x, c); 4 -> Triple(x, 0f, c); else -> Triple(c, 0f, x)
        }
        return Color(r + m, g + m, b + m).rgb()
    }

    companion object {
        fun of(c: Int): Hsv {
            val r = ((c shr 16) and 0xFF) / 255f; val g = ((c shr 8) and 0xFF) / 255f; val b = (c and 0xFF) / 255f
            val hi = maxOf(r, g, b); val d = hi - minOf(r, g, b)
            val h = when { d == 0f -> 0f; hi == r -> ((g - b) / d + 6) % 6; hi == g -> (b - r) / d + 2; else -> (r - g) / d + 4 }
            return Hsv(h * 60, if (hi == 0f) 0f else d / hi, hi)
        }
    }
}

/** A palette from a picked accent and ground, readable whatever they are. Pure. */
object MyPalette {
    /** Between two opaque colours, channel by channel (so that the tests need nothing of Compose's own colour spaces). */
    internal fun mix(a: Color, b: Color, t: Float) = Color(a.red + (b.red - a.red) * t, a.green + (b.green - a.green) * t, a.blue + (b.blue - a.blue) * t, 1f)

    /** [c] moved toward [ink] until it reads at [min]:1 on every one of [on] (at once when it does already; at most the ink itself). */
    internal fun legible(c: Color, ink: Color, on: List<Color>, min: Double = READS): Color {
        val solid = c.copy(alpha = 1f)
        for (k in 0..20) { val x = mix(solid, ink, k / 20f); if (on.all { contrast(x, it) >= min }) return x }
        return ink
    }

    /** The picked ground, dark enough for light words or light enough for dark ones. */
    internal fun ground(c: Color): Color {
        val light = c.luminance() > LIGHT_FROM
        for (k in 0..100) {
            val x = mix(c, if (light) Color.White else Color.Black, k / 100f)
            if (if (light) x.luminance() >= LIGHTEST else x.luminance() <= DARKEST) return x
        }
        return if (light) Color.White else Color.Black
    }

    /** How much of the ground has to lie over a picture, at least, for the words on it: worked out for a white one and a black one. */
    fun leastDim(p: NovaPalette): Float {
        for (k in 50..95 step 5) {
            val over = overPicture(p, k / 100f)
            if (over.all { contrast(p.ink, it) >= INK_ON_PICTURE }) return k / 100f
        }
        return .95f
    }

    private fun overPicture(p: NovaPalette, dim: Float) = p.deep.copy(alpha = dim).let { listOf(it.over(Color.White), it.over(Color.Black)) }

    fun of(look: NovaLook, p: NovaPalette, accent: Color?, ground: Color?): NovaPalette {
        val set = if (ground == null) p else grounded(p, ground(ground))
        val colour = accent ?: p.accent
        val tinted = if (accent == null && ground == null) set else accented(set, colour)
        // what is behind the words is partly in the accent's colour, which may move to be read: so until it stays
        var q = tinted
        for (n in 0 until 10) { val next = readable(look, tinted, q); if (next == q) break; q = next }
        return q
    }

    /** The surfaces, inks and lines on the ground [deep]; the status colours are those of a look that is as light or dark. */
    private fun grounded(p: NovaPalette, deep: Color): NovaPalette {
        val light = deep.luminance() > .5f
        val far = if (light) Color.Black else Color.White
        val ink = mix(far, deep, if (light) .1f else .06f)
        val navy = if (light) mix(deep, Color.White, .7f) else mix(deep, ink, .045f)
        val panel = mix(deep, ink, if (light) .05f else .09f)
        val said = if (light) NovaLooks.Driftwood.palette else if (!p.light) p else NovaLooks.Ocean.palette
        return NovaPalette(
            deep = deep, navy = navy, panel = panel,
            glass = navy.copy(alpha = if (light) .92f else .8f), glassDark = deep.copy(alpha = .85f), edge = ink.copy(alpha = .14f),
            accent = p.accent, accentSoft = p.accentSoft, onAccent = p.onAccent,
            ink = ink, muted = mix(ink, deep, .22f), dim = mix(ink, deep, .42f),
            good = said.good, warn = said.warn, bad = said.bad,
            edgeHi = ink.copy(alpha = .24f), dock = navy.copy(alpha = .95f), toast = panel.copy(alpha = .95f),
            glowA = p.glowA, glowB = p.glowB, line = p.line,
            mapTop = navy, mapBottom = deep, coastA = panel, coastB = navy, mapTint = mix(panel, ink, .4f),
        )
    }

    private fun accented(p: NovaPalette, a: Color): NovaPalette = p.copy(
        accent = a, accentSoft = a.copy(alpha = .15f),
        glowA = a.copy(alpha = if (p.light) .08f else .2f), glowB = a.copy(alpha = if (p.light) .05f else .12f),
        line = mix(a, p.ink, .35f), mapTint = mix(p.panel, a, .45f),
    )

    /** [p] with every colour of words moved until it reads on all it can stand on; [seen] is what the background is painted in. */
    private fun readable(look: NovaLook, p: NovaPalette, seen: NovaPalette): NovaPalette {
        val grounds = listOf(p.deep, p.navy, p.panel)
        val picture = look.background == BackgroundStyle.PICTURE
        // over a picture a card is a little fuller, and only ink and muted stand on it bare
        val glass = if (picture) p.glass.copy(alpha = maxOf(p.glass.alpha, .85f)) else p.glass
        // a frosted card lets the picture through: every word stands on it
        val through = picture && look.surfaces.style == SurfaceStyle.FROSTED
        val bare: List<Color>; val under: List<Color>
        if (picture) { bare = overPicture(p, leastDim(p)); under = bare }
        else {
            val l = backdropLights(look.copy(palette = seen))
            bare = l.bare.map { it.second }
            under = l.anywhere.map { (_, c) -> l.moving?.invoke(c) ?: c }
        }
        val cards = under.map { glass.over(it) }.flatMap { listOf(it, p.ink.copy(alpha = 0x12 / 255f).over(it)) }
        val ink = legible(p.ink, if (p.light) Color.Black else Color.White, grounds, 7.0)
        val veiled = if (through) bare.map { p.ink.copy(alpha = 0x0D / 255f).over(it) } else emptyList()
        val inks = grounds + cards + veiled + if (picture && !through) emptyList() else bare
        val accent = legible(p.accent, ink, inks)
        val lit = (under.map { glass.over(it) } + p.panel).map { accent.copy(alpha = p.accentSoft.alpha).over(it) }
        fun wordsOn(c: Color) = if (contrast(c, Color.Black) >= contrast(c, Color.White)) Color.Black else Color.White
        fun status(c: Color) = legible(c, ink, inks + lit)
        val good = status(p.good); val warn = status(p.warn); val bad = status(p.bad)
        val same = accent == p.accent
        return p.copy(
            glass = glass, ink = ink, accent = accent, accentSoft = accent.copy(alpha = p.accentSoft.alpha),
            onAccent = if (same && contrast(accent, p.onAccent) >= READS) p.onAccent else wordsOn(accent),
            muted = legible(p.muted, ink, inks + lit + bare), dim = legible(p.dim, ink, inks),
            good = good, warn = warn, bad = bad,
            // what is filled has the picked color itself; only words in it are moved until they read
            primary = p.accent.copy(alpha = 1f), onPrimary = wordsOn(p.accent.copy(alpha = 1f)),
            tiles = listOf(accent, good, warn, bad, mix(accent, bad, .5f), mix(accent, good, .5f))
                .map { if (p.light) mix(it, Color.Black, .35f) to it else mix(it, p.deep, .62f) to it },
        )
    }

    /** What the accent could be taken for ("a warning"), or null: it is at least as far from the status colours as in Driftwood's own looks. */
    fun mistaken(p: NovaPalette): String? = listOf(p.good to "charging and all is well", p.warn to "a warning", p.bad to "a fault")
        .map { (c, what) -> apart(p.accent, c) to what }.minByOrNull { it.first }?.takeIf { it.first < 40.0 }?.second

    /** How far two colours are apart to the eye (CIELAB). */
    internal fun apart(a: Color, b: Color): Double {
        fun lin(c: Float): Double = if (c <= .04045f) c / 12.92 else Math.pow((c + .055) / 1.055, 2.4)
        fun lab(c: Color): DoubleArray {
            val r = lin(c.red); val g = lin(c.green); val l = lin(c.blue)
            fun f(t: Double) = if (t > .008856) Math.cbrt(t) else 7.787 * t + 16.0 / 116
            val x = f((.4124 * r + .3576 * g + .1805 * l) / .95047); val y = f(.2126 * r + .7152 * g + .0722 * l); val z = f((.0193 * r + .1192 * g + .9505 * l) / 1.08883)
            return doubleArrayOf(116 * y - 16, 500 * (x - y), 200 * (y - z))
        }
        val x = lab(a); val y = lab(b)
        return Math.sqrt((0..2).sumOf { (x[it] - y[it]) * (x[it] - y[it]) })
    }

    /** A little over the 4.5:1 that is asked for. */
    private const val READS = 4.6
    private const val INK_ON_PICTURE = 5.5
    private const val LIGHT_FROM = .4f
    private const val LIGHTEST = .82f
    private const val DARKEST = .02f
}
