package org.oceanlive.nova.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.oceanlive.nova.icc.DogMode
import org.oceanlive.nova.icc.DogModeLogic
import kotlin.math.roundToInt
import org.oceanlive.nova.message.MessageIcon
import org.oceanlive.nova.message.Messages

/**
 * Dog mode's full-screen page on the main display (icc/DogMode.kt): a calm, dark, large-type message for people
 * looking in through the windows, with the climate, outside temperature, battery and how long it has been running.
 * Not marked safe while driving (it only runs in Park and closes itself when the car leaves Park). The screen stays
 * on, the system bars are hidden, Back does nothing: the only way out is holding Exit for 2 seconds. The layout drifts
 * slowly so nothing burns in.
 */
class DogModeActivity : ComponentActivity() {
    /** Back to Driftwood, not to what Android has under this page. */
    override fun finish() { org.oceanlive.nova.ui.BackToDriftwood.from(this); super.finish() }

    override fun attachBaseContext(newBase: android.content.Context) {
        Lang.load(newBase)
        super.attachBaseContext(Lang.wrap(newBase))
    }

    /** The car's keys (icc/CarKeys.kt) work here too: only mapped keys are taken (CarButtonsRunner.onKey). */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val down = event.action == android.view.KeyEvent.ACTION_DOWN
        if (org.oceanlive.nova.Platform.get(this) == org.oceanlive.nova.Platform.ICC && (down || event.action == android.view.KeyEvent.ACTION_UP) &&
            runCatching { org.oceanlive.nova.icc.CarButtonsRunner.onKey(this, event.keyCode, down, event.repeatCount, eventTime = event.eventTime) }.getOrDefault(false)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Dog mode already over (or Android brought this screen back after Driftwood restarted): closes, but not from
        // inside onCreate. On Android 8.1 (API 27, the head unit) finishing an activity before its launch completes can have the system drop it
        // first, and the launch then fails in reportSizeConfigurations ("ActivityRecord not found"), ending Driftwood.
        if (!DogMode.active) { finishAfterLaunch(); return }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Full brightness while dog mode is on, so the message reads through the windows in daylight. This only
        // overrides this window; the screen's own brightness comes back as soon as dog mode closes.
        window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL }
        // setShowWhenLocked is API 27 (the head unit's 8.1); 8.0 takes the window flag
        if (android.os.Build.VERSION.SDK_INT >= 27) runCatching { setShowWhenLocked(true) }
        else @Suppress("DEPRECATION") window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                Messages.show(this@DogModeActivity, "Hold Exit for 2 seconds to end dog mode")
            }
        })
        org.oceanlive.nova.icc.KeyFocus.watch(window.decorView)
        setContent {
            NovaTheme {
                val st by DogMode.state.collectAsState()
                LaunchedEffect(st.active) {
                    if (!st.active) {
                        val toast = when (st.endedBy) {
                            DogModeLogic.ENDED_LEFT_PARK -> "Dog mode ended: the car left Park"
                            DogModeLogic.ENDED_NO_GEAR -> "Dog mode ended: Driftwood lost the car's gear reading (the car may be locked or asleep)"
                            else -> null
                        }
                        toast?.let { Messages.show(this@DogModeActivity, it, MessageIcon.WARNING) }
                        finish()
                    }
                }
                DogModeScreen(st, onExit = { DogMode.stop("held Exit") })
            }
        }
    }

    private fun finishAfterLaunch() {
        window.decorView.post { if (!isFinishing && !isDestroyed) finish() }
    }

    /** The main screen closed some other way (the system, a task change): dog mode ends with it, climate untouched. */
    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing && DogMode.active) DogMode.stop(DogModeLogic.ENDED_SCREEN_CLOSED)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) WindowInsetsControllerCompat(window, window.decorView).hide(WindowInsetsCompat.Type.systemBars())
    }

    companion object {
        fun open(context: Context) {
            context.startActivity(Intent(context, DogModeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
    }
}

/** Dog mode's own colours: always dark and calm, whatever look Driftwood wears. */
private object DogColors {
    val Back = Color(0xFF05080D)
    val Ink = Color(0xFFE8EEF4)
    val Soft = Color(0xFF9AA8B6)
    val Tile = Color(0xFF0E151E)
    val Warn = Color(0xFFFFB347)
    val WarnBack = Color(0xFF3A2208)
    val Calm = Color(0xFF7FD3C4)
}

@Composable
private fun rememberNow(everyMs: Long): Long {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(everyMs) { while (true) { delay(everyMs); now = SystemClock.elapsedRealtime() } }
    return now
}

private fun tempText(c: Double, f: Boolean, decimals: Int = 0) = LiveText.temp(c, f, decimals)

/** The main display's page. */
@Composable
fun DogModeScreen(st: DogMode.State, onExit: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    // the Ocean's climate bar covers the foot of the upright screen: the button stands above it, where the owner's Dock position is
    val lift by DockLift.flow(context).collectAsState()
    val icc = remember(context) { runCatching { org.oceanlive.nova.Platform.isIcc(context) }.getOrDefault(false) }
    val f = cabinFahrenheit()
    val now = rememberNow(10_000)
    val since = now - st.startedAt
    val (dx, dy) = DogModeLogic.drift(since)
    val msg = DogModeLogic.message(st.warnings, st.readings)
    val r = st.readings
    BoxWithConstraints(Modifier.fillMaxSize().background(DogColors.Back)) {
        val foot = dogExitFoot(lift, icc, upright = maxHeight > maxWidth)
        Column(
            Modifier.fillMaxSize().offset(dx.dp, dy.dp).padding(horizontal = 64.dp, vertical = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        ) {
            msg.banner?.let {
                Text(it, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = 56.sp, color = DogColors.Warn, textAlign = TextAlign.Center,
                    modifier = Modifier.clip(RoundedCornerShape(28.dp)).background(DogColors.WarnBack).padding(horizontal = 40.dp, vertical = 18.dp))
            }
            Text(msg.headline, fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = if (msg.banner == null) 64.sp else 48.sp,
                lineHeight = if (msg.banner == null) 76.sp else 58.sp, color = DogColors.Ink, textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 1400.dp).padding(top = 28.dp))
            msg.note?.let { Text(it, fontFamily = Body, fontSize = 30.sp, color = DogColors.Soft, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 16.dp)) }
            Row(Modifier.padding(top = 44.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                val main = DogModeLogic.mainTemp(r)
                main?.let { (label, c) -> DogTile(label, tempText(c, f, if (label == "Set to") 1 else 0)) }
                if (main?.first == "Set to") r.outsideC?.let { DogTile("Outside", tempText(it, f)) }
                DogTile("Climate", DogModeLogic.climateText(r), warn = r.climateOn == false)
                r.batteryPct?.let { DogTile("Battery", "${it.roundToInt()}%", warn = DogModeLogic.Warning.BATTERY_LOW in st.warnings) }
            }
            Text(DogModeLogic.elapsed(since), fontFamily = Body, fontSize = 26.sp, color = DogColors.Soft, modifier = Modifier.padding(top = 36.dp))
            st.hint?.let {
                Text(it, fontFamily = Body, fontSize = 20.sp, color = DogColors.Warn, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 14.dp))
            }
        }
        HoldToExit(onExit, Modifier.align(Alignment.BottomEnd).padding(start = 28.dp, top = 28.dp, end = 28.dp, bottom = foot.dp))
    }
}

/** Pure: the gap under the button, dp: over the climate bar with a little air, where there is one. */
internal fun dogExitFoot(lift: Int, icc: Boolean, upright: Boolean): Int = 28 + if (icc && upright) lift.coerceAtLeast(0) else 0

@Composable
private fun DogTile(label: String, value: String, warn: Boolean = false) {
    Column(Modifier.clip(RoundedCornerShape(26.dp)).background(DogColors.Tile).padding(horizontal = 34.dp, vertical = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, fontFamily = Body, fontSize = 22.sp, color = DogColors.Soft)
        Text(value, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = 52.sp, color = if (warn) DogColors.Warn else DogColors.Calm, maxLines = 1)
    }
}

/** Exit, held for 2 seconds (a ring of light fills while held; letting go early does nothing). */
@Composable
private fun HoldToExit(onExit: () -> Unit, modifier: Modifier = Modifier) {
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    Box(
        modifier.clip(RoundedCornerShape(30.dp)).background(DogColors.Tile)
            .drawBehind { drawRect(DogColors.Calm.copy(alpha = .28f), size = Size(size.width * progress.value.coerceIn(0f, 1f), size.height)) }
            .semantics { contentDescription = "Hold for 2 seconds to end dog mode" }
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    val run = scope.launch {
                        progress.snapTo(0f)
                        progress.animateTo(1f, tween(2_000, easing = LinearEasing))
                        onExit()
                    }
                    tryAwaitRelease()
                    if (progress.value < 1f) { run.cancel(); scope.launch { progress.animateTo(0f, tween(250)) } }
                })
            },
    ) {
        Text("Hold to exit", fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, color = DogColors.Soft,
            modifier = Modifier.padding(horizontal = 28.dp, vertical = 16.dp))
    }
}

