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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.oceanlive.nova.BoxApi
import org.oceanlive.nova.Hub
import org.oceanlive.nova.NovaService

/**
 * Pairing a phone for SuperNova remote commands (docs/nrf.md): a code and QR code on the car screen; the
 * Ocean Live app scans it and sends its public key; the owner approves here, in the car; the key goes to
 * the nRF9151 over its UART (never over the network) and the nRF9151 answers with the phone's slot.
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

    LaunchedEffect(uid) {
        if (uid == null) { message = "The nRF9151 isn't answering yet."; return@LaunchedEffect }
        try {
            pairing = withContext(Dispatchers.IO) { BoxApi.pairStart(uid) }
            message = "In the Ocean Live app: Driftwood → Pair this phone, then scan the code or type it."
            while (!done) {
                delay(2000)
                val r = withContext(Dispatchers.IO) { BoxApi.pairPoll(pairing!!) }
                if (r.status == "requested" && request == null) request = r
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            message = if (pairing == null) BoxApi.startProblem(e) else "Pairing stopped: ${e.message}"
        }
    }
    // the nRF9151's answer to NRF_PAIR
    LaunchedEffect(nrf.pairAnswers) {
        if (approved && !done && nrf.pairAnswers > answersAtApprove && nrf.pairSlot != null) {
            val slot = nrf.pairSlot!!
            try { withContext(Dispatchers.IO) { BoxApi.pairFinish(pairing!!, slot) } } catch (_: Exception) {}
            message = if (slot >= 0) "Paired. The phone can now lock, unlock and start the climate." else "Four phones are paired already: unpair them first."
            done = true
        }
    }

    NovaAlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onClose) { Text(if (done) "Done" else "Cancel") } },
        title = { Text("Pair a phone") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                pairing?.code?.takeIf { !done }?.let { c ->
                    qr(BoxApi.qrText(c))?.let { Image(it.asImageBitmap(), "Pairing code", Modifier.size(220.dp)) }
                    Text(c.chunked(4).joinToString(" "), fontSize = 34.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                }
                Text(message, color = NovaColors.Muted)
                val r = request
                if (r != null && !approved && !done) {
                    Text("Pair \u201c${r.phoneName ?: "a phone"}\u201d with this car?", fontSize = 20.sp)
                    Text("It will be able to lock, unlock and run the climate remotely.", color = NovaColors.Muted, fontSize = NovaType.Secondary)
                    // the key came through the server: this is what tells the owner's phone from another one
                    BoxApi.keyCheck(r.phonePub)?.let { Text("Phone key check: $it", fontFamily = FontFamily.Monospace, fontSize = NovaType.Secondary) }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = {
                            val pub = r.phonePub!!.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
                            answersAtApprove = nrf.pairAnswers
                            approved = true
                            message = "Pairing…"
                            Hub.command(NovaService.Command.Pair(pub))
                        }) { Text("Approve") }
                        OutlinedButton(onClick = {
                            done = true
                            message = "Refused."
                            pairing?.let { p -> Thread { runCatching { BoxApi.pairFinish(p, null) } }.start() }
                        }) { Text("Refuse") }
                    }
                }
            }
        },
    )
}

private fun qr(text: String): Bitmap? = runCatching {
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 440, 440)
    Bitmap.createBitmap(m.width, m.height, Bitmap.Config.RGB_565).apply {
        for (x in 0 until m.width) for (y in 0 until m.height) setPixel(x, y, if (m[x, y]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
    }
}.getOrNull()
