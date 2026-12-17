package org.oceanlive.nova.ui

import android.content.Context
import android.content.Intent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.sin
import kotlin.random.Random

/** Navigation apps Nova opens, best first. (Nova has no built-in navigation yet.) */
private val NAV_APPS = listOf(
    "app.organicmaps" to "Organic Maps", "net.osmand.plus" to "OsmAnd", "net.osmand" to "OsmAnd",
    "com.google.android.apps.maps" to "Google Maps", "com.waze" to "Waze", "com.iternio.abrpapp" to "ABRP",
)

fun navApp(context: Context): Pair<String, String>? =
    NAV_APPS.firstOrNull { (pkg, _) -> context.packageManager.getLaunchIntentForPackage(pkg) != null }

/**
 * The map card: a drawn coastline and streets with a pulsing "you are here" (a picture, not a real map),
 * and "Where to?". Tapping opens the navigation app that's installed.
 */
@Composable
fun NavCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val app = remember { navApp(context) }
    Box(modifier.glass().press {
        if (app != null) context.packageManager.getLaunchIntentForPackage(app.first)?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        else toast("Install a navigation app (OsmAnd, Organic Maps or ABRP) to navigate")
    }) {
        // The live map once the car has a position; the drawn map until then (or offline).
        val here by org.oceanlive.nova.nav.LiveMap.location.collectAsState()
        LaunchedEffect(Unit) { org.oceanlive.nova.nav.LiveMap.start(context) }
        val loc = here
        if (loc == null) MapArt(Modifier.fillMaxSize().clip(GlassShape))
        else {
            androidx.compose.ui.viewinterop.AndroidView(
                factory = { c -> org.oceanlive.nova.nav.LiveMap.view(c) },
                update = { m -> org.oceanlive.nova.nav.LiveMap.show(m, loc) },
                onRelease = { m -> m.onDetach() },
                modifier = Modifier.fillMaxSize().clip(GlassShape),
            )
            Text("© OpenStreetMap", fontFamily = Body, fontSize = NovaType.Caption, color = NovaColors.Dim,
                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp))
        }
        // a clear layer on top, so a tap anywhere opens the nav app (the map itself takes no gestures)
        Box(Modifier.fillMaxSize().press {
            if (app != null) context.packageManager.getLaunchIntentForPackage(app.first)?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            else toast("Install a navigation app (Organic Maps is in the Store) to navigate")
        })
        Row(
            Modifier.align(Alignment.TopStart).padding(16.dp).background(NovaColors.GlassDark, PillShape).padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(NovaIcon.SEARCH, NovaColors.Cyan, 18.dp)
            Text("Where to?", fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
        }
        Row(
            Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(16.dp)
                .background(NovaColors.GlassDark, rounded(22.dp)).padding(14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(Modifier.size(44.dp).background(NovaColors.Cyan, rounded(14.dp)), contentAlignment = Alignment.Center) {
                Icon(NovaIcon.NAVIGATE, NovaColors.OnCyan, 22.dp)
            }
            Column {
                Text("Navigate", fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Lead, color = NovaColors.Ink)
                Text(app?.let { "Opens ${it.second}" } ?: "No navigation app yet", fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
            }
        }
    }
}

/** A stylised coastline (sea on the left, Pacific style), streets, and a pulsing position. */
@Composable
fun MapArt(modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    // The pulse is read only while drawing, and the coast is built once per size (drawWithCache), not every frame.
    val t: androidx.compose.runtime.State<Float> = if (motion) rememberInfiniteTransition(label = "here").animateFloat(0f, 1f, infiniteRepeatable(tween(2000, easing = LinearEasing)), label = "here")
        else remember { androidx.compose.runtime.mutableFloatStateOf(.4f) }
    val roads = remember {
        val r = Random(7)
        List(24) { val x = r.nextFloat() * 1.6f - .3f; val y = r.nextFloat() * 1.6f - .3f; val a = r.nextFloat() * 3.1416f; val l = .4f + r.nextFloat() * .8f
            floatArrayOf(x, y, x + kotlin.math.cos(a) * l, y + kotlin.math.sin(a) * l, if (r.nextFloat() < .25f) 1f else 0f) }
    }
    val map = LocalNovaLook.current.palette
    androidx.compose.foundation.layout.Spacer(modifier.drawWithCache {
        val w = size.width; val h = size.height
        val sky = Brush.linearGradient(listOf(map.mapTop, map.mapBottom), end = Offset(w, h))
        val coast = Path().apply {
            moveTo(0f, 0f); lineTo(w * .16f, 0f)
            for (i in 0..20) { val y = h * i / 20f; lineTo(w * (.12f + .06f * sin(i * .9f + 1f) + .03f * sin(i * 2.3f)) + w * .1f * (i / 20f), y) }
            lineTo(0f, h); close()
        }
        val sea = Brush.horizontalGradient(listOf(map.coastA, map.coastB), endX = w * .3f)
        onDrawBehind {
            drawRect(sky)
            drawPath(coast, sea)
            drawPath(coast, NovaColors.Cyan.copy(alpha = .25f), style = Stroke(1.5.dp.toPx()))
            for (rd in roads) drawLine(
                map.muted.copy(alpha = if (rd[4] > 0f) .2f else .08f), Offset(rd[0] * w, rd[1] * h), Offset(rd[2] * w, rd[3] * h),
                strokeWidth = (if (rd[4] > 0f) 4 else 2).dp.toPx(), cap = StrokeCap.Round,
            )
            val here = Offset(w * .55f, h * .42f)
            val p = t.value
            drawCircle(NovaColors.Cyan.copy(alpha = .35f * (1 - p)), radius = (10 + 30 * p).dp.toPx(), center = here)
            drawCircle(NovaColors.Cyan.copy(alpha = .3f), radius = 12.dp.toPx(), center = here)
            drawCircle(Color.White, radius = 7.dp.toPx(), center = here)
            drawCircle(NovaColors.Cyan, radius = 4.5.dp.toPx(), center = here)
        }
    })
}
