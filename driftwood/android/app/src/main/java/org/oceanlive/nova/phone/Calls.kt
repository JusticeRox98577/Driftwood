package org.oceanlive.nova.phone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.SystemClock
import android.telephony.PhoneNumberUtils
import android.telephony.PhoneStateListener
import android.telephony.TelephonyManager
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.icc.BootId
import org.oceanlive.nova.icc.ClimateOverlay
import org.oceanlive.nova.icc.FiskerLauncher
import org.oceanlive.nova.media.BtDevices

/**
 * Phone calls on the car's screen, through the phone that is connected by Bluetooth: the one place that knows about them. The
 * car is the phone's headset, so to the car a call taken or started here looks like one taken or started on the phone: it
 * rings, pauses the music and carries the sound by itself, and Fisker's own phone screen loses nothing. Driftwood isn't
 * Android's phone app and never becomes it here; no call is answered but by a tap or the steering wheel's button.
 *
 * What is on screen is [ui]; what may be sent is [CallDesk]'s to decide, on the "phone" thread. Off until the driver turns it
 * on ([setEnabled]), only on the Ocean's own screen, not with the Demo car. Logs and settings hold no number and no name.
 */
object Calls {
    /** Set once a drive with it went well (docs/vhal-confirmed.md, "Phone calls"): then every build has the page. */
    const val CONFIRMED = false
    /** Until then the owner's own car alone: calls are something that is sent, so not a tester's either (OwnerPreview). */
    val OFFERED: Boolean get() = CONFIRMED || OwnerPreview.untriedCommands

    private const val FILE = "phone"
    private const val ON = "on"
    private const val WHEEL = "wheel"

    private val state = MutableStateFlow(CallsUi())
    val ui: StateFlow<CallsUi> = state.asStateFlow()
    /** Any call at all; for the other parts of Driftwood, cheap. */
    val live: Boolean get() = waits.on
    private val waits = AfterCall()

    /** [f] when the last call is over, a moment later so that the car has its sound back; false: no call is on, nothing is kept. */
    fun afterCall(f: () -> Unit): Boolean = waits.keep(f)
    /** Goes up with every change of the two switches. */
    private val switched = MutableStateFlow(0)
    val switches: StateFlow<Int> = switched.asStateFlow()

