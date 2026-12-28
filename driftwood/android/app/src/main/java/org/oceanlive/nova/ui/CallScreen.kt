package org.oceanlive.nova.ui

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.oceanlive.nova.media.BtDevices
import org.oceanlive.nova.phone.CallRules
import org.oceanlive.nova.phone.CallRules.Command
import org.oceanlive.nova.phone.CallState
import org.oceanlive.nova.phone.Calls
import org.oceanlive.nova.phone.CallsUi
import org.oceanlive.nova.phone.PhoneBook
import org.oceanlive.nova.phone.PhoneCall

/** The words and colours the Phone page, the call screen, the card and the pill share. */
internal object CallText {
    /** White reads on both. */
    val GREEN = Color(0xFF1F7D3C)
    val RED = Color(0xFFC02C2C)
    const val NO_NUMBER = "No number"
    const val EMERGENCY = "Emergency call"
    const val SURE = "Tap again to end"
    const val OTHER_PHONE = "Answer it on that phone"
    const val ON_YOUR_PHONE = "Answer it on your phone"

    /** Pure: how a call's running time is written: 0:07, 12:30, 1:02:03. */
    fun time(ms: Long): String { val s = (ms / 1000).coerceAtLeast(0); return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

    /** Pure: what a call is doing. */
    fun state(c: PhoneCall, since: Long?, now: Long): String = when (c.state) {
        CallState.RINGING, CallState.WAITING -> "Incoming call"
        CallState.ASKED -> "Asking your phone..."
        CallState.DIALING -> "Calling..."
        CallState.ACTIVE -> if (since != null) time(now - since) else "In a call"
        CallState.HELD -> "On hold"
    }

    /** Pure: why there is no Answer key for the ringing [c]; null: there is one. */
    fun noAnswer(u: CallsUi, c: PhoneCall): String? = when {
        u.may(Command.ANSWER, c) -> null
        u.calls.any { it.phone != c.phone && !it.rings } -> OTHER_PHONE
        else -> ON_YOUR_PHONE
    }

    /** Pure: the word on the Answer key. */
    fun answer(u: CallsUi, c: PhoneCall): String = if (u.calls.any { it.phone == c.phone && it.state == CallState.ACTIVE }) "Answer and hold" else "Answer"
}

@Composable
internal fun callName(u: CallsUi, c: PhoneCall): String {
    val book by PhoneBook.book.collectAsState()
    return if (c.id in u.emergencies) CallText.EMERGENCY else remember(book, c.number) { PhoneBook.nameOf(c.number) } ?: c.number.ifEmpty { CallText.NO_NUMBER }
}

/** The clock of a call, on its own so that only it is drawn again each second. */
@Composable
private fun callClock(running: Boolean): Long {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    if (running && !LocalInspectionMode.current) WhileShown(Unit) { while (true) { now = SystemClock.elapsedRealtime(); delay(1_000) } }
    return now
}

@Composable
internal fun CallState(u: CallsUi, c: PhoneCall): String = CallText.state(c, u.activeSinceMs.takeIf { c.state == CallState.ACTIVE }, callClock(c.state == CallState.ACTIVE))

private val ink: Color get() = if (Stock.on) Stock.colours.ink else NovaColors.Ink
private val quiet: Color get() = if (Stock.on) Stock.colours.let { if (it === Stock.Night) NovaColors.Muted else it.quiet } else NovaColors.Muted

@Composable
internal fun PhoneWords(text: String, size: TextUnit, modifier: Modifier = Modifier, color: Color = ink, bold: Boolean = false, lines: Int = 1, align: TextAlign? = null) =
    Text(text, modifier, color = color, fontFamily = if (bold) Display else Body, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, fontSize = size, textAlign = align,
        maxLines = lines, overflow = TextOverflow.Ellipsis, lineHeight = size * 1.25f)

@Composable internal fun PhoneQuiet(text: String, modifier: Modifier = Modifier, lines: Int = 3, align: TextAlign? = null) = PhoneWords(text, StockType.Body, modifier, quiet, lines = lines, align = align)

/** What decides where the keys of [calls] are, and what each is for: once it changes, a tap waits a moment ([Steady]). */
internal fun keysOf(calls: List<PhoneCall>): Any = calls.map { Triple(it.id, it.rings, it.state == CallState.HELD) }

/** A key with its sign over its word, or just the word; it counts only where it has been for a moment ([Steady]). [fill] null: the look's own key. */
@Composable
internal fun CallKey(text: String, icon: NovaIcon?, modifier: Modifier, fill: Color? = null, enabled: Boolean = true, says: String = text, wide: Boolean = false, onClick: () -> Unit) {
    val c = Stock.colours
    val ground = fill ?: if (Stock.on) c.control else NovaColors.haze(0x1A)
    val on = if (fill != null) Color.White else ink
    val shape = RoundedCornerShape(25.dp)
    val base = modifier.press(enabled = enabled, onClick = steady(onClick)).alpha(if (enabled) 1f else .4f).background(ground, shape).semantics { contentDescription = says }.padding(horizontal = 10.dp)
    if (wide) Row(base, Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
        if (icon != null) Icon(icon, on, 36.dp)
        if (text.isNotEmpty()) PhoneWords(text, if (text.length > 10) StockType.Body else StockType.Title, Modifier.weight(1f, fill = false), on, bold = true, lines = 2, align = TextAlign.Center)
    } else Column(base, Arrangement.spacedBy(10.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        if (icon != null) Icon(icon, on, 36.dp)
        PhoneWords(text, StockType.Small, color = on, lines = 2, align = TextAlign.Center)
    }
}

/** Ends the call; an emergency call says what the second tap does. */
@Composable
internal fun HangUpKey(u: CallsUi, c: PhoneCall, modifier: Modifier, short: Boolean = false) {
    val sure = u.sure == c.id
    CallKey(if (sure) CallText.SURE else if (short) "" else "Hang up", NovaIcon.HANG_UP.takeIf { !sure || !short }, modifier, CallText.RED, u.may(Command.HANG_UP, c), says = if (sure) CallText.SURE else "Hang up", wide = !short || !sure) { Calls.hangUp(c) }
}

/** Answer and Decline for the ringing [c]; without a safe way to answer it here, a line says where. */
@Composable
internal fun RingKeys(u: CallsUi, c: PhoneCall, keys: Modifier) {
    val no = CallText.noAnswer(u, c)
    if (no == null) CallKey(CallText.answer(u, c), NovaIcon.PHONE, keys, CallText.GREEN, wide = true) { Calls.answer(c) }
    else Box(keys, contentAlignment = Alignment.Center) { PhoneQuiet(no, align = TextAlign.Center) }
    CallKey("Decline", NovaIcon.HANG_UP, keys, CallText.RED, u.may(Command.DECLINE, c), wide = true) { Calls.decline(c) }
}

/** Where the sound of the call is, and the key that moves it. The car takes no emergency call's sound, so that isn't offered. */
@Composable
internal fun SoundKey(u: CallsUi, c: PhoneCall, modifier: Modifier) {
    when {
        u.soundInCar == false && c.id !in u.emergencies -> CallKey("Use the car", null, modifier, wide = true) { Calls.useCar(true) }
        u.soundInCar == true -> CallKey("Use the phone", null, modifier, wide = true) { Calls.useCar(false) }
    }
}

/** The page during a call, in place of the lists (ui/PhoneScreen.kt). */
@Composable
internal fun CallScreen(u: CallsUi, modifier: Modifier = Modifier) {
    val rings = u.calls.filter { it.rings }
    val main = CallRules.front(u.calls.filter { !it.rings })
    var keypad by rememberSaveable { mutableStateOf(false) }
    Steady(keysOf(u.calls)) { BoxWithConstraints(modifier.fillMaxSize()) {
        val wide = maxWidth >= 700.dp
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(horizontal = if (wide) 40.dp else 16.dp, vertical = if (wide) 30.dp else 12.dp),
            Arrangement.spacedBy(if (wide) 26.dp else 14.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            for (r in rings) {
                Who(u, r)
                Row(Modifier.fillMaxWidth().widthIn(max = 900.dp), Arrangement.spacedBy(24.dp)) { RingKeys(u, r, Modifier.weight(1f).height(if (wide) 125.dp else 80.dp)) }
            }
            if (main != null) Running(u, main, wide, keypad) { keypad = it }
            u.note?.let { PhoneWords(it, StockType.Body, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, NovaColors.Warn, lines = 2, align = TextAlign.Center) }
        }
    } }
}

@Composable
private fun ColumnScope.Who(u: CallsUi, c: PhoneCall) {
    val name = callName(u, c)
    PhoneWords(name, 40.sp, bold = true, align = TextAlign.Center)
    if (c.number.isNotEmpty() && c.number != name) PhoneQuiet(c.number, lines = 1)
    PhoneWords(CallState(u, c), StockType.Section, align = TextAlign.Center)
    if (u.phones.size > 1) phoneName(c.phone)?.let { PhoneQuiet("On $it", lines = 1) }
}

/** The connected phone's own name. */
@Composable
internal fun phoneName(address: String?): String? { val all by BtDevices.paired.collectAsState(); return all.firstOrNull { it.address == address }?.name }

@Composable
private fun ColumnScope.Running(u: CallsUi, c: PhoneCall, wide: Boolean, keypad: Boolean, onKeypad: (Boolean) -> Unit) {
    Who(u, c)
    val held = u.calls.firstOrNull { it.id != c.id && it.state == CallState.HELD }
    if (held != null) PhoneQuiet("${callName(u, held)}, on hold", lines = 1)
    val key = if (wide) Modifier.size(180.dp, 125.dp) else Modifier.size(110.dp, 80.dp)
    Row(horizontalArrangement = Arrangement.spacedBy(if (wide) 24.dp else 12.dp)) {
        val muted = u.muted == true
        CallKey(if (u.mutedByCar) "Muted by the car" else if (muted) "Muted" else "Mute", if (muted) NovaIcon.MIC_OFF else NovaIcon.MIC, key, if (muted) CallText.RED else null, u.muted != null,
            says = if (muted) "Microphone off, tap to turn it on" else "Turn the microphone off") { Calls.mute(!muted) }
        CallKey("Keypad", NovaIcon.KEYPAD, key, if (keypad) (if (Stock.on) Stock.colours.on else NovaColors.haze(0x55)).takeIf { Stock.on } else null, u.may(Command.TONE, c)) { onKeypad(!keypad) }
        if (c.state == CallState.HELD) CallKey("Resume", NovaIcon.PLAY, key, enabled = u.may(Command.RESUME, c)) { Calls.resume(c) }
        else CallKey(if (held != null) "Swap" else "Hold", NovaIcon.PAUSE, key, enabled = u.may(Command.HOLD, c)) { Calls.hold(c) }
    }
    if (keypad && u.may(Command.TONE, c)) {
        u.rest?.let { PhoneQuiet("Then type $it", lines = 1) }
        KeyPad(wide) { Calls.tone(it) }
    }
    HangUpKey(u, c, Modifier.fillMaxWidth().widthIn(max = 900.dp).height(if (wide) 125.dp else 70.dp))
    u.sound?.let { PhoneWords(it, StockType.Body, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, lines = 2, align = TextAlign.Center) }
    SoundKey(u, c, Modifier.widthIn(min = 260.dp).height(if (wide) 80.dp else 60.dp))
}

/** 1 to 9, * 0 #. */
@Composable
internal fun KeyPad(wide: Boolean, onKey: (Char) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(if (wide) 16.dp else 8.dp)) {
    for (row in listOf("123", "456", "789", "*0#")) Row(horizontalArrangement = Arrangement.spacedBy(if (wide) 20.dp else 10.dp)) {
        for (k in row) Box((if (wide) Modifier.size(130.dp, 100.dp) else Modifier.size(84.dp, 52.dp)).press { onKey(k) }.background(if (Stock.on) Stock.colours.control else NovaColors.haze(0x1A), RoundedCornerShape(25.dp))
            .semantics { contentDescription = when (k) { '*' -> "Star"; '#' -> "Hash"; else -> "$k" } }, contentAlignment = Alignment.Center) { PhoneWords("$k", if (wide) 40.sp else 26.sp) }
    }
}
