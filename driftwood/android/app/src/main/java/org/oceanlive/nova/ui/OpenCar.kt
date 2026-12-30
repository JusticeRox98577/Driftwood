package org.oceanlive.nova.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.delay
import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.icc.BackgroundCar
import org.oceanlive.nova.icc.DriveSide
import org.oceanlive.nova.icc.HeadUnit
import org.oceanlive.nova.icc.LowTire
import org.oceanlive.nova.icc.LowTire.Wheel
import org.oceanlive.nova.icc.OpenParts
import org.oceanlive.nova.icc.OpenParts.Part
import org.oceanlive.nova.icc.OpenWatch

/** What is open and which tire the car means, for the pages: [parts] from icc/OpenParts.kt, [wheels] to look at, [tires] in words ("–": not known). */
internal class OpenShown(val parts: OpenParts.Now, val wheels: List<Wheel>, val tires: String) {
    val words: String get() = OpenParts.words(parts) ?: "–"
    /** Whether the wheel that is meant is known by the car's lamps alone, which nobody has compared with a car yet. */
    val wheelSettled: Boolean get() = OpenParts.CONFIRMED || wheels.isEmpty()
    /** Which tire, marked while that isn't settled; null: none is meant. */
    val wheelWords: String? get() = LowTire.words(wheels)?.let { OwnerPreview.guess(it, wheelSettled) }
    /** Said with the picture of the car. */
    val spoken: String get() = listOfNotNull(OpenParts.words(parts), wheelWords).joinToString("") { ". $it" }
}

/** The picture tests' own car. */
internal var openPreview: OpenShown? by mutableStateOf(null)

/** Pure: the tires in words. The car warns, or its lamps are dark, or nobody knows: dark lamps are "No warning", never "OK". */
internal object OpenTires {
    /** The wheels to look at: those whose lamp is lit, and where something measures them those that are low. */
    fun wheels(lamps: LowTire.Lamps, sig: Map<String, Double>): List<Wheel> {
        val low = listOf(CarKeys.TIRE_FL, CarKeys.TIRE_FR, CarKeys.TIRE_RL, CarKeys.TIRE_RR).map { TireText.low(sig[it]) }
        return Wheel.entries.filter { it in lamps.wheels || low[it.ordinal] }
    }

    fun words(lamps: LowTire.Lamps, sig: Map<String, Double>, linkUp: Boolean): String = LowTire.words(wheels(lamps, sig)) ?: when {
        lamps.warns || sig[HeadUnit.TIRE_WARNING] == 1.0 -> TireText.CHECK
        TireText.hasPressures(sig) -> TireText.onCar(sig) ?: "–"
        lamps.dark || TireText.warning(sig, linkUp) == false -> "No warning"
        else -> "–"
    }
}

/**
 * What is open and which tire is meant, as the screens have it: the quick readings of a stop or of the Car page
 * (icc/OpenWatch.kt), else what the pages read anyway (LiveCarData).
 */
@Composable
internal fun rememberOpen(): OpenShown {
    openPreview?.let { return it }
    val sig = rememberCarSignals()
    val live = rememberLiveCar()
    val quick by OpenWatch.engine.raws.collectAsState()
    val seen by OpenWatch.engine.seen.collectAsState()
    val hub by org.oceanlive.nova.Hub.state.collectAsState()
    // (not a doggy window's scale: its position and status are read at different moments here, together in OpenWatch)
    LaunchedEffect(live) { if (live.isNotEmpty()) OpenWatch.engine.learn { p -> if (p.status == null) live[p.prop]?.raw else null } }
    // the tire lamps are read every half minute; and quick readings nobody renews any more have to go
    var lamps by remember { mutableStateOf(LowTire.Lamps()) }
    WhileShown { while (true) { lamps = LowTire.of(BackgroundCar.TIRE_LAMPS.map { BackgroundCar.raw(it) }); OpenWatch.engine.trim(); delay(5_000) } }
    return remember(sig, live, quick, seen, lamps, hub.linkUp) {
        OpenShown(OpenParts.now(seen) { p -> quick[p] ?: OpenParts.raw(p) { live[it]?.raw } }, OpenTires.wheels(lamps, sig), OpenTires.words(lamps, sig, hub.linkUp))
    }
}

