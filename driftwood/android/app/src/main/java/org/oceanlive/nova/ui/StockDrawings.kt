package org.oceanlive.nova.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.PathParser
import org.oceanlive.nova.cluster.Telltale
import org.oceanlive.nova.icc.StripIcons

/*
 * What stands in each place of the Stock look when its picture can't be had from the car (ui/StockArt.kt): one missing
 * picture is drawn here and nothing else changes. First a build's own backup drawings, if it brings some
 * (ui/BackupDrawings.kt); else the icons Driftwood has anyway (ui/Icons.kt, icc/StripIcons.kt), as large as the picture and
 * in the look's own thin lines; the plain shapes (the lit key, the bars and arcs of the radios, the glows) are drawn right
 * here. There is no icon for the dashboard and the seats: the climate page's controls stand on its plain ground then. Home
 * carries Driftwood's own mark. All in dp.
 */

/** A path in dp, read on first use (a Path needs Android's graphics, which the plain unit tests don't load). */
private class Lines(private val d: String) {
    val path: Path by lazy { PathParser().parsePathString(d).toPath() }
}

private val RUNE = Lines("M2 9.6L21.6 28L12 36.6V1.4L21.6 10L2 28.4")
private val NOTE = Lines("M36 60V30L58 22.6V52.5")
private val NOTE_HEADS = Lines("M36 60.5a5.5 5.5 0 1 1-11 0a5.5 5.5 0 1 1 11 0M58 53a5.5 5.5 0 1 1-11 0a5.5 5.5 0 1 1 11 0")

/** The menu's handset, a slim one with round ends, 45 x 45. */
private val HANDSET = Lines("M9.1 1.3C13 1.3 17.4 6.2 17 9.6C16.7 12.2 12.6 12.8 12.6 15.4C12.6 19.5 24.6 32.6 30 32.6C32.2 32.6 32.8 28 35.6 28C39 28 43.8 32.8 43.8 36C43.8 39.8 38.4 43.8 34.6 43.8C22 43.8 1.3 23 1.3 10.2C1.3 5.6 5.2 1.3 9.1 1.3Z")

/** Drawn at [w] x [h] dp, as big as fits, in the middle; [block] works in dp. */
private inline fun DrawScope.dp(w: Float, h: Float, crossinline block: DrawScope.() -> Unit) {
    val s = minOf(size.width / w, size.height / h)
    translate((size.width - w * s) / 2, (size.height - h * s) / 2) { scale(s, s, Offset.Zero) { block() } }
}

private fun line(w: Float) = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round)

/** One of Driftwood's icons in the middle of a place of [placeW] x [placeH] dp, what is seen of it as large as [w] x [h] hold, in lines of [weight]. */
private fun DrawScope.icon(icon: NovaIcon, placeW: Float, placeH: Float, w: Float, h: Float, ink: Color, weight: Float = LINE) {
    val s = minOf(size.width / placeW, size.height / placeH)
    fitted(icon.path, icon.filled, Rect(Offset((size.width - w * s) / 2, (size.height - h * s) / 2), Size(w * s, h * s)), ink, weight * s)
}

/** A menu icon, [w] x [h] dp, in the middle of its key. */
private fun DrawScope.menuIcon(icon: NovaIcon, w: Float, h: Float, ink: Color) = icon(icon, 110f, 140f, w, h, ink)

/** [path] in the middle of [at], as large as it holds it with the lines' own width. */
private fun DrawScope.fitted(path: Path, filled: Boolean, at: Rect, ink: Color, weight: Float) {
    val b = path.getBounds()
    val round = if (filled) 0f else weight
    val k = minOf((at.width - round) / b.width, (at.height - round) / b.height)
    // (the path as large as it is seen: [atSize] says why)
    translate(at.center.x - b.center.x * k, at.center.y - b.center.y * k) { drawPath(atSize(path, k), ink, style = if (filled) Fill else line(weight)) }
}

/** The look's usual line. */
private const val LINE = 2.5f

/** One of the climate strip's own icons (icc/StripIcons.kt), in lines of [weight] dp. */
private inline fun DrawScope.stripIcon(ink: Color, weight: Float = LINE, draw: StripIcons.(android.graphics.Canvas, Paint) -> Unit) =
    StripIcons.draw(drawContext.canvas.nativeCanvas, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink.toArgb(); strokeWidth = weight })

