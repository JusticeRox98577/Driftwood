package org.oceanlive.nova.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/*
 * Galaxy: Driftwood's own space-opera look (NovaLooks.Galaxy), all original artwork drawn in code. A nebula and a
 * ringed planet drawn once, a few drifting star layers, glassy cards with a rim light, three glowing energy colours,
 * a short light-streak tab change (Park only) and, on May 4, a slanted greeting card in our own words.
 *
 * Cheap on the head unit's Atom: the still part is one offscreen layer (the Backdrop's), the moving part is ~50 dots
 * stepped 15 times a second and only with Motion effects on and the car in Park (still while driving); the streak is
 * 36 lines for 360 ms at ~30 fps; nothing runs while the screen is off or Driftwood is hidden (Compose's frame clock
 * stops with the activity).
 */

/** Settings, Theme, Galaxy theme. */
enum class GalaxyMode(val label: String) {
    OFF("Off"), ON("On"), MAY4("Only on May 4");

    companion object {
        val DEFAULT = MAY4
        fun parse(s: String?): GalaxyMode = entries.firstOrNull { it.name == s } ?: DEFAULT
    }
}

/** Pure: when Galaxy shows, and what follows from the owner's choices. Dates are the car's local dates. */
object GalaxySchedule {
    /** The local date at [epochMs] in [zone] (the head unit's time zone). */
    fun localDate(epochMs: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate()

    fun isMay4(d: LocalDate): Boolean = d.monthValue == 5 && d.dayOfMonth == 4

    /**
     * Whether Galaxy shows on [today]: always when On, never when Off; with "Only on May 4", on May 4 unless the owner
     * turned it off that very day ([offOn], the date of "Not today" or of picking another look).
     */
    fun active(mode: GalaxyMode, today: LocalDate, offOn: LocalDate?): Boolean = when (mode) {
        GalaxyMode.OFF -> false
        GalaxyMode.ON -> true
        GalaxyMode.MAY4 -> isMay4(today) && offOn != today
    }

    /** The look on screen: Galaxy while [active], otherwise the owner's own saved look [chosen], untouched. */
    fun lookName(chosen: String, mode: GalaxyMode, today: LocalDate, offOn: LocalDate?): String =
        if (active(mode, today, offOn)) NovaLooks.Galaxy.name else chosen

    /**
     * The setting after the owner turns Galaxy away while it shows (picks another look, or "Back to my theme" / "Not
     * today"): it goes for the rest of today and the default schedule stays, so On becomes "Only on May 4" off today.
     */
    data class Pick(val mode: GalaxyMode, val offOn: LocalDate?)

    fun afterPick(mode: GalaxyMode, today: LocalDate, offOn: LocalDate?): Pick = when (mode) {
        GalaxyMode.ON, GalaxyMode.MAY4 -> Pick(GalaxyMode.MAY4, today)
        GalaxyMode.OFF -> Pick(GalaxyMode.OFF, offOn)
    }

    /** The May 4 greeting: on May 4 with Galaxy showing, in Park, once a year ([introYear]: the year it last showed). */
    fun introDue(active: Boolean, today: LocalDate, introYear: Int, parked: Boolean): Boolean =
        active && parked && isMay4(today) && introYear != today.year

    /** The star drift: only with Motion effects on and in Park (while driving the stars stand still). */
    fun driftAllowed(parked: Boolean, motion: Boolean): Boolean = parked && motion

    /** The tab change streak: Park only, Motion effects on, and not with the system's animations off (reduced motion). */
    fun streakAllowed(parked: Boolean, motion: Boolean, systemAnimScale: Float): Boolean = parked && motion && systemAnimScale > 0f

    /** How long the streak runs (ms): under 400. */
    const val STREAK_MS = 360

    /** The greeting's lines: our own words. */
    val INTRO_LINES = listOf("A long time ago, in a car not so far away…", "DRIFTWOOD", "Happy May the 4th.")
}

/** Galaxy's setting in prefs ("nova": galaxyMode, galaxyOffOn, galaxyIntroYear), and what it changes on screen. */
object GalaxyTheme {
    private const val MODE = "galaxyMode"
    private const val OFF_ON = "galaxyOffOn"
    private const val INTRO = "galaxyIntroYear"