/**
 * The driver display's dog-mode card (ClusterApp shows it instead of the gauges while dog mode runs): the same message
 * and the set or outside temperature and battery. Text only, laid out in the driver display's design frame.
 */
@Composable
fun DogClusterCard(st: DogMode.State) {
    val f = cabinFahrenheit()
    val msg = DogModeLogic.message(st.warnings, st.readings)
    val r = st.readings
    BoxWithConstraints(Modifier.fillMaxSize().background(DogColors.Back)) {
        val px = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        CompositionLocalProvider(LocalDensity provides Density(px / CLUSTER_DESIGN_HEIGHT, 1f)) {
            val since = rememberNow(10_000) - st.startedAt
            val (dx, dy) = DogModeLogic.drift(since, amplitude = 12f)
            Column(Modifier.fillMaxSize().offset(dx.dp, dy.dp).padding(horizontal = 60.dp, vertical = 30.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                msg.banner?.let {
                    Text(it, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = 40.sp, color = DogColors.Warn, textAlign = TextAlign.Center,
                        modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(DogColors.WarnBack).padding(horizontal = 28.dp, vertical = 10.dp))
                }
                Text(msg.headline, fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = 40.sp, lineHeight = 50.sp,
                    color = DogColors.Ink, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 18.dp))
                msg.note?.let { Text(it, fontFamily = Body, fontSize = 26.sp, color = DogColors.Soft, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 10.dp)) }
                val parts = listOfNotNull(
                    DogModeLogic.mainTemp(r)?.let { (label, c) -> "$label ${tempText(c, f, if (label == "Set to") 1 else 0)}" },
                    r.batteryPct?.let { "Battery ${it.roundToInt()}%" },
                )
                if (parts.isNotEmpty()) Text(parts.joinToString("   ·   "), fontFamily = Body, fontSize = 30.sp, color = DogColors.Calm,
                    modifier = Modifier.padding(top = 22.dp))
            }
        }
    }
}