/**
 * Draws what stands in for [pic], to fill the scope; [on]: its lit state. [tint] is only for the glows. A little heavier
 * than a picture to issue, and only issued when something about it changes (it is drawn in drawBehind of its own node).
 */
fun DrawScope.stockFallback(pic: StockPic, on: Boolean, c: StockColours, tint: Color? = null) {
    if (songKey(pic, c.ink)) return
    // the heated wheel is always the Ocean's own
    if (pic != StockPic.WHEEL_HEAT && BackupDrawings.own?.run { picture(pic, on, c, tint) } == true) return
    val day = c.ground.luminance() > .5f
    // an icon of the menu: white, black by day, and white again on the lit key
    val ink = if (on) c.onKey else c.ink
    when (pic) {
        StockPic.MENU_KEY -> if (on) dp(110f, 140f) { menuKey(c) }
        StockPic.HOME -> dp(110f, 140f) { translate(30f, 45f) { mark(ink) } }
        StockPic.NAV -> menuIcon(NovaIcon.NAVIGATE, 45f, 48f, ink)
        StockPic.MUSIC -> menuIcon(NovaIcon.MUSIC, 45f, 45f, ink)
        StockPic.PHONE -> dp(110f, 140f) { translate(32.5f, 47.5f) { drawPath(HANDSET.path, ink, style = line(LINE)) } }
        StockPic.CAR_FRONT -> menuIcon(NovaIcon.CAR_FRONT, 48f, 38f, ink)
        // the key opens the battery first
        StockPic.CAR -> menuIcon(NovaIcon.BOLT, 45f, 50f, ink)
        StockPic.APPS -> menuIcon(NovaIcon.APPS, 45f, 45f, ink)
        StockPic.COASTPLAY -> menuIcon(NovaIcon.SCREEN, 52f, 45f, ink)
        StockPic.CLIMATE -> menuIcon(NovaIcon.CLIMATE, 45f, 48f, ink)
        StockPic.SETTINGS -> menuIcon(NovaIcon.SETTINGS, 49f, 49f, ink)

        // the status bar has the driver's own letter instead, as soon as somebody is chosen (ui/StockStatusBar.kt)
        StockPic.PROFILE -> dp(40f, 40f) {
            drawCircle(c.ink, 18.5f, Offset(20f, 20f), style = Stroke(2.4f))
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif", Typeface.BOLD); textSize = 21f; textAlign = Paint.Align.CENTER; color = c.ink.toArgb() }
            drawContext.canvas.nativeCanvas.drawText("D", 20f, 27.5f, p)
        }
        StockPic.WIFI_0 -> wifi(0, c.ink)
        StockPic.WIFI_1 -> wifi(1, c.ink)
        StockPic.WIFI_2 -> wifi(2, c.ink)
        StockPic.WIFI_3 -> wifi(3, c.ink)
        StockPic.WIFI_FULL -> wifi(4, c.ink)
        StockPic.SIGNAL_0 -> bars(0, c.ink)
        StockPic.SIGNAL_2 -> bars(2, c.ink)
        StockPic.SIGNAL_3 -> bars(3, c.ink)
        StockPic.SIGNAL_4 -> bars(4, c.ink)
        StockPic.BLUETOOTH -> bluetooth(false, c.ink)
        StockPic.BLUETOOTH_ON -> bluetooth(true, c.ink)
        StockPic.AIRBAG_OFF, StockPic.AIRBAG_ON -> airbag(pic == StockPic.AIRBAG_ON, c)

        StockPic.POWER -> dp(80f, 80f) {
            drawCircle(if (on) c.on else c.control, 40f, Offset(40f, 40f))
            val i = if (on) c.onKey else c.ink
            drawArc(i, -52f, 284f, false, Offset(24.5f, 26f), Size(31f, 31f), style = line(3.2f))
            drawLine(i, Offset(40f, 21f), Offset(40f, 39f), 3.2f, StrokeCap.Round)
        }
        StockPic.RECIRC -> dp(44f, 30f) { stripIcon(c.ink) { a, p -> recirc(a, p, 22f, 15f, 38f, LINE) } }
        StockPic.WHEEL_HEAT -> dp(141f, 70f) {
            drawRoundRect(c.control, size = Size(141f, 70f), cornerRadius = CornerRadius(35f))
            stripIcon(if (on) c.heat else c.ink) { a, p -> wheelHeat(a, p, 70.5f, 36.5f, 50f) }
        }
        StockPic.AIR_FACE -> air(1, ink)
        StockPic.AIR_FACE_FLOOR -> air(2, ink)
        StockPic.AIR_FLOOR -> air(3, ink)
        StockPic.AIR_FLOOR_WINDOW -> air(4, ink)
        StockPic.AIR_WINDOW -> air(5, ink)
        StockPic.DEFROST -> icon(NovaIcon.DEFROST, 60f, 48f, 60f, 48f, ink)
        // no icon is a dashboard or a seat: the page's own ground
        StockPic.DASH, StockPic.SEATS -> {}
        StockPic.HOME_SEATS -> homeSeats(day)
        StockPic.GLOW_WINDOW -> tint?.let { t -> for ((x, r) in listOf(.24f to .2f, .5f to .22f, .76f to .2f)) glow(t, x, .55f, r, .48f) }
        StockPic.GLOW_LEFT, StockPic.GLOW_RIGHT -> tint?.let { glow(it, .5f, .5f, .48f, .42f) }

        StockPic.KNOB -> dp(100f, 100f) {
            drawCircle(c.control, 50f, Offset(50f, 50f))
            drawCircle(if (on) c.knobRing else c.faint, 48.7f, Offset(50f, 50f), style = Stroke(2.5f))
            val i = if (on) c.ink else c.ink.copy(alpha = .5f)
            stripIcon(i) { a, p -> fan(a, p, 50f, 50f, 54f) }
            // closed: struck through
            if (!on) drawLine(i, Offset(30f, 70f), Offset(70f, 30f), 2.8f, StrokeCap.Round)
        }
        StockPic.SEAT_LEFT_0, StockPic.SEAT_RIGHT_0 -> seat(0, pic == StockPic.SEAT_RIGHT_0, c)
        StockPic.SEAT_LEFT_1, StockPic.SEAT_RIGHT_1 -> seat(1, pic == StockPic.SEAT_RIGHT_1, c)
        StockPic.SEAT_LEFT_2, StockPic.SEAT_RIGHT_2 -> seat(2, pic == StockPic.SEAT_RIGHT_2, c)
        StockPic.SEAT_LEFT_3, StockPic.SEAT_RIGHT_3 -> seat(3, pic == StockPic.SEAT_RIGHT_3, c)
        StockPic.REAR_LOCK, StockPic.REAR_UNLOCK -> lock(open = pic == StockPic.REAR_UNLOCK, ink)

        StockPic.STRIP_FAN -> dp(68f, 68f) {
            stripIcon(ink, 2.8f) { a, p -> fan(a, p, 34f, 34f, 44f) }
            // off: struck through
            if (!on) drawLine(ink, Offset(17f, 51f), Offset(51f, 17f), 2.7f, StrokeCap.Round)
        }
        StockPic.STRIP_FRONT -> dp(68f, 68f) { stripIcon(ink, 2.8f) { a, p -> frontDefrost(a, p, 34f, 33f, 42f) } }
        StockPic.STRIP_REAR -> dp(68f, 68f) { stripIcon(ink, 2.8f) { a, p -> rearDefrost(a, p, 34f, 33f, 42f) } }
        StockPic.STRIP_SOUND -> dp(68f, 68f) { stripIcon(ink, 2.8f) { a, p -> speaker(a, p, 36f, 34f, 56f, muted = !on) } }
        StockPic.STRIP_LINK -> icon(NovaIcon.ROTATE, 48f, 68f, 36f, 36f, ink, 2.8f)

        StockPic.CAR_TOP -> carTop()
        // behind the temperature, which stands in the middle of its half
        StockPic.HOME_GLOW_LEFT, StockPic.HOME_GLOW_RIGHT -> tint?.let { glow(it, .5f, .5f, .5f, .5f) }
        StockPic.PREV, StockPic.NEXT, StockPic.PLAY, StockPic.PAUSE -> {}      // [songKey]
        StockPic.ART_EMPTY -> dp(88f, 88f) {
            drawRoundRect(EMPTY_TILE, size = Size(88f, 88f), cornerRadius = CornerRadius(8f))
            drawPath(NOTE_HEADS.path, c.secondary)
            val note = if (day) c.faint else c.knobRing
            drawPath(NOTE.path, note, style = line(1.5f)); drawPath(NOTE_HEADS.path, note, style = line(1.5f))
        }
    }
}