    private var flow: kotlinx.coroutines.flow.MutableStateFlow<GalaxyMode>? = null
    private fun prefs(c: android.content.Context) = c.getSharedPreferences("nova", android.content.Context.MODE_PRIVATE)

    fun flow(c: android.content.Context): kotlinx.coroutines.flow.StateFlow<GalaxyMode> = flow
        ?: kotlinx.coroutines.flow.MutableStateFlow(GalaxyMode.parse(prefs(c).getString(MODE, null))).also { flow = it }

    private fun today(): LocalDate = GalaxySchedule.localDate(System.currentTimeMillis(), ZoneId.systemDefault())
    private fun offOn(c: android.content.Context): LocalDate? =
        prefs(c).getString(OFF_ON, null)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    fun mode(c: android.content.Context): GalaxyMode = GalaxyMode.parse(prefs(c).getString(MODE, null))

    /** Whether Galaxy shows now (read once a minute by NovaTheme, and when the app starts). */
    fun activeNow(c: android.content.Context): Boolean = GalaxySchedule.active(mode(c), today(), offOn(c))

    fun setMode(c: android.content.Context, m: GalaxyMode) {
        // picking "Only on May 4" (or On) on purpose undoes an earlier "Not today"
        prefs(c).edit().putString(MODE, m.name).also { if (m != GalaxyMode.OFF) it.remove(OFF_ON) }.apply()
        (flow(c) as kotlinx.coroutines.flow.MutableStateFlow<GalaxyMode>).value = m
        Themes.galaxyChanged(activeNow(c))
    }

    /** "Not today" / "Back to my theme": the owner's look until tomorrow, whether Galaxy was On or "Only on May 4". */
    fun notToday(c: android.content.Context) {
        stepAside(c)
        Themes.galaxyChanged(activeNow(c))
    }

    /** The owner picked a look in Settings, Theme while Galaxy showed (Themes.set). */
    fun ownerPickedLook(c: android.content.Context) = stepAside(c)

    private fun stepAside(c: android.content.Context) {
        val p = GalaxySchedule.afterPick(mode(c), today(), offOn(c))
        prefs(c).edit().putString(MODE, p.mode.name).putString(OFF_ON, p.offOn?.toString()).apply()
        flow?.value = p.mode
    }

    fun introDue(c: android.content.Context, parked: Boolean): Boolean =
        GalaxySchedule.introDue(activeNow(c), today(), prefs(c).getInt(INTRO, 0), parked)

    fun introShown(c: android.content.Context) { prefs(c).edit().putInt(INTRO, today().year).apply() }

