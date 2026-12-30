package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.CarProbe
import org.oceanlive.nova.icc.LocalAdb
import org.oceanlive.nova.ui.kit.Button
import org.oceanlive.nova.ui.kit.OutlinedButton

/** Settings, "ADB on this car": shell commands through the head unit's own adbd (icc/LocalAdb.kt). */
@Composable
fun AdbSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var ok by remember { mutableStateOf<Boolean?>(null) }
    var output by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var cmd by remember { mutableStateOf("id") }
    var bridge by remember { mutableStateOf(LocalAdb.bridgeOn) }
    val revCtx = androidx.compose.ui.platform.LocalContext.current
    // the address saved for the Wi-Fi it's on: Wifi.current is a WifiManager call, so it's read off the main thread
    // (and only fills the box while nobody has typed in it)
    var host by remember { mutableStateOf("192.0.2.10:443") }
    LaunchedEffect(Unit) {
        val start = withContext(Dispatchers.IO) {
            val auto = org.oceanlive.nova.icc.ReverseAuto
            auto.shown(auto.saved(revCtx, org.oceanlive.nova.icc.Wifi.current(revCtx)), auto.typed(revCtx), "192.0.2.10:443")
        }
        if (host == "192.0.2.10:443") host = start
    }
    var reverse by remember { mutableStateOf(LocalAdb.reverseRunning) }
    var reverseStatus by remember { mutableStateOf(LocalAdb.reverseStatus) }
    var reverseAuto by remember { mutableStateOf(false) }
    var reverseSaved by remember { mutableStateOf(emptyMap<String, String>()) }
    fun recheck() { ok = null; LocalAdb.forgetAbsent(); scope.launch { ok = withContext(Dispatchers.IO) { LocalAdb.available() } } }
    LaunchedEffect(Unit) { LocalAdb.forgetAbsent(); ok = withContext(Dispatchers.IO) { LocalAdb.available() } }
    WhileShown {
        while (true) {
            reverseStatus = LocalAdb.reverseStatus; reverse = LocalAdb.reverseRunning
            bridge = LocalAdb.bridgeOn                      // it switches itself off after 30 minutes
            val (auto, saved) = withContext(Dispatchers.IO) {
                org.oceanlive.nova.icc.ReverseAuto.enabled(revCtx) to org.oceanlive.nova.icc.ReverseAuto.savedAll(revCtx)
            }
            if (reverseAuto != auto) reverseAuto = auto
            if (reverseSaved != saved) reverseSaved = saved
            kotlinx.coroutines.delay(1000)
        }
    }

    // [after]: more for the text, read once the commands are done
    fun run(label: String, upload: Boolean, vararg commands: String, after: (() -> String)? = null) {
        busy = true; output = "$label…"
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                LocalAdb.forgetAbsent()                      // asked by the owner: really try, even if adbd was missing just now
                commands.joinToString("\n") { c ->
                    "$ $c\n" + runCatching { LocalAdb.exec(c) }.getOrElse {
                        ((it as? LocalAdb.StreamTimeout)?.partial ?: "") + "(failed: ${it.javaClass.simpleName}: ${it.message})\n"
                    }
                } + after?.let { "\n" + it() }.orEmpty()
            }
            output = text
            if (upload) {
                val r = withContext(Dispatchers.IO) { CarProbe.upload("Nova Car Probe report ($label)\n$text") }
                output = r + "\n\n" + text
            }
            busy = false
        }
    }

    // the owner's own car only: the testers' cars and everybody else's don't have it
    if (org.oceanlive.nova.icc.InlayTest.here(context)) Group("Driver display test", open = true) {
        Text("Whether a picture of Driftwood's can be seen on the driver display, and where. In Park, about five minutes.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary)
        Button(onClick = { org.oceanlive.nova.icc.InlayTest.open(context) }, modifier = Modifier.padding(top = 8.dp)) { RowTitle("Open the driver display test") }
    }

    // the owner's own car, and only a build that brings them (build.gradle.kts, driftwoodOwnTrial)
    if (org.oceanlive.nova.icc.InlayTest.here(context) && OwnTrial.there) Group("Driftwood World", open = true) {
        val parked by rememberParked()
        fun open(page: Class<*>?) { if (page != null) context.startActivity(android.content.Intent(context, page).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
        Text("The 3D world, with a speed test that says how smoothly this screen draws it. In Park, about two minutes.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary)
        Button(enabled = parked, onClick = { open(OwnTrial.world) }, modifier = Modifier.padding(top = 8.dp)) { RowTitle("Open the world") }
        if (OwnTrial.window != null) Button(enabled = parked, onClick = { open(OwnTrial.window) }, modifier = Modifier.padding(top = 8.dp)) { RowTitle("Driver's window test") }
    }

    Group("Remote diagnostics") {
        var on by remember { mutableStateOf(org.oceanlive.nova.icc.RemoteDiag.enabled(context)) }
        var st by remember { mutableStateOf(org.oceanlive.nova.icc.RemoteDiag.status) }
        var maySet by remember { mutableStateOf(org.oceanlive.nova.icc.RemoteDiag.maySet(context)) }
        var stays by remember { mutableStateOf(org.oceanlive.nova.icc.RemoteDiag.stays(context)) }
        WhileShown(on) { while (true) {
            st = org.oceanlive.nova.icc.RemoteDiag.status
            if (on && !org.oceanlive.nova.icc.RemoteDiag.enabled(context)) { on = false; maySet = false }   // its time was up
            if (maySet && !org.oceanlive.nova.icc.RemoteDiag.maySet(context)) maySet = false
            kotlinx.coroutines.delay(1000)
        } }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                RowTitle("Let Ocean Live run checks on this car remotely", fontSize = NovaType.Body)
                Text("Driftwood asks hardware.oceanlive.org for a command every 20 s, runs it through this car's ADB and sends back the " +
                    "output. Only this car (once approved), and only while this is on. The server takes commands only with Ocean Live's " +
                    "release key; the car trusts the server and can't check that itself. " +
                    (if (org.oceanlive.nova.OwnerPreview.untriedCommands) "In Park every command runs. While driving only those run that just read: logs, displays, memory and car data. " +
                        "Whatever could change or open something is refused then. "
                    else "Shell commands run only in Park; reading car data works while driving, too. ") +
                    "In Park each command shows on the screen; while driving nothing shows. All of them are in the Drive log. " +
                    (if (stays) "Stays on until you switch it off." else "Switches itself off after 4 hours."),
                    color = NovaColors.Muted, fontSize = NovaType.Secondary)
            }
            NovaSwitch(checked = on, onCheckedChange = { on = it; if (!it) maySet = false; org.oceanlive.nova.icc.RemoteDiag.setEnabled(context, it) })
        }
        // the owner's own car only
        if (on && org.oceanlive.nova.OwnerPreview.untriedCommands) SettingSwitch("Keep it on", "No limit of 4 hours, also after the car was off. What may change car settings still ends after 4 hours.",
            stays, { stays = it; org.oceanlive.nova.icc.RemoteDiag.setStays(context, it) }, Modifier.padding(top = 6.dp), line = "No limit of 4 hours, also after the car was off")
        if (on) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
            Column(Modifier.weight(1f)) {
                RowTitle("Let it change car settings, too", fontSize = NovaType.Body)
                Text("Off: it can't change the car's own settings (climate, lights and the like), but its shell commands can still change " +
                    "Android settings and apps on this screen. On: it can also change what Driftwood's own Set button can, in Park, " +
                    "without asking here each time.", color = NovaColors.Warn, fontSize = NovaType.Secondary)
            }
            NovaSwitch(checked = maySet, onCheckedChange = { maySet = it; org.oceanlive.nova.icc.RemoteDiag.setMaySet(context, it) })
        }
        Text(st, fontSize = NovaType.Secondary, color = NovaColors.Muted, modifier = Modifier.padding(top = 6.dp))
        if (org.oceanlive.nova.icc.RemoteDiag.last.isNotEmpty())
            Text("Last command: " + org.oceanlive.nova.icc.RemoteDiag.last.take(120), fontSize = NovaType.Secondary, color = NovaColors.Dim)
    }

    Group("ADB to my computer") {
        var on by remember { mutableStateOf(org.oceanlive.nova.icc.AdbBridge.enabled(context)) }
        var addr by remember { mutableStateOf(org.oceanlive.nova.icc.AdbBridge.host(context).let { h ->
            if (h.isEmpty()) "" else "$h:${org.oceanlive.nova.icc.AdbBridge.port(context)}" }) }
        var st by remember { mutableStateOf(org.oceanlive.nova.icc.AdbBridge.status) }
        // (the switch too: it goes off by itself after 2 hours)
        WhileShown { while (true) { st = org.oceanlive.nova.icc.AdbBridge.status; on = org.oceanlive.nova.icc.AdbBridge.enabled(context); kotlinx.coroutines.delay(1000) } }
        Text("Driftwood connects out to your computer and joins it to this car's ADB, so adb on the computer reaches the car " +
            "directly. Same rights as Driftwood's ADB, not root. Switches itself off after 2 hours. On the computer run: " +
            "${org.oceanlive.nova.icc.AdbBridge.SOCAT}, then adb connect 127.0.0.1:15555.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary)
        Text("Only on your own network: the connection isn't encrypted or checked, and whoever answers at that address gets " +
            "the car's ADB while this is on.", color = NovaColors.Warn, fontSize = NovaType.Secondary)
        androidx.compose.material3.OutlinedTextField(value = addr, onValueChange = { addr = it.take(80) }, singleLine = true,
            label = { Text("Computer address (IP or IP:port, port 7000 if none)") },
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
            Text(st, fontSize = NovaType.Secondary, color = NovaColors.Muted, modifier = Modifier.weight(1f))
            NovaSwitch(checked = on, onCheckedChange = { want ->
                if (want && org.oceanlive.nova.icc.AdbBridge.parse(addr) == null) { st = "That address doesn't look right"; return@NovaSwitch }
                on = want; org.oceanlive.nova.icc.AdbBridge.setEnabled(context, want, addr)
            })
        }
    }

    Group("ADB on this car") {
        Text(
            when (ok) {
                null -> "Checking…"
                true -> "This car's ADB answers Driftwood directly (as Android's shell user, not root)."
                false -> "ADB didn't answer just now (it may be restarting). The buttons still try, waiting up to 15 s."
            },
            color = if (ok == true) NovaColors.Good else NovaColors.Muted, fontSize = NovaType.Secondary,
        )
        if (ok == false) OutlinedButton(onClick = { recheck() }, modifier = Modifier.padding(top = 6.dp)) { Text("Try again") }

        val pkg = context.packageName
        Row(Modifier.padding(top = 8.dp)) {
            Button(enabled = !busy, onClick = {
                run("permissions", false,
                    "pm grant $pkg android.permission.READ_LOGS",
                    "pm grant $pkg android.permission.DUMP",
                    "pm grant $pkg android.permission.WRITE_SECURE_SETTINGS",
                    "pm grant $pkg android.permission.PACKAGE_USAGE_STATS",
                    "appops set $pkg GET_USAGE_STATS allow",
                    // notification access: Nova's media card shows and controls what other apps play
                    "cmd notification allow_listener $pkg/org.oceanlive.nova.media.MediaListener",
                    "pm grant $pkg android.permission.ACCESS_FINE_LOCATION",
                    "pm grant $pkg android.permission.ACCESS_COARSE_LOCATION",
                    // the microphone is granted only when voice commands are switched on (Settings, Voice)
                    "dumpsys package $pkg | grep -E 'READ_LOGS|DUMP|WRITE_SECURE|USAGE_STATS|RECORD_AUDIO'")
            }) { RowTitle("Give Driftwood extra permissions") }
        }
        Text("Reading the system log, dumping services, changing secure settings, which apps are used and when, notification " +
            "access (what's playing, and the notifications in quick settings) and the car's location. Driftwood restarts after a " +
            "permission change.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary)
        Row(Modifier.padding(top = 8.dp)) {
            Button(enabled = !busy, onClick = {
                run("car dump", true,
                    "dumpsys car_service",
                    "dumpsys activity service com.android.car",
                    "logcat -d -v time -t 3000 | grep -iE 'battery|soc|charg|range|VHAL|Vehicle|kwh|ICC_'")
            }) { RowTitle("Car data dump (uploads)") }
        }
        Text("What the car service and the log show about the car, uploaded to hardware.oceanlive.org for you.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary)
        Row(Modifier.padding(top = 8.dp)) {
            Button(enabled = !busy, onClick = {
                run("display check", true,
                    "dumpsys display",
                    "dumpsys clusterproxyservice",
                    "dumpsys activity service com.harman.car.cluster",
                    "dumpsys activity service com.harman.ethernetapp",
                    "dumpsys package com.harman.car.cluster | grep -iE 'activity|service|permission|Receiver' | head -60",
                    "getprop | grep -iE 'cluster|display|hdmi|multidisplay|ipc'",
                    "settings list global | grep -iE 'cluster|display'",
                    "settings list system | grep -iE 'cluster|display'",
                    "dumpsys window displays | head -80",
                    "dumpsys activity activities | grep -E 'Display #|Stack #|TaskRecord|Hist #' | head -60",
                    "dumpsys SurfaceFlinger | grep -iE 'layerStack|Display [0-9]|name=|HWC' | head -120",
                    "dumpsys activity services | grep -iE 'ServiceRecord.*(cluster|display|fisker|harman)' | head -40",
                    "pm list packages | grep -iE 'cluster|fisker|harman|tomtom|nav'",
                    "dumpsys package com.harman.car.cluster | grep -iE 'Activity|Service|Receiver|Provider|exported' | head -40",
                    "logcat -d -v brief -t 6000 | grep -iE 'cluster|HDMI|Display[A-Z]|Presentation' | grep -v ipcclient | tail -120")
            }) { RowTitle("Display check (uploads)") }
        }
        var screenMsg by remember { mutableStateOf("") }
        Row(Modifier.padding(top = 8.dp)) {
            Button(onClick = { screenMsg = org.oceanlive.nova.icc.ScreenTest.run(context) }) { RowTitle("Screen test") }
        }
        Text("Puts a big \"DISPLAY 1\" (blue) and \"DISPLAY 2\" (green) on the extra screens for 20 s. In Park only. Tell me where each one appears.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary)
        if (screenMsg.isNotEmpty()) Text(screenMsg, fontSize = NovaType.Body)
    }

    Group("Car controls (test)") {
        Text("Through Fisker's own Alexa car controls: Driftwood sends the same message Alexa would, and Fisker's software acts on it. " +
            "Try one at a time in Park, then Check what Fisker did.", color = NovaColors.Muted, fontSize = NovaType.Secondary)
        var ccMsg by remember { mutableStateOf("") }
        @Composable fun cc(label: String, act: () -> String) =
            OutlinedButton(onClick = { ccMsg = act() }, modifier = Modifier.padding(end = 6.dp, top = 4.dp)) { Text(label) }
        val acc = org.oceanlive.nova.icc.AlexaCarControl
        Row { cc("Windows down (California)") { acc.californiaMode(context, true) }; cc("Windows up") { acc.californiaMode(context, false) } }
        Row { cc("Recirculate on") { acc.recirculate(context, true) }; cc("Recirculate off") { acc.recirculate(context, false) } }
        Row { cc("Ambient on") { acc.ambient(context, true) }; cc("Ambient off") { acc.ambient(context, false) }
            cc("Bright 10") { acc.ambientBrightness(context, 10) }; cc("Bright 2") { acc.ambientBrightness(context, 2) } }
        Row { cc("Passenger seat −") { acc.passengerSeatStep(context, -1) }; cc("Passenger seat +") { acc.passengerSeatStep(context, 1) } }
        Text("Experimental climate (only in Fisker's test files, may do nothing):", color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 6.dp))
        Row { cc("Climate on") { acc.climate(context, "default", true) }; cc("Climate off") { acc.climate(context, "default", false) } }
        Row { cc("Driver 20 °C") { acc.temperature(context, "driver", 20.0) }; cc("Driver 23 °C") { acc.temperature(context, "driver", 23.0) }
            cc("Driver −1") { acc.temperatureStep(context, "driver", -1.0) }; cc("Driver +1") { acc.temperatureStep(context, "driver", 1.0) } }
        Row { cc("All 21 °C") { acc.temperature(context, "default", 21.0) } }
        if (ccMsg.isNotEmpty()) Text(ccMsg, fontSize = NovaType.Body)
        Row(Modifier.padding(top = 6.dp)) {
            Button(enabled = !busy, onClick = {
                run("car controls log", true,
                    "logcat -d -v time -t 8000 | grep -iE 'aacs|alexa|carcontrol|controller|california|recirc|ambient|passenger|Permission Denial|AacsMessage|BroadcastQueue|aasb|FiskerHome|tomtom.*(error|exception)' | tail -200",
                    "dumpsys activity broadcasts | grep -iE -B2 -A6 'aasb' | head -40",
                    "pm list permissions -f 2>/dev/null | grep -A6 -iE 'alexaautoclientservice|aacs' | head -40",
                    "dumpsys package org.oceanlive.nova | grep -iE 'alexaautoclientservice' ",
                    "dumpsys package com.tomtom.ivi.fisker.product.fiskerapp | grep -iE -A3 'declared permissions|alexaautoclientservice' | head -30")
            }) { RowTitle("Check what Fisker did (uploads)") }
        }
    }

    Group("Climate check") {
        Text("With Fisker's climate buttons on screen, uploads how they're built (the screen's layout and the words on it, the " +
            "windows, the climate values in the log), so Driftwood can get its own climate controls.", color = NovaColors.Muted, fontSize = NovaType.Secondary)
        Row(Modifier.padding(top = 6.dp)) {
            Button(enabled = !busy, onClick = {
                run("climate check", true,
                    "uiautomator dump /sdcard/nova-ui.xml >/dev/null 2>&1; cat /sdcard/nova-ui.xml; rm -f /sdcard/nova-ui.xml",
                    "dumpsys window windows | grep -E 'Window #|mOwnerUid|mFrame=|mDisplayId|ty=' | head -120",
                    "dumpsys activity activities | grep -E 'Display #|ActivityRecord' | head -40",
                    "logcat -d -v brief -t 6000 | grep -iE 'hvac|climate|temperature|fanspeed|fan_speed|defrost|seatheat|seat_heat|onHvac' | tail -150",
                    "dumpsys car_service | grep -iE -A3 'hvac|climate' | head -60",
                    "getevent -lp 2>&1 | head -200",
                    "dumpsys input | grep -iE -A12 'Device [0-9]+:' | grep -iE 'Device [0-9]+:|Name|Classes|Path|AssociatedDisplay|Touch|X:|Y:' | head -120")
            }) { RowTitle("Climate check (uploads)") }
        }
        Row(Modifier.padding(top = 6.dp)) {
            OutlinedButton(enabled = !busy, onClick = {
                run("climate apps", true,
                    "pm list packages | grep -iE 'hvac|climate|fisker|tomtom|harman|alexa|voice'",
                    "for p in \$(pm list packages | grep -iE 'hvac|climate|tomtom|fisker' | cut -d: -f2); do echo \"== \$p\"; " +
                        "dumpsys package \$p | grep -iE 'Action: \\\"[^\\\"]*(hvac|climate|temp|fan|seat|defrost|defog|heat|cool|ac[_.]|alexa|voice|command|intent)' | sort -u | head -40; done",
                    "dumpsys package com.tomtom.ivi.fisker.product.fiskerapp | grep -E '^ +[0-9a-f]+ com\\.tomtom[^ ]* filter|^ +(Action|Scheme|Category):' | head -200",
                    "dumpsys activity providers | grep -iE 'Provider\\{|authority' | grep -iE 'hvac|climate|vehicle|car|fisker|tomtom' | head -40")
            }) { RowTitle("Climate apps check (uploads)") }
        }
        Text("Climate screen touches: tap Record, then within 20 seconds press each climate button once, slowly, in this order: " +
            "driver temp up, driver temp down, fan up, fan down, A/C, front defrost, rear defrost, driver seat heat, " +
            "passenger temp up, passenger temp down, passenger seat heat, steering wheel heat. Then wait for the upload. " +
            "It also takes a picture of the climate screen and uploads it: whatever that screen shows is in it.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 10.dp))
        Row(Modifier.padding(top = 6.dp)) {
            Button(enabled = !busy, onClick = {
                run("climate touches", true,
                    "id; ls -l /dev/input/event1",
                    "timeout 20 getevent -lt /dev/input/event1 | grep -E 'POSITION_X|POSITION_Y|BTN_TOUCH|TRACKING_ID'",
                    "screencap -d 1 -p > /data/local/tmp/climate.png 2>/dev/null; ls -l /data/local/tmp/climate.png; " +
                        "echo BEGIN-PNG; base64 /data/local/tmp/climate.png; echo END-PNG; rm -f /data/local/tmp/climate.png")
            }) { RowTitle("Record climate touches (uploads)") }
        }
        Text("Climate buttons: tap Listen, then within 25 seconds press the physical buttons slowly: driver temp up, driver " +
            "temp down, fan +, fan −, volume +, volume −, passenger temp up, passenger temp down. Then wait for the upload.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 10.dp))
        Row(Modifier.padding(top = 6.dp)) {
            Button(enabled = !busy, onClick = {
                run("climate listen", true,
                    "logcat -c; sleep 25; logcat -d -v time | grep -vE 'ipcclient|SecureTime' | " +
                        "grep -iE 'event=|vhal|hvac|fan|temp|setpoint|climate|volume|defrost|recirc|onPropertyEvent|CarPropertyEvent' | head -400",
                    "logcat -d -v brief | grep -oE 'event=on[A-Za-z]+' | sort | uniq -c | sort -rn | head -80",
                    "lshal debug android.hardware.automotive.vehicle@2.0::IVehicle/default 2>&1 | head -300",
                    "dumpsys activity service com.android.car --hal 2>&1 | head -200")
            }) { RowTitle("Listen to climate buttons (uploads)") }
        }
        Row(Modifier.padding(top = 6.dp)) {
            OutlinedButton(enabled = !busy, onClick = {
                busy = true; output = "Reading Fisker's car controls…"
                scope.launch {
                    output = withContext(Dispatchers.IO) {
                        CarProbe.upload("Nova Car Probe report (fisker car control)\n" + org.oceanlive.nova.icc.FiskerCarControl.report(context))
                    }
                    busy = false
                }
            }) { RowTitle("Fisker car controls check (uploads)") }
        }
        Text("Adaptive cruise: start this, then use the cruise as normal for 40 s (on, set, + and -, gap, cancel). " +
            "A passenger presses the button; the driver only drives. Driftwood only listens: it never sends anything to the car.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 10.dp))
        Row(Modifier.padding(top = 6.dp)) {
            Button(enabled = !busy, onClick = {
                run("cruise listen", true, *org.oceanlive.nova.icc.Cruise.listenCommands(),
                    after = { "seen by Nova: " + org.oceanlive.nova.icc.Cruise.seen().entries.joinToString { "${it.key}=${it.value}" } + "\n" })
            }) { RowTitle("Listen to cruise (uploads)") }
        }
        Row(Modifier.padding(top = 6.dp)) {
            OutlinedButton(enabled = !busy, onClick = {
                busy = true; output = "Looking for the ICC's blocked features…"
                scope.launch {
                    output = withContext(Dispatchers.IO) {
                        CarProbe.upload("Nova Car Probe report (blocked features)\n" + org.oceanlive.nova.icc.FeatureCheck.report(context))
                    }
                    busy = false
                }
            }) { RowTitle("Blocked features check (uploads)") }
        }
    }

    Group("Media sources check") {
        Text("Uploads what the car's media service offers (Bluetooth, USB), the media sessions, which apps make sound now, and " +
            "what the last presses of the track buttons and the volume did.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary)
        Row(Modifier.padding(top = 6.dp)) {
            Button(enabled = !busy, onClick = {
                busy = true; output = "Checking…"
                scope.launch {
                    output = withContext(Dispatchers.IO) {
                        val sessions = runCatching { LocalAdb.exec("dumpsys media_session | head -120", 20_000) }.getOrElse { "dumpsys: ${it.message}" }
                        val audio = runCatching { LocalAdb.exec("dumpsys audio | grep -iE 'bluetooth|a2dp|focus|state:started' | head -60", 20_000) }.getOrElse { "" }
                        CarProbe.upload("Nova Car Probe report (media sources)\n" + org.oceanlive.nova.media.BluetoothAudio.describe() +
                            "\n$ dumpsys media_session\n" + sessions + "\n$ dumpsys audio (bluetooth, focus, players)\n" + audio +
                            "\nLast presses\n" + org.oceanlive.nova.icc.CarButtonsRunner.lastNotes().joinToString("\n"))
                    }
                    busy = false
                }
            }) { RowTitle("Media sources check (uploads)") }
        }
    }

    Group("Home screen") {
        Text("Which app the car's Home goes to and starts on. The floating Home button's long press always opens Fisker's.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary)
        Row(Modifier.padding(top = 6.dp)) {
            Button(enabled = !busy, onClick = {
                org.oceanlive.nova.icc.HomeRecovery.setOwnerChoseFisker(context, false)
                run("home screen", false, org.oceanlive.nova.icc.Setup.homeCommand(context.packageName),
                    "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME")
            }) { RowTitle("Make Driftwood the home screen") }
            OutlinedButton(enabled = !busy, modifier = Modifier.padding(start = 8.dp), onClick = {
                val fisker = context.packageManager.queryIntentActivities(
                    android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME), 0)
                    .map { it.activityInfo }.firstOrNull { it.packageName == org.oceanlive.nova.icc.BackButtonService.FISKER }
                if (fisker == null) output = "Fisker's home screen wasn't found."
                // the owner's own choice: Driftwood never takes the home screen back by itself (icc/HomeRecovery.kt)
                else {
                    org.oceanlive.nova.icc.HomeRecovery.setOwnerChoseFisker(context, true)
                    run("home screen", false, "cmd package set-home-activity ${fisker.packageName}/${fisker.name}",
                        "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME")
                }
            }) { Text("Back to Fisker's") }
        }
        OutlinedButton(modifier = Modifier.padding(top = 6.dp), onClick = {
            if (!org.oceanlive.nova.icc.Setup.homeSettings(context)) output = "Android's list of home apps didn't open."
        }) { Text("Pick it myself") }
    }

    Group("Stream test (Driftwood Box)") {
        Text("Shows video from a computer running tools/stream-test/stream_server.py (port 80) and times each tap " +
            "to the changed picture. Tap the picture a few times, then Stop and upload.", color = NovaColors.Muted, fontSize = NovaType.Secondary)
        val streamPrefs = remember { context.getSharedPreferences("stream_test", android.content.Context.MODE_PRIVATE) }
        var streamAddr by remember { mutableStateOf(streamPrefs.getString("addr", "192.0.2.10:80")!!) }
        OutlinedTextField(value = streamAddr, onValueChange = { streamAddr = it.trim() }, label = { Text("Computer address:port") },
            singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
        Row(Modifier.padding(top = 6.dp)) {
            Button(onClick = {
                streamPrefs.edit().putString("addr", streamAddr).apply()
                val host = streamAddr.substringBefore(':')
                val port = streamAddr.substringAfter(':', "80").toIntOrNull() ?: 80
                context.startActivity(android.content.Intent(context, org.oceanlive.nova.icc.StreamTestActivity::class.java)
                    .putExtra("host", host).putExtra("port", port))
            }) { RowTitle("Start stream test") }
        }
    }

    Group("Newer Android check") {
        Text("Read-only: the kernel, partitions, A/B slots, vendor interfaces and HALs, uploaded so we can judge a newer Android. Changes nothing.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary)
        Row(Modifier.padding(top = 6.dp)) {
            Button(enabled = !busy, onClick = {
                run("upgrade check", true,
                    "uname -a; cat /proc/version",
                    "cat /proc/cmdline | sed -E 's/(serialno|vin|mac)[^ ]*/\\1=x/gI'",
                    "getprop | grep -iE 'treble|vndk|slot|ab_update|verifiedboot|vbmeta|flash.locked|first_api|build.version|vendor.build|bootimage|system_root|dynamic|virtual_ab|bootctrl|ro.boot.mode|hypervisor|crypto'",
                    "ls -l /dev/block/by-name /dev/block/platform/*/by-name 2>/dev/null | head -80",
                    "cat /proc/partitions",
                    "df -h /system /vendor /data 2>/dev/null; mount | grep -E ' /system| /vendor| / ' | head",
                    "ls /vendor/etc/vintf /vendor/manifest.xml /vendor/etc/vintf/manifest 2>/dev/null",
                    "cat /vendor/manifest.xml /vendor/etc/vintf/manifest.xml 2>/dev/null | grep -E '<name>|<version>|<fqname>|<instance>|target-level|sepolicy' | head -200",
                    "lshal --types=b,c,l 2>/dev/null | head -150 || lshal | head -150",
                    "cat /proc/cpuinfo | grep -m3 -E 'model name|flags'",
                    "grep -E 'MemTotal' /proc/meminfo",
                    "ls /dev/kvm /dev/vda* /sys/bus/virtio/devices 2>/dev/null | head -40",
                    "getenforce")
            }) { RowTitle("Newer Android check (uploads)") }
        }
    }

    Group("App crashes") {
        Text("After an app crashes, this uploads why: the crash log, the WebView and Google services versions, and memory.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary)
        Row(Modifier.padding(top = 6.dp)) {
            Button(enabled = !busy, onClick = {
                run("crash report", true,
                    "logcat -d -b crash -t 400",
                    "logcat -d -v brief -t 6000 | grep -iE 'FATAL|AndroidRuntime|DEBUG|libc|abrp|iternio|chromium|webview|flutter|GooglePlayServices|gms|lowmemorykiller|am_low_memory' | tail -250",
                    "dumpsys webviewupdate",
                    "pm list packages -f | grep -iE 'webview|gms|gsf|vending|chrome|iternio'",
                    "dumpsys package com.iternio.abrpapp | grep -iE 'versionName|versionCode|primaryCpuAbi|minSdk|targetSdk|flags=' | head",
                    "getprop ro.product.cpu.abilist",
                    "grep -E 'MemTotal|MemAvailable' /proc/meminfo")
            }) { RowTitle("Crash report (uploads)") }
        }
    }

    Group("Memory") {
        Text("Closes the background processes of the apps you installed (never Fisker's, Bluetooth or Android's own, " +
            "nothing on screen or playing). Shows the free memory before and after. Speed up all apps compiles " +
            "every installed app fully ahead of time (a few minutes; apps open and run faster afterwards).", color = NovaColors.Muted, fontSize = NovaType.Secondary)
        Row(Modifier.padding(top = 6.dp)) {
            Button(enabled = !busy, onClick = {
                run("free memory", false,
                    "grep -E 'MemTotal|MemAvailable' /proc/meminfo",
                    org.oceanlive.nova.icc.Grants.freeMemoryCommand(context.packageName, org.oceanlive.nova.icc.Grants.keepRunning(context)),
                    "sleep 2; grep -E 'MemAvailable' /proc/meminfo",
                    "dumpsys meminfo | grep -A12 'Total PSS by process' | tail -11")
            }) { RowTitle("Free memory") }
        OutlinedButton(enabled = !busy, modifier = Modifier.padding(start = 8.dp), onClick = {
            run("speed up apps", false, org.oceanlive.nova.icc.Grants.compileAllCommand())
        }) { RowTitle("Speed up all apps") }
        }
    }

    Group("App library") {
        val libId = remember { org.oceanlive.nova.icc.AppLibrary.id(context) }
        var libApps by remember { mutableStateOf<List<org.oceanlive.nova.icc.AppLibrary.App>>(emptyList()) }
        var libMsg by remember { mutableStateOf("") }
        fun loadLibrary() { libMsg = "Loading…"; scope.launch {
            withContext(Dispatchers.IO) { org.oceanlive.nova.icc.AppLibrary.list(context) }
                .onSuccess { libApps = it; libMsg = if (it.isEmpty()) "The library is empty." else "" }
                .onFailure { libMsg = it.message ?: "Can't load the library" }
        } }
        LaunchedEffect(Unit) { loadLibrary() }
        var fullId by remember { mutableStateOf(false) }
        Text("Apps chosen for this car on hardware.oceanlive.org. Library ID: " +
            (if (fullId) libId else org.oceanlive.nova.icc.AppLibrary.short(libId)), color = NovaColors.Muted, fontSize = NovaType.Secondary)
        if (fullId) Text("Like a password: it opens this car's app library and its remote diagnostics. Give it to Ocean Live only, and keep it out of " +
            "screenshots.", color = NovaColors.Warn, fontSize = NovaType.Secondary)
        OutlinedButton(onClick = { fullId = !fullId }, modifier = Modifier.padding(top = 6.dp)) { Text(if (fullId) "Hide the ID" else "Show full ID") }
        if (libMsg.isNotEmpty()) Text(libMsg, color = NovaColors.Warn, fontSize = NovaType.Body)
        libApps.forEach { a ->
            val have = org.oceanlive.nova.icc.AppLibrary.installed(context, a.pkg)
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(a.label, fontSize = NovaType.Body)
                    Text("${a.size / 1_000_000} MB" + (if (have != null) " · installed" else ""), color = NovaColors.Muted, fontSize = NovaType.Secondary)
                }
                Button(enabled = !busy && (have == null || have < a.version), onClick = {
                    busy = true; output = "Starting ${a.label}…"
                    scope.launch {
                        output = withContext(Dispatchers.IO) { org.oceanlive.nova.icc.AppInstaller.fromUrl(context, a.url,
                            org.oceanlive.nova.icc.AppInstaller.Target(pkg = a.pkg, sha256 = a.sha256)) { s -> output = s } }
                        busy = false; loadLibrary()
                    }
                }) { Text(when { have == null -> "Install"; have < a.version -> "Update"; else -> "Installed" }) }
            }
        }
        OutlinedButton(onClick = { loadLibrary() }, modifier = Modifier.padding(top = 6.dp)) { Text("Refresh") }
    }

    Group("Install an app") {
        Text("From an https download link (the APK itself, not the web page) or a file on a USB stick. Android's install screen opens in Park: tap Install.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary)
        var link by remember { mutableStateOf("") }
        OutlinedTextField(value = link, onValueChange = { link = it.trim() }, label = { Text("Download link") }, singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
        val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) { busy = true; scope.launch {
                output = withContext(Dispatchers.IO) { org.oceanlive.nova.icc.AppInstaller.fromUri(context, uri) { s -> output = s } }; busy = false } }
        }
        Row(Modifier.padding(top = 6.dp)) {
            Button(enabled = !busy && link.startsWith("https://", ignoreCase = true), onClick = {
                busy = true; output = "Starting…"
                scope.launch { output = withContext(Dispatchers.IO) { org.oceanlive.nova.icc.AppInstaller.fromUrl(context, link) { s -> output = s } }; busy = false }
            }) { Text("Download and install") }
            OutlinedButton(enabled = !busy, onClick = {
                runCatching { pick.launch("*/*") }.onFailure { output = "This screen has no file picker. Use a download link, or Store, Install from file." }
            }, modifier = Modifier.padding(start = 8.dp)) { Text("Pick a file") }
        }
    }

    Group("Commands") {
        OutlinedTextField(value = cmd, onValueChange = { cmd = it }, label = { Text("Command") }, singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp))
        Row(Modifier.padding(top = 6.dp)) {
            Button(enabled = !busy && cmd.isNotBlank(), onClick = { run("command", false, cmd) }) { Text("Run") }
            OutlinedButton(enabled = !busy && cmd.isNotBlank(), onClick = { run("command", true, cmd) }, modifier = Modifier.padding(start = 8.dp)) { Text("Run and upload") }
        }

        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                RowTitle("Wi-Fi bridge for a computer", fontSize = NovaType.Body)
                Text("Lets a computer on this Wi-Fi run adb connect <car address>:${LocalAdb.BRIDGE_PORT}. Anyone on the same Wi-Fi " +
                    "could use it while it's on: only on your own network. Turns off after 30 minutes.",
                    color = NovaColors.Warn, fontSize = NovaType.Body)
            }
            NovaSwitch(checked = bridge, onCheckedChange = { on ->
                if (on) runCatching { LocalAdb.startBridge() }.onFailure { output = "Bridge failed: ${it.message}" } else LocalAdb.stopBridge()
                bridge = LocalAdb.bridgeOn
            })
        }

        BtNetworkPanel(onUse = { host = it })

        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                RowTitle("Reverse bridge to a computer", fontSize = NovaType.Body)
                Text("For when the computer can't reach the car (the car's firewall refuses incoming connections): " +
                    "Driftwood connects out to the computer, where icc-adb-relay.py runs; then adb connect 127.0.0.1:15555 there. " +
                    "Turns off after 30 minutes.", color = NovaColors.Muted, fontSize = NovaType.Secondary)
                OutlinedTextField(value = host, onValueChange = { host = it.trim(); org.oceanlive.nova.icc.ReverseAuto.setTyped(revCtx, host) }, label = { Text("Computer's address (address:port)") },
                    singleLine = true, modifier = Modifier.padding(top = 6.dp))
                if (reverseStatus.isNotEmpty()) Text(reverseStatus, fontSize = NovaType.Secondary,
                    color = if (reverseStatus.startsWith("Connected")) NovaColors.Good else NovaColors.Muted)
            }
            NovaSwitch(checked = reverse, onCheckedChange = { on ->
                // "address" or "address:port": the car's firewall only lets it connect out to some ports (web: 80, 443).
                if (on) { if (!org.oceanlive.nova.icc.ReverseAuto.startManual(revCtx, host)) output = "That address isn't host or host:port." }
                else LocalAdb.stopReverse()
                reverse = LocalAdb.reverseRunning
            })
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                RowTitle("Reconnect automatically", fontSize = NovaType.Body)
                Text("Driftwood remembers the address that worked on each Wi-Fi and connects by itself when the car is on that " +
                    "Wi-Fi again (also after a restart), for up to ${org.oceanlive.nova.icc.ReverseAuto.AUTO_MINUTES / 60} hours each time. A Wi-Fi is known by its name " +
                    "only and the computer isn't checked: whoever has that address on that Wi-Fi gets this car's ADB, so switch it on only " +
                    "for your own network and leave it off unless you need it.",
                    color = NovaColors.Muted, fontSize = NovaType.Secondary)
                val offSinceUpdate = remember { org.oceanlive.nova.icc.ReverseAuto.offSinceUpdate(revCtx) }
                if (offSinceUpdate && !reverseAuto)
                    Text("An update switched this off. Switch it on again if you still want it.", color = NovaColors.Warn, fontSize = NovaType.Secondary)
                reverseSaved.forEach { (ssid, addr) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("$ssid → $addr", color = NovaColors.Ink, fontSize = NovaType.Body, modifier = Modifier.weight(1f))
                        org.oceanlive.nova.ui.kit.TextButton(onClick = {
                            org.oceanlive.nova.icc.ReverseAuto.forget(revCtx, ssid); reverseSaved = org.oceanlive.nova.icc.ReverseAuto.savedAll(revCtx)
                        }) { Text("Forget") }
                    }
                }
            }
            NovaSwitch(checked = reverseAuto, onCheckedChange = { on ->
                org.oceanlive.nova.icc.ReverseAuto.setEnabled(revCtx, on); reverseAuto = on
            })
        }
    }

    if (output.isNotEmpty()) {
        LogText(output, 480.dp)
    }
}

/** Settings, "Regenerative braking": choose a regen level that Driftwood applies on every car start (icc/RegenLevel.kt). */
@Composable
fun RegenSettings() {
    val context = LocalContext.current
    val regen = org.oceanlive.nova.icc.RegenLevel
    var level by remember { mutableStateOf(regen.savedLevel(context)) }
    var current by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(Unit) { withContext(kotlinx.coroutines.Dispatchers.IO) { current = regen.readCurrent() } }
    Group("Regenerative braking") {
        SettingNote("Pick a regen level and Driftwood applies it every time the car starts, so it stays where you set it. " +
            "The car resets regen to High on every start; this overrides that." +
            (if (current != null) "\n\nCurrent level: ${regen.label(current!!)}" else ""),
            line = "Applied automatically on every start")
        SettingPick("Start-up regen level", listOf("Car default (High)", "Off / Low", "Normal", "High"),
            when (level) { regen.OFF_LOW -> 1; regen.NORMAL -> 2; regen.HIGH -> 3; else -> 0 },
            line = if (level == regen.DISABLED) "Not set" else regen.label(level)
        ) { picked ->
            val l = when (picked) { 1 -> regen.OFF_LOW; 2 -> regen.NORMAL; 3 -> regen.HIGH; else -> regen.DISABLED }
            level = l
            regen.save(context, l)
            if (l != regen.DISABLED) kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                regen.apply(l)
                current = regen.readCurrent()
            }
        }
    }
}