/** The four keys of a song, filled and with round corners, in 48 x 48; false: [pic] is none of them. */
private fun DrawScope.songKey(pic: StockPic, ink: Color): Boolean {
    /** A triangle with its point at [tip], its corners [r] round. */
    fun DrawScope.triangle(back: Float, tip: Float, half: Float, r: Float) {
        val p = Path().apply { moveTo(back, 24f - half); lineTo(tip, 24f); lineTo(back, 24f + half); close() }
        drawPath(p, ink); drawPath(p, ink, style = line(2 * r))
    }
    fun DrawScope.bar(x: Float, w: Float, h: Float) = drawRoundRect(ink, Offset(x, 24f - h / 2), Size(w, h), CornerRadius(2f))
    when (pic) {
        // a point of the triangle touches the bar
        StockPic.PREV -> dp(48f, 48f) { bar(12.75f, 5f, 35f); triangle(33.75f, 18f, 12.2f, 1.5f) }
        StockPic.NEXT -> dp(48f, 48f) { bar(30.25f, 5f, 35f); triangle(14.25f, 30f, 12.2f, 1.5f) }
        // it stands right of the middle: that looks like the middle
        StockPic.PLAY -> dp(48f, 48f) { triangle(14.5f, 41.2f, 19f, 3.5f) }
        StockPic.PAUSE -> dp(48f, 48f) { bar(11.5f, 8.75f, 45f); bar(27.75f, 8.75f, 45f) }
        else -> return false
    }
    return true
}