/**
 * The Climate screen's "Dog mode" button: Park only; then the confirm sheet (the warning, the battery threshold,
 * Start / Cancel); Start turns AUTO on when it reads off and opens [DogModeActivity].
 */
@Composable
fun DogModeEntry(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val left = remember { java.util.concurrent.atomic.AtomicBoolean() }
    DisposableEffect(Unit) { onDispose { left.set(true) } }
    var confirm by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var starting by remember { mutableStateOf(false) }
    val running by DogMode.state.collectAsState()
    Column(modifier) {
        Row(Modifier.fillMaxWidth().glass(rounded(24.dp), CardFill).press {
            msg = ""
            if (running.active) { DogModeActivity.open(context); return@press }
            val why = DogMode.mayStart()
            if (why != null) msg = why else confirm = true
        }.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Dog mode", fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, color = NovaColors.Ink)
                Text(if (running.active) "Running · tap to show it" else "Keeps a calm message on the screens while a pet waits in the car. Park only.",
                    fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
            }
        }
        if (msg.isNotEmpty()) Text(msg, fontFamily = Body, fontSize = NovaType.Label, color = NovaColors.Warn, modifier = Modifier.padding(top = 8.dp))
    }
    if (confirm) {
        var min by remember { mutableIntStateOf(DogMode.batteryMin(context)) }
        NovaAlertDialog(
            onDismissRequest = { if (!starting) confirm = false },
            title = { Text("Dog mode") },
            text = {
                Column {
                    Text(DogModeLogic.CONFIRM)
                    Row(Modifier.padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Battery warning below", modifier = Modifier.weight(1f))
                        OutlinedButton(onClick = { min = DogModeLogic.batteryMin(min - 5) }) { Text("−") }
                        Text("$min%", fontWeight = FontWeight.SemiBold)
                        OutlinedButton(onClick = { min = DogModeLogic.batteryMin(min + 5) }) { Text("+") }
                    }
                }
            },
            confirmButton = {
                Button(enabled = !starting, onClick = {
                    starting = true
                    DogMode.setBatteryMin(context, min)
                    val app = context.applicationContext
                    val main = android.os.Handler(android.os.Looper.getMainLooper())
                    // not in this card's scope: dog mode starts even if the screen is left meanwhile, and then its page
                    // (or the reason it didn't start) still has to show
                    kotlin.concurrent.thread(isDaemon = true, name = "dog-mode-start") {
                        val why = runCatching { DogMode.start(app) }.getOrElse { "Dog mode didn't start: ${it.message}" }
                        main.post {
                            starting = false; confirm = false
                            if (why == null) runCatching { DogModeActivity.open(app) }
                            else { msg = why; if (left.get()) Messages.show(app, why, MessageIcon.WARNING) }
                        }
                    }
                }) { Text("Start") }
            },
            dismissButton = { TextButton(enabled = !starting, onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}
