package org.oceanlive.nova.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.foundation.layout.Box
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

/** What is open and which tire, over the car's picture ([StockPic.CAR_TOP]) of [width] x [height]; doors reach out of it at the sides. */
@Composable
internal fun OpenOverlay(shown: OpenShown, width: Dp, height: Dp, modifier: Modifier = Modifier) {
    if (shown.parts.open.isEmpty() && shown.wheels.isEmpty()) return
    val rhd = DriveSide.flow(LocalContext.current).collectAsState().value == true
    val day = Stock.on && Themes.current.palette.light
    Spacer(modifier.size(width, height).drawBehind {
        drawIntoCanvas { OpenShapes.draw(it.nativeCanvas, 0f, 0f, size.width, size.height, shown.parts.open, shown.wheels, rhd, day, shown.parts.amount) }
    })
}

/** The car from above with what is open lit and the tire that is meant in amber. */
@Composable
internal fun OpenCar(shown: OpenShown?, width: Dp, height: Dp, modifier: Modifier = Modifier) {
    Box(modifier.size(width, height)) {
        StockPicture(StockPic.CAR_TOP, width, height, description = "Your car" + shown?.spoken.orEmpty())
        // the picture stands whole and in the middle of its place
        if (shown != null) { val w = minOf(width, height * OpenShapes.WIDE); OpenOverlay(shown, w, w / OpenShapes.WIDE, Modifier.align(androidx.compose.ui.Alignment.Center)) }
    }
}

/**
 * Where the parts are on our picture of the car (res/drawable-nodpi/car_top.webp), as shares of its width and length from its
 * left front corner, and how an open one looks. Drawn on Android's own canvas, so that a page and the card (icc/OpenCard.kt)
 * show the same.
 */
internal object OpenShapes {
    /** The picture's width for its length. */
    const val WIDE = 277f / 620f

    private const val OPEN_NIGHT = 0xFFA4ABD6
    private const val OPEN_DAY = 0xFF8187BF
    private const val AMBER = 0xFFFFB200

    /** The left side's glass; the right side is its mirror image. */
    val GLASS: Map<Part, FloatArray> = mapOf(
        Part.FRONT_LEFT to floatArrayOf(.125f, .355f, .160f, .345f, .203f, .470f, .203f, .557f, .127f, .537f),
        Part.REAR_LEFT to floatArrayOf(.130f, .580f, .203f, .580f, .205f, .703f, .183f, .726f, .145f, .682f),
        Part.SMALL_LEFT to floatArrayOf(.170f, .738f, .200f, .762f, .212f, .820f, .185f, .836f, .163f, .760f),
        Part.REAR_WINDOW to floatArrayOf(.245f, .908f, .755f, .908f, .810f, .925f, .680f, .950f, .500f, .957f, .320f, .950f, .190f, .925f),
        Part.ROOF to floatArrayOf(.235f, .480f, .765f, .480f, .765f, .738f, .235f, .738f),
    )
    private val MIRROR = mapOf(Part.FRONT_RIGHT to Part.FRONT_LEFT, Part.REAR_RIGHT to Part.REAR_LEFT, Part.SMALL_RIGHT to Part.SMALL_LEFT)

    /** A door: where its hinge is, and how long it is. */
    private class Door(val x: Float, val y: Float, val long: Float)
    private val FRONT_DOOR = Door(.070f, .370f, .200f)
    private val REAR_DOOR = Door(.075f, .580f, .150f)
    /** How far a door stands open, in degrees, and how thick it is drawn (of the car's width). */
    private const val AJAR = 36f
    private const val THICK = .050f

    /** Pure: whether [p] is on the left of the car. The driver's door is where the wheel is ([rhd]: on the right). */
    fun left(p: Part, rhd: Boolean): Boolean = when (p) {
        Part.DRIVER_DOOR -> !rhd
        Part.PASSENGER_DOOR -> rhd
        else -> "LEFT" in p.name
    }

    fun draw(c: Canvas, x: Float, y: Float, w: Float, h: Float, open: List<Part>, wheels: List<Wheel>, rhd: Boolean, day: Boolean,
             amount: Map<Part, Float> = emptyMap()) {
        val lit = (if (day) OPEN_DAY else OPEN_NIGHT).toInt()
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = w * .018f; strokeJoin = Paint.Join.ROUND; color = lit }
        fun soft(colour: Int, alpha: Int) = (colour and 0xFFFFFF) or (alpha shl 24)
        fun shape(at: FloatArray, mirror: Boolean) = Path().apply {
            for (i in at.indices step 2) { val px = x + (if (mirror) 1 - at[i] else at[i]) * w; val py = y + at[i + 1] * h; if (i == 0) moveTo(px, py) else lineTo(px, py) }
            close()
        }
        for (p in open) when (p.kind) {
            OpenParts.Kind.DOOR -> {
                val d = if (p == Part.DRIVER_DOOR || p == Part.PASSENGER_DOOR) FRONT_DOOR else REAR_DOOR
                val left = left(p, rhd)
                val hx = x + (if (left) d.x else 1 - d.x) * w; val hy = y + d.y * h
                val t = THICK * w; val long = d.long * h
                // the opening it leaves, then the door itself, swung out on its front edge
                fill.color = soft(lit, 0x66)
                c.drawRoundRect(hx - t, hy, hx + t, hy + long, t, t, fill)
                c.save(); c.rotate(if (left) AJAR else -AJAR, hx, hy)
                fill.color = lit
                c.drawRoundRect(hx - t / 2, hy, hx + t / 2, hy + long, t / 2, t / 2, fill)
                c.restore()
            }
            OpenParts.Kind.TRUNK -> {
                // the tailgate from above: it stands out behind the car
                val s = shape(floatArrayOf(.130f, .915f, .870f, .915f, .850f, 1.050f, .150f, 1.050f), false)
                fill.color = soft(lit, 0x73); c.drawPath(s, fill); c.drawPath(s, edge)
            }
            else -> {
                val s = shape(GLASS.getValue(MIRROR[p] ?: p), p in MIRROR)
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
            val cx = x + (if (left) .040f else .960f) * w; val cy = y + (if (front) .215f else .785f) * h
            val rw = .075f * w; val rh = .062f * h
            fill.color = soft(AMBER.toInt(), 0x4D); c.drawRoundRect(cx - rw * 1.9f, cy - rh * 1.25f, cx + rw * 1.9f, cy + rh * 1.25f, rw * 1.6f, rw * 1.6f, fill)
            fill.color = AMBER.toInt(); c.drawRoundRect(cx - rw, cy - rh, cx + rw, cy + rh, rw * .7f, rw * .7f, fill)
        }
    }
}
