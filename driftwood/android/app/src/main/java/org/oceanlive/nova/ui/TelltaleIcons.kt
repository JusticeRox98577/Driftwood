package org.oceanlive.nova.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import org.oceanlive.nova.cluster.Telltale
import org.oceanlive.nova.cluster.TelltaleColor
import org.oceanlive.nova.nav.Turn

/** The light's colour in the Nova palette (red, amber, green as ISO 2575; blue for high beam). */
fun TelltaleColor.color(): Color = when (this) {
    TelltaleColor.RED -> NovaColors.Bad
    TelltaleColor.AMBER -> NovaColors.Warn
    TelltaleColor.GREEN -> NovaColors.Good
    TelltaleColor.BLUE -> Color(0xFF6EA8FF)
    TelltaleColor.INFO -> NovaColors.Cyan
}

private fun path(d: String): Path = PathParser().parsePathString(d).toPath()

private class Glyph(val d: String, val text: String? = null, val filled: Boolean = false) {
    val path: Path = path(d)
}

/** Line drawings of the lights on the launcher's 24-unit icon grid; some carry a short word (ABS, ESC...). */
private val GLYPHS: Map<Telltale, Glyph> = mapOf(
    Telltale.BRAKE_FAULT to Glyph("M18 12a6 6 0 1 1-12 0a6 6 0 1 1 12 0M4.2 6.5a9 9 0 0 0 0 11M19.8 6.5a9 9 0 0 1 0 11M12 8.6v4M12 15.3v.2"),
    Telltale.ABS_FAULT to Glyph("M19 12a7 7 0 1 1-14 0a7 7 0 1 1 14 0M3 6a10 10 0 0 0 0 12M21 6a10 10 0 0 1 0 12", "ABS"),
    Telltale.AIRBAG to Glyph("M10 4.5a1.8 1.8 0 1 1-3.6 0a1.8 1.8 0 1 1 3.6 0M8 8.5v6h4.5l2 5.5M8 11.5l3.5 1M20.5 11a3.5 3.5 0 1 1-7 0a3.5 3.5 0 1 1 7 0"),
    Telltale.SEAT_BELT to Glyph("M13.8 4.2a1.8 1.8 0 1 1-3.6 0a1.8 1.8 0 1 1 3.6 0M8.5 20v-8a3.5 3.5 0 0 1 7 0v8M9 9.5l6.5 8M6.5 20h11"),
    Telltale.ESC_FAULT to Glyph("M5 13l2-5h10l2 5v3H5zM7.5 16v1.5M16.5 16v1.5M4 21c2.5-2 5 2 8 0s5.5 2 8 0"),
    Telltale.STEERING_FAULT to Glyph("M20 12a8 8 0 1 1-16 0a8 8 0 1 1 16 0M4.5 11h5M14.5 11h5M12 14v6M14 12a2 2 0 1 1-4 0a2 2 0 1 1 4 0"),
    Telltale.POWERTRAIN_FAULT to Glyph("M3 16v-3.5l2.5-5h13l2.5 5V16zM7 16v2M17 16v2M12 9.5v3M12 14.3v.2"),
    Telltale.REDUCED_POWER to Glyph("M4 16a7.5 6.5 0 0 1 15 0zM19 13.5h2.5a1 1 0 0 0 0-2H19M6.5 16v2.5M16.5 16v2.5M8 12.5l3-3 3 3 3-3"),
    Telltale.LOW_12V to Glyph("M4 8h16v11H4zM6.5 8V5.8h3V8M14.5 8V5.8h3V8M6.5 13.5h3.5M8.25 11.75v3.5M14 13.5h3.5"),
    Telltale.LOW_SOC to Glyph("M3 7.5h15.5v9H3zM18.5 10.2h2.3v3.6h-2.3M5.5 10v4"),
    Telltale.HIGH_BEAM to Glyph("M11 5.5c5.5 0 9 2.7 9 6.5s-3.5 6.5-9 6.5zM2 7.5h6M2 10.5h6M2 13.5h6M2 16.5h6"),
    Telltale.DOOR_OPEN to Glyph("M8.5 3.5h7l1 3v12l-1 2h-7l-1-2v-12zM16.5 9.5l4 4M9.5 8.5h5"),
    Telltale.TPMS to Glyph("M6.5 18.5C4 16 3.5 12 5 8.5L6.5 5h11L19 8.5c1.5 3.5 1 7.5-1.5 10M4 21h2.5M8.5 21H11M13 21h2.5M17.5 21H20M12 8.5v5M12 16v.3"),
    Telltale.AUTO_HIGH_BEAM to Glyph("M11 5.5c5.5 0 9 2.7 9 6.5s-3.5 6.5-9 6.5zM2 7.5h6M2 10.5h6M2 13.5h6M2 16.5h6", "A"),
    Telltale.EARTH_MODE to Glyph("M5 19c0-8 6-13 14-14c-1 8-6 14-14 14zM5 19l7-7"),
    Telltale.CRUISE_READY to Glyph("M4 16.5a8 8 0 1 1 16 0M12 16.5l4-5M6 12.5l1 .6M18 12.5l-1 .6M12 8.5v1.2"),
    Telltale.LANE_KEEP to Glyph("M5 21 9 3M19 21 15 3M10.5 12.5h3v6h-3z"),
    Telltale.AUTO_HOLD to Glyph("M20 12a8 8 0 1 1-16 0a8 8 0 1 1 16 0", "HOLD"),
    Telltale.CHARGE_PORT to Glyph("M9 3v4M15 3v4M7 7h10v3.5a5 5 0 0 1-10 0zM12 15.5V21"),
    Telltale.FROST to Glyph("M12 3v18M4.2 7.5l15.6 9M4.2 16.5l15.6-9M10 4.5l2 2 2-2M10 19.5l2-2 2 2"),
    Telltale.HAZARD to Glyph("M12 3.5 21 19H3zM12 8.5 16.5 16.5H7.5z"),
    Telltale.TURN_LEFT to Glyph("M2 12 10 4.5v4.5h10v6H10v4.5z", filled = true),
    Telltale.TURN_RIGHT to Glyph("M22 12 14 4.5v4.5H4v6h10v4.5z", filled = true),
)

