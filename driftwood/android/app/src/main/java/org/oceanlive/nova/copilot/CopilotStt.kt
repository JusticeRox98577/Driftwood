package org.oceanlive.nova.copilot

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.oceanlive.nova.voice.CloudStt
import java.io.IOException

/**
 * POST /copilot/stt: the audio of one copilot question (16 kHz mono PCM16 WAV, silence trimmed, at most 30 s) is
 * transcribed by Ocean Live's server (with Cloudflare Workers AI), which keeps neither the audio nor the text. Only for
 * utterances that are not a voice command the car recognised clearly (VoiceEngine decides; those never leave the car).
 * Same bearer token as /copilot. Nothing is sent without a validated network, or while the server has said it is off
 * or the limit is reached ([CloudStt.skipUntil], remembered in memory for this run of Nova).
 *
 * Suspends, is cancellable (closing the voice panel disconnects at once) and gives up after [CloudStt.TIMEOUT_MS]; every
 * failure but 401 means "decode on the car" ([CloudStt.Outcome.OnCar]). Logs sizes, timings and the status only, never
 * the audio or the words.
 */
object CopilotStt {
    private const val TAG = "NovaCopilot"

    /** Elapsed-ms time until which uploads are skipped (the server said off or limit reached); 0 = none. */
    @Volatile private var skipUntil = 0L

    /** No validated network (offline, captive portal): not worth a connect attempt. Unknown counts as online. */
    private fun offline(c: Context): Boolean = runCatching {
        val cm = c.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return true) ?: return true
        !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(false)

    suspend fun transcribe(c: Context, pcm: ShortArray): CloudStt.Outcome {
        val token = Copilot.token(c) ?: return CloudStt.Outcome.SignedOut
        if (SystemClock.elapsedRealtime() < skipUntil) return CloudStt.Outcome.OnCar("server off or limit reached")
        if (offline(c)) {
            Log.i(TAG, "stt: no validated network, on-car fallback")
            return CloudStt.Outcome.OnCar("offline")
        }
        val wav = CloudStt.wav(pcm)
        try { return upload(c, token, pcm, wav) } finally { wav.fill(0) }
    }

    private suspend fun upload(c: Context, token: String, pcm: ShortArray, wav: ByteArray): CloudStt.Outcome {
        val query = CloudStt.query(CloudStt.LANGUAGE, runCatching { org.oceanlive.nova.icc.AppLibrary.id(c) }.getOrNull())
        val t = SystemClock.elapsedRealtime()
        var status = "timeout"
        val ms = CloudStt.TIMEOUT_MS.toInt()
        val out = withTimeoutOrNull(CloudStt.TIMEOUT_MS) {
            try {
                val body = CopilotClient.postBytes(c, "/copilot/stt$query", wav, "audio/wav", token, readMs = ms, connectMs = CloudStt.CONNECT_MS)
                status = "200"
                CloudStt.outcome(200, body)
            } catch (e: CancellationException) { throw e }
            catch (e: CopilotClient.HttpError) {
                status = "${e.code}"
                val until = CloudStt.skipUntil(e.code, e.body, SystemClock.elapsedRealtime(), System.currentTimeMillis())
                if (until > 0) skipUntil = until
                CloudStt.outcome(e.code, e.body)
            }
            catch (e: IOException) { status = e.javaClass.simpleName; CloudStt.outcome(null, null) }
            catch (e: Exception) { status = e.javaClass.simpleName; CloudStt.Outcome.OnCar(status) }
        } ?: CloudStt.Outcome.OnCar("timeout")
        if (out is CloudStt.Outcome.SignedOut) Copilot.forgetToken(c)
        Log.i(TAG, "stt: audio ${CloudStt.ms(pcm.size)} ms, ${wav.size} B, $status in ${SystemClock.elapsedRealtime() - t} ms" +
            if (out is CloudStt.Outcome.OnCar) ", on-car fallback" else "")
        return out
    }
}