/** The grey a cover stands in for: the family's 500 at a fifth, so it is a shade off its card by day as at night. */
private val EMPTY_TILE = Color(0x33808285)

/** The key round the open page's icon: a plain field with one even rim. */
private fun DrawScope.menuKey(c: StockColours) {
    val at = Offset(1f, 1f); val field = Size(108f, 138f); val r = CornerRadius(22f)
    drawRoundRect(c.key, at, field, r)
    drawRoundRect(c.onKey.copy(alpha = .35f), at, field, r, style = Stroke(2f))
}

/** Driftwood's own mark in thin lines: the sun over two swells in a ring. */
private fun DrawScope.mark(ink: Color) = scale(50f / 96f, 50f / 96f, Offset.Zero) {
    drawCircle(ink, 45f, Offset(48f, 48f), style = Stroke(5f))
    drawCircle(ink, 9.5f, Offset(61f, 34f), style = Stroke(4.6f))
    drawPath(MARK_SWELL.path, ink, style = line(5f))
}

private val MARK_SWELL = Lines("M12 57.5C24 49.5 36 65.5 48 57.5S74 49.5 84 57.5M17 73C29 66 40 80 52 73S72 66 80 73")

/** Where the air goes, by the car's own number of it: a figure with an arrow to each part of it that air comes to. */
private fun DrawScope.air(mode: Int?, ink: Color) = dp(40f, 33f) { stripIcon(ink) { a, p -> airflow(a, p, 18.2f, 17.4f, 33f, mode, mirror = false) } }

/** A heated seat's key: the seat, warm air, and as many warm dots as its [level]. */
private fun DrawScope.seat(level: Int, right: Boolean, c: StockColours) = dp(100f, 100f) {
    drawRoundRect(c.control, size = Size(100f, 100f), cornerRadius = CornerRadius(25f))
    stripIcon(c.ink) { a, p -> seatHeat(a, p, 50f, 45f, 60f, level = null, mirror = right) }
    // where the car's own picture has them, so that StockSeatKey's hollow ones fit both
    for (k in 0..2) drawCircle(if (k < level) c.heat else c.dotOff, 5f, Offset(35f + 15f * k, 80f))
}