    /** The system's animator scale (0: the owner turned animations off, a reduced-motion setting). */
    fun systemAnimScale(c: android.content.Context): Float = runCatching {
        android.provider.Settings.Global.getFloat(c.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    }.getOrDefault(1f)
}

// ---------------------------------------------------------------------------------------------------------------------
// The background (Backdrop, FunBackdrops' still and moving parts)
// ---------------------------------------------------------------------------------------------------------------------

private const val TAU = (2 * PI).toFloat()

/** A fixed pseudo-random number in 0..1 for (i, salt): the same stars and streaks every time. */
private fun grnd(i: Int, salt: Int): Float {
    var x = i * 374761393 + salt * 668265263
    x = (x xor (x ushr 13)) * 1274126177
    x = x xor (x ushr 16)
    return (x and 0xFFFFFF) / 16777215f
}

private fun gfrac(x: Float) = x - kotlin.math.floor(x)

/** The planet: centre and radius as shares of the screen (lower right, mostly behind the cards). */
private const val PLANET_X = .9f
private const val PLANET_Y = .9f
private const val PLANET_R = .26f
/** The planet's lit side, at its brightest: the panel colour this far toward the accent. */
internal const val PLANET_LIT = .16f
/** The far nebula's purple core. */
internal val NEBULA = Color(0xFF8A4DFF)

/** The still picture, drawn once into the Backdrop's offscreen layer: deep space, the nebula, far stars, a planet. */
internal fun DrawScope.drawGalaxyStill(look: NovaLook, unit: Float) {
    val p = look.palette
    val w = size.width; val h = size.height
    drawRect(Brush.verticalGradient(listOf(p.deep, lerp(p.deep, p.navy, .9f))))
    fun cloud(cx: Float, cy: Float, r: Float, c: Color) =
        drawCircle(Brush.radialGradient(listOf(c, Color.Transparent), center = Offset(cx, cy), radius = r), radius = r, center = Offset(cx, cy))
    // the nebula: a purple veil with a blue heart, and a fainter wisp low on the left
    cloud(w * .64f, h * .3f, w * .4f, p.glowB)
    cloud(w * .74f, h * .24f, w * .22f, p.glowA)
    cloud(w * .16f, h * .82f, w * .3f, p.glowA.copy(alpha = p.glowA.alpha * .7f))
    // far stars: tiny, faint, fixed
    for (i in 0 until 120) {
        val s = (.8f + grnd(i, 3)) * unit
        drawRect(p.line.copy(alpha = .1f + .3f * grnd(i, 4)), Offset(grnd(i, 1) * w, grnd(i, 2) * h), Size(s, s))
    }
    // a ringed planet, dark, lit from the upper left with a thin cold rim
    val r = h * PLANET_R
    val c = Offset(w * PLANET_X, h * PLANET_Y)
    drawCircle(Brush.radialGradient(listOf(lerp(p.panel, p.accent, PLANET_LIT), p.navy, p.deep),
        center = Offset(c.x - r * .45f, c.y - r * .45f), radius = r * 1.6f), radius = r, center = c)
    drawArc(p.accent.copy(alpha = .5f), 150f, 120f, false, Offset(c.x - r, c.y - r), Size(2 * r, 2 * r), style = Stroke(1.5f * unit))
    rotate(-14f, c) {
        drawOval(p.line.copy(alpha = .16f), Offset(c.x - r * 1.7f, c.y - r * .32f), Size(r * 3.4f, r * .64f), style = Stroke(1.2f * unit))
    }
    // a small far moon
    drawCircle(lerp(p.panel, p.line, .1f), radius = 6f * unit, center = Offset(w * .3f, h * .2f))
    drawArc(p.line.copy(alpha = .35f), 160f, 100f, false, Offset(w * .3f - 6f * unit, h * .2f - 6f * unit), Size(12f * unit, 12f * unit), style = Stroke(unit))
}

/** Stars per layer (far to near): about 50 dots in all. */
private val GALAXY_STARS = intArrayOf(26, 16, 8)

/**
 * The drifting stars at loop phase [t] (0..1, seamless): far ones small and slow, near ones bigger and faster, a few
 * tinted in the look's energy colours. Plain circles in solid colours (no allocation per frame).
 */
internal fun DrawScope.drawGalaxyMoving(look: NovaLook, t: Float, unit: Float) {
    val p = look.palette
    val w = size.width; val h = size.height
    val tints = look.accents
    for (layer in 0..2) {
        val speed = (layer + 1).toFloat()
        val r = (.8f + .55f * layer) * unit
        val a = .35f + .25f * layer
        for (i in 0 until GALAXY_STARS[layer]) {
            val x = gfrac(grnd(i, 70 + layer) - t * speed) * w
            val y = grnd(i, 80 + layer) * h
            val c = if (i % 6 == 0 && tints.isNotEmpty()) tints[(i / 6) % tints.size] else p.line
            drawCircle(c.copy(alpha = a * (.6f + .4f * grnd(i, 90 + layer))), radius = r, center = Offset(x, y))
        }
    }
}

/** For ThemeTest (backdropLights): the brightest colours Galaxy's still picture shows under text. */
internal fun galaxyLights(look: NovaLook): List<Pair<String, Color>> {
    val p = look.palette
    val veil = p.glowB.over(lerp(p.deep, p.navy, .5f))
    return listOf(
        "the nebula's veil" to veil,
        "the nebula's heart" to p.glowA.over(veil),
        "the planet's lit side" to lerp(p.panel, p.accent, PLANET_LIT),
    )
}

/** Whether the stars may drift now (Backdrop): in Park only. */
@Composable
internal fun galaxyDrifts(motion: Boolean): Boolean {
    if (!motion) return false
    val parked by rememberParked()
    return GalaxySchedule.driftAllowed(parked, motion)
}

// ---------------------------------------------------------------------------------------------------------------------
// The tab change streak
// ---------------------------------------------------------------------------------------------------------------------

private const val STREAKS = 36
private val STREAK_ANGLE = FloatArray(STREAKS) { (it + grnd(it, 101) * .8f) / STREAKS * TAU }
private val STREAK_START = FloatArray(STREAKS) { .05f + .25f * grnd(it, 102) }
private val STREAK_LEN = FloatArray(STREAKS) { .25f + .45f * grnd(it, 103) }

/**
 * A brief light-streak burst from the middle of the page when the tab changes (≤ 400 ms): only with Galaxy showing,
 * in Park, with Motion effects on and the system's animations on. Draws nothing the rest of the time.
 */
@Composable
fun GalaxyTabStreak(key: Any, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val motion = LocalMotion.current
    val parked by rememberParked()
    val look = LocalNovaLook.current
    val t = remember { mutableFloatStateOf(1f) }
    var first by remember { mutableStateOf(true) }
    LaunchedEffect(key) {
        if (first) { first = false; return@LaunchedEffect }
        if (!GalaxySchedule.streakAllowed(parked, motion, GalaxyTheme.systemAnimScale(context))) return@LaunchedEffect
        val start = withFrameMillis { it }
        t.floatValue = 0f
        while (t.floatValue < 1f) {
            kotlinx.coroutines.delay(33)   // ~30 fps is plenty for a third of a second
            t.floatValue = withFrameMillis { ms -> ((ms - start) / GalaxySchedule.STREAK_MS.toFloat()).coerceIn(0f, 1f) }
        }
    }
    val running by remember { derivedStateOf { t.floatValue < 1f } }
    if (running) Canvas(modifier) { drawStreak(look, t.floatValue) }
}

/** The streak at progress [k] (0..1): lines racing outward from the middle, brightest halfway. */
internal fun DrawScope.drawStreak(look: NovaLook, k: Float) {
    val c = Offset(size.width / 2, size.height / 2)
    val reach = maxOf(size.width, size.height) * .75f
    val fade = sin(PI.toFloat() * k)
    val tints = look.accents.ifEmpty { listOf(look.palette.accent) }
    for (i in 0 until STREAKS) {
        val r0 = reach * (STREAK_START[i] + k * .9f)
        val r1 = r0 + reach * STREAK_LEN[i] * (.3f + k)
        val dx = cos(STREAK_ANGLE[i]); val dy = sin(STREAK_ANGLE[i])
        val col = if (i % 4 == 0) tints[(i / 4) % tints.size] else look.palette.line
        drawLine(col.copy(alpha = .7f * fade), Offset(c.x + dx * r0, c.y + dy * r0), Offset(c.x + dx * r1, c.y + dy * r1),
            strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
    }
}

// ---------------------------------------------------------------------------------------------------------------------
// The May 4 greeting
// ---------------------------------------------------------------------------------------------------------------------

/**
 * Shows the May 4 greeting once a year, on the first open that day in Park, only with Galaxy showing; it goes the
 * moment the car leaves Park and never shows while driving. Only in the real Driftwood (not the floating window).
 */
@Composable
fun GalaxyIntroHost() {
    val context = LocalContext.current
    val parked by rememberParked()
    var showing by remember { mutableStateOf(false) }
    // also when Galaxy comes on while the car stays in Park (midnight, or turned On in Settings)
    val galaxyUp = Themes.current.name == NovaLooks.Galaxy.name
    LaunchedEffect(parked, galaxyUp) {
        if (!parked) { showing = false; return@LaunchedEffect }
        if (!showing && galaxyUp && GalaxyTheme.introDue(context, parked)) showing = true
    }
    // the year's greeting is used up only when the owner answers it (leaving Park first brings it back next time)
    if (showing && parked) GalaxyIntroCard(
        onDone = { showing = false; GalaxyTheme.introShown(context) },
        onNotToday = { showing = false; GalaxyTheme.introShown(context); GalaxyTheme.notToday(context) },
    )
}

/** The greeting: our own words on a slanted card in perspective, an energy stroke, and two buttons. Still (no crawl). */
@Composable
fun GalaxyIntroCard(onDone: () -> Unit, onNotToday: () -> Unit, modifier: Modifier = Modifier) {
    val look = NovaLooks.Galaxy
    val p = look.palette
    val (lead, title, wish) = GalaxySchedule.INTRO_LINES
    // nearly opaque (Home must not show through the words); the scrim eats touches without being a button for TalkBack
    Box(modifier.fillMaxSize().background(p.deep.copy(alpha = .97f)).pointerInput(Unit) {
        awaitPointerEventScope { while (true) awaitPointerEvent() }
    }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) { drawGalaxyMoving(look, .2f, 1.dp.toPx()) }
        Column(Modifier.widthIn(max = 900.dp).padding(horizontal = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(
                Modifier.fillMaxWidth().graphicsLayer {
                    rotationX = 34f
                    cameraDistance = 9f * density
                    transformOrigin = TransformOrigin(.5f, 1f)
                }.semantics { contentDescription = "$lead $title. $wish" },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(lead, fontFamily = SpaceGrotesk, fontStyle = FontStyle.Italic, fontSize = 30.sp, color = p.accent, textAlign = TextAlign.Center)
                Spacer(Modifier.height(18.dp))
                Text(title, fontFamily = SpaceGrotesk, fontWeight = FontWeight.SemiBold, fontSize = 96.sp, letterSpacing = 14.sp,
                    color = p.ink, textAlign = TextAlign.Center, maxLines = 1)
                Spacer(Modifier.height(10.dp))
                Text(wish, fontFamily = SpaceGrotesk, fontSize = 40.sp, color = p.muted, textAlign = TextAlign.Center)
            }
            // three energy strokes under the card
            Canvas(Modifier.padding(top = 28.dp).width(520.dp).height(24.dp)) {
                val tints = look.accents
                for ((i, c) in tints.withIndex()) {
                    val y = size.height * (i + .5f) / tints.size
                    val x0 = size.width * (.1f + .08f * i); val x1 = size.width * (.9f - .08f * i)
                    drawLine(c.copy(alpha = .25f), Offset(x0, y), Offset(x1, y), 7.dp.toPx(), cap = StrokeCap.Round)
                    drawLine(c, Offset(x0, y), Offset(x1, y), 2.dp.toPx(), cap = StrokeCap.Round)
                }
            }
            Row(Modifier.padding(top = 28.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                Box(Modifier.press(onClick = onDone).heightIn(min = ChipHeight).background(p.accent, PillShape).padding(horizontal = 34.dp),
                    contentAlignment = Alignment.Center) {
                    Text("Let's go", fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Lead, color = p.onAccent)
                }
                Box(Modifier.press(onClick = onNotToday).heightIn(min = ChipHeight).edge(1.5.dp, p.edgeHi, PillShape).padding(horizontal = 30.dp),
                    contentAlignment = Alignment.Center) {
                    Text("Back to my theme", fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Lead, color = p.ink)
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------------------------------
// Settings, Theme, Galaxy theme
// ---------------------------------------------------------------------------------------------------------------------

/** Off / On / Only on May 4 (the default), a miniature, and "Not today" while May 4 has it on. */
@Composable
fun GalaxySettings() {
    val context = LocalContext.current
    val mode by GalaxyTheme.flow(context).collectAsState()
    if (Stock.on) {
        StockSetting("Galaxy theme", "Deep space and drifting stars, for May 4 or any day") {
            StockChoices(GalaxyMode.entries.map { it.label }, setOf(mode.ordinal)) { GalaxyTheme.setMode(context, GalaxyMode.entries[it]) }
        }
        return
    }
    Row(Modifier.fillMaxWidth().padding(top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
        ThemeMiniature(NovaLooks.Galaxy, Modifier.width(196.dp).height(116.dp))
        Column(Modifier.weight(1f).padding(start = 18.dp)) {
            RowTitle("Galaxy theme", fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Lead, color = NovaColors.Ink)
            Text("Deep space, drifting stars and glowing energy accents. \"Only on May 4\" puts it on for the day and brings " +
                "your own theme back on May 5. Picking a theme above while it shows turns it off for the day.",
                color = NovaColors.Muted, fontSize = NovaType.Secondary)
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (m in GalaxyMode.entries) ChoiceChip(m.label, m == mode, role = Role.RadioButton) { GalaxyTheme.setMode(context, m) }
            }
            if (mode != GalaxyMode.OFF && Themes.current.name == NovaLooks.Galaxy.name) {
                Box(Modifier.padding(top = 10.dp).press { GalaxyTheme.notToday(context) }.heightIn(min = ChipHeight)
                    .edge(1.dp, NovaColors.Edge, PillShape).padding(horizontal = 22.dp), contentAlignment = Alignment.Center) {
                    Text("Not today", fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Body, color = NovaColors.Ink)
                }
            }
        }
    }
}