/** The open windows and roof and which tire, over the car's picture of [width] x [height]. Its open doors and trunk are in the picture (ui/CarTop.kt). */
@Composable
internal fun OpenOverlay(shown: OpenShown, width: Dp, height: Dp, modifier: Modifier = Modifier) {
    if (shown.parts.open.isEmpty() && shown.wheels.isEmpty()) return
    val rhd = DriveSide.flow(LocalContext.current).collectAsState().value == true
    val day = Stock.on && Themes.current.palette.light
    val glass = rememberGlassRoof()
    Spacer(modifier.size(width, height).drawBehind {
        drawIntoCanvas { OpenShapes.draw(it.nativeCanvas, 0f, 0f, size.width, size.height, shown.parts.open, shown.wheels, rhd, day, shown.parts.amount, glass) }
    })
}

/** The car from above with what is open lit and the tire that is meant in amber. */
@Composable
internal fun OpenCar(shown: OpenShown?, width: Dp, height: Dp, modifier: Modifier = Modifier) {
    val says = "Your car" + shown?.spoken.orEmpty()
    CarFromAbove(shown, width, height, modifier.semantics { contentDescription = says })
}

/**
 * Where the parts are on our picture of the car (res/drawable-nodpi/car_top.webp), as shares of its width and length from its
 * left front corner, and how an open window or roof and a tire look. Drawn on Android's own canvas, so that a page and the card
 * (icc/OpenCard.kt) show the same.
 */
internal object OpenShapes {
    /** The picture's width for its length. */
    const val WIDE = 277f / 620f

    private const val OPEN_NIGHT = 0xFFA4ABD6
    private const val OPEN_DAY = 0xFF8187BF
    private const val AMBER = 0xFFFFB200

    /** The left side's glass; the right side is its mirror image. */
    val GLASS: Map<Part, FloatArray> = mapOf(
        Part.FRONT_LEFT to floatArrayOf(.134f, .368f, .161f, .381f, .182f, .442f, .191f, .488f, .193f, .539f, .143f, .543f, .137f, .473f),
        Part.REAR_LEFT to floatArrayOf(.141f, .577f, .191f, .577f, .199f, .583f, .200f, .704f, .179f, .721f, .166f, .722f, .144f, .665f),
        Part.SMALL_LEFT to floatArrayOf(.173f, .766f, .181f, .760f, .202f, .745f, .202f, .821f, .184f, .834f, .173f, .773f),
        Part.REAR_WINDOW to floatArrayOf(.245f, .918f, .380f, .927f, .500f, .930f, .620f, .927f, .755f, .918f, .762f, .930f, .682f, .938f, .500f, .945f, .319f, .938f, .238f, .930f),
        Part.ROOF to floatArrayOf(.245f, .440f, .755f, .440f, .755f, .633f, .245f, .633f),
    )
    /** The same glass where its door, or the trunk, stands open. */
    val SWUNG: Map<Part, FloatArray> = mapOf(
        Part.FRONT_LEFT to floatArrayOf(-.307f, .426f, .032f, .338f, .018f, .356f, -.116f, .402f, -.182f, .421f, -.264f, .442f, -.283f, .445f),
        Part.REAR_LEFT to floatArrayOf(-.179f, .622f, -.065f, .598f, .126f, .573f, .139f, .597f, .125f, .601f, -.123f, .631f, -.150f, .631f),
        Part.REAR_WINDOW to floatArrayOf(.231f, .947f, .256f, .903f, .269f, .898f, .733f, .898f, .747f, .906f, .771f, .947f),
    )
    private val MIRROR = mapOf(Part.FRONT_RIGHT to Part.FRONT_LEFT, Part.REAR_RIGHT to Part.REAR_LEFT, Part.SMALL_RIGHT to Part.SMALL_LEFT)