/** Settings, "Nova while driving": the full Nova over the car's driving lock (icc/DriveOverlay.kt). */
@Composable
fun DriveSettings() {
    val context = LocalContext.current
    var on by remember { mutableStateOf(org.oceanlive.nova.icc.DriveOverlay.enabled(context)) }
    Group("Driftwood while driving") {
        BigButton("Restart Driftwood UI", true, onClick = LocalRestartDriftwood.current)
        OnFirst(StockFirst.STAY) { SettingSwitch("Keep Driftwood on screen in Drive", "The car blocks apps that aren't Fisker's once it leaves Park. With this on, Driftwood comes back over that lock " +
            "(needs the Driftwood back button turned on in Android's Accessibility settings). Other apps can be opened too, but the car may cover them once you leave Park.",
            on, { on = it; org.oceanlive.nova.icc.DriveOverlay.setEnabled(context, it) }, line = "Driftwood stays when you drive off", size = NovaType.Body) }
        var updater by remember { org.oceanlive.nova.car.Driving.load(context); mutableStateOf(org.oceanlive.nova.car.Driving.updaterWhileDriving) }
        SettingSwitch("Allow Fisker's updater while driving", "For the vehicle-data bridge, which runs inside Fisker's updater app: lets you open it from the app menu " +
            "outside Park. It has no video and goes to the background by itself. Don't install updates while driving.",
            updater, { updater = it; org.oceanlive.nova.car.Driving.setUpdaterWhileDriving(context, it) }, Modifier.padding(top = 10.dp), line = "For the vehicle-data bridge. Don't install updates while driving.", size = NovaType.Body)
        var always by remember { mutableStateOf(org.oceanlive.nova.icc.DriveOverlay.alwaysOnTop(context)) }
        SettingSwitch("Keep Driftwood on top in every gear", "Driftwood floats over the car's screen in Park too, so changing gear never flashes Fisker's screen. It still " +
            "makes way for other apps you open, for Fisker's screen (long press), and for the camera in Reverse.",
            always, { always = it; org.oceanlive.nova.icc.DriveOverlay.setAlwaysOnTop(context, it) }, Modifier.padding(top = 10.dp), line = "Changing gear never flashes Fisker's screen", size = NovaType.Body)
        var home by remember { mutableStateOf(org.oceanlive.nova.icc.DriveOverlay.replacesHome(context)) }
        SettingSwitch("Open Driftwood instead of Fisker's home", "When the car starts or Fisker's home comes up by itself, Driftwood opens. Long press a floating button " +
            "for Fisker's screen; it stays until you open Driftwood again.",
            home, { home = it; org.oceanlive.nova.icc.DriveOverlay.setReplacesHome(context, it) }, Modifier.padding(top = 10.dp), line = "When the car starts, Driftwood opens", size = NovaType.Body)
        val np = remember { context.getSharedPreferences("nova", android.content.Context.MODE_PRIVATE) }
        var free by remember { mutableStateOf(np.getBoolean("freeMemoryOnStart", true)) }
        SettingSwitch("Free memory when Driftwood starts", "Once per car start, in Park: closes the background processes of apps you installed (never Fisker's or the " +
            "car's own), so Driftwood and your apps run smoother.",
            free, { free = it; np.edit().putBoolean("freeMemoryOnStart", it).apply() }, Modifier.padding(top = 10.dp), line = "Closes apps you left open, once per start", size = NovaType.Body)
        var fip by remember { mutableStateOf(org.oceanlive.nova.icc.FiPilotShortcut.enabled(context)) }
        SettingSwitch("Open FiPilot's speed warning on start", "When the car starts, Driftwood opens Fisker's Settings, Driving Assistance, FiPilot at Speed Limit Assistance, " +
            "so you can switch the speed warning off for this drive with one tap. You tap the switch; Driftwood never does. " +
            "Needs the Driftwood back button turned on.",
            fip, { fip = it; org.oceanlive.nova.icc.FiPilotShortcut.setEnabled(context, it) }, Modifier.padding(top = 10.dp), line = "Opens its page, so you can switch it off with one tap", size = NovaType.Body)
        // runs before the FiPilot shortcut at car start and hands over to it (ClimateAutoOnStart.kt)
        org.oceanlive.nova.icc.ClimateAutoSetting()
        // each vent closed and opened again once per car start (icc/VentsAtStart.kt); off by default
        VentsAtStartSetting(Modifier.padding(top = 10.dp))
        var strip by remember { mutableStateOf(org.oceanlive.nova.icc.ClimateOverlay.enabled(context)) }
        SettingSwitch("Driftwood climate strip", "Driftwood's own climate strip on the climate display: " +
            (if (Stock.on) "with OV Oops it looks like the car's own, and sliding it sideways brings two more views (seats, A/C and air; plus and minus). "
            else "swipe it for its pages (Climate, Heat, Air). ") +
            "Quick settings' Climate bar tile swaps it for Fisker's own strip while Fisker's launcher is there.",
            strip, { strip = it; org.oceanlive.nova.icc.ClimateOverlay.setEnabled(context, it) }, Modifier.padding(top = 10.dp), line = "Driftwood's own strip on the climate display", size = NovaType.Body)
    }
}

