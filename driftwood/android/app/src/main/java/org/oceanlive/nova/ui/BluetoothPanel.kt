package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.oceanlive.nova.media.BtDevices
import org.oceanlive.nova.media.BtKind
import org.oceanlive.nova.media.CoastPlayPhones

/**
 * The car's Bluetooth phones, run by Nova (media/BtDevices.kt). [forgetInPark]: while driving (the quick settings sheet),
 * "Forget" waits for Park, so one touch can't unpair the driver's phone on the move.
 */
@Composable
fun BluetoothPanel(modifier: Modifier = Modifier, forgetInPark: Boolean = false) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { BtDevices.start(context) }
    val paired by BtDevices.paired.collectAsState()
    val status by BtDevices.status.collectAsState()
    val known = rememberKnownPhones(paired)
    Column(modifier.glass().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Label("Phones")
        if (paired.isEmpty()) Text("No paired phones yet.", fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
        for (d in paired) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BtIcon(d, known[d.address], if (d.audio) NovaColors.Good else NovaColors.Muted, 26.dp)
            Column(Modifier.weight(1f)) {
                androidx.compose.material3.Text(d.name, fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Body, color = NovaColors.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                androidx.compose.material3.Text(BtWords.line(known[d.address]?.label, Lang.t(if (d.audio) "Playing in the car" else "Paired")), fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
            }
            BtPill(if (d.audio) "Disconnect" else "Connect", on = !d.audio) { if (d.audio) BtDevices.disconnect(d.address) else BtDevices.connect(d.address) }
            if (forgetInPark) Text("Forget in Park", fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted, maxLines = 1)
            else BtPill("Forget", on = false) { BtDevices.forget(d.address) }
        }
        // Pairing needs the car's own confirmation, which only Fisker's software can give: Fisker's screen comes up
        // (BtDevices.openPairing), and Nova comes back once the phone is paired.
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 6.dp)) {
            BtPill("Pair a new phone", on = true) { BtDevices.openPairing(context) }
        }
        if (status.isNotEmpty()) Text(status, fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
    }
}

/** Pure: the words of the lists of paired phones (here and ui/StockDropdown.kt). */
internal object BtWords {
    /** What [d] is: CoastPlay's word for it before Bluetooth's. */
    fun kind(d: BtDevices.Device, known: CoastPlayPhones.Known?): BtKind = known?.kind ?: d.kind

    /** What a phone is connected for. */
    fun state(d: BtDevices.Device): String = when {
        d.audio && d.calls -> "Music and calls"
        d.audio -> "Music only"
        d.calls -> "Calls only"
        else -> "Paired"
    }

    /** The line under its name: what is known of it ("iPhone 17 Pro · iOS 27.2"), then its [state]. */
    fun line(label: String?, state: String): String = if (label.isNullOrBlank()) state else "$label · $state"

    /** Over the list: who is connected. */
    fun summary(paired: List<BtDevices.Device>): String = paired.filter { it.audio || it.calls }.let { on ->
        if (on.isNotEmpty()) "Connected to ${on.joinToString(", ") { it.name }}" else if (paired.isEmpty()) "No paired phones yet." else "No phone connected"
    }
}

/** Tests and previews: what CoastPlay would say about the phones. */
internal val LocalKnownPhones = staticCompositionLocalOf<Map<String, CoastPlayPhones.Known>?> { null }

/** What CoastPlay knows about [paired], by address: asked when the list comes up and when other phones are in it. */
@Composable
internal fun rememberKnownPhones(paired: List<BtDevices.Device>): Map<String, CoastPlayPhones.Known> {
    LocalKnownPhones.current?.let { return it }
    val context = LocalContext.current
    val addresses = paired.map { it.address }.sorted()
    return produceState(emptyMap<String, CoastPlayPhones.Known>(), addresses) { value = CoastPlayPhones.ask(context, addresses) }.value
}

/** The picture of what [d] is ([BtWords.kind]). */
@Composable
internal fun BtIcon(d: BtDevices.Device, known: CoastPlayPhones.Known?, color: Color, size: Dp) {
    val kind = BtWords.kind(d, known)
    Icon(when (kind) {
        BtKind.IPHONE -> NovaIcon.MOBILE_IPHONE
        BtKind.ANDROID -> NovaIcon.MOBILE_ANDROID
        BtKind.PHONE -> NovaIcon.MOBILE
        BtKind.UNIT -> NovaIcon.CAR_UNIT
    }, color, size, Modifier.semantics { contentDescription = kind.words })
}

@Composable
private fun BtPill(text: String, on: Boolean, onClick: () -> Unit) = ChoiceChip(text, on, onClick = onClick)
