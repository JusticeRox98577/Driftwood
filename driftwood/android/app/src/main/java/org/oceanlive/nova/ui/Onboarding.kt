package org.oceanlive.nova.ui

import androidx.compose.ui.platform.LocalInspectionMode
import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Slider
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.DriveOverlay
import org.oceanlive.nova.icc.Setup
import org.oceanlive.nova.ui.kit.SecondButton
import org.oceanlive.nova.ui.kit.TextButton

/** First-start tour on the Ocean: shown once, replayable from Settings, About. Remembers its step across restarts. */
object Tour {
    private fun prefs(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)
    private val shown = kotlinx.coroutines.flow.MutableStateFlow<Boolean?>(null)
    fun flow(c: Context): kotlinx.coroutines.flow.StateFlow<Boolean?> {
        if (shown.value == null) shown.value = !prefs(c).getBoolean("tourDone", false)
        return shown
    }
    fun step(c: Context) = prefs(c).getInt("tourStep", 0)
    fun saveStep(c: Context, i: Int) = prefs(c).edit().putInt("tourStep", i).apply()
    fun finish(c: Context) { prefs(c).edit().putBoolean("tourDone", true).putInt("tourStep", 0).apply(); shown.value = false }
    fun replay(c: Context) { prefs(c).edit().putInt("tourStep", 0).apply(); shown.value = true }
}

/** A setting a step can check and fix: its state, the fix (blocking, off the main thread) and a manual fallback. */
private class Check(
    val label: String,
    val isOn: (Context) -> Boolean,
    val fix: ((Context, (String) -> Unit) -> String?)? = null,
    val fixLabel: String = "Do it for me",
    val manual: ((Context) -> Unit)? = null,
    val manualLabel: String = "",
    /** The car data bridge: set up by itself as soon as the page is there (icc/BridgeSetup.setUpByItself). */
    val bridge: Boolean = false,
)

private class Step(val title: String, val lines: List<String>, val checks: List<Check> = emptyList(), val dock: Boolean = false,
    val side: Boolean = false, val wifi: Boolean = false)

/** Whether the car is on the internet now, by its own connection or Wi-Fi. */
private fun online(c: Context): Boolean = org.oceanlive.nova.nav.map.NavMap.online(c)

