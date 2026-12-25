package org.oceanlive.nova.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.oceanlive.nova.car.Battery12VGuard
import org.oceanlive.nova.car.V12Grade
import org.oceanlive.nova.car.V12Health
import org.oceanlive.nova.car.V12Kind
import org.oceanlive.nova.car.V12Point
import org.oceanlive.nova.car.V12Rules
import org.oceanlive.nova.car.V12UiState

/** The 12 V battery guard card, wired to [Battery12VGuard.state]. Place it on Home or the Battery screen. */
@Composable
fun Battery12VCard(modifier: Modifier = Modifier) {
    val s by Battery12VGuard.state.collectAsState()
    // the car's own 12 V voltage and charge, with the VHAL bridge (LiveCar.kt); nothing more on other cars
    val car = rememberLiveCar()
    Battery12VCard(s, modifier, carLine = LiveText.v12Line(car), carUnconfirmed = car[org.oceanlive.nova.icc.LiveCatalog.V12_VOLTS]?.number != null)
}

/** The card for a given state (previews, tests). */
@Composable
fun Battery12VCard(s: V12UiState, modifier: Modifier = Modifier, now: Long = System.currentTimeMillis(), carLine: String? = null,
                   carUnconfirmed: Boolean = false) {
    val v = s.verdict
    val color = healthColor(v.health)
    GlassCard(modifier.fillMaxWidth(), padding = 18.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Dot(color, 10.dp)
                Text(v12Headline(s), color = NovaColors.Ink, fontFamily = Body, fontSize = NovaType.Lead, fontWeight = FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (s.spark.size >= 2) Sparkline(s.spark, color, Modifier.width(96.dp).height(30.dp))
            }
            v12Subline(s, now)?.let { Text(it, color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary) }
            carLine?.let {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(it, color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
                    if (carUnconfirmed) UnconfirmedTag()
                }
            }
            v12Advice(s)?.let {
                Spacer(Modifier.height(2.dp))
                Text(it, color = if (v.health.ordinal >= V12Health.Weak.ordinal) color else NovaColors.Ink, fontFamily = Body, fontSize = NovaType.Body)
            }
            Text(V12_SENSOR_NOTE, color = NovaColors.Dim, fontFamily = Body, fontSize = NovaType.Secondary)
        }
    }
}

/**
 * Under the full 12 V card. The grade here comes from the measured voltage; the car's own 12 V charge and health
 * percentages come from its battery sensor, which reads wrong until it is recalibrated. Help has the owner steps
 * (Troubleshooting, "12 V charge or health looks wrong").
 */
internal const val V12_SENSOR_NOTE = "The car's own 12 V charge and health figures can be wrong after a 12 V disconnect, " +
    "a deep drain, or on cars built before Oct 2023, until its battery sensor is recalibrated. Help, Troubleshooting has the steps."

@Composable
internal fun healthColor(h: V12Health): Color = when (h) {
    V12Health.Ok -> NovaColors.Good
    V12Health.Watch -> NovaColors.Warn
    V12Health.Weak, V12Health.Critical -> NovaColors.Bad
    V12Health.Unknown -> NovaColors.Dim
}

/** The grade first (the word that matters if the line is cut): "12 V battery OK · 12.5 V resting", or the live reading. */
internal fun v12Headline(s: V12UiState): String {
    val v = s.verdict
    val grade = V12Grade.label(v.health)
    v.restingV?.let { return "12 V battery %s · %.1f V resting".format(grade, it) }
    val live = s.lastVolts ?: return "12 V battery: no reading yet"
    val kind = when (s.lastKind) {
        V12Kind.Charging -> "charging"
        V12Kind.Resting -> "resting"
        V12Kind.Dip -> "dip"
        V12Kind.Loaded, null -> "now"
    }
    return if (v.health == V12Health.Unknown) "12 V battery · %.1f V %s".format(live, kind) else "12 V battery %s · %.1f V %s".format(grade, live, kind)
}

/**
 * [v12Headline] for the small summary cards (Home, Car): while the guard has no sample yet, the live reading the
 * header chip shows ([hubMv], the hub status) instead of "no reading yet", so the two never disagree on one screen.
 */
internal fun v12Headline(s: V12UiState, hubMv: Int?): String {
    if (s.verdict.restingV == null && s.lastVolts == null) hubMv?.takeIf { it > 0 }?.let { return "12 V battery · %.1f V now".format(it / 1000.0) }
    return v12Headline(s)
}

/** Shown while no 12 V reading has come from any source. */
internal const val V12_NO_SOURCE =
    "No 12 V reading from the car yet. It comes from the OBD adapter, Driftwood hardware, or the ICC's own 12 V reading."

/** The advice under the card: the grade's, or where readings come from while there are none at all. */
internal fun v12Advice(s: V12UiState): String? =
    if (s.verdict.health == V12Health.Unknown && s.lastAt == null) V12_NO_SOURCE else V12Grade.advice(s.verdict)

