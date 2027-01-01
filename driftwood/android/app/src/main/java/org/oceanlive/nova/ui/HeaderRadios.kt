package org.oceanlive.nova.ui

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.oceanlive.nova.Platform
import org.oceanlive.nova.icc.CarWifi

/*
 * The car's mobile signal, Wi-Fi and Bluetooth in the header of every look but Stock, by the same readings and rules as in Stock's
 * status bar (ui/StockStatusBar.kt). Stock never shows this header, so only one of the two ever asks the radios.
 */

/** What of the signs is shown: [bars] of 4 with the network's [word], Wi-Fi 0 to 4 ([wifiOff]: faint), Bluetooth. */
internal data class HeaderSigns(val bars: Int?, val word: String?, val wifi: Int?, val wifiOff: Boolean, val bluetooth: Boolean) {
    /** How many fields that takes. */
    val fields: Int get() = listOf(bars != null, wifi != null, bluetooth).count { it }

    companion object {
        /** Pure: all that [r] knows. */
        fun of(r: StockRadios): HeaderSigns {
            val off = r.wifiOff && r.bars == null && r.carWifi == null
            val (bars, wifi) = StockStatus.levels(r.wifi, r.bars, r.carWifi)
            return HeaderSigns(bars, r.network?.takeIf { (bars ?: 0) > 0 }, wifi ?: 0.takeIf { off }, off, r.bluetooth != null || r.bluetoothOff)
        }

        /**
         * Pure: what of [all] fits [room]: the network's word ([word] wide) goes first, then the mobile signal, then Bluetooth, then
         * Wi-Fi, each sign [field] wide. The rest of the header never gives way to them.
         */
        fun fit(all: HeaderSigns, room: Int, field: Int, word: Int): HeaderSigns? = sequenceOf(
            all, all.copy(word = null), all.copy(word = null, bars = null), all.copy(word = null, bars = null, bluetooth = false),
        ).firstOrNull { it.fields > 0 && it.fields * field + (if (it.word != null) word else 0) <= room }
    }
}

/** A finger's field round each sign. */
internal val HEADER_SIGN = 48.dp
private val WORD_AIR = 2.dp
internal val HeaderWord @Composable get() = TextStyle(fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Caption)

/** The signs [s] of [r], each a key to what it stands for. */
@Composable
internal fun HeaderRadios(s: HeaderSigns, r: StockRadios) {
    val context = LocalContext.current
    val openTab = LocalOpenTab.current
    val quick = LocalQuickSheet.current
    val ink = NovaColors.Ink
    val rest = ink.copy(alpha = .35f)
    fun settings(section: String) { SettingsFocus.request(section); openTab(Tab.SETTINGS) }
    val wifi = { if (Platform.isIcc(context)) settings("Wi-Fi") else androidWifi(context) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (s.bars != null) Key(StockStatus.mobileWords(r.bars ?: 0, r.network), { if (Platform.isIcc(context) && CarWifi.offered) settings("Car's internet") else wifi() }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (s.word != null) Text(s.word, Modifier.padding(start = WORD_AIR), color = ink, style = HeaderWord, maxLines = 1, softWrap = false)
                Sign(22.dp, 17.dp) { bars(s.bars, ink, rest) }
            }
        }
        if (s.wifi != null) Key(StockStatus.wifiWords(r), wifi) { Sign(26.dp, 21.dp) { wifi(s.wifi, if (s.wifiOff) ink.copy(alpha = FAINT) else ink) } }
        if (s.bluetooth) Key(StockStatus.bluetoothWords(r.bluetooth), { quick?.openPhones() }) {
            Sign(14.dp, 22.dp) { bluetooth(r.bluetooth == true, if (r.bluetooth == null) ink.copy(alpha = FAINT) else ink) }
        }
    }
}

@Composable
private fun Key(label: String, onClick: () -> Unit, content: @Composable () -> Unit) =
    Box(Modifier.height(HEADER_SIGN).widthIn(min = HEADER_SIGN).press(onClick = onClick).semantics { contentDescription = label }, contentAlignment = Alignment.Center) { content() }

@Composable
private fun Sign(w: Dp, h: Dp, draw: DrawScope.() -> Unit) = Box(Modifier.size(HEADER_SIGN), contentAlignment = Alignment.Center) { Canvas(Modifier.size(w, h), draw) }

/** Android's own Wi-Fi page, where Driftwood has none. */
private fun androidWifi(context: Context) {
    runCatching { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}