private val STEPS = listOf(
    Step("Welcome to Driftwood", listOf(
        "Driftwood is a faster home screen for your Ocean: your car, music, maps, apps and climate in one place.",
        "This short tour sets everything up. Most steps have a \"Do it for me\" button, so you won't need Android's menus.",
        "You can skip any step and come back later: Settings, About, \"Show the tour again\".",
    )),
    Step("Driving side", listOf(
        "Is your Ocean left-hand drive (steering wheel on the left) or right-hand drive?",
        "Driftwood puts the dock's Home, the floating buttons and the driver's climate controls on your side. You can change it later in Settings.",
    ), side = true),
    Step("Connect to Wi-Fi", listOf(
        "The next step downloads the car data bridge, so the car has to be online: on your home Wi-Fi or your phone's hotspot.",
        "Tap your network, type its password and tap Connect. Once the car is online, tap Next.",
    ), listOf(Check("Internet", ::online)), wifi = true),
    Step("Setting up", listOf(
        "Driftwood uses the car's own Android tools to give itself the permissions it needs (car data, music, location).",
        "This happens by itself a few seconds after Driftwood first opens. Driftwood may close and reopen once while it does: that's normal, and the tour carries on where it was.",
        "Driftwood also installs the car data bridge, a small app of ours for the climate, the cameras, charging and more. " +
            "Tap Install when Android asks. Driftwood then starts it, now and after every restart of the car.",
        "Voice commands are off until you switch them on in Settings, Voice; only then does Driftwood use the microphone.",
    ), listOf(
        Check("Car data bridge", { org.oceanlive.nova.icc.BridgeSetup.bridgeUp() }, bridge = true, fixLabel = "Set up"),
        Check("Permissions", Setup::permissionsGranted, fix = { c, _ -> org.oceanlive.nova.icc.Grants.grantNow(c) }, fixLabel = "Try again"),
    )),
    Step("Floating Back and Home", listOf(
        "The Ocean's screen has no Back or Home button, so Driftwood adds a small floating one over every app.",
        "Tap it: go back.  Hold it: go home.  Drag it: move it anywhere.",
        "Android lists this under Accessibility because it draws over other apps. It doesn't read your screen.",
        "If \"Do it for me\" doesn't work: open Android's settings, tap Accessibility, then \"Driftwood back button\", and switch it on.",
    ), listOf(Check("Floating buttons", Setup::backButtonOn,
        fix = { c, _ -> Setup.turnOnBackButton(c) },
        manual = { c -> Setup.accessibilitySettings(c) }, manualLabel = "Open Android's settings"))),
    Step("Home screen and driving", listOf(
        "Make Driftwood the car's home screen, so the car starts on Driftwood and Home comes back to it.",
        "Holding the floating button always opens Fisker's own screen, so nothing of Fisker's is lost.",
        "While driving, the car normally blocks other apps. Driftwood stays on top so you keep your music and map. The car's warning lights and driver display aren't touched.",
    ), listOf(
        Check("Driftwood is the home screen", Setup::novaIsHome,
            fix = { c, _ -> org.oceanlive.nova.icc.HomeRecovery.setOwnerChoseFisker(c, false); Setup.makeNovaHome(c) },
            manual = { c -> Setup.homeSettings(c) }, manualLabel = "Pick it myself"),
        Check("Driftwood stays on while driving", DriveOverlay::enabled, fix = { c, _ -> DriveOverlay.setEnabled(c, true); null }, fixLabel = "Turn on"),
    )),
    Step("Music", listOf(
        "Driftwood shows what's playing and its cover art from any app, and from your phone over Bluetooth.",
        "Pair your phone in Fisker's screen first (hold the floating button). After that Driftwood can switch phones and play from them.",
        "On the Music tab, pick the source: Apps or Bluetooth.",
        "The same access lets quick settings list the notifications of all your apps. They're read on the car only, and you can " +
            "switch that off in Settings, Quick settings.",
    ), listOf(Check("Music access", Setup::mediaAccessOn, fix = { c, _ -> Setup.turnOnMediaAccess(c) }))),
    Step("A voice for maps", listOf(
        "The car's own voice is locked to Fisker's apps, so map apps like Organic Maps and ABRP crash when they try to speak.",
        "Driftwood installs a small free voice (eSpeak) and makes it the default, so they work. Android may ask you to tap Install.",
    ), listOf(Check("Voice installed", Setup::voiceInstalled, fix = { c, p -> Setup.installVoice(c, p) }, fixLabel = "Install the voice"))),
    Step("Climate strip", listOf(
        "The thin strip at the bottom of the screen is the climate bar. Driftwood can show its own there.",
        "To switch between Driftwood's and Fisker's, swipe down from the top for quick settings and tap Climate bar.",
        "Temperature, fan, volume and the Home button below the screen are physical buttons and keep working as always.",
        "The full climate controls are on Driftwood's Climate tab.",
    )),
    Step("Dock position", listOf(
        "Slide until Driftwood's menu bar sits just above the climate buttons. It moves as you slide.",
        "Other apps (maps, ABRP, Firefox) end at the bottom of this bar too, so nothing hides behind the climate strip.",
    ), dock = true),
    Step("You're all set", listOf(
        "Driftwood updates itself: it checks for new versions after it starts, and you can check any time in Settings, Updates.",
        "Settings has everything from this tour, plus Motion effects (off by default to keep Driftwood fast).",
        "Enjoy the drive.",
    )),
)

@Composable
fun Onboarding(onDone: () -> Unit) {
    val context = LocalContext.current
    var i by remember { mutableIntStateOf(Tour.step(context).coerceIn(0, STEPS.lastIndex)) }
    fun go(n: Int) { i = n.coerceIn(0, STEPS.lastIndex); Tour.saveStep(context, i) }
    // the Wi-Fi step is passed over while the car is online; Back still goes to it
    var isOnline by remember { mutableStateOf(false) }
    WhileShown { while (true) { isOnline = withContext(Dispatchers.IO) { online(context) }; delay(2000) } }
    fun next() = go(if (STEPS.getOrNull(i + 1)?.wifi == true && isOnline) i + 2 else i + 1)
    val lift by DockLift.flow(context).collectAsState()
    val dockStep = STEPS[i].dock
    Box(Modifier.fillMaxSize().overPanel().background(NovaColors.Deep)) {
        Backdrop()
        // On the dock step, a stand-in menu bar sits exactly where the real one will, so the slider shows what it does.
        if (dockStep) Box(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 28.dp).padding(bottom = lift.dp),
            contentAlignment = Alignment.BottomCenter) {
            Box(Modifier.fillMaxWidth().height(72.dp).glass(PillShape), contentAlignment = Alignment.Center) {
                Text("Driftwood's menu bar", color = NovaColors.Ink, fontSize = 18.sp)
            }
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 40.dp)
            .padding(top = 48.dp, bottom = if (dockStep) lift.dp + 100.dp else 48.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Step ${i + 1} of ${STEPS.size}", color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.weight(1f))
                if (i < STEPS.lastIndex) TextButton(onClick = onDone) { Text("Skip tour", fontSize = NovaType.Body) }
            }
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                STEPS.indices.forEach { n ->
                    Box(Modifier.height(6.dp).width(if (n == i) 34.dp else 14.dp)
                        .background(if (n <= i) NovaColors.Cyan else NovaColors.haze(0x33), CircleShape))
                }
            }
            AnimatedContent(i, Modifier.weight(1f).fillMaxWidth(), label = "tour",
                transitionSpec = { fadeIn(tween(250)).togetherWith(fadeOut(tween(150))) }) { n ->
                StepPage(STEPS[n])
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                if (i > 0) SecondButton(onClick = { go(i - 1) }, Modifier.weight(1f).height(64.dp)) { Text("Back", fontSize = 20.sp) }
                Button(onClick = { if (i == STEPS.lastIndex) onDone() else next() }, Modifier.weight(1f).height(64.dp)) {
                    Text(if (i == STEPS.lastIndex) "Start using Driftwood" else "Next", fontSize = 20.sp)
                }
            }
        }
    }
}