/** When the resting reading was taken, and the live reading when the converter is running. */
internal fun v12Subline(s: V12UiState, now: Long): String? {
    val parts = mutableListOf<String>()
    s.verdict.restingAt?.let { parts += "Resting reading " + ago(now - it) }
    if (s.verdict.restingV != null && s.lastVolts != null && s.lastKind == V12Kind.Charging) parts += "now %.1f V charging".format(s.lastVolts)
    s.verdict.worstDip?.let { parts += "wake dip %.1f V".format(it) }
    if (parts.isEmpty()) s.lastAt?.let { parts += "Read " + ago(now - it) }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

private fun ago(ms: Long): String {
    val m = (ms / 60_000).coerceAtLeast(0)
    return when {
        m < 1 -> "just now"
        m < 60 -> "$m min ago"
        m < 48 * 60 -> "${m / 60} h ago"
        else -> "${m / (24 * 60)} days ago"
    }
}

/** Resting voltage over 30 days, with a faint line at 12.4 V (the OK threshold) when it's in range. */
@Composable
internal fun Sparkline(points: List<V12Point>, color: Color, modifier: Modifier) {
    val guide = NovaColors.haze(0x30)
    val data = remember(points) { points.map { it.time to it.rest!! } }
    Canvas(modifier) {
        val t0 = data.first().first; val t1 = maxOf(data.last().first, t0 + 1)
        val lo = minOf(data.minOf { it.second }, V12Rules.OK_V) - 0.1
        val hi = maxOf(data.maxOf { it.second }, V12Rules.OK_V) + 0.1
        fun x(t: Long) = (t - t0).toFloat() / (t1 - t0) * size.width
        fun y(vv: Double) = ((hi - vv) / (hi - lo)).toFloat() * size.height
        val gy = y(V12Rules.OK_V)
        drawLine(guide, Offset(0f, gy), Offset(size.width, gy), strokeWidth = 1.dp.toPx())
        val path = Path()
        data.forEachIndexed { i, (t, vv) -> if (i == 0) path.moveTo(x(t), y(vv)) else path.lineTo(x(t), y(vv)) }
        drawPath(path, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
        val (lt, lv) = data.last()
        drawCircle(color, 3.dp.toPx(), Offset(x(lt), y(lv)))
    }
}

/** Whether the 12 V guard's alerts show (Settings, 12 V battery); on by default. Read once, applied live. */
object V12AlertsSetting {
    private const val KEY = "v12Alerts"
    private var flow: kotlinx.coroutines.flow.MutableStateFlow<Boolean>? = null
    fun flow(context: android.content.Context): kotlinx.coroutines.flow.StateFlow<Boolean> = flow
        ?: kotlinx.coroutines.flow.MutableStateFlow(context.getSharedPreferences("nova", android.content.Context.MODE_PRIVATE)
            .getBoolean(KEY, true)).also { flow = it }
    fun set(context: android.content.Context, on: Boolean) {
        context.getSharedPreferences("nova", android.content.Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
        (flow(context) as kotlinx.coroutines.flow.MutableStateFlow<Boolean>).value = on
        if (!on) V12Notice.clear()
    }
}

/**
 * The alert the Home card highlights until the owner taps it (or the grade is back to OK). [Battery12VGuard.alert]
 * only fires when the grade gets worse (and the guard saves the last one), so each change is shown once.
 */
object V12Notice {
    private val _current = kotlinx.coroutines.flow.MutableStateFlow<org.oceanlive.nova.car.V12Alert?>(null)
    val current: kotlinx.coroutines.flow.StateFlow<org.oceanlive.nova.car.V12Alert?> = _current
    fun show(a: org.oceanlive.nova.car.V12Alert) { _current.value = a }
    fun clear() { _current.value = null }
}

/** Takes the guard's alerts (once each): a toast and the Home card's highlight, or nothing when alerts are off. */
@Composable
fun V12AlertHost() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val toast = LocalToast.current
    val alert by Battery12VGuard.alert.collectAsState()
    val enabled by V12AlertsSetting.flow(context).collectAsState()
    val health = Battery12VGuard.state.collectAsState().value.verdict.health
    androidx.compose.runtime.LaunchedEffect(alert) {
        val a = alert ?: return@LaunchedEffect
        if (enabled) { toast(a.title); V12Notice.show(a) }
        Battery12VGuard.acknowledgeAlert()
    }
    androidx.compose.runtime.LaunchedEffect(health) { if (health == V12Health.Ok) V12Notice.clear() }
}

/** Whether Home's 12 V card has something to say: the grade is "a bit low" or worse, or an alert is new. */
@Composable
internal fun says12V(): Boolean = V12Notice.current.collectAsState().value != null || Battery12VGuard.state.collectAsState().value.verdict.health.ordinal >= V12Health.Watch.ordinal

/**
 * Home's one-line 12 V card, only when there's something to act on: the grade is "a bit low" or worse, or an alert is
 * new (then outlined in the grade's colour with the advice under it). Tapping opens Battery on its Details (the full
 * card); when the Battery tab is hidden, the full card opens here instead.
 */
@Composable
fun Battery12VCompact(modifier: Modifier = Modifier) {
    val s by Battery12VGuard.state.collectAsState()
    val notice by V12Notice.current.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val openTab = LocalOpenTab.current
    val canOpen = Tab.BATTERY in LocalTabs.current
    var expanded by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    val n = notice
    if (!says12V()) return
    if (expanded && !canOpen) {
        Column(modifier.press { expanded = false }) { Battery12VCard(s) }
        return
    }
    val color = healthColor(s.verdict.health)
    val shape = rounded(22.dp)
    Column(
        modifier.fillMaxWidth().heightIn(min = 56.dp).press {
            V12Notice.clear()
            if (canOpen) {
                // Battery opens on the view it was left on: ask for Details, where the full 12 V card is
                context.getSharedPreferences("nova", android.content.Context.MODE_PRIVATE).edit().putString("batteryView", "details").apply()
                openTab(Tab.BATTERY)
            } else expanded = true
        }.glass(shape)
            .then(if (n != null) Modifier.edge(2.dp, color, shape) else Modifier)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Dot(color, 9.dp)
            Text(v12Headline(s), color = NovaColors.Ink, fontFamily = Body, fontSize = NovaType.Body, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (s.spark.size >= 2) Sparkline(s.spark, color, Modifier.width(72.dp).height(22.dp))
        }
        if (n != null) Text(n.text, color = color, fontFamily = Body, fontSize = NovaType.Body, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
