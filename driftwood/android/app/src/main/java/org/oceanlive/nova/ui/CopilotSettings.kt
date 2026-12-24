package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.oceanlive.nova.copilot.Copilot
import org.oceanlive.nova.copilot.CopilotClient
import org.oceanlive.nova.copilot.CopilotFallback
import org.oceanlive.nova.nav.phone.PhoneTripPoll

/** Privacy note shown before the copilot is switched on (and always below it). Pure text, kept here for the UI. */
object CopilotText {
    const val TITLE = "Copilot (ask Driftwood)"
    const val WHAT = "Ask Driftwood questions in your own words: \"find a fast charger on my way that has coffee\", " +
        "\"will I make it to Chicago with 20% left?\", \"why is my range lower today?\". Tap the mic and ask; " +
        "tap again or pause when you're done."
    const val PRIVACY = "Voice commands the car recognises clearly stay on the car: their audio is never sent. " +
        "Anything else you say after tapping the mic or saying \"Hey Nova\" (a question, or a command the car isn't sure of) is sent as audio " +
        "to Ocean Live's server to be turned into text using Cloudflare Workers AI, and is not stored (if the server " +
        "can't be reached, the car does it itself). The text of the question is sent to " +
        "Ocean Live's server and to Claude (Anthropic) to answer it, " +
        "with your units, the local time and whether you are driving. When a question needs it, the car also sends them " +
        "its readings (battery level, range, power, charging, temperatures, gear, speed, drive mode, the 12 V battery), your trips and charging history " +
        "(dates and start times, distances, durations, energy used, charge levels, charging cost), the weather and the planned route. " +
        "Your exact GPS position isn't sent to the copilot or Claude, but the names of nearby chargers and places, with their distances and directions, are, and they " +
        "show roughly where you are. Route planning sends the start (rounded to about 100 m) and end points to " +
        "OpenStreetMap routing services; with Ocean Live sign-in, routing goes through Ocean Live's map gateway, " +
        "which keeps no logs; positions rounded. Your questions are logged with your account for 90 days (of the answers " +
        "only the length, and not the readings or trips); delete them sooner by deleting the account on account.oceanlive.org."
    const val RULES = "The copilot can look things up and start navigation. It never controls the car."
    const val PARKED = "Sign in while parked."
    const val OFF_SIGNED_IN = "The copilot is off, but Navigate and Driftwood's other online features still use this " +
        "account. Sign out to stop that."
    const val PHONE_TRIPS = "A trip you send from the Ocean Live app or website starts here by itself. " +
        "While this is on, the car asks Ocean Live's server for new trips."
}

/**
 * Settings, Copilot: opt-in switch (off by default), the privacy note, and the link to the owner's Ocean Live
 * account (email code, typed only while parked; trips from the phone; Sign out). Network calls run in CopilotClient on
 * Dispatchers.IO.
 */
