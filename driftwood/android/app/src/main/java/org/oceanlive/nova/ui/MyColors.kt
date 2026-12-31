package org.oceanlive.nova.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving

/**
 * OV Oops in the driver's own accent and background: everything stays where it is, only the colours change. The greys keep their
 * steps from the background to the words, so one card still stands on another. Day and night each have their own; an accent picked for
 * the day is there at night too until night has one. In prefs "nova"; a theme made from OV Oops starts with them.
 */
object MyColors {
    private const val ACCENT = "myAccent"
    private const val GROUND = "myBackground"
    private const val NIGHT_ACCENT = "myAccentNight"
    private const val NIGHT_GROUND = "myBackgroundNight"
    /** There once night has its own. Before that one background was there at every hour, and it stays at night until that is changed. */
    private const val SPLIT = "myColorsByDay"

    var accent: Int? by mutableStateOf(null)
        private set
    var ground: Int? by mutableStateOf(null)
        private set
    var nightAccent: Int? by mutableStateOf(null)
        private set
    var nightGround: Int? by mutableStateOf(null)
        private set

    private fun prefs(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)

    /** Reads them. Call before the first frame. */
    fun load(context: Context) = prefs(context).let { p ->
        fun colour(key: String) = p.getString(key, null)?.let(::parseHex)
        val split = p.getBoolean(SPLIT, false)
        setForPreview(colour(ACCENT), colour(GROUND), colour(NIGHT_ACCENT).takeIf { split }, colour(if (split) NIGHT_GROUND else GROUND))
    }

    fun set(context: Context, accent: Int? = this.accent, ground: Int? = this.ground, nightAccent: Int? = this.nightAccent, nightGround: Int? = this.nightGround) {
        prefs(context).edit().putString(ACCENT, accent?.let(::hex)).putString(GROUND, ground?.let(::hex))
            .putString(NIGHT_ACCENT, nightAccent?.let(::hex)).putString(NIGHT_GROUND, nightGround?.let(::hex)).putBoolean(SPLIT, true).apply()
        setForPreview(accent, ground, nightAccent, nightGround)
        Themes.changed()
    }

    /** For tests and previews: nothing is saved. */
    internal fun setForPreview(accent: Int? = null, ground: Int? = null, nightAccent: Int? = null, nightGround: Int? = ground) {
        this.accent = accent; this.ground = ground; this.nightAccent = nightAccent; this.nightGround = nightGround
    }

    /** [stock] as it is by day or at [night], in the colours picked for that half. */
    fun on(stock: NovaLook, night: Boolean): NovaLook {
        val a = nightAccent?.takeIf { night } ?: accent
        val g = if (night) nightGround else ground
        return if (a == null && g == null) stock else paint(stock, a, g)
    }

    /** Pure. */
    internal fun paint(stock: NovaLook, accent: Int?, ground: Int?): NovaLook {
        val was = stock.palette
        val p = MyPalette.of(stock, was, accent?.let(::rgb), ground?.let(::rgb))
            .copy(tiles = was.tiles, glowA = was.glowA, glowB = was.glowB)
            // by day the map keeps the car's greys: its roads are white
            .let { q -> if (!q.light) q else NovaLooks.Stock.palette.let { d -> q.copy(mapTop = d.mapTop, mapBottom = d.mapBottom, coastA = d.coastA, coastB = d.coastB, mapTint = d.mapTint) } }
        val c = Stock.colours(p.light)
        /** How far a grey is from the background to the words, there and here. */
        fun grey(g: Color) = if (ground == null) g else MyPalette.mix(p.deep, p.ink, if (c.day) 1 - g.green else g.green)
        val card = grey(c.card); val body = grey(c.body)
        val on = accent?.let(::rgb)
        val key = on?.let { if (contrast(Color.White, it) >= contrast(Color.Black, it)) Color.White else Color.Black }
        return stock.copy(palette = if (accent == null) p.copy(primary = was.primary, onPrimary = was.onPrimary) else p, stockColours = c.copy(
            ground = grey(c.ground), card = card, body = body, footer = grey(c.footer), control = grey(c.control),
            on = on ?: c.on, homeOn = on ?: c.homeOn, key = on ?: c.key, onKey = key ?: c.onKey,
            ink = if (ground == null) c.ink else p.ink, quiet = grey(c.quiet).let { if (ground == null) it else MyPalette.legible(it, p.ink, listOf(p.deep, card, body)) }, faint = grey(c.faint),
            divider = grey(c.divider), dotOff = grey(c.dotOff), switchOff = grey(c.switchOff), secondary = grey(c.secondary), knobRing = grey(c.knobRing), track = grey(c.track),
        ))
    }
}

/** Settings, Theme on OV Oops: the driver's own colours in it, or the theme's. [page]: on the first view of Display. */
@Composable
internal fun MyColorsSetting(page: Boolean = false) {
    val context = LocalContext.current
    val car by Hub.state.collectAsState()
    if (Driving.knownDriving(car.vehicle)) return
    // the half of the day whose colours are picked: the one that is on, until the other is chosen
    var atNight by androidx.compose.runtime.remember { mutableStateOf(Themes.night) }
    val plain = NovaLooks.Stock.after(atNight)
    val m = MyColors
    val accent = if (atNight) m.nightAccent else m.accent
    val ground = if (atNight) m.nightGround else m.ground
    // without one of its own night has the accent of the day, where one was picked
    val noAccent = m.accent?.takeIf { atNight } ?: Stock.colours(plain).on.rgb(); val noGround = plain.palette.deep.rgb()
    DayOrNight(atNight, page = page) { atNight = it }
    ColorLine("Accent color", accent ?: noAccent, noAccent, accent == null, ACCENTS, { m.paint(plain, it, ground) }, page = page) { if (atNight) m.set(context, nightAccent = it) else m.set(context, accent = it) }
    ColorLine("Background color", ground ?: noGround, noGround, ground == null, GROUNDS, { m.paint(plain, accent ?: m.accent, it) }, page = page) { if (atNight) m.set(context, nightGround = it) else m.set(context, ground = it) }
}