/** The cabin from above, 532 x 577: two seats, and the bench behind them. The middles of the backs are where [StockHomeClimate] puts the keys. */
private fun DrawScope.homeSeats(day: Boolean) = dp(532f, 577f) {
    val back = if (day) Color(0xFFD2D6DE) else Color(0xFF2A3238); val cushion = if (day) Color(0xFFBFC4CD) else Color(0xFF3A434A)
    val rim = if (day) Color(0xFFA3AEBB) else Color(0xFF66747F)
    fun part(x: Float, y: Float, w: Float, h: Float, r: Float, fill: Color) {
        drawRoundRect(fill, Offset(x - w / 2, y), Size(w, h), CornerRadius(r)); drawRoundRect(rim, Offset(x - w / 2, y), Size(w, h), CornerRadius(r), style = Stroke(4f))
    }
    for (x in listOf(141.5f, 390.5f)) {
        part(x, 132f, 164f, 128f, 44f, cushion); part(x, 4f, 156f, 158f, 38f, back)
        drawRoundRect(rim, Offset(x - 32f, 202f), Size(64f, 36f), CornerRadius(10f))
    }
    for (x in listOf(266f, 147f, 385f)) {
        val w = if (x == 266f) 92f else 134f
        part(x, 440f, w, 100f, 24f, cushion); part(x, 312f, w + 6f, 150f, 22f, back)
        drawRoundRect(rim, Offset(x - 36f, 516f), Size(72f, 38f), CornerRadius(10f))
    }
}

/** Driftwood's lock in 30 x 30, or its [open] one. */
private fun DrawScope.lock(open: Boolean, ink: Color) = dp(30f, 30f) { fitted((if (open) NovaIcon.UNLOCK else NovaIcon.LOCK).path, true, Rect(0f, 1f, 30f, 30f), ink, 0f) }

/** The passenger airbag's words beside the sign the driver display has for the airbag. */
private fun DrawScope.airbag(isOn: Boolean, c: StockColours) = dp(126f, 30f) {
    val sign = if (isOn) c.ink else c.amber
    fitted(telltalePath(Telltale.AIRBAG), false, Rect(4f, 1f, 34f, 29f), sign, 2.3f)
    val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif", Typeface.BOLD); textSize = 13f }
    val canvas = drawContext.canvas.nativeCanvas
    fun word(text: String, x: Float, y: Float, colour: Color): Float { words.color = colour.toArgb(); canvas.drawText(text, x, y, words); return x + words.measureText(text) }
    word("PASSENGER", 41f, 12.8f, c.ink)
    word(if (isOn) "ON" else "OFF", word("AIRBAG ", 41f, 27.6f, c.ink), 27.6f, sign)
}

/** The grey box for a cover that isn't there, with a radio in place of the note. */
internal fun DrawScope.radioTile(c: StockColours) {
    drawRoundRect(EMPTY_TILE, cornerRadius = CornerRadius(size.minDimension / 11))
    radio(if (c.day) c.faint else c.knobRing, .56f)
}

/** The sign of a radio in the middle, [part] of the size. */
internal fun DrawScope.radio(ink: Color, part: Float) {
    val s = size.minDimension * part
    translate((size.width - s) / 2, (size.height - s) / 2) { drawPath(atSize(NovaIcon.RADIO.path, s / 24f), ink) }
}

/** Bluetooth's rune, between two dots while a phone is [connected]. */
internal fun DrawScope.bluetooth(connected: Boolean, ink: Color) = dp(24f, 38f) {
    drawPath(RUNE.path, ink, style = line(2.6f))
    if (connected) { drawCircle(ink, 2.2f, Offset(1.4f, 19f)); drawCircle(ink, 2.2f, Offset(22.6f, 19f)) }
}

/** Four slim bars, each taller than the one before; the ones past [level] (0 to 4) in [off]: grey, as the car's own are. */
internal fun DrawScope.bars(level: Int, ink: Color, off: Color = BAR_OFF) = dp(44f, 34f) {
    for ((k, h) in listOf(12.5f, 20f, 26.5f, 32.5f).withIndex())
        drawRect(if (level > k) ink else off, Offset(4.5f + 10f * k, 33.25f - h), Size(5f, h))
}
private val BAR_OFF = Color(0xFF92979D)

