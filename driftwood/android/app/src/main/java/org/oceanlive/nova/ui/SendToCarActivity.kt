package org.oceanlive.nova.ui

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.icc.ApkFile
import org.oceanlive.nova.icc.AppInstaller
import org.oceanlive.nova.send.LocalSendServer
import org.oceanlive.nova.send.ReceivedFile
import org.oceanlive.nova.send.ReceivedFiles
import org.oceanlive.nova.send.SendInterfaces
import org.oceanlive.nova.send.ServerSend
import org.oceanlive.nova.send.ServerSendRules
import java.text.DateFormat
import java.util.Date
import kotlin.concurrent.thread
import org.oceanlive.nova.ui.kit.TextButton

/**
 * Send to car (docs/send-to-car.md): get a file from the owner's phone into the car. Two ways, both on this screen:
 *
 *  - Same Wi-Fi: while this screen is open, a tiny web server (send/LocalSendServer.kt) listens on the car's Wi-Fi or
 *    hotspot address; the QR code opens its upload page on the phone. Nothing leaves the car. The server stops when the
 *    screen closes (onStop) or after 15 minutes; each time the screen opens, the link is new.
 *  - Through the server: for a phone that isn't on the car's network, a one-file link on hardware.oceanlive.org
 *    (send/ServerSend.kt); the car fetches the file and deletes it there.
 *
 * Received files are listed with Open, Install (apps only, only in Park, through Android's own install screen) and
 * Delete. Nothing opens or installs by itself. Not marked safe while driving: the car's driving lock covers it.
 */
class SendToCarActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        Lang.load(newBase)
        super.attachBaseContext(Lang.wrap(newBase))
    }

    private var server: LocalSendServer? = null
    private val local = mutableStateOf<String?>(null)        // the local link, or null
    private val localNote = mutableStateOf("")
    private val remote = mutableStateOf<String?>(null)       // the server link, or null
    private val remoteNote = mutableStateOf("")
    private val localOthers = mutableStateOf(0)               // how many other addresses the local server is on
    private var localIndex = 0                                // which of the server's addresses the QR shows
    private var remoteSlot: ServerSend.Slot? = null
    /** The owner tapped Open/Install: the local server waits [TRIP_GRACE_MS] for them to come back instead of stopping. */
    private var trip = false
    private var asking = false                                // a server link is on its way
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val stopAfterTrip = Runnable { stopLocal("closed") }

    /** The car's keys (icc/CarKeys.kt) work here too, as on Dog mode's screen: only mapped keys are taken. */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val down = event.action == android.view.KeyEvent.ACTION_DOWN
        if (org.oceanlive.nova.Platform.get(this) == org.oceanlive.nova.Platform.ICC && (down || event.action == android.view.KeyEvent.ACTION_UP) &&
            runCatching { org.oceanlive.nova.icc.CarButtonsRunner.onKey(this, event.keyCode, down, event.repeatCount, eventTime = event.eventTime) }.getOrDefault(false)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Android 8.1: the public Downloads folder needs the storage permission (asked once; without it files go to
        // Driftwood's own Downloads folder)
        if (Build.VERSION.SDK_INT <= 28 && !ReceivedFiles.publicWritable(this)) {
            runCatching { requestPermissions(arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 1) }
        }
        org.oceanlive.nova.icc.KeyFocus.watch(window.decorView)
        setContent { NovaTheme {
            val used by ServerSend.usedTokens.collectAsState()
            val trouble by ServerSend.trouble.collectAsState()   // a file the car couldn't download
            androidx.compose.runtime.LaunchedEffect(used) { checkRemote() }
            WhileShown { while (true) { kotlinx.coroutines.delay(10_000); checkRemote() } }
            SendToCarScreen(local.value, localNote.value, remote.value, listOf(trouble, remoteNote.value).filter { it.isNotEmpty() }.joinToString("\n"),
                onRestartLocal = { restartLocal() }, onServerLink = { serverLink() }, onClose = { finish() },
                otherAddress = if (localOthers.value > 0) ({ nextAddress() }) else null,
                onTrip = { trip = true })
        } }
    }

    override fun onStart() {
        super.onStart()
        val app = applicationContext
        thread(isDaemon = true, name = "send-to-car-list") { ReceivedFiles.cleanParts(app); ReceivedFiles.refresh(app) }   // looks at each file
        handler.removeCallbacks(stopAfterTrip)
        trip = false
        startLocal()
        checkRemote()
        ServerSend.screen(this, true)
    }

    /**
     * The screen is gone (closed, another app in front, the screen off): the local server stops at once. Only when the
     * owner tapped Open or Install here does it wait a little ([TRIP_GRACE_MS]) for them to come back, so the phone's
     * page (and its code) still works afterwards.
     */
    override fun onStop() {
        if (trip && !isFinishing && server?.running == true) handler.postDelayed(stopAfterTrip, TRIP_GRACE_MS)
        else stopLocal("closed")
        trip = false
        ServerSend.screen(this, false)
        super.onStop()
    }

    override fun onDestroy() {
        handler.removeCallbacks(stopAfterTrip)
        stopLocal("closed")
        super.onDestroy()
    }

    /** The server link goes once its slot expired or its one file arrived (scanning it then only says "expired"). */
    private fun checkRemote() {
        val s = remoteSlot ?: return
        if (ServerSendRules.slotLive(s.token, s.expiresAt, android.os.SystemClock.elapsedRealtime(), ServerSend.usedTokens.value)) return
        val used = s.token in ServerSend.usedTokens.value
        remoteSlot = null
        remote.value = null
        remoteNote.value = if (used) "The file arrived. Tap Get a link to send another." else "That link expired. Tap Get a link for a new one."
    }

    /** Shows the QR for the server's next address (the car on Wi-Fi and its own hotspot, or Ethernet). */
    private fun nextAddress() {
        val urls = server?.urls.orEmpty()
        if (urls.size < 2) return
        localIndex = (localIndex + 1) % urls.size
        local.value = urls[localIndex]
    }

    private fun startLocal() {
        if (server?.running == true) return
        val app = applicationContext
        val addresses = SendInterfaces.pick(SendInterfaces.current())
        if (addresses.isEmpty()) {
            local.value = null
            localNote.value = "The car isn't on Wi-Fi. Connect it to your phone's hotspot or a Wi-Fi network (or turn on its hotspot), then tap Try again."
            return
        }
        val s = LocalSendServer(
            dir = { ReceivedFiles.dir(app) }, addresses = addresses, carName = "Driftwood",
            onReceived = { f -> ReceivedFiles.received(app, f) },
            onStopped = { reason ->
                if (reason != "closed") {
                    local.value = null
                    localNote.value = "Stopped after 15 minutes. Tap Try again for a new code."
                }
            },
        )
        if (!s.start()) { local.value = null; localNote.value = "Couldn't start. Tap Try again."; return }
        server = s
        localIndex = 0
        local.value = s.url
        localOthers.value = s.urls.size - 1
        localNote.value = "Your phone must be on the same Wi-Fi as the car (or on the car's hotspot). Up to 10 files, 500 MB each. " +
            "Works for 15 minutes while this screen is open, for one phone per code. The Wi-Fi link isn't encrypted: don't use it on public Wi-Fi."
    }

    private fun stopLocal(reason: String) { server?.stop(reason); server = null; local.value = null; localOthers.value = 0 }

    private fun restartLocal() { stopLocal("closed"); startLocal() }

    /** Asks for a server link. The one on screen stays when that fails, and is cancelled on the server when it works. */
    private fun serverLink() {
        if (asking) return
        asking = true
        remoteNote.value = "Asking the server…"
        val app = applicationContext
        val old = remoteSlot
        thread(isDaemon = true, name = "send-to-car-slot") {
            val got = ServerSend.slot(app)
            handler.post {
                asking = false
                got.onSuccess { slot ->
                    remoteSlot = slot
                    remote.value = slot.url
                    remoteNote.value = REMOTE_NOTE
                }.onFailure {
                    val why = it.message ?: "Couldn't get a link."
                    val live = remoteSlot != null && remoteSlot == old &&
                        ServerSendRules.slotLive(old!!.token, old.expiresAt, android.os.SystemClock.elapsedRealtime(), ServerSend.usedTokens.value)
                    if (!live) { remoteSlot = null; remote.value = null }
                    remoteNote.value = if (live) "$why The link above still works." else why
                }
            }
            got.onSuccess { ServerSend.startPolling(app); if (old != null) ServerSend.cancel(app, old) }
        }
    }

    companion object {
        /** How long the local server waits for the owner to come back from Open/Install. */
        const val TRIP_GRACE_MS = 3 * 60_000L

        private const val REMOTE_NOTE = "Works from anywhere with internet, for 30 minutes, for one file up to 200 MB. The file is kept on " +
            "Ocean Live's server only until the car has it (at most a day)."

        fun open(context: Context) {
            runCatching {
                context.startActivity(Intent(context, SendToCarActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
        }
    }
}

/** Pure: the code under a QR, in groups of four so it can be read out or typed ("1a2b 3c4d ..."). */
internal fun groupedCode(token: String): String = token.chunked(4).joinToString(" ")

@Composable
private fun SendToCarScreen(
    local: String?, localNote: String, remote: String?, remoteNote: String,
    onRestartLocal: () -> Unit, onServerLink: () -> Unit, onClose: () -> Unit,
    otherAddress: (() -> Unit)? = null, onTrip: () -> Unit = {},
) {
    val files by ReceivedFiles.files.collectAsState()
    val state by Hub.state.collectAsState()
    val driving = Driving.knownDriving(state.vehicle)
    // pictures, films and web pages only in a known Park and standing still (an unknown gear isn't Park here)
    val parked = Driving.parked(state.vehicle) && (state.vehicle?.speedCentiKmh ?: 0) <= 0
    var confirm by remember { mutableStateOf<ReceivedFile?>(null) }
    var note by remember { mutableStateOf("") }
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    Box(Modifier.fillMaxSize().background(NovaColors.Deep)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 32.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Send to car", fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = 34.sp, color = NovaColors.Ink,
                    modifier = Modifier.semantics { heading() })
                Spacer(Modifier.weight(1f))
                SendButton("Close", primary = false, onClick = onClose)
            }
            Text("Scan a code with your phone, pick a file, and it lands in the car's Downloads. Nothing opens by itself.",
                fontFamily = Body, fontSize = NovaType.Body, color = NovaColors.Muted)
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp), modifier = Modifier.fillMaxWidth()) {
                SendCard("Same Wi-Fi", "The file goes straight to the car, not over the internet.", local, localNote, Modifier.weight(1f),
                    action = if (local == null) "Try again" else "New code", onAction = onRestartLocal,
                    other = if (local != null) otherAddress else null)
                SendCard("Through the internet", "When your phone isn't on the car's Wi-Fi.", remote, remoteNote, Modifier.weight(1f),
                    action = if (remote == null) "Get a link" else "New link", onAction = onServerLink)
            }
            Text("Received", fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = 24.sp, color = NovaColors.Ink,
                modifier = Modifier.semantics { heading() })
            if (note.isNotEmpty()) Text(note, fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Warn)
            if (!Driving.gearRead(state.vehicle) && files.any { it.parkOnly })
                Text("Photos, films and web pages open in Park. ${Driving.NO_GEAR}", fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
            if (files.isEmpty()) Text("Nothing yet.", fontFamily = Body, fontSize = NovaType.Body, color = NovaColors.Muted)
            for (f in files) Row(
                Modifier.fillMaxWidth().heightIn(min = 72.dp).glass(rounded(22.dp)).padding(horizontal = 22.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    androidx.compose.material3.Text(f.name, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = 19.sp, color = NovaColors.Ink, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                    Text("${ApkFile.sizeText(f.size)} · ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(f.at))}",
                        fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
                }
                if (f.apk) {
                    SendButton(if (driving) "Not while driving" else "Install", primary = true, enabled = !driving) {
                        note = ""
                        val uri = runCatching { ReceivedFiles.uri(context, f) }.getOrNull()
                        if (uri == null) note = "Can't read that file." else {
                            val app = context.applicationContext
                            // Android's own install screen, through Nova's installer (it waits for Park again if needed)
                            onTrip()
                            thread(isDaemon = true, name = "send-to-car-install") { AppInstaller.fromUri(app, uri) {} }
                        }
                    }
                } else {
                    // moving pictures, photos and web pages wait for Park whatever app shows them (car/Driving.kt)
                    val wait = f.parkOnly && !parked
                    SendButton(if (wait) "Open in Park" else "Open", primary = true, enabled = !wait) {
                        val why = ReceivedFiles.open(context, f)
                        if (why == null) onTrip()             // only now: the local server stays on for a real trip
                        note = why.orEmpty()
                    }
                }
                SendButton("Delete", primary = false) { confirm = f }
            }
        }
        confirm?.let { f ->
            NovaAlertDialog(
                onDismissRequest = { confirm = null },
                title = { Text("Delete ${f.name}?") },
                text = { Text("It is removed from the car's Downloads.") },
                confirmButton = { TextButton(onClick = {
                    confirm = null
                    val app = context.applicationContext
                    scope.launch { if (!withContext(Dispatchers.IO) { ReceivedFiles.delete(app, f) }) note = "Couldn't delete ${f.name}." }
                }) { Text("Delete") } },
                dismissButton = { TextButton(onClick = { confirm = null }) { Text("Keep") } },
            )
        }
    }
}

@Composable
private fun SendCard(title: String, sub: String, link: String?, note: String, modifier: Modifier, action: String, onAction: () -> Unit,
    other: (() -> Unit)? = null) {
    Column(modifier.glass(rounded(28.dp)).padding(22.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = 22.sp, color = NovaColors.Ink)
        Text(sub, fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
        if (link != null) {
            val bmp by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, link) {
                value = withContext(Dispatchers.Default) { qr(link, 400)?.asImageBitmap() }
            }
            Box(Modifier.background(androidx.compose.ui.graphics.Color.White, rounded(16.dp)).padding(12.dp).size(240.dp)) {
                bmp?.let { Image(it, contentDescription = "QR code for sending a file to the car", modifier = Modifier.size(240.dp)) }
            }
            val token = link.substringAfterLast('/')
            Text(link.substringBeforeLast('/') + "/", fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            Text(groupedCode(token), fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Body, color = NovaColors.Ink)
        }
        if (note.isNotEmpty()) Text(note, fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted,
            modifier = Modifier.widthIn(max = 460.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SendButton(action, primary = link == null, onClick = onAction)
            // the car is on more than one network (its Wi-Fi and its own hotspot, or Ethernet): the other address
            if (other != null) SendButton("Other address", primary = false, onClick = other)
        }
    }
}

@Composable
private fun SendButton(text: String, primary: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Box(Modifier.alpha(if (enabled) 1f else .45f).press(enabled = enabled, onClick = onClick).heightIn(min = ChipHeight)
        .background(if (primary) NovaColors.Cyan else NovaColors.haze(0x1A), PillShape).padding(horizontal = 22.dp),
        contentAlignment = Alignment.Center) {
        Text(text, fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Body,
            color = if (primary) NovaColors.OnCyan else NovaColors.Ink, maxLines = 1, softWrap = false)
    }
}