@Composable
private fun StepPage(step: Step) {
    val context = LocalContext.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 40.dp, bottom = 24.dp)) {
        Text(step.title, fontFamily = Display, fontWeight = FontWeight.Light, fontSize = 52.sp, color = NovaColors.Ink, lineHeight = 58.sp)
        Spacer(Modifier.height(24.dp))
        step.lines.forEach { Text(inThisLook(it), fontSize = 21.sp, lineHeight = 30.sp, color = NovaColors.Muted, modifier = Modifier.padding(bottom = 16.dp)) }
        step.checks.forEach { CheckRow(it) }
        if (step.side) DriveSidePicker()
        if (step.wifi) Column(Modifier.fillMaxWidth().padding(top = 16.dp)) { WifiPanel(ask = true) }
        if (step.dock) {
            DockLiftSlider(Modifier.padding(top = 16.dp), numberSize = 18.sp, numberStart = 14.dp)
        }
    }
}


@Composable
private fun CheckRow(check: Check) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<Boolean?>(null) }          // null: not looked yet
    val on = state == true
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    // Re-check now and then: a manual switch in Android's settings, or the set-up finishing in the background.
    // Each look asks Android several things: off the main thread, and only while this page is in front.
    WhileShown { while (true) { state = withContext(Dispatchers.IO) { check.isOn(context) }; delay(1500) } }
    Column(Modifier.fillMaxWidth().padding(top = 12.dp).glass(rounded(22.dp)).padding(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(14.dp).background(when (state) { true -> NovaColors.Good; false -> NovaColors.Warn; null -> NovaColors.Dim }, CircleShape))
            Text(check.label, fontSize = 21.sp, color = NovaColors.Ink, modifier = Modifier.padding(start = 14.dp).weight(1f))
            Text(when (state) { true -> "On"; false -> "Not yet"; null -> "…" }, fontSize = 18.sp,
                color = when (state) { true -> NovaColors.Good; false -> NovaColors.Warn; null -> NovaColors.Muted })
        }
        if (check.bridge) {
            val s by org.oceanlive.nova.icc.BridgeSetup.settingUp.collectAsState()
            var offline by remember { mutableStateOf(false) }
            if (state == false && !LocalInspectionMode.current) LaunchedEffect(Unit) {
                // it begins once, as soon as the car is in Park and online: the bridge is a download
                while (true) {
                    offline = !withContext(Dispatchers.IO) { online(context) }
                    if (!offline) org.oceanlive.nova.icc.BridgeSetup.setUpByItself(context)
                    delay(3000)
                }
            }
            if (state == false && !s.busy) Button(onClick = { org.oceanlive.nova.icc.BridgeSetup.setUpByItself(context, byHand = true) },
                modifier = Modifier.padding(top = 14.dp).height(56.dp)) { Text(check.fixLabel, fontSize = 18.sp) }
            if (state == false && offline && !s.busy) Text("The car isn't online yet. Tap Back to connect it to Wi-Fi.", color = NovaColors.Warn,
                fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 10.dp))
            if (state != true) s.said?.let { Text(liveNumbers(it, s.busy), color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 10.dp)) }
        } else if (state == false) Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            check.fix?.let { fix ->
                Button(enabled = !busy, onClick = {
                    busy = true; note = "Working…"
                    scope.launch {
                        val r = withContext(Dispatchers.IO) {
                            runCatching { fix(context) { p -> scope.launch { note = p } } }.getOrElse { it.message ?: "That didn't work." }
                        }
                        val now = withContext(Dispatchers.IO) { check.isOn(context) }
                        state = now; busy = false
                        note = if (r == null || now) null else r
                    }
                }, modifier = Modifier.height(56.dp)) { Text(check.fixLabel, fontSize = 18.sp) }
            }
            check.manual?.let { m ->
                SecondButton(onClick = { m(context) }, modifier = Modifier.height(56.dp)) { Text(check.manualLabel, fontSize = 18.sp) }
            }
        }
        note?.let { Text(liveNumbers(it, busy), color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 10.dp)) }
    }
}
