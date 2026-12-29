package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.CarWifi
import org.oceanlive.nova.icc.Wifi
import org.oceanlive.nova.ui.kit.Button
import org.oceanlive.nova.ui.kit.OutlinedButton

/**
 * Settings, Car's internet: the hotspot the car's own modem joins ([CarWifi]). The names in range come from the screen's
 * Wi-Fi, so a name with an apostrophe or an emoji needn't be typed. The password lives in this page only.
 */
@Composable
fun CarWifiPanel() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<Int?>(null) }
    var near by remember { mutableStateOf(emptyList<String>()) }
    var name by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    WhileShown {
        while (true) {
            val read = withContext(Dispatchers.IO) {
                Wifi.scan(context)
                CarWifi.status() to Wifi.networks(context).filter { it.security == Wifi.Security.WPA }.map { it.ssid }.distinct().take(6)
            }
            if (!busy && status != read.first) status = read.first
            if (near != read.second) near = read.second
            delay(10_000)
        }
    }
    SettingStatus(CarWifi.words(status))
    SettingNote("The hotspot the car itself uses for its internet. It isn't the screen's own Wi-Fi. In Park only. The new one replaces the one the car has now.",
        Modifier.padding(top = 4.dp), color = NovaColors.Dim, line = "Replaces the hotspot the car has now. In Park only")
    for (n in near) OutlinedButton(enabled = !busy, onClick = { name = n; note = "" }, modifier = Modifier.padding(top = 8.dp)) { Text(n, maxLines = 1) }
    OutlinedTextField(name, { name = it; note = "" }, singleLine = true, enabled = !busy, label = { Text("Hotspot's name") },
        modifier = Modifier.fillMaxWidth().padding(top = 10.dp))
    OutlinedTextField(password, { password = it; note = "" }, singleLine = true, enabled = !busy, label = { Text("Password") },
        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth().padding(top = 10.dp))
    Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(enabled = !busy, onClick = {
            val (n, p) = name to password
            busy = true; note = "Sending it to the car…"
            scope.launch {
                try {
                    val before = withContext(Dispatchers.IO) { CarWifi.status() }
                    val err = withContext(Dispatchers.IO) { CarWifi.send(n, p) }
                    if (err != null) { note = err; return@launch }
                    note = "The car is connecting to $n. This can take a minute…"
                    val seen = mutableListOf<Int?>()
                    val end = android.os.SystemClock.elapsedRealtime() + CarWifi.WAIT_MS
                    var a = CarWifi.Answer.WAITING
                    while (a == CarWifi.Answer.WAITING) {
                        delay(1_000)
                        val s = withContext(Dispatchers.IO) { CarWifi.status() }
                        seen += s; if (s != null) status = s
                        a = CarWifi.answer(before, seen, android.os.SystemClock.elapsedRealtime() >= end)
                    }
                    note = when (a) {
                        CarWifi.Answer.JOINED -> { password = ""; "The car is connected to $n." }
                        CarWifi.Answer.STILL -> "The car says it is connected, but not to which hotspot. Turn the old one off and look here again."
                        else -> "The car couldn't join $n. Check the password, and that the hotspot is on, then try again."
                    }
                } finally { busy = false }
            }
        }) { Text("Connect the car") }
        OutlinedButton(onClick = { show = !show }) { Text(if (show) "Hide" else "Show") }
    }
    if (note.isNotEmpty()) SettingStatus(note, Modifier.padding(top = 10.dp))
}
