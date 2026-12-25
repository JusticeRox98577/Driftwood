package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import org.oceanlive.nova.profile.ProfileIcon

/** The lines of each of a driver's icons on a field of 24 x 24, 2 wide, drawn by us. */
internal fun profileLines(icon: ProfileIcon): String = when (icon) {
    ProfileIcon.STAR -> "M12.0 3.1L14.5 9.4L21.3 9.9L16.1 14.2L17.8 20.8L12.0 17.2L6.2 20.8L7.9 14.2L2.7 9.9L9.5 9.4z"
    ProfileIcon.HEART -> "M12 20.6C5.6 15.8 2.6 12.6 2.6 8.9A4.9 4.9 0 0 1 12 6.7A4.9 4.9 0 0 1 21.4 8.9C21.4 12.6 18.4 15.8 12 20.6z"
    ProfileIcon.BOLT -> "M13.6 2.6L4.8 13.8H11.4L10.4 21.4L19.2 10.2H12.6z"
    ProfileIcon.SUN -> "M16.4 12a4.4 4.4 0 1 1-8.8 0a4.4 4.4 0 1 1 8.8 0M19.2 12.0L21.8 12.0M17.1 17.1L18.9 18.9M12.0 19.2L12.0 21.8M6.9 17.1L5.1 18.9M4.8 12.0L2.2 12.0M6.9 6.9L5.1 5.1M12.0 4.8L12.0 2.2M17.1 6.9L18.9 5.1"
    ProfileIcon.MOON -> "M20.6 14.4A9 9 0 1 1 9.6 3.4A7.2 7.2 0 0 0 20.6 14.4z"
    ProfileIcon.WAVES -> "M2.4 8.4Q4.8 5.4 7.2 8.4T12 8.4T16.8 8.4T21.6 8.4M2.4 13Q4.8 10 7.2 13T12 13T16.8 13T21.6 13M2.4 17.6Q4.8 14.6 7.2 17.6T12 17.6T16.8 17.6T21.6 17.6"
    ProfileIcon.MOUNTAINS -> "M2.2 19.4L9.2 6L13.2 13.6L15.6 10L21.8 19.4zM6.9 10.4L9 12L11.4 10.2"
    ProfileIcon.PINE -> "M12 2.6L17.4 9.6H14.9L19.4 16.6H4.6L9.1 9.6H6.6zM12 16.6V21.4"
    ProfileIcon.LEAF -> "M6.2 17.8C2.8 10.4 9 4.2 20.4 3.8C20.8 15.2 13.8 21.4 6.2 17.8zM3.4 21C6 15.4 9.6 11.6 14.6 9.2"
    ProfileIcon.FLAME -> "M12.4 2.4C12.8 6.6 18.4 9 18.4 14.8A6.4 6.4 0 0 1 5.6 14.8C5.6 12 7 10.2 8.4 8.8C8.8 10.6 9.6 11.6 10.8 11.8C10.2 8.4 10.6 5 12.4 2.4z"
    ProfileIcon.BOAT -> "M11.4 2.8V15M11.4 3.4L19.6 14.6H11.4M8.4 7L4.2 14.6H8.4zM2.6 18H21.4L18.8 21.4H5.8z"
    ProfileIcon.CAR -> "M4.4 17H3.4Q2.4 17 2.4 16V13.4Q2.4 12 3.8 11.6L6 11L8.2 7.4Q8.8 6.4 10 6.4H14.8Q16 6.4 16.8 7.4L19.4 10.8L20.4 11.2Q21.6 11.8 21.6 13V16Q21.6 17 20.6 17H19.4" +
        "M9.4 17H14.4M6.6 11H18.6M9.4 17a2.5 2.5 0 1 1-5 0a2.5 2.5 0 1 1 5 0M19.4 17a2.5 2.5 0 1 1-5 0a2.5 2.5 0 1 1 5 0"
    ProfileIcon.NOTE -> "M9 17.8V5.4L19.6 3.2V15.6M9 9.4L19.6 7.2M9 17.8a2.9 2.9 0 1 1-5.8 0a2.9 2.9 0 1 1 5.8 0M19.6 15.6a2.9 2.9 0 1 1-5.8 0a2.9 2.9 0 1 1 5.8 0"
    ProfileIcon.PAW -> "M12 11.6C9.2 11.6 6.4 15 6.4 17.6C6.4 19.6 8 20.6 9.6 20.2C10.8 19.9 11.2 19.6 12 19.6S13.2 19.9 14.4 20.2C16 20.6 17.6 19.6 17.6 17.6C17.6 15 14.8 11.6 12 11.6z" +
        "M5.8 11a1.7 2.1 0 1 1-3.4 0a1.7 2.1 0 1 1 3.4 0M10.6 6.2a1.7 2.3 0 1 1-3.4 0a1.7 2.3 0 1 1 3.4 0M16.8 6.2a1.7 2.3 0 1 1-3.4 0a1.7 2.3 0 1 1 3.4 0M21.6 11a1.7 2.1 0 1 1-3.4 0a1.7 2.1 0 1 1 3.4 0"
    ProfileIcon.CROWN -> "M3.6 18.8L2.6 7.4L7.8 11.6L12 4.4L16.2 11.6L21.4 7.4L20.4 18.8z"
    ProfileIcon.CUP -> "M4.4 9H16.8V15.4A4.8 4.8 0 0 1 12 20.2H9.2A4.8 4.8 0 0 1 4.4 15.4zM16.8 10.6H18.4A2.7 2.7 0 0 1 18.4 16H16.8M8.4 2.8V5.6M12.8 2.8V5.6"
}

/** Read once each: a driver's picture is on every page of the Stock look. */
private val paths = HashMap<ProfileIcon, Path>()
internal fun profilePath(icon: ProfileIcon): Path = paths.getOrPut(icon) { PathParser().parsePathString(profileLines(icon)).toPath() }

/** [icon] in lines of [ink], [size] wide. */
@Composable
internal fun ProfileIconLines(icon: ProfileIcon, size: Dp, ink: Color) {
    Spacer(Modifier.size(size).drawBehind {
        scale(this.size.width / 24f, this.size.height / 24f, Offset.Zero) { drawPath(profilePath(icon), ink, style = Stroke(2f, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
    })
}
