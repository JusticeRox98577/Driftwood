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
    var on by remember { mutableStateOf(Wifi.isOn(context)) }
    var current by remember { mutableStateOf(Wifi.current(context)) }
    var nets by remember { mutableStateOf(Wifi.networks(context)) }
    var picked by remember { mutableStateOf<Wifi.Network?>(null) }
    var password by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    // Scan every 10 s while this is open; read the state every 2 s.
    LaunchedEffect(on) {
        var n = 0
        while (true) {
            if (on && n % 5 == 0) Wifi.scan(context)
            on = Wifi.isOn(context); current = Wifi.current(context); nets = Wifi.networks(context)
            n++; delay(2000)
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Wi-Fi", fontSize = 20.sp)
            Text(when { !on -> "Off"; current != null -> "Connected to $current"; else -> "On, not connected" },
                color = if (current != null) NovaColors.Good else NovaColors.Muted, fontSize = NovaType.Secondary)
        }
        NovaSwitch(checked = on, onCheckedChange = { want ->
            on = want; note = ""
            scope.launch { withContext(Dispatchers.IO) { Wifi.setOn(context, want) } }
        })
    }
    Text("Use your phone's hotspot or home Wi-Fi, for video and downloads without the car's own data.",
        color = NovaColors.Dim, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 4.dp))
    if (!on) return
    if (nets.isEmpty()) Text("Looking for networks… Turn on your phone's hotspot if you're using it.",
        color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 12.dp))
    nets.take(15).forEach { n ->
        val here = n.ssid == current
        Column(Modifier.fillMaxWidth().padding(top = 8.dp)
            .background(if (here) NovaColors.CyanSoft else NovaColors.haze(0x0D), rounded(16.dp)).litEdge(here, rounded(16.dp))
            .press { if (!here) { picked = if (picked == n) null else n; password = ""; note = "" } }
            .padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("▂▄▆█".take(n.level.coerceIn(1, 4)).padEnd(4, ' '), color = NovaColors.Cyan, fontSize = NovaType.Body)
                Text(n.ssid, fontSize = NovaType.Lead, color = NovaColors.Ink, modifier = Modifier.padding(start = 12.dp).weight(1f))
                Text(when { here -> "Connected"; n.security == Wifi.Security.OPEN -> "Open"; else -> "🔒" },
                    color = if (here) NovaColors.Good else NovaColors.Muted, fontSize = NovaType.Secondary)
            }
            if (picked == n) {
                if (n.security != Wifi.Security.OPEN) {
                    OutlinedTextField(password, { password = it }, singleLine = true, label = { Text("Password") },
                        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp))
                }
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = {
                        val err = Wifi.connect(context, n, password)
                        note = err ?: "Connecting to ${n.ssid}…"
                        if (err == null) picked = null
                    }) { Text("Connect") }
                    if (n.security != Wifi.Security.OPEN) OutlinedButton(onClick = { show = !show }) { Text(if (show) "Hide" else "Show") }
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