/** Three arcs over a dot, the ones past [level] (0 to 4) faint. */
internal fun DrawScope.wifi(level: Int, ink: Color) = dp(50f, 40f) {
    fun part(k: Int) = if (level >= k) ink else ink.copy(alpha = ink.alpha * .35f)
    drawCircle(part(1), 3.3f, Offset(25f, 36.4f))
    fun arc(k: Int, r: Float, y: Float) = drawArc(part(k), -135f, 90f, false, Offset(25f - r, y - r), Size(2 * r, 2 * r), style = line(2.9f))
    arc(2, 13.3f, 37.2f); arc(3, 23.4f, 37f); arc(4, 33.2f, 34.8f)
}

/** A soft round light at [x], [y] (parts of the size), [r] of the width wide, [strong] in its middle. */
private fun DrawScope.glow(tint: Color, x: Float, y: Float, r: Float, strong: Float) {
    val at = Offset(size.width * x, size.height * y)
    val radius = size.width * r
    scale(1f, (size.height * .9f / (2 * radius)).coerceAtMost(1f), at) {
        drawCircle(Brush.radialGradient(0f to tint.copy(alpha = strong), .45f to tint.copy(alpha = strong * .55f), .75f to tint.copy(alpha = strong * .16f), 1f to tint.copy(alpha = 0f),
            center = at, radius = radius), radius, at)
    }
}

/** Only if our own picture of the car can't be read: a plain car from above, nose up. */
private fun DrawScope.carTop() = dp(137.5f, 307.5f) {
    val body = Path().apply {
        moveTo(68.7f, 2f); cubicTo(100f, 2f, 122f, 16f, 126f, 46f); lineTo(130f, 240f); cubicTo(128f, 290f, 108f, 304f, 68.7f, 305f)
        cubicTo(29f, 304f, 9f, 290f, 7f, 240f); lineTo(11f, 46f); cubicTo(15f, 16f, 37f, 2f, 68.7f, 2f); close()
    }
    drawPath(body, Color(0xFF1B1C1E)); drawPath(body, Color(0xFF808285), style = Stroke(1.6f))
    drawRoundRect(Color(0xFF0B0C0D), Offset(24f, 70f), Size(89f, 200f), CornerRadius(22f))
    drawRoundRect(Color(0xFF3A3C3F), Offset(30f, 140f), Size(77f, 84f), CornerRadius(8f), style = Stroke(1.4f))
    drawArc(Color.White, 200f, 50f, false, Rect(14f, 6f, 124f, 76f).topLeft, Size(110f, 70f), style = line(2f))
    drawArc(Color.White, 290f, 50f, false, Rect(14f, 6f, 124f, 76f).topLeft, Size(110f, 70f), style = line(2f))
}

/** Draws what stands in for a picture of the lower screen's strip, in white: one that is always ours, or one the page on the center screen has too. */
internal fun DrawScope.stripDrawing(pic: StripPic) {
    fun air(mode: Int?) = dp(68f, 68f) { stripIcon(Color.White) { a, p -> airflow(a, p, 34f, 35f, 62f, mode, false) } }
    when (pic) {
        StripPic.WHEEL -> dp(68f, 68f) { stripIcon(Color.White) { a, p -> wheelHeat(a, p, 34f, 35f, 62f) } }
        StripPic.RECIRC -> dp(68f, 68f) { stripIcon(Color.White) { a, p -> recirc(a, p, 34f, 34f, 60f, 4f) } }
        StripPic.AIR_FACE -> air(1)
        StripPic.AIR_FACE_FLOOR -> air(2)
        StripPic.AIR_FLOOR -> air(3)
        StripPic.AIR_FLOOR_WINDOW -> air(4)
        StripPic.AIR_WINDOW -> air(5)
        StripPic.AIR_NONE -> air(null)
        // the strip is black by day too
        else -> stockFallback(pic.car!!, pic.on, Stock.Night)
    }
}

/** The sign on a side camera's key, in the middle of the scope: a build's own is turned by [turn] to where the camera looks, Driftwood's stands upright. */
internal fun DrawScope.cameraSign(turn: Float, ink: Color) {
    if (BackupDrawings.own?.run { camera(turn, ink) } != true) icon(NovaIcon.CAMERA, 50f, 50f, 32f, 32f, ink)
}
