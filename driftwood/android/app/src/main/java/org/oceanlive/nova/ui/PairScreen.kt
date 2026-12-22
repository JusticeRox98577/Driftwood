package org.oceanlive.nova.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.oceanlive.nova.BoxApi
import org.oceanlive.nova.Hub
import org.oceanlive.nova.NovaService
import org.oceanlive.nova.PhoneKey

/**
 * Pairing a phone for SuperNova remote commands (docs/nrf.md): a code and QR code on the car screen; the
 * Ocean Live app scans it and sends its public key through the server; the phone and this screen show the same check code
 * (BoxApi.checkCode) when that key arrived unchanged; the owner compares the two and approves here, in the car; the key
 * then goes to the nRF9151 over its UART (never over the network) and the nRF9151 answers with the phone's slot.
 */
@Composable
fun PairDialog(onClose: () -> Unit) {
    val nrf by Hub.nrfState.collectAsState()
    var pairing by remember { mutableStateOf<BoxApi.Pairing?>(null) }
    var request by remember { mutableStateOf<BoxApi.Request?>(null) }
    var message by remember { mutableStateOf("Getting a pairing code…") }
    var approved by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    val uid = nrf.peerUid ?: nrf.bootHello?.uid
    var answersAtApprove by remember { mutableStateOf(Int.MAX_VALUE) }
    // the nRF9151 has the phone (its slot), but the server doesn't know yet: a Retry button
    var unsaved by remember { mutableStateOf<Int?>(null) }
    var saveFailed by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(0) }

    LaunchedEffect(uid) {
        if (uid == null) { message = "The nRF9151 isn't answering yet."; return@LaunchedEffect }
        val p = try {
            withContext(Dispatchers.IO) { BoxApi.pairStart(uid) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            message = BoxApi.startProblem(e)
            return@LaunchedEffect
        }
        pairing = p
        message = SCAN
        while (!done && !approved) {
            delay(2000)
            try {
                val r = withContext(Dispatchers.IO) { BoxApi.pairPoll(p) }
                if (message == OFFLINE) message = SCAN
                if (r.status == "requested" && request == null) request = r
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (done || approved) break
                // the code is gone for good, or only this one request: a drive through a dead spot keeps the code working
                if (BoxApi.isFinal(e)) { pairing = null; request = null; message = "That code has expired. Close this and start again."; break }
                message = OFFLINE
            }
        }
    }
    // the nRF9151's answer to NRF_PAIR
    LaunchedEffect(nrf.pairAnswers) {
        // (also one that comes after the wait below ended)
        if (!done && nrf.pairAnswers > answersAtApprove) nrf.pairSlot?.let { approved = true; unsaved = it; saving++ }
    }
    // no answer at all (it restarted, or missed the message): Approve comes back
    LaunchedEffect(approved) {
        if (!approved) return@LaunchedEffect
        delay(NRF_ANSWER_MS)
        if (!done && unsaved == null) { approved = false; message = "The nRF9151 didn't answer. Try Approve again." }
    }
    // the phone is paired only once the server has it too
    LaunchedEffect(saving) {
        val slot = unsaved ?: return@LaunchedEffect
        val p = pairing ?: return@LaunchedEffect
        message = "Pairing…"; saveFailed = false
        val why = withContext(Dispatchers.IO) { BoxApi.pairFinishSurely(p, slot) }
        if (slot < 0) { message = "Four phones are paired already: unpair them first."; done = true }
        else if (why == null) { message = "Paired. The phone can now lock, unlock and start the climate."; done = true }
        else { message = "Not paired yet: the server didn't take it ($why)."; saveFailed = true }
    }
    val code = pairing?.code?.takeIf { !done }
    val picture by produceState<Bitmap?>(null, code) { value = code?.let { withContext(Dispatchers.Default) { qr(BoxApi.qrText(it)) } } }

    NovaAlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onClose) { Text(if (done) "Done" else "Cancel") } },
        title = { Text("Pair a phone") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                code?.let { c ->
                    picture?.let { Image(it.asImageBitmap(), "Pairing code", Modifier.size(220.dp)) }
                    Text(c.chunked(4).joinToString(" "), fontSize = 34.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                }
                Text(message, color = NovaColors.Muted)
                val r = request
                val p = pairing
                if (saveFailed && !done) Button(onClick = { saving++ }) { Text("Retry") }
                val key = remember(r) { PhoneKey.parse(r?.phonePub) }
                if (r != null && !approved && !done && key == null)
                    Text("The phone's key didn't arrive intact. Close this and start again.", color = NovaColors.Warn, fontSize = NovaType.Secondary)
                if (r != null && p != null && !approved && !done && key != null) {
                    Text("Pair \u201c${r.phoneName ?: "a phone"}\u201d with this car?", fontSize = 20.sp)
                    Text("It will be able to lock, unlock and run the climate remotely.", color = NovaColors.Muted, fontSize = NovaType.Secondary)
                    Text("Approve only if the phone shows this same check code:")
                    Text(BoxApi.checkCode(p.code, r.phonePub.orEmpty()), fontSize = 28.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                    Text("If it shows another one, or none, refuse: update the Ocean Live app and pair again.",
                        color = NovaColors.Muted, fontSize = NovaType.Secondary)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = {
                            answersAtApprove = nrf.pairAnswers
                            approved = true
                            message = "Pairing…"
                            Hub.command(NovaService.Command.Pair(key))
                        }) { Text("Approve") }
                        OutlinedButton(onClick = {
                            done = true
                            message = "Refused."
                            Thread { runCatching { BoxApi.pairFinish(p, null) } }.start()
                        }) { Text("Refuse") }
                    }
                }
            }
        },
    )
}

private const val SCAN = "In the Ocean Live app: Driftwood → Pair this phone, then scan the code or type it."
private const val OFFLINE = "No connection right now. The code still works: trying again…"
private const val NRF_ANSWER_MS = 10_000L

/** Slow on the head unit: call off the main thread. */
internal fun qr(text: String, side: Int = 440): Bitmap? = runCatching {
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, side, side)
    val px = IntArray(m.width * m.height) { i -> if (m[i % m.width, i / m.width]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
    Bitmap.createBitmap(m.width, m.height, Bitmap.Config.RGB_565).apply { setPixels(px, 0, m.width, 0, 0, m.width, m.height) }
}.getOrNull()