/** A warning or indicator light in its colour, with a soft glow like a real telltale. */
@Composable
fun TelltaleIcon(t: Telltale, size: Dp, modifier: Modifier = Modifier, color: Color = t.color.color(), glow: Boolean = true) {
    val g = GLYPHS.getValue(t)
    Box(modifier.size(size).semantics { contentDescription = t.label }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size).drawBehind {
            if (glow) drawCircle(color.copy(alpha = .16f), radius = this.size.minDimension * .62f)
        }) {
            val s = this.size.minDimension / 24f
            scale(s, s, pivot = Offset.Zero) {
                drawPath(g.path, color, style = if (g.filled) Fill else Stroke(1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        g.text?.let {
            Text(it, color = color, fontFamily = Display, fontWeight = FontWeight.Bold,
                fontSize = (size.value * (if (it.length > 3) .19f else if (it.length > 1) .27f else .3f)).sp)
        }
    }
}

private val TURN_GLYPHS: Map<Turn, Path> = mapOf(
    Turn.STRAIGHT to "M12 21V4M6 10l6-6 6 6",
    Turn.SLIGHT_LEFT to "M15 21v-7l-7-7M8 13V7h6",
    Turn.LEFT to "M16 21v-8a4 4 0 0 0-4-4H5M10 4 5 9l5 5",
    Turn.SHARP_LEFT to "M17 21V8L7 18M7 11v7h7",
    Turn.SLIGHT_RIGHT to "M9 21v-7l7-7M16 13V7h-6",
    Turn.RIGHT to "M8 21v-8a4 4 0 0 1 4-4h7M14 4l5 5-5 5",
    Turn.SHARP_RIGHT to "M7 21V8l10 10M17 11v7h-7",
    Turn.U_TURN to "M8 21V9a4 4 0 0 1 8 0v8M12 13l4 4 4-4",
    Turn.ROUNDABOUT to "M15 10a3 3 0 1 1-6 0a3 3 0 1 1 6 0M12 13v8M14.2 7.8 19 3M15 3h4v4",
    Turn.EXIT_LEFT to "M15 21V9M15 13 7 5M7 10V5h5",
    Turn.EXIT_RIGHT to "M9 21V9M9 13l8-8M17 10V5h-5",
    Turn.MERGE to "M7 21c0-6 5-8 5-13V3M17 21c0-6-5-8-5-13M8 7l4-4 4 4",
    Turn.ARRIVE to "M12 21s-6-6.2-6-10.5a6 6 0 0 1 12 0C18 14.8 12 21 12 21zM14 10.5a2 2 0 1 1-4 0a2 2 0 1 1 4 0",
).mapValues { path(it.value) }

/** The next turn as a bold arrow. */
@Composable
fun TurnArrow(turn: Turn, color: Color, size: Dp, modifier: Modifier = Modifier) {
    val p = TURN_GLYPHS.getValue(turn)
    Canvas(modifier.size(size).semantics { contentDescription = "Next: ${turn.name.lowercase().replace('_', ' ')}" }) {
        val s = this.size.minDimension / 24f
        scale(s, s, pivot = Offset.Zero) { drawPath(p, color, style = Stroke(2.6f, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
    }
}
