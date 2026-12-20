package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.Wifi

/** Settings, Wi-Fi: switch it on, pick a network (a phone's hotspot or home Wi-Fi), type the password. */
@Composable
fun WifiPanel() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    if (!Wifi.available(context)) {
        Text("This screen has no Wi-Fi of its own.", color = NovaColors.Muted, fontSize = NovaType.Secondary)
        return
    }
    // Every WifiManager call is a binder call into system_server: none of them runs on the main thread.
    var on by remember { mutableStateOf(true) }
    var current by remember { mutableStateOf<String?>(null) }
    var nets by remember { mutableStateOf(emptyList<Wifi.Network>()) }
    var picked by remember { mutableStateOf<String?>(null) }   // by name: a poll that changes the signal level keeps it open
    var note by remember { mutableStateOf("") }
    var connecting by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }   // until the first read comes back from IO
    // Scan every 10 s while this is open; read the state every 2 s. A state is only set when it changed, so a poll
    // that finds the same networks recomposes nothing.
    LaunchedEffect(on) {
        var n = 0
        while (true) {
            val scan = on && n % 5 == 0
            val read = withContext(Dispatchers.IO) {
                if (scan) Wifi.scan(context)
                Triple(Wifi.isOn(context), Wifi.current(context), Wifi.networks(context))
            }
            if (on != read.first) on = read.first
            if (current != read.second) current = read.second
            if (nets != read.third) nets = read.third
            loaded = true
            n++; delay(2000)
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Wi-Fi", fontSize = 20.sp)
            Text(when { !loaded -> "Checking…"; !on -> "Off"; current != null -> "Connected to $current"; else -> "On, not connected" },
                color = if (current != null) NovaColors.Good else NovaColors.Muted, fontSize = NovaType.Secondary)
        }
        NovaSwitch(checked = loaded && on, onCheckedChange = { want ->
            on = want; note = ""
            scope.launch { withContext(Dispatchers.IO) { Wifi.setOn(context, want) } }
        })
    }
    Text("Use your phone's hotspot or home Wi-Fi, for video and downloads without the car's own data.",
        color = NovaColors.Dim, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 4.dp))
    if (!on || !loaded) return
    if (nets.isEmpty()) Text("Looking for networks… Turn on your phone's hotspot if you're using it.",
        color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 12.dp))
    nets.take(15).forEach { n ->
        val here = n.ssid == current
        Column(Modifier.fillMaxWidth().padding(top = 8.dp)
            .background(if (here) NovaColors.CyanSoft else NovaColors.haze(0x0D), rounded(16.dp)).litEdge(here, rounded(16.dp))
            .press { if (!here) { picked = if (picked == n.ssid) null else n.ssid; note = "" } }
            .padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("▂▄▆█".take(n.level.coerceIn(1, 4)).padEnd(4, ' '), color = NovaColors.Cyan, fontSize = NovaType.Body)
                Text(n.ssid, fontSize = NovaType.Lead, color = NovaColors.Ink, modifier = Modifier.padding(start = 12.dp).weight(1f))
                Text(when { here -> "Connected"; n.security == Wifi.Security.OPEN -> "Open"; else -> "🔒" },
                    color = if (here) NovaColors.Good else NovaColors.Muted, fontSize = NovaType.Secondary)
            }
            if (picked == n.ssid) {
                WifiJoin(n, busy = connecting) { password ->
                    connecting = true
                    scope.launch {
                        val err = withContext(Dispatchers.IO) { Wifi.connect(context, n, password) }
                        note = err ?: "Connecting to ${n.ssid}…"
                        if (err == null) picked = null
                        connecting = false
                    }
                }
            }
        }
    }
    if (note.isNotEmpty()) Text(note, color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 10.dp))
    OutlinedButton(onClick = {
        runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_WIFI_SETTINGS)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }, modifier = Modifier.padding(top = 12.dp)) { Text("Android's Wi-Fi settings") }
}

/**
 * The password and Connect for the network picked, in its own composable: typing recomposes only this, not the
 * network list (which the 2 s poll updates). The password starts empty each time a network is picked.
 */
@Composable
private fun WifiJoin(n: Wifi.Network, busy: Boolean, connect: (String) -> Unit) {
    var password by remember(n.ssid) { mutableStateOf("") }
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
