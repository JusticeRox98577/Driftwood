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
 * steps from the background to the words, so one card still stands on another. In prefs "nova"; a theme made from OV Oops starts with them.
 */
object MyColors {
    private const val ACCENT = "myAccent"
    private const val GROUND = "myBackground"

    var accent: Int? by mutableStateOf(null)
        private set
    var ground: Int? by mutableStateOf(null)
        private set

    private fun prefs(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)

    /** Reads them. Call before the first frame. */
    fun load(context: Context) = prefs(context).let { p ->
        setForPreview(p.getString(ACCENT, null)?.let(::parseHex), p.getString(GROUND, null)?.let(::parseHex))
    }

    fun set(context: Context, accent: Int? = this.accent, ground: Int? = this.ground) {
        prefs(context).edit().putString(ACCENT, accent?.let(::hex)).putString(GROUND, ground?.let(::hex)).apply()
        setForPreview(accent, ground)
        Themes.changed()
    }

    /** For tests and previews: nothing is saved. */
    internal fun setForPreview(accent: Int? = null, ground: Int? = null) { this.accent = accent; this.ground = ground }

    /** [stock] by day or at night, in these colours where one was picked. */
    fun on(stock: NovaLook): NovaLook = if (accent == null && ground == null) stock else paint(stock, accent, ground)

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
    val plain = NovaLooks.Stock.after(Themes.night)
    val accent = Stock.colours(plain).on.rgb(); val ground = plain.palette.deep.rgb()
    ColorLine("Accent color", MyColors.accent ?: accent, accent, MyColors.accent == null, ACCENTS, { MyColors.paint(plain, it, MyColors.ground) }, page = page) { MyColors.set(context, accent = it) }
    ColorLine("Background color", MyColors.ground ?: ground, ground, MyColors.ground == null, GROUNDS, { MyColors.paint(plain, MyColors.accent, it) }, page = page) { MyColors.set(context, ground = it) }
}
