package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.oceanlive.nova.Hub
import org.oceanlive.nova.NovaService
import org.oceanlive.nova.link.CanFrame
import org.oceanlive.nova.link.Msg
import org.oceanlive.nova.link.Tap

/** The supervisor, the video card, and the cable #28 tap discovery (the same as fw/tools/novamon.py). */
@Composable
fun StatusScreen() {
    val s by Hub.state.collectAsState()
    val err by Hub.linkError.collectAsState()
    val tapLog by Hub.tapLog.collectAsState()

    Column(Modifier.fillMaxSize().glass().verticalScroll(rememberScrollState()).padding(horizontal = 28.dp, vertical = 8.dp)) {
        SectionTitle("Driftwood link")
        Fact("Supervisor", if (s.linkUp) "Connected" else "Not connected", if (s.linkUp) NovaColors.Good else NovaColors.Bad)
        err?.let { Fact("UART", it, NovaColors.Bad) }
        Fact("Protocol", s.supervisorVersion?.toString() ?: "–")
        Fact("Frames", "${s.goodFrames} good, ${s.badFrames} damaged", live = true)
        s.status?.let {
            Fact("Power state", it.power.name.lowercase())
            Fact("On screen", if (it.novaOnScreen) "Driftwood" else "Factory: ${it.why.text}")
            Fact("12 V", volts(it.v12mV))
        }

        for ((title, h) in listOf("Supervisor firmware" to s.bootHello, "Video card firmware" to s.cardBootHello)) h?.let { h ->
            SectionTitle(title)
            Fact("Firmware", if (h.firmwareValid) "${h.version}, ${if (h.developerFirmware) "developer build" else "Ocean Live"}" else "none")
            Fact("Device ID", h.uid)
            if (h.hasCertificate) {
                Fact("Developer certificate", h.certSerial.toString(), NovaColors.Warn)
                if (h.certLease > 0) Fact("Developer starts", "${h.devStarts} of ${h.leaseUntil}")
            }
            if (h.startCheck == 13) Fact("Developer access", "Revoked", NovaColors.Bad)
            if (h.startCheck == 14) Fact("Developer access", "Lease ran out: waiting for a renewal", NovaColors.Warn)
        }

        val n by Hub.nrfState.collectAsState()
        n.nrf?.let { r ->
            SectionTitle("nRF9151 (Driftwood Harbor)")
            Fact("Firmware", "%d.%d.%d".format(r.firmwareVersion ushr 24, (r.firmwareVersion ushr 16) and 0xFF, r.firmwareVersion and 0xFFFF))
            Fact("LTE", r.lteText + if (r.rsrpDbm != 0) ", ${r.rsrpDbm} dBm" else "")
            Fact("GNSS", if (r.fix) "%.5f, %.5f".format(r.lat, r.lon) else "no fix yet")
            Fact("Last check-in", if (r.lastCheckinAgeS == 0xFFFFFFFFL) "never" else "${r.lastCheckinAgeS / 60} min ago")
            Fact("Paired phones", r.phones.toString())
        }
        n.bootHello?.let { h -> Fact("nRF9151 bootloader", if (h.hasCertificate) "developer certificate ${h.certSerial}" else "locked") }

        SectionTitle("Video card")
        val c = s.card
        if (c == null) Fact("Card", "No report") else {
            Fact("Ready", if (c.ready) "Yes" else "No", if (c.ready) NovaColors.Good else NovaColors.Warn)
            Fact("ICC link (DS90UB948)", if (c.iccLocked) "Locked" else "Not locked")
            Fact("Display link (DS90UB941AS)", if (c.displayLocked) "Locked" else "Not locked")
            Fact("Relays", if (c.relaysOn) "Driftwood" else "Factory (bypass)")
            val line = if (c.wakeHigh) "line high" else "line low"
            when {
                c.wakeFault -> Fact("Display wake (#28)", "Fault: 12 V on, $line", NovaColors.Warn)
                c.wakeDriven -> Fact("Display wake (#28)", "Held at 12 V by Driftwood, $line",
                    if (c.wakeHigh) NovaColors.Good else NovaColors.Warn)
                else -> Fact("Display wake (#28)", "Not driven by Driftwood, $line")
            }
            Fact("DIP switch", (1..4).joinToString(" ") { n -> "$n:" + if (c.dip and (1 shl (n - 1)) != 0) "on" else "off" })
            Fact("ICC link mode", listOf("none", "single", "dual").getOrElse(c.iccMode) { "?" })
            Fact("ICC pixel clock (raw)", c.iccPclkKhz.toString())
            if (c.takeoverOff) Fact("Takeover", "Off (DIP 4)", NovaColors.Warn)
        }

        SectionTitle("Cable #28 tap")
        val t = s.tap
        if (t == null) Fact("Discovery", "No report yet") else {
            Fact("Discovery", Tap.STATES.getOrElse(t.state) { "?" })
            if (t.state >= 4) {
                Fact("Answer", describe(t), NovaColors.Cyan)
                Fact("Confidence", "${t.confidence} %")
                Fact("Seen", t.count.toString())
            }
            for (i in 0..2) Fact("Line ${"ABC"[i]}", "${mv(t.mV[i])}, ${Tap.KINDS.getOrElse(t.lineKind[i]) { "?" }}", live = true)
        }
        Row(Modifier.padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = { Hub.clearTap(); Hub.command(NovaService.Command.TapControl(Msg.TAPC_RESCAN)) }) { Text("Look again") }
            OutlinedButton(onClick = { Hub.command(NovaService.Command.TapControl(Msg.TAPC_ALL)) }) { Text("Every frame") }
            OutlinedButton(onClick = { Hub.command(NovaService.Command.TapControl(0)) }) { Text("Changes only") }
        }
        Text("Touch the factory screen and watch which lines change.", color = NovaColors.Muted, fontSize = NovaType.Secondary)
        for (f in tapLog.take(60)) Text(line(f), fontFamily = FontFamily.Monospace, fontSize = NovaType.Caption)
    }
}

private fun mv(v: Int) = if (v >= 3200) "≥ 3.3 V" else "%.2f V".format(v / 1000.0)

private fun rate(r: Long) = when {
    r >= 1_000_000 -> "%.3g Mbit/s".format(r / 1e6)
    r >= 1000 -> "%.4g kbit/s".format(r / 1e3)
    else -> "$r bit/s"
}

fun describe(t: Tap): String {
    val kind = Tap.KINDS.getOrElse(t.kind) { "?" }
    val where = Tap.LINES.getOrElse(t.line) { "?" }
    return when (t.kind) {
        3 -> "$kind, ${rate(t.rate)}" + (if (t.dataRate > 0) " (FD data ${rate(t.dataRate)})" else "") + " on $where"
        4, 5 -> "$kind, ${rate(t.rate)}, rests ${if (t.flags and 1 != 0) "high" else "low"}, on $where"
        6 -> "$kind, ${t.rate} Hz, ${t.dutyPct} % high, on $where"
        else -> "$kind on $where"
    }
}

private fun line(f: CanFrame): String {
    val hex = f.data.joinToString(" ") { "%02X".format(it) }
    val t = "%9.3f".format(f.tsMs / 1000.0)
    return if (f.serial) "$t  serial  $hex" else {
        val id = if (f.extended) "%08X".format(f.id) else "%03X".format(f.id)
        "$t  $id${if (f.fd) " FD" else ""} [${f.data.size}]  $hex"
    }
}

/** The status screen inside the app frame, opened on its tab (for screenshots). */
@Composable
fun StatusScreenPreview() = NovaApp(start = Tab.STATUS, hardware = true)
