package org.oceanlive.nova.ui

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import org.oceanlive.nova.R
import kotlin.concurrent.thread

/** What Settings, Theme, Font offers; the last one is what Driftwood comes with. */
enum class AppFont(val title: String, val saved: String) {
    /** The car's own, read on the car (ui/StockArt.kt). */
    FISKER("Fisker", "fisker"),
    INTER("Inter", "inter"),
    NUNITO("Nunito Sans", "nunito"),
    /** Each look's own two fonts. */
    THEME("Theme", "theme");

    companion object {
        fun of(saved: String?): AppFont = entries.firstOrNull { it.saved == saved } ?: THEME
        /** Pure: what is offered; [car]: the car's own font can be read here. */
        fun offered(car: Boolean): List<AppFont> = entries.filter { car || it != FISKER }
    }
}

/**
 * One font for every ready-made look, headings and text alike, or each look's own ([AppFont.THEME]). A theme of the driver's own
 * has its font on its page (ui/MyLookEditor.kt). In Compose state: a choice shows at once. Saved in prefs "nova", "font". Fonts of equal width stay (Terminal's headings, code), and so does the driver
 * display ([LookDisplay], [LookBody]).
 */
object AppFonts {
    const val KEY = "font"

    /** As it was chosen; [shown] is what is drawn. */
    var choice: AppFont by mutableStateOf(AppFont.THEME)
        private set
    /** The car's own font, once it was asked for and can be read. */
    internal var car: StockArt.CarFonts? by mutableStateOf(null)
        private set
    /** The car's own only where it is there; else each look's own. */
    val shown: AppFont get() = choice.takeIf { it != AppFont.FISKER || car != null } ?: AppFont.THEME

    /** The one font for everything; null: each look has its own. */
    val family: FontFamily? get() = when (shown) {
        AppFont.FISKER -> car?.family
        AppFont.INTER -> Inter
        AppFont.NUNITO -> NunitoSans
        AppFont.THEME -> null
    }
    fun heading(look: NovaLook): FontFamily = family?.takeIf { look.mine == null && look.heading != FontFamily.Monospace } ?: look.ownHeading
    fun body(look: NovaLook): FontFamily = family?.takeIf { look.mine == null } ?: look.ownBody

    /** The chosen font for a plain view, at [weight] (400, 500 or 700); null: the view keeps its own. */
    fun face(context: Context, weight: Int): Typeface? = when (if (Themes.current.mine == null) shown else AppFont.THEME) {
        AppFont.FISKER -> car?.run { if (weight >= 600) bold else if (weight >= 500) medium ?: regular else regular }
        AppFont.INTER -> font(context, R.font.inter)?.let { inter(it, weight) }
        AppFont.NUNITO -> font(context, if (weight >= 600) R.font.nunito_sans_bold else if (weight >= 500) R.font.nunito_sans_semibold else R.font.nunito_sans_regular)
        AppFont.THEME -> null
    }
    /** A theme's font for the climate bar's words (icc/StripDesigns.kt), a step bolder than running text: that is a small screen, read at a glance. */
    internal fun strip(context: Context, f: MyFont): Typeface? = when (f) {
        MyFont.INTER -> font(context, R.font.inter)?.let { inter(it, 600) }
        MyFont.NUNITO -> font(context, R.font.nunito_sans_semibold)
        MyFont.GROTESK -> font(context, R.font.space_grotesk)?.let { inter(it, 600) }
        MyFont.SORA -> font(context, R.font.sora_semibold)
        MyFont.SERIF -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
        MyFont.MONO -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        MyFont.CONDENSED, MyFont.RACE -> Typeface.create("sans-serif-condensed", Typeface.BOLD)
        MyFont.HEAVY -> Typeface.create("sans-serif-black", Typeface.NORMAL)
        MyFont.CAPS -> Typeface.create("sans-serif-smallcaps", Typeface.BOLD)
    }
    private fun font(context: Context, id: Int): Typeface? = runCatching { context.resources.getFont(id) }.getOrNull()
    /** Inter (and Space Grotesk) comes in one file: a paint makes the font in the weight that is asked of it. */
    internal fun inter(inter: Typeface, weight: Int): Typeface? = Paint().apply { typeface = inter; fontVariationSettings = "'wght' $weight" }.typeface

    private fun prefs(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)

    /** Reads the choice. Call before the first frame. */
    fun load(context: Context) {
        choice = AppFont.of(prefs(context).getString(KEY, null))
        if (choice == AppFont.FISKER) look(context)
    }

    fun set(context: Context, font: AppFont) {
        prefs(context).edit().putString(KEY, font.saved).apply()
        show { choice = font }
    }

    private var asked = false
    /** Looks for the car's own font, off the main thread and once. */
    internal fun look(context: Context) {
        if (asked) return
        asked = true
        val app = context.applicationContext ?: context
        thread(name = "car-font", isDaemon = true) {
            val found = StockArt.carFonts(app) ?: return@thread
            Handler(Looper.getMainLooper()).post { show { car = found } }
        }
    }

    /** The overlays that are no Compose read the font only when they are made. */
    private fun show(change: () -> Unit) {
        val was = family
        change()
        if (family == was) return
        org.oceanlive.nova.icc.ClimateOverlay.refont()
        org.oceanlive.nova.icc.BackButtonService.restyle()
    }

    /** For tests and previews. */
    internal fun setForPreview(font: AppFont, car: StockArt.CarFonts? = null) { choice = font; this.car = car; asked = car != null }
}

/** Settings, Theme: the font, each choice written in itself. [page]: on OV Oops' first view of Display. */
@Composable
internal fun FontSetting(page: Boolean = false) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { AppFonts.look(context) }
    val look = Themes.current
    val offered = AppFont.offered(AppFonts.car != null)
    val fonts = offered.map { when (it) { AppFont.FISKER -> AppFonts.car!!.family; AppFont.INTER -> Inter; AppFont.NUNITO -> NunitoSans; AppFont.THEME -> look.ownBody } }
    val at = offered.indexOf(AppFonts.shown)
    val pick = { i: Int -> AppFonts.set(context, offered[i]) }
    if (Stock.on) StockSettingAs("Font", "Font", line = "For every theme, or each theme's own", page = page) { StockChoices(offered.map { it.title }, setOf(at), fonts = fonts, onPick = pick) }
    else Beside(Modifier.padding(top = 18.dp), alone = true, { SettingTitle("Font") }) { SettingChoices(offered.map { it.title }, at, lay = ChoiceRow.FLOW, fonts = fonts, onPick = pick) }
}