/**
 * "Network over Bluetooth" (icc/BtNetwork.kt): when the car's Wi-Fi won't join anything, a computer or phone shares
 * a network over Bluetooth and the reverse bridge runs over that. [onUse] puts the sharing side's address in the
 * reverse bridge's address box.
 */
@Composable
fun BtNetworkPanel(onUse: (String) -> Unit) {
    val context = LocalContext.current
    val bt = org.oceanlive.nova.icc.BtNetwork
    val scope = rememberCoroutineScope()
    // Bluetooth adapter calls are binder calls: all read off the main thread, every 2 s
    var on by remember { mutableStateOf(false) }
    var paired by remember { mutableStateOf(emptyList<org.oceanlive.nova.icc.BtNetwork.Paired>()) }
    var joined by remember { mutableStateOf(emptySet<String>()) }
    var link by remember { mutableStateOf<org.oceanlive.nova.icc.BtNetwork.Link?>(null) }
    var ready by remember { mutableStateOf(bt.panSupported()) }
    var msg by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        while (true) {
            withContext(Dispatchers.IO) {
                bt.start(context)
                val o = bt.isOn(); val p = bt.paired(); val j = bt.joined(); val r = bt.panSupported(); val l = bt.link()
                withContext(Dispatchers.Main) {
                    if (on != o) on = o
                    if (paired != p) paired = p
                    if (joined != j) joined = j
                    if (ready != r) ready = r
                    if (link != l) link = l
                }
            }
            kotlinx.coroutines.delay(2000)
        }
    }

    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        RowTitle("Network over Bluetooth", fontSize = NovaType.Body)
        Text("For when this car's Wi-Fi won't join anything. Pair a phone with this car and turn on its hotspot " +
            "(iPhone: Personal Hotspot, which also shares over Bluetooth; Android: Bluetooth tethering), then join its " +
            "network here. Put the computer on the same phone's hotspot (Wi-Fi or USB), run icc-adb-relay.py there and " +
            "enter the computer's own address below (Mac: ipconfig getifaddr en0). A Windows or Linux computer that " +
            "shares over Bluetooth itself can be joined directly: then use its address.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary)
        if (!bt.available()) {
            Text("This screen has no Bluetooth for Android.", color = NovaColors.Warn, fontSize = NovaType.Body, modifier = Modifier.padding(top = 6.dp))
            return@Column
        }
        Text(when {
            !on -> "Bluetooth: off"
            link != null -> "On a Bluetooth network: this car ${link!!.address}, the sharing device ${link!!.gateway} (${link!!.iface})"
            ready == null -> "Bluetooth: on. Waiting for Android's Bluetooth network service…"
            else -> "Bluetooth: on, not on a Bluetooth network"
        }, fontSize = NovaType.Body, modifier = Modifier.padding(top = 6.dp))
        Row(Modifier.padding(top = 6.dp)) {
            if (!on) Button(onClick = { scope.launch { msg = withContext(Dispatchers.IO) { bt.turnOn() } ?: "Switching Bluetooth on…" } }) { Text("Turn on Bluetooth") }
            OutlinedButton(onClick = { bt.openSettings(context) }, modifier = Modifier.padding(start = if (on) 0.dp else 8.dp)) { Text("Bluetooth settings") }
            link?.let { l ->
                Button(onClick = { onUse("${l.gateway}:443"); msg = "Reverse bridge address set to ${l.gateway}:443" },
                    modifier = Modifier.padding(start = 8.dp)) { Text("Bridge to the sharing device") }
            }
        }
        if (on) {
            if (paired.isEmpty()) Text("Nothing paired yet: pair the computer in Bluetooth settings.", color = NovaColors.Muted,
                fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 6.dp))
            paired.forEach { d ->
                val isJoined = d.address in joined
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(d.name + if (isJoined) "  (joined)" else "", fontSize = NovaType.Body, modifier = Modifier.weight(1f))
                    if (isJoined) OutlinedButton(onClick = { bt.leave(d.address); msg = "Leaving ${d.name}'s network" }) { Text("Leave") }
                    else OutlinedButton(onClick = { scope.launch { msg = withContext(Dispatchers.IO) { bt.join(d.address) } ?: "Joining ${d.name}'s network…" } }) { Text("Join network") }
                }
            }
        }
        if (msg.isNotEmpty()) Text(msg, color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 6.dp))
    }
}

/** What the owner tries on the owner's car first: its pages, or null in every build that doesn't bring them. */
internal object OwnTrial {
    private fun page(name: String): Class<*>? = runCatching { Class.forName("org.oceanlive.nova.world.$name") }.getOrNull()
    val world: Class<*>? by lazy { page("WorldTestActivity") }
    val window: Class<*>? by lazy { page("WindowTestActivity") }
    val there: Boolean get() = world != null
}
