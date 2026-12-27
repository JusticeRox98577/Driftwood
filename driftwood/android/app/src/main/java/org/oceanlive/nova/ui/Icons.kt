package org.oceanlive.nova.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp

/**
 * Line icons on a 24-unit grid, drawn with round 1.8-unit strokes (the same set as the launcher mock-up).
 * [filled] icons (media buttons) are drawn solid.
 */
enum class NovaIcon(d: String, val filled: Boolean = false) {
    HOME("M3 11.5 12 4l9 7.5M5.5 9.8V20h13V9.8M10 20v-5.5h4V20"),
    NAVIGATE("M12 2.8 19.5 21 12 16.8 4.5 21z"),
    MUSIC("M9 18V5l11-2v13M9 18a3 3 0 1 1-6 0a3 3 0 1 1 6 0M20 16a3 3 0 1 1-6 0a3 3 0 1 1 6 0"),
    CAR("M3 15.5v-3l2.2-4.6A2 2 0 0 1 7 6.8h10a2 2 0 0 1 1.8 1.1L21 12.5v3a1 1 0 0 1-1 1h-1.2M5.2 16.5H4a1 1 0 0 1-1-1M9.5 16.5a2 2 0 1 1-4 0a2 2 0 1 1 4 0M18.5 16.5a2 2 0 1 1-4 0a2 2 0 1 1 4 0M9.5 16.5h5M3.5 12h17"),
    APPS("M6.2 4h2.1a2.2 2.2 0 0 1 2.2 2.2v2.1a2.2 2.2 0 0 1-2.2 2.2H6.2A2.2 2.2 0 0 1 4 8.3V6.2A2.2 2.2 0 0 1 6.2 4zM15.7 4h2.1A2.2 2.2 0 0 1 20 6.2v2.1a2.2 2.2 0 0 1-2.2 2.2h-2.1a2.2 2.2 0 0 1-2.2-2.2V6.2A2.2 2.2 0 0 1 15.7 4zM6.2 13.5h2.1a2.2 2.2 0 0 1 2.2 2.2v2.1A2.2 2.2 0 0 1 8.3 20H6.2A2.2 2.2 0 0 1 4 17.8v-2.1a2.2 2.2 0 0 1 2.2-2.2zM15.7 13.5h2.1a2.2 2.2 0 0 1 2.2 2.2v2.1a2.2 2.2 0 0 1-2.2 2.2h-2.1a2.2 2.2 0 0 1-2.2-2.2v-2.1a2.2 2.2 0 0 1 2.2-2.2z"),
    /** Calls (ui/PhoneScreen.kt): a handset, its two ends and the grip between them. */
    PHONE("M5.2 3.6h2.6a1.4 1.4 0 0 1 1.35 1l.85 2.9a1.4 1.4 0 0 1-.36 1.4L8.3 10.2a13 13 0 0 0 5.5 5.5l1.3-1.34a1.4 1.4 0 0 1 1.4-.36l2.9.85a1.4 1.4 0 0 1 1 1.35v2.6a1.6 1.6 0 0 1-1.6 1.6A15.2 15.2 0 0 1 3.6 5.2 1.6 1.6 0 0 1 5.2 3.6z"),
    /** Hanging up: the same handset lying down. */
    HANG_UP("M3.2 14.6v-1.8a1.9 1.9 0 0 1 1-1.7 16.6 16.6 0 0 1 15.6 0 1.9 1.9 0 0 1 1 1.7v1.8a1.2 1.2 0 0 1-1.5 1.16l-3-.8a1.2 1.2 0 0 1-.9-1.16v-1.7a12 12 0 0 0-6.8 0v1.7a1.2 1.2 0 0 1-.9 1.16l-3 .8A1.2 1.2 0 0 1 3.2 14.6z", filled = true),
    MIC("M12 3.5a3 3 0 0 1 3 3v5a3 3 0 0 1-6 0v-5a3 3 0 0 1 3-3zM5.8 11.2a6.2 6.2 0 0 0 12.4 0M12 17.4v3.1"),
    MIC_OFF("M12 3.5a3 3 0 0 1 3 3v5a3 3 0 0 1-6 0v-5a3 3 0 0 1 3-3zM5.8 11.2a6.2 6.2 0 0 0 12.4 0M12 17.4v3.1M4.5 4l15 16"),
    KEYPAD("M7 5.5a1 1 0 1 1-2 0a1 1 0 1 1 2 0M13 5.5a1 1 0 1 1-2 0a1 1 0 1 1 2 0M19 5.5a1 1 0 1 1-2 0a1 1 0 1 1 2 0M7 12a1 1 0 1 1-2 0a1 1 0 1 1 2 0M13 12a1 1 0 1 1-2 0a1 1 0 1 1 2 0M19 12a1 1 0 1 1-2 0a1 1 0 1 1 2 0M7 18.5a1 1 0 1 1-2 0a1 1 0 1 1 2 0M13 18.5a1 1 0 1 1-2 0a1 1 0 1 1 2 0M19 18.5a1 1 0 1 1-2 0a1 1 0 1 1 2 0"),
    /** Which way a call went: an arrow in, an arrow out. */
    CALL_IN("M18.5 5.5 6 18M6 9v9h9"),
    CALL_OUT("M5.5 18.5 18 6M9 6h9v9"),
    PULSE("M3 12h4l2.5-6 5 12 2.5-6h4"),
    ROAD("M8.5 3 4 21M15.5 3 20 21M12 4v3M12 10.5v3M12 17v3"),
    TV("M5 5h14a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2zM8.5 21h7M10 8.8v5.4l4.6-2.7z"),
    SETTINGS("M15 12a3 3 0 1 1-6 0a3 3 0 1 1 6 0M12 2v3M12 19v3M4.9 4.9 7 7M17 17l2.1 2.1M2 12h3M19 12h3M4.9 19.1 7 17M17 7l2.1-2.1"),
    CLIMATE("M12 2v20M4.9 6l14.2 12M4.9 18 19.1 6"),
    SUN("M16 12a4 4 0 1 1-8 0a4 4 0 1 1 8 0M12 2v2M12 20v2M4.9 4.9l1.4 1.4M17.7 17.7l1.4 1.4M2 12h2M20 12h2M4.9 19.1l1.4-1.4M17.7 6.3l1.4-1.4"),
    TAILGATE("M4 17h16M6 17V9l3-3h6l3 3v8M9 6l-1 5h8l-1-5"),
    SCREEN("M3.5 5h17a1.5 1.5 0 0 1 1.5 1.5v9a1.5 1.5 0 0 1-1.5 1.5h-17A1.5 1.5 0 0 1 2 15.5v-9A1.5 1.5 0 0 1 3.5 5zM8 21h8M12 17v4"),
    LOCK("M6.5 11h11a1.5 1.5 0 0 1 1.5 1.5v6a1.5 1.5 0 0 1-1.5 1.5h-11A1.5 1.5 0 0 1 5 18.5v-6A1.5 1.5 0 0 1 6.5 11zM8 11V8a4 4 0 0 1 8 0v3"),
    BOLT("M13 2 5 14h6l-1 8 8-12h-6z"),
    /** A charging plug (two pins, the body, the cable): the Charge tab, distinct from Battery's bolt. */
    PLUG("M9 2.5v4.5M15 2.5v4.5M6 7h12v3.5a6 6 0 0 1-12 0zM12 16.5V21.5"),
    /** A route between two points: the Route planner tab. */
    ROUTE("M7.5 18.5a2 2 0 1 1-4 0a2 2 0 1 1 4 0M20.5 5.5a2 2 0 1 1-4 0a2 2 0 1 1 4 0M7.5 18.5h8a3.25 3.25 0 0 0 0-6.5h-7a3.25 3.25 0 0 1 0-6.5h8"),
    SEARCH("M18 11a7 7 0 1 1-14 0a7 7 0 1 1 14 0M20 20l-4-4"),
    STORE("M5 8h14l-1.2 11.2a1 1 0 0 1-1 .8H7.2a1 1 0 0 1-1-.8zM9 8V6.5a3 3 0 0 1 6 0V8"),
    TURN_RIGHT("M7 20v-7a4 4 0 0 1 4-4h7M14 5l4 4-4 4"),
    PLAY("M7 4v16l13-8z", filled = true),
    PAUSE("M7 5h3.5v14H7zM13.5 5H17v14h-3.5z", filled = true),
    PREV("M6 5h2v14H6zM20 5v14L9 12z", filled = true),
    NEXT("M16 5h2v14h-2zM4 5v14l11-7z", filled = true),
    /** Quick settings (ui/QuickSettings.kt): Wi-Fi, Bluetooth, Do not disturb, media volume. */
    WIFI("M2.5 9.2a14 14 0 0 1 19 0M5.6 12.6a9.5 9.5 0 0 1 12.8 0M8.8 16a5 5 0 0 1 6.4 0M12 19.6v.1"),
    BLUETOOTH("M7 7.5l10 9-5 4.5V3l5 4.5-10 9"),
    MOON("M20 14.5A8.5 8.5 0 1 1 9.5 4a6.8 6.8 0 0 0 10.5 10.5z"),
    VOLUME("M4 9.5h3.5L12 5.5v13l-4.5-4H4zM15.5 9a4 4 0 0 1 0 6M18.5 6.5a7.5 7.5 0 0 1 0 11"),
    /** Quick settings' "Day or night" on Auto: a disc half shaded (by the sun). */
    DAY_NIGHT("M21 12a9 9 0 1 1-18 0a9 9 0 1 1 18 0M12 3v18M12 7h7M12 11h9M12 15h8"),
    /** Quick settings' Settings tile: sliders, clearly not the brightness sun at tile size. */
    TUNE("M3 6h11M18 6h3M3 12h3M10 12h11M3 18h13M20 18h1M16 3.5v5M8 9.5v5M18 15.5v5"),
    /** The dock strip (ui/DockStrip.kt): climate AUTO (an "A" over a small fan arc). */
    AUTO("M6 18 12 5l6 13M8.4 13h7.2M5 21h14"),
    /** The dock strip: defrost (a windscreen with three rising wavy lines). */
    DEFROST("M3.5 9Q12 4.5 20.5 9L19 13.5H5zM8 20.5q-1.2-1.5 0-3t0-3M12 20.5q-1.2-1.5 0-3t0-3M16 20.5q-1.2-1.5 0-3t0-3"),
    /** The dock strip: FiPilot's speed warning (a gauge). */
    GAUGE("M4 17a8 8 0 1 1 16 0M12 17l3.5-4.5M7.5 12.5l-1-.8M12 9V8M16.5 12.5l1-.8"),
    /** The dock strip: the dashcam (a camera). */
    CAMERA("M4 7.5h3l1.5-2h7l1.5 2h3a1 1 0 0 1 1 1V18a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V8.5a1 1 0 0 1 1-1zM15.5 13a3.5 3.5 0 1 1-7 0a3.5 3.5 0 1 1 7 0"),
    /** Apps, "Arrange" (ui/AppsArrange.kt): an app that comes first, and one that is shown or hidden. */
    STAR("M12 3.4l2.7 5.5 6 .9-4.4 4.2 1.1 6L12 17.1 6.6 20l1.1-6-4.4-4.2 6-.9z"),
    STAR_ON("M12 3l2.8 5.7 6.3.9-4.6 4.4 1.1 6.3L12 17.3 6.4 20.3l1.1-6.3-4.6-4.4 6.3-.9z", filled = true),
    EYE("M2.5 12Q7 5.5 12 5.5T21.5 12Q17 18.5 12 18.5T2.5 12M15 12a3 3 0 1 1-6 0a3 3 0 1 1 6 0"),
    EYE_OFF("M2.5 12Q7 5.5 12 5.5T21.5 12Q17 18.5 12 18.5T2.5 12M5.5 4l13 16"),
    /** The dock strip: Fisker's 3D car view (two circular arrows). */
    ROTATE("M4.5 11a7.5 7.5 0 0 1 13.4-3.8M19.5 13a7.5 7.5 0 0 1-13.4 3.8M18.5 3.5v4h-4M5.5 20.5v-4h4"),
    ;

    /** Made when it is first drawn: the plain unit tests name icons and tabs without Android's graphics. */
    val path: Path by lazy(LazyThreadSafetyMode.PUBLICATION) { PathParser().parsePathString(d).toPath() }
}

@Composable
fun Icon(icon: NovaIcon, color: Color, size: Dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        val s = this.size.minDimension / 24f
        drawPath(atSize(icon.path, s), color, style = if (icon.filled) Fill else Stroke(1.8f * s, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

private data class AtSize(val path: Path, val by: Float)
private val sized by lazy { android.util.LruCache<AtSize, Path>(128) }

/**
 * [path] made [by] times as large, kept for the next time. Android 8 makes pixels of a path at the size its own numbers have and then
 * stretches those by what the canvas is scaled: an icon of 24 units came out with steps at its edges. So the path itself is made as
 * large as it is seen, and the canvas isn't scaled.
 */
internal fun atSize(path: Path, by: Float): Path {
    if (by == 1f) return path
    val key = AtSize(path, by)
    return sized.get(key) ?: Path().also { to ->
        path.asAndroidPath().transform(android.graphics.Matrix().apply { setScale(by, by) }, to.asAndroidPath()); sized.put(key, to)
    }
}