@Composable
fun CopilotSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    androidx.compose.runtime.LaunchedEffect(Unit) { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Copilot.load(context) } }
    val status by Copilot.status.collectAsState()
    val parked by rememberParked()   // only Park, so a speed update doesn't recompose the email and code fields

    Column(Modifier.fillMaxWidth()) {
        Text(CopilotText.WHAT, color = NovaColors.Muted, fontSize = NovaType.Secondary)
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                RowTitle("Use the copilot", color = NovaColors.Ink, fontSize = NovaType.Lead)
                Text("Questions that aren't voice commands go to the copilot. Needs the voice model and the internet.",
                    color = NovaColors.Muted, fontSize = NovaType.Secondary)
            }
            NovaSwitch(checked = status.enabled, onCheckedChange = { Copilot.setEnabled(context, it) })
        }
        Text(CopilotText.PRIVACY, color = NovaColors.Dim, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 8.dp))
        Text(CopilotText.RULES, color = NovaColors.Dim, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 4.dp))
        if (status.slowCpu) Text(CopilotFallback.SLOW_CPU, color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 6.dp))

        // ---- the Ocean Live account: shown whenever one is linked, also with the copilot off (Navigate uses it too)
        var signOutNote by remember { mutableStateOf<String?>(null) }
        if (!status.enabled && !status.signedIn) {
            signOutNote?.let { Text(it, color = NovaColors.Warn, fontSize = NovaType.Body, modifier = Modifier.padding(top = 12.dp)) }
            return@Column
        }

        if (status.signedIn) {
            Text("Signed in as ${status.email ?: "your Ocean Live account"}.", color = NovaColors.Ink, fontSize = NovaType.Body,
                modifier = Modifier.padding(top = 12.dp))
            if (!status.enabled) Text(CopilotText.OFF_SIGNED_IN, color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 4.dp))
            var trips by remember { mutableStateOf(PhoneTripPoll.enabled(context)) }
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    RowTitle("Trips from your phone", color = NovaColors.Ink, fontSize = NovaType.Lead)
                    Text(CopilotText.PHONE_TRIPS, color = NovaColors.Muted, fontSize = NovaType.Secondary)
                }
                NovaSwitch(checked = trips, onCheckedChange = { trips = it; PhoneTripPoll.setEnabled(context, it) })
            }
            var busy by remember { mutableStateOf(false) }
            OutlinedButton(enabled = !busy, modifier = Modifier.padding(top = 6.dp), onClick = {
                busy = true
                scope.launch {
                    signOutNote = if (CopilotClient.signOut(context)) null else
                        "Signed out here, but Ocean Live's server couldn't be told: that sign-in stays valid there until it runs out."
                    busy = false
                }
            }) { Text(if (busy) "Signing out…" else "Sign out") }
            return@Column
        }

        signOutNote?.let { Text(it, color = NovaColors.Warn, fontSize = NovaType.Body, modifier = Modifier.padding(top = 12.dp)) }
        Text("Link Driftwood to your Ocean Live account. A 6-digit code is emailed to you (open it on your phone).",
            color = NovaColors.Ink, fontSize = NovaType.Body, modifier = Modifier.padding(top = 12.dp))
        if (!parked) {
            Text(CopilotText.PARKED, color = NovaColors.Warn, fontSize = NovaType.Body, modifier = Modifier.padding(top = 6.dp))
            return@Column
        }
        var email by remember { mutableStateOf(status.email.orEmpty()) }
        var code by remember { mutableStateOf("") }
        var sent by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        var problem by remember { mutableStateOf<String?>(null) }
        OutlinedTextField(value = email, onValueChange = { email = it; sent = false }, label = { Text("Email") },
            singleLine = true, enabled = !busy, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
        if (!sent) {
            Button(enabled = !busy && email.trim().contains('@'), modifier = Modifier.padding(top = 8.dp), onClick = {
                busy = true; problem = null
                scope.launch {
                    email = email.trim()   // trimmed when sent, not while typing (changing the text resets the keyboard's word)
                    problem = CopilotClient.startEmail(context, email)
                    sent = problem == null
                    busy = false
                }
            }) { Text(if (busy) "Sending…" else "Email me a code") }
        } else {
            OutlinedTextField(value = code, onValueChange = { v -> code = v.filter { it.isDigit() }.take(8) }, label = { Text("Code") },
                singleLine = true, enabled = !busy, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(enabled = !busy && code.length >= 6, onClick = {
                    busy = true; problem = null
                    scope.launch {
                        problem = CopilotClient.verifyEmail(context, email, code)
                        if (problem == null) code = ""
                        busy = false
                    }
                }) { Text(if (busy) "Checking…" else "Sign in") }
                OutlinedButton(enabled = !busy, onClick = { sent = false; code = "" }) { Text("New code") }
            }
        }
        problem?.let { Text(it, color = NovaColors.Warn, fontSize = NovaType.Body, modifier = Modifier.padding(top = 6.dp)) }
    }
}
