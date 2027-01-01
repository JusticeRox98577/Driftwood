package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.oceanlive.nova.icc.WayOnline
import org.oceanlive.nova.icc.Wifi
import org.oceanlive.nova.ui.kit.Button
import org.oceanlive.nova.ui.kit.OutlinedButton

/** Tests and previews: the Wi-Fi as it should look in Settings. */
internal data class WifiSeen(val on: Boolean, val network: String? = null)
internal val LocalWifiSeen = staticCompositionLocalOf<WifiSeen?> { null }

/** Settings, Wi-Fi: switch it or the car's hotspot on (one chip: only one of them at a time), pick a network (a phone's hotspot or home Wi-Fi), type the password. [ask]: asks Android at once for what the list needs. */
@Composable
fun WifiPanel(ask: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val given = LocalWifiSeen.current
    if (given == null && !Wifi.available(context)) {
        SettingStatus("This screen has no Wi-Fi of its own.")
        return
    }
    // Every WifiManager call is a binder call into system_server: none of them runs on the main thread.
    var on by remember { mutableStateOf(given?.on ?: true) }
    var current by remember { mutableStateOf(given?.network) }
    var nets by remember { mutableStateOf(emptyList<Wifi.Network>()) }
    var picked by remember { mutableStateOf<String?>(null) }   // by name and lock (Network.key): a poll that changes the signal level keeps it open
    var note by remember { mutableStateOf("") }
    var connecting by remember { mutableStateOf(false) }
    var throughCar by remember { mutableStateOf(false) }   // online over the car's modem, not over this Wi-Fi
    var loaded by remember { mutableStateOf(given != null) }   // until the first read comes back from IO
    var blind by remember { mutableStateOf<Wifi.Blind?>(null) }     // why nothing is listed
    if (ask) LaunchedEffect(Unit) { if (withContext(Dispatchers.IO) { Wifi.blind(context) } == Wifi.Blind.PERMISSION) Wifi.askToSee(context) }
    var currentLock by remember { mutableStateOf<Wifi.Security?>(null) }
    var sure by remember { mutableStateOf<String?>(null) }     // the open copy of a protected network, warned about once
    // what the switch was set to, shown until Android says the same (it takes a few seconds) or for 8 s
    var want by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(want) { if (want != null) { delay(8_000); want = null } }
    // Scan every 10 s while this is open; read the state every 2 s. A state is only set when it changed, so a poll
    // that finds the same networks recomposes nothing.
    if (given == null) WhileShown {
        var scanned = Long.MIN_VALUE / 2
        while (true) {
            val now = android.os.SystemClock.elapsedRealtime()
            val scan = on && now - scanned >= 10_000
            if (scan) scanned = now
            val read = withContext(Dispatchers.IO) {
                if (scan) Wifi.scan(context)
                Triple(Wifi.isOn(context), Wifi.current(context) to Wifi.currentSecurity(context), Wifi.networks(context))
            }
            if (on != read.first) on = read.first
            if (want == read.first) want = null
            if (current != read.second.first) current = read.second.first
            if (currentLock != read.second.second) currentLock = read.second.second
            if (nets != read.third) nets = read.third
            throughCar = withContext(Dispatchers.IO) { WayOnline.throughCar(context) }
            blind = if (nets.isEmpty()) withContext(Dispatchers.IO) { Wifi.blind(context) } else null
            loaded = true
            delay(2000)
        }
    }
    val now = when { !loaded -> "Checking…"; want == true && !on -> "Switching on…"; want == false && on -> "Switching off…"; !on -> "Off"
        else -> WayOnline.words(current, throughCar, "On, not connected") { "Connected to $it" } }
    val session by coastPlayRuns()
    val hotspot = rememberHotspot()
    var question by remember { mutableStateOf<StockAsk?>(null) }
    fun turnWifi(turn: Boolean) { want = turn; scope.launch { withContext(Dispatchers.IO) { Wifi.setOn(context, turn) } } }
    SettingSwitch("Wi-Fi", now, loaded && (want ?: on), { turn ->
        note = ""
        scope.launch {
            val q = if (turn) StockAsk.wifiOn(withContext(Dispatchers.IO) { Wifi.hotspotOn(context) }) else StockAsk.wifiOff(session?.session != null)
            question = q
            if (q == null) turnWifi(turn)
        }
    }, line = now, noteColor = if (current != null) NovaColors.Good else NovaColors.Muted)
    SettingNote("Use your phone's hotspot or home Wi-Fi, for video and downloads without the car's own data.", Modifier.padding(top = 4.dp), color = NovaColors.Dim)
    val hot = hotspot.state
    if (hot.on != null) {
        val line = when { hot.want == true -> "Switching on…"; hot.want == false -> "Switching off…"; hot.on -> "On"; else -> "Off" }
        SettingSwitch("Hotspot", line, hot.want ?: hot.on, { turn ->
            val q = StockAsk.hotspot(turn, session?.session != null)
            question = q
            if (q == null) hotspot.turn(turn)
        }, Modifier.padding(top = 12.dp), line = line, enabled = hot.want == null)
        if (hot.refused) SettingStatus(HOTSPOT_REFUSED, Modifier.padding(top = 10.dp))
    }
    question?.let { q ->
        SettingStatus(q.words, Modifier.padding(top = 10.dp))
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            OutlinedButton(onClick = { question = null }) { Text("Cancel") }
            Button(onClick = { question = null; if (q.hotspot) hotspot.turn(q.on) else turnWifi(q.on) }) { Text(if (q.on) "Turn on" else "Turn off") }
        }
    }
    if (!on || !loaded) return
    if (nets.isEmpty()) SettingStatus(when (blind) {
        Wifi.Blind.PERMISSION -> "Android only lists networks for an app that may use the location."
        Wifi.Blind.LOCATION_OFF -> "Android lists no networks while its location is off. Pick yours in Android's Wi-Fi settings."
        null -> "Looking for networks… Turn on your phone's hotspot if you're using it."
    }, Modifier.padding(top = 12.dp))
    if (nets.isEmpty() && blind == Wifi.Blind.PERMISSION) Button(onClick = { Wifi.askToSee(context) }, modifier = Modifier.padding(top = 10.dp)) { Text("Show networks") }
    nets.take(15).forEach { n ->
        val here = n.ssid == current && (currentLock == null || currentLock == n.security)
        Column(Modifier.fillMaxWidth().padding(top = 8.dp)
            .background(if (here) NovaColors.CyanSoft else NovaColors.haze(0x0D), rounded(16.dp)).litEdge(here, rounded(16.dp))
            .press { if (!here) { picked = if (picked == n.key) null else n.key; note = ""; sure = null } }
            .padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("▂▄▆█".take(n.level.coerceIn(1, 4)).padEnd(4, ' '), color = NovaColors.Cyan, fontSize = NovaType.Body)
                androidx.compose.material3.Text(n.ssid, fontSize = NovaType.Lead, color = NovaColors.Ink, modifier = Modifier.padding(start = 12.dp).weight(1f))
                Text(when { here -> "Connected"; n.security == Wifi.Security.OPEN -> "Open"; else -> "🔒" },
                    color = if (here) NovaColors.Good else NovaColors.Muted, fontSize = NovaType.Secondary)
            }
            if (picked == n.key) {
                WifiJoin(n, busy = connecting) { password ->
                    connecting = true
                    scope.launch {
                        val err = withContext(Dispatchers.IO) { Wifi.connect(context, n, password, sure = sure == n.key) }
                        sure = n.key.takeIf { err == Wifi.OPEN_TWIN }
                        note = err ?: "Connecting to ${n.ssid}…"
                        if (err == null) {
                            // Android only took it; whether the password was right shows by joining, or not
                            val ok = withContext(Dispatchers.IO) {
                                withTimeoutOrNull(20_000) { while (!Wifi.joined(context, n.ssid)) delay(1_000); true }
                            }
                            note = if (ok == true) "Connected to ${n.ssid}." else "Couldn't join ${n.ssid}. " +
                                (if (n.security == Wifi.Security.OPEN) "Move closer" else "Check the password") + " and try again."
                            if (ok == true) picked = null
                        }
                        connecting = false
                    }
                }
            }
        }
    }
    if (note.isNotEmpty()) SettingStatus(note, Modifier.padding(top = 10.dp))
    OutlinedButton(onClick = {
        runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_WIFI_SETTINGS)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }, modifier = Modifier.padding(top = 12.dp)) { RowTitle("Android's Wi-Fi settings") }
}

/**
 * The password and Connect for the network picked, in its own composable: typing recomposes only this, not the
 * network list (which the 2 s poll updates). The password starts empty each time a network is picked.
 */
@Composable
private fun WifiJoin(n: Wifi.Network, busy: Boolean, connect: (String) -> Unit) {
    var password by remember(n.key) { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    if (n.security != Wifi.Security.OPEN) {
        OutlinedTextField(password, { password = it }, singleLine = true, label = { Text("Password") },
            visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp))
    }
    Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(enabled = !busy, onClick = { connect(password) }) { Text("Connect") }
        if (n.security != Wifi.Security.OPEN) OutlinedButton(onClick = { show = !show }) { Text(if (show) "Hide" else "Show") }
    }
}