    private val worker by lazy { Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "phone").apply { isDaemon = true } } }
    private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main) }
    @Volatile private var app: Context? = null
    /** Everything below is the "phone" thread's own. */
    private var desk: CallDesk? = null
    private var care: CallCare? = null
    private var next: ScheduledFuture<*>? = null
    /** Switched off in the middle of a call: looked after until it ends, without a screen. */
    private var leaving = false
    /** From the moment it is switched off: a reading that is still under way shows nothing any more and reads no contacts. */
    @Volatile private var off = false
    @Volatile private var chosen: String? = null
    private var receiver: BroadcastReceiver? = null
    private var listener: PhoneStateListener? = null
    private var demo: Job? = null

    private fun prefs(c: Context) = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    fun enabled(c: Context): Boolean = OFFERED && runCatching { prefs(c).getBoolean(ON, false) }.getOrDefault(false)
    /** "Phone button on the wheel": off until the driver has seen that button in learn mode (icc/CallKeys.kt). */
    fun wheel(c: Context): Boolean = enabled(c) && runCatching { prefs(c).getBoolean(WHEEL, false) }.getOrDefault(false)
    fun setWheel(c: Context, on: Boolean) { prefs(c).edit().putBoolean(WHEEL, on).apply(); switched.value++ }

    fun setEnabled(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean(ON, on).apply()
        switched.value++
        if (on) start(c) else stop()
    }

    /** Safe to call again. From the buttons service and Driftwood's own screen, whichever comes up first. */
    @Synchronized fun start(context: Context) {
        val c = context.applicationContext ?: context
        if (!OFFERED || !org.oceanlive.nova.Platform.isIcc(c)) return
        app = c
        if (demo == null) demo = scope.launch { org.oceanlive.nova.Demo.on.collect { if (it) stop() else if (enabled(c)) start(c) } }
        if (!enabled(c) || org.oceanlive.nova.Demo.on.value) { leftovers(c); return }
        off = false
        BtDevices.start(c)
        BtDevices.onHandsFree = ::look
        if (receiver == null) receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, i: Intent) = heard(ctx, i)
        }.also { r ->
            runCatching {
                androidx.core.content.ContextCompat.registerReceiver(c, r, IntentFilter().apply { for (a in LINK + BOOK_READ + BOOK_ERROR) addAction(a) }, androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
            }.onFailure { log("events: ${it.javaClass.simpleName}") }
        }
        worker.execute {
            if (desk == null) desk = CallDesk(CarHandsFree(BtDevices::handsFree, BtDevices::phoneAt, BtDevices::addressOf), Env(c))
            if (care == null) care = CallCare(CareEnv(c))
            leaving = false
        }
        // a second wake, made on a thread with a looper; the number it brings isn't looked at
        scope.launch {
            if (listener == null && receiver != null) listener = object : PhoneStateListener() {
                @Deprecated("Deprecated in Java") override fun onCallStateChanged(state: Int, phoneNumber: String?) = look()
            }.also { l -> runCatching { @Suppress("DEPRECATION") c.getSystemService(TelephonyManager::class.java)?.listen(l, PhoneStateListener.LISTEN_CALL_STATE) } }
        }
        look()                                                   // a call may be on already
    }

    @Synchronized fun stop() {
        val c = app ?: return
        off = true
        BtDevices.onHandsFree = null
        receiver?.let { runCatching { c.unregisterReceiver(it) } }; receiver = null
        scope.launch { listener?.let { l -> runCatching { @Suppress("DEPRECATION") c.getSystemService(TelephonyManager::class.java)?.listen(l, PhoneStateListener.LISTEN_NONE) } }; listener = null }
        PhoneBook.clear()
        state.value = CallsUi(); chosen = null
        worker.execute {
            // the microphone, the echo line and the rest of Driftwood go back when the call is over, not in the middle of it
            if (desk?.busy == true && live) leaving = true else { end(); around(c, false) }
            // once more: a reading that had begun before may have written both again
            if (off) { PhoneBook.clear(); state.value = CallsUi() }
        }
    }

    private fun end() { care?.tick(active = false, any = false); care = null; desk = null; leaving = false; next?.cancel(false); next = null }

    /** What a crash in a call left on, with the page off or not up yet. */
    private fun leftovers(c: Context) = worker.execute { if (desk == null && CareEnv(c).kept != null && androidIdle(c) == true) CallCare(CareEnv(c)).recover() }

    private const val HFP = "android.bluetooth.headsetclient.profile.action."
    private val LINK = listOf(HFP + "AG_CALL_CHANGED", HFP + "AUDIO_STATE_CHANGED", HFP + "CONNECTION_STATE_CHANGED")
    private const val PBAP = "android.bluetooth.pbap.profile.action."
    private const val BOOK_READ = PBAP + "DATABASE_UPDATE_INDICATOR"
    private const val BOOK_ERROR = PBAP + "DOWNLOAD_STATUS"

    /** An event only says that something changed; for the calls it isn't read, the phone's list is. */
    private fun heard(c: Context, i: Intent) {
        when (i.action) {
            BOOK_READ, BOOK_ERROR -> {
                val phone = i.getStringExtra(PBAP + "extra.PHONEBOOK_DEVICE") ?: return
                val error = i.action == BOOK_ERROR
                if (!error && i.getStringExtra(PBAP + "extra.UPDATE_STATUS") != "END") return
                PhoneBook.arrived(c, phone, contacts = i.getStringExtra(PBAP + "extra.PHONEBOOK_TYPE") != "CALLLOG", error = error)
            }
            else -> look()
        }
    }

    /** Looks at the phone's list, soon. */
    fun look() { runCatching { worker.execute { runCatching { looked() }.onFailure { log("reading: ${it.javaClass.simpleName}") } } } }

    private var saidLast = ""

    private fun looked() {
        val d = desk ?: return
        val c = app ?: return
        publish(c, d.read())
        next?.cancel(false)
        next = if (d.busy) worker.schedule({ runCatching { looked() } }, 1, TimeUnit.SECONDS) else null
    }

    private fun publish(c: Context, u: CallsUi) {
        val calls = u.calls
        val k = care
        if (k != null) {
            if (calls.isEmpty() && !live) { if (CareEnv(c).kept != null && androidIdle(c) != false) k.recover() }
            else k.tick(active = calls.any { it.state == CallState.ACTIVE }, any = calls.isNotEmpty())
        }
        if (leaving) { if (calls.isEmpty()) { end(); around(c, false) }; return }
        if (off) return
        around(c, calls.isNotEmpty())
        state.value = u.copy(mutedByCar = u.muted == true && k?.driverMuted != true)
        val says = "call: " + (u.front?.state?.name?.lowercase() ?: "none")
        if (says != saidLast) { saidLast = says; log(says) }
        if (u.phone == null) { if (PhoneBook.phone != null) PhoneBook.clear() } else if (PhoneBook.phone != u.phone) PhoneBook.load(c, u.phone)
    }

    /** The rest of Driftwood makes room for a call, from its first ring on; none of it is about who calls. */
    private fun around(c: Context, on: Boolean) {
        if (on == live) return
        val kept = waits.set(on)
        org.oceanlive.nova.voice.VoiceTts.inCall = on
        scope.launch {
            if (on) {
                runCatching { org.oceanlive.nova.ui.VoiceUi.close(); org.oceanlive.nova.voice.VoiceTts.stop() }
                runCatching { org.oceanlive.nova.icc.CampingScreen.wake() }
            }
            runCatching { org.oceanlive.nova.voice.WakeListener.refresh() }
            if (kept.isNotEmpty()) { kotlinx.coroutines.delay(AFTER_MS); for (f in kept) runCatching { f() } }
        }
    }

    private const val AFTER_MS = 1_500L

    private fun log(m: String) { runCatching { android.util.Log.i("NovaPhone", m) } }

    // ---- what the driver taps: each for the call that was on screen then ----

    private fun tap(f: (CallDesk) -> Unit) { worker.execute { runCatching { desk?.takeIf { !leaving }?.let(f) }.onFailure { log("a tap: ${it.javaClass.simpleName}") }; runCatching { looked() } } }

    /** Every way to call: the keypad, a contact, a recent call. What it says is what will happen. */
    fun dial(raw: String): DialCheck {
        val c = app ?: return DialCheck.No(DialRules.NO_PHONE)
        val u = state.value
        return DialRules.check(raw, u.phone, u.calls) { isEmergency(c, it) }.also { tap { d -> d.dial(raw) } }
    }
    fun answer(call: PhoneCall) = tap { it.answer(call) }
    fun decline(call: PhoneCall) = tap { it.decline(call) }
    fun hangUp(call: PhoneCall) = tap { it.hangUp(call) }
    fun hold(call: PhoneCall) = tap { it.hold(call) }
    fun resume(call: PhoneCall) = tap { it.resume(call) }
    fun tone(c: Char) = tap { it.tone(c) }
    fun useCar(inCar: Boolean) = tap { it.useCar(inCar) }
    fun mute(on: Boolean) = tap { if (live) care?.mute(on) }
    /** The wheel's button, for the call that is in front as it goes down. */
    fun phoneKey() { val pressed = state.value.front; tap { it.phoneKey(pressed) } }
    fun askPhoneForEmergency(number: String) = tap { it.askPhoneForEmergency(number) }
    fun closeEmergency() = tap { it.closeEmergency() }
    /** The phone to call with; forgotten when it goes. */
    fun choose(phone: String) { chosen = phone; look() }
    /** Whether [phone] is in a call: its link must not be cut by something else. */
    fun inCall(phone: String): Boolean = live && state.value.calls.any { it.phone.equals(phone, ignoreCase = true) }

    // ---- Android ----

    /** Android's own list, exact numbers only (0800 ... isn't one); 911 and 112 whatever country it believes to be in. */
    fun isEmergency(c: Context, number: String): Boolean = number == "911" || number == "112" ||
        runCatching { @Suppress("DEPRECATION") PhoneNumberUtils.isLocalEmergencyNumber(c, number) }.getOrDefault(false)

    private fun androidIdle(c: Context): Boolean? = runCatching {
        @Suppress("DEPRECATION") c.getSystemService(TelephonyManager::class.java)?.callState?.let { it == TelephonyManager.CALL_STATE_IDLE }
    }.getOrNull()

    private fun audio(c: Context) = c.getSystemService(AudioManager::class.java)

    private class Env(private val c: Context) : CallsEnv {
        override fun linked() = BtDevices.handsFree() != null
        override fun now() = SystemClock.elapsedRealtime()
        override fun isEmergency(number: String) = isEmergency(c, number)
        override fun carKnows() = androidIdle(c)?.not()
        override fun muted() = runCatching { audio(c)?.isMicrophoneMute }.getOrNull()
        override fun chosen(connected: List<String>) = pick(connected, chosen, BtDevices.paired.value.firstOrNull { it.audio }?.address)
    }

    /** Pure: the phone the driver chose, else the only one, else the one that plays the music. */
    fun pick(connected: List<String>, chosen: String?, plays: String?): String? =
        connected.firstOrNull { it == chosen } ?: connected.singleOrNull() ?: connected.firstOrNull { it == plays } ?: connected.firstOrNull()

    /** The line Fisker's own app tells the sound system with at the start and the end of a call. */
    private const val ECHO = "ecnr_scenario=Handsfree_BT_Tel_WB;ecnr_zenable="

    private class CareEnv(private val c: Context) : CallCare.Env {
        private val p get() = c.getSharedPreferences(FILE + "_call", Context.MODE_PRIVATE)
        override fun fiskerGone() = gone(ClimateOverlay.launcher.value)
        override fun muted() = runCatching { audio(c)?.isMicrophoneMute }.getOrNull()
        override fun mute(on: Boolean) { runCatching { audio(c)?.isMicrophoneMute = on } }
        override fun echo(on: Boolean) { runCatching { audio(c)?.setParameters(ECHO + if (on) "1" else "0") } }
        override var kept: CallCare.Kept?
            get() = p.takeIf { it.getString("boot", null) == BootId.now }?.let {
                CallCare.Kept(if (it.contains("muted")) it.getBoolean("muted", false) else null, it.getBoolean("echo", false), it.getBoolean("driver", false),
                    if (it.contains("wrote")) it.getBoolean("wrote", false) else null)
            }
            set(v) {
                p.edit().clear().apply { if (v != null) { putString("boot", BootId.now); v.mutedBefore?.let { putBoolean("muted", it) }; v.wrote?.let { putBoolean("wrote", it) }; putBoolean("echo", v.echo); putBoolean("driver", v.driver) } }.commit()
            }
    }

    /** Pure: Fisker's launcher surely doesn't run, however it was taken off; not known counts as there. */
    fun gone(s: FiskerLauncher.State?): Boolean = s == FiskerLauncher.State.REMOVED || s == FiskerLauncher.State.DISABLED || s == FiskerLauncher.State.UNINSTALLED

    internal fun setForPreview(u: CallsUi, on: Boolean = u.calls.isNotEmpty()) { state.value = u; waits.set(on) }

    /**
     * Gets what the page reads and reads it, on a scope of its own: "Turn on" leaves the screen as soon as the page is on. [ask]:
     * Android's own question, where nothing else can grant it.
     */
    fun turnOn(c: Context, ask: () -> Unit, granted: () -> Unit) {
        setEnabled(c, true)
        scope.launch { allow({ kotlinx.coroutines.withContext(Dispatchers.IO) { org.oceanlive.nova.icc.Grants.grantPhone(c) } }, ask, granted) }
    }

    /** [turnOn] without Android (PhoneTurnOnTest): [grant] waits for the car; a refusal is still followed by a reading, which says so. */
    internal suspend fun allow(grant: suspend () -> String?, ask: () -> Unit, granted: () -> Unit) {
        val r = runCatching { grant() }.getOrDefault(org.oceanlive.nova.icc.Grants.NO_ADB)
        if (r == org.oceanlive.nova.icc.Grants.NO_ADB) ask() else granted()
    }
}

/** What has to wait until no call is on: music that Driftwood paused for its microphone must not start into the ring. */
internal class AfterCall {
    @Volatile var on = false; private set
    private val kept = ArrayList<() -> Unit>()
    @Synchronized fun keep(f: () -> Unit): Boolean { if (on) kept += f; return on }
    /** A call is there, or none is any more; then what waited comes back, once. */
    @Synchronized fun set(now: Boolean): List<() -> Unit> { on = now; return if (now) emptyList() else kept.toList().also { kept.clear() } }
}