    /** The colour of what is open, on a dark page or a light one ([day]). */
    fun lit(day: Boolean): Int = (if (day) OPEN_DAY else OPEN_NIGHT).toInt()

    /** Pure: what stands open with [p] in it, as [CarTop] has it; 0: nothing does. */
    private fun holder(p: Part): Int = when (p) {
        Part.FRONT_LEFT -> CarTop.FL; Part.FRONT_RIGHT -> CarTop.FR; Part.REAR_LEFT -> CarTop.RL; Part.REAR_RIGHT -> CarTop.RR
        Part.REAR_WINDOW -> CarTop.TRUNK
        else -> 0
    }

    /** Pure: whether [p] is on the left of the car. The driver's door is where the wheel is ([rhd]: on the right). */
    fun left(p: Part, rhd: Boolean): Boolean = when (p) {
        Part.DRIVER_DOOR -> !rhd
        Part.PASSENGER_DOOR -> rhd
        else -> "LEFT" in p.name
    }

    /** [glass]: the roof is a plain pane, which can't stand open. */
    fun draw(c: Canvas, x: Float, y: Float, w: Float, h: Float, open: List<Part>, wheels: List<Wheel>, rhd: Boolean, day: Boolean,
             amount: Map<Part, Float> = emptyMap(), glass: Boolean = false) {
        val lit = lit(day)
        val doors = CarTop.open(open, rhd)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = w * .018f; strokeJoin = Paint.Join.ROUND; color = lit }
        fun soft(colour: Int, alpha: Int) = (colour and 0xFFFFFF) or (alpha shl 24)
        fun shape(at: FloatArray, mirror: Boolean) = Path().apply {
            for (i in at.indices step 2) { val px = x + (if (mirror) 1 - at[i] else at[i]) * w; val py = y + at[i + 1] * h; if (i == 0) moveTo(px, py) else lineTo(px, py) }
            close()
        }
        for (p in open) if (!glass || p != Part.ROOF) when (p.kind) {
            OpenParts.Kind.DOOR, OpenParts.Kind.TRUNK -> {}            // the picture itself has them ([CarTop])
            else -> {
                val at = MIRROR[p] ?: p
                val s = shape((if (doors and holder(p) != 0) SWUNG[at] else null) ?: GLASS.getValue(at), p in MIRROR)
                fill.color = if (p == Part.ROOF) soft(lit, 0x8C) else lit
                val part = amount[p]?.takeIf { it < OpenParts.ALL_DOWN }
                if (part == null) c.drawPath(s, fill) else {
                    // partly open: its outline, and as much of it filled as is open
                    val b = android.graphics.RectF().also { s.computeBounds(it, true) }
                    fill.color = soft(lit, 0x40); c.drawPath(s, fill)
                    c.save(); c.clipRect(b.left, b.bottom - b.height() * part.coerceAtLeast(.12f), b.right, b.bottom); fill.color = lit; c.drawPath(s, fill); c.restore()
                    c.drawPath(s, Paint(edge).apply { strokeWidth = w * .009f })
                }
                if (p == Part.ROOF) c.drawPath(s, edge)
            }
        }
        for (wheel in wheels) {
            val left = wheel == Wheel.FRONT_LEFT || wheel == Wheel.REAR_LEFT
            val front = wheel == Wheel.FRONT_LEFT || wheel == Wheel.FRONT_RIGHT
            val cx = x + (if (left) .070f else .930f) * w; val cy = y + (if (front) .203f else .798f) * h
            val rw = .075f * w; val rh = .062f * h
            fill.color = soft(AMBER.toInt(), 0x4D); c.drawRoundRect(cx - rw * 1.9f, cy - rh * 1.25f, cx + rw * 1.9f, cy + rh * 1.25f, rw * 1.6f, rw * 1.6f, fill)
            fill.color = AMBER.toInt(); c.drawRoundRect(cx - rw, cy - rh, cx + rw, cy + rh, rw * .7f, rw * .7f, fill)
        }
    }
}
