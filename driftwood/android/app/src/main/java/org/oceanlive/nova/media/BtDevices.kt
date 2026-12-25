package org.oceanlive.nova.media

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The car's Bluetooth, run by Nova: paired phones, which one plays audio, connect or disconnect, and pairing a
 * new phone. The head unit is the audio *sink* (the phone plays into the car), so Nova talks to Android's
 * A2DP-sink profile, plus the hands-free client so calls follow the same phone. Those connect calls are hidden
 * in Android 8.1's API but need only Bluetooth admin, which Nova has; they're reached by reflection.
 */
@SuppressLint("MissingPermission")
object BtDevices {
    const val A2DP_SINK = 11              // BluetoothProfile.A2DP_SINK (hidden)
    const val HEADSET_CLIENT = 16         // BluetoothProfile.HEADSET_CLIENT (hidden)

    /** [phone]: a phone or another player, not an adapter or a keyboard. */
    data class Device(val address: String, val name: String, val audio: Boolean, val paired: Boolean, val phone: Boolean = true)

    private val _paired = MutableStateFlow<List<Device>>(emptyList())
    val paired: StateFlow<List<Device>> = _paired.asStateFlow()
    private val _found = MutableStateFlow<List<Device>>(emptyList())
    val found: StateFlow<List<Device>> = _found.asStateFlow()
    private val _status = MutableStateFlow("")
    val status: StateFlow<String> = _status.asStateFlow()
    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    private val adapter: BluetoothAdapter? get() = BluetoothAdapter.getDefaultAdapter()
    @Volatile private var sink: BluetoothProfile? = null
    @Volatile private var handsFree: BluetoothProfile? = null
    private var receiver: BroadcastReceiver? = null
    /**
     * Profiles asked for and not closed since. Android keeps such a request (it connects when Bluetooth comes on or the
     * profile's service comes back up), so each is asked for once: asking each time the panel opens leaves another proxy behind.
     */
    private val asked = HashSet<Int>()
    /** All of this asks the Bluetooth service, one call per phone: one thread of its own, never the main one. */
    private val worker by lazy { java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "bt-devices").apply { isDaemon = true } } }

    fun start(context: Context) {
        val c = context.applicationContext
        worker.execute { runCatching { startNow(c) } }
    }

    private val listener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (profile == A2DP_SINK) sink = proxy else if (profile == HEADSET_CLIENT) handsFree = proxy
            refresh()
        }
        override fun onServiceDisconnected(profile: Int) { if (profile == A2DP_SINK) sink = null else if (profile == HEADSET_CLIENT) handsFree = null }
    }

    /** On [worker]. */
    private fun askProfiles(c: Context, a: BluetoothAdapter) {
        for (p in listOf(A2DP_SINK, HEADSET_CLIENT))
            if (p !in asked && runCatching { a.getProfileProxy(c, listener, p) }.getOrDefault(false)) asked += p
    }

    /** On [worker], when Bluetooth goes off: the connected ones are given back and asked for again when it is on. */
    private fun closeProfiles(a: BluetoothAdapter) {
        sink?.let { runCatching { a.closeProfileProxy(A2DP_SINK, it) }; sink = null; asked.remove(A2DP_SINK) }
        handsFree?.let { runCatching { a.closeProfileProxy(HEADSET_CLIENT, it) }; handsFree = null; asked.remove(HEADSET_CLIENT) }
    }

    private fun startNow(c: Context) {
        val a = adapter ?: run { _status.value = "This car has no Bluetooth adapter for Driftwood."; return }
        askProfiles(c, a)
        if (receiver == null) {
            receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, i: Intent) {
                    when (i.action) {
                        BluetoothDevice.ACTION_FOUND -> {
                            val d = i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
                            if (d.bondState != BluetoothDevice.BOND_BONDED && _found.value.none { it.address == d.address })
                                _found.value = _found.value + Device(d.address, d.name ?: d.address, false, false)
                        }
                        BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> _scanning.value = false
                        BluetoothAdapter.ACTION_STATE_CHANGED -> {
                            val s = i.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                            worker.execute { adapter?.let { if (s == BluetoothAdapter.STATE_OFF) closeProfiles(it) else if (s == BluetoothAdapter.STATE_ON) askProfiles(c, it) } }
                            refresh()
                        }
                        BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                            val d = i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                            if (d?.bondState == BluetoothDevice.BOND_BONDED) {
                                _found.value = _found.value.filter { it.address != d.address }
                                _status.value = "Paired with ${d.name ?: d.address}"
                                // Only a phone (or another player) takes over the car's audio and calls: an OBD
                                // adapter, keyboard or gamepad must not disconnect the phone that plays.
                                if (playsAudio(runCatching { d.bluetoothClass?.majorDeviceClass }.getOrNull(),
                                        runCatching { d.uuids }.getOrNull().orEmpty().map { it.uuid.toString() })) connect(d.address)
                                if (pairingDone(pairingSince, System.currentTimeMillis())) {
                                    pairingSince = 0L
                                    org.oceanlive.nova.icc.BackButtonService.showNova("phone paired in Fisker's screen")
                                }
                            }
                            refresh()
                        }
                        else -> refresh()
                    }
                }
            }
            val f = IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_FOUND); addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
                addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED); addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED); addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                addAction("android.bluetooth.a2dp-sink.profile.action.CONNECTION_STATE_CHANGED")
                addAction("android.bluetooth.headsetclient.profile.action.CONNECTION_STATE_CHANGED")
            }
            runCatching { c.registerReceiver(receiver, f) }
        }
        refresh()
    }

    /** Reads the paired phones again (soon, on a thread of its own). */
    fun refresh() { worker.execute { runCatching { refreshNow() } } }

    private fun refreshNow() {
        val a = adapter ?: return
        val bonded = runCatching { a.bondedDevices.orEmpty() }.getOrDefault(emptySet())
        _paired.value = bonded.map { d ->
            Device(d.address, d.name ?: d.address, sink?.let { runCatching { it.getConnectionState(d) }.getOrNull() } == BluetoothProfile.STATE_CONNECTED, true,
                playsAudio(runCatching { d.bluetoothClass?.majorDeviceClass }.getOrNull(), runCatching { d.uuids }.getOrNull().orEmpty().map { it.uuid.toString() }))
        }.sortedWith(compareByDescending<Device> { it.audio }.thenBy { it.name.lowercase() })
    }

    /**
     * The addresses of the paired devices that are connected right now, for music, calls or anything else: who is in the
     * car (profile/WhoDrives.kt). Off the main thread. The addresses go nowhere else, no log either.
     */
    fun connectedNow(): Set<String> {
        val a = adapter ?: return emptySet()
        return runCatching { a.bondedDevices.orEmpty() }.getOrDefault(emptySet()).filter { d ->
            runCatching { BluetoothDevice::class.java.getMethod("isConnected").invoke(d) as? Boolean }.getOrNull() == true ||
                listOfNotNull(sink, handsFree).any { p -> runCatching { p.getConnectionState(d) }.getOrNull() == BluetoothProfile.STATE_CONNECTED }
        }.map { it.address }.toSet()
    }

    private fun device(address: String): BluetoothDevice? = runCatching { adapter?.getRemoteDevice(address) }.getOrNull()

    private fun call(proxy: BluetoothProfile?, method: String, d: BluetoothDevice): Boolean = proxy != null && runCatching {
        proxy.javaClass.getMethod(method, BluetoothDevice::class.java).invoke(proxy, d) as? Boolean ?: true
    }.getOrDefault(false)

    /** Plays this phone's audio in the car (and takes its calls); another phone playing is disconnected first. */
    fun connect(address: String) {
        val d = device(address) ?: return
        _paired.value.filter { it.audio && it.address != address }.forEach { disconnect(it.address) }
        val ok = call(sink, "connect", d)
        call(handsFree, "connect", d)
        _status.value = if (ok) "Connecting ${d.name ?: address}…" else "The car refused to connect ${d.name ?: address}."
    }

    fun disconnect(address: String) {
        val d = device(address) ?: return
        call(sink, "disconnect", d); call(handsFree, "disconnect", d)
        _status.value = "Disconnecting ${d.name ?: address}…"
    }

    /** Forgets a paired phone. */
    fun forget(address: String) {
        val d = device(address) ?: return
        runCatching { d.javaClass.getMethod("removeBond").invoke(d) }
        _status.value = "Forgot ${d.name ?: address}"
        refresh()
    }

    /** Looks for phones nearby (the phone must have its Bluetooth screen open). */
    fun scan() {
        val a = adapter ?: return
        _found.value = emptyList()
        runCatching { a.cancelDiscovery() }
        _scanning.value = runCatching { a.startDiscovery() }.getOrDefault(false)
        _status.value = if (_scanning.value) "Looking for phones… open Bluetooth settings on your phone." else "Couldn't start looking (location may be off)."
    }

    fun pair(address: String) {
        val d = device(address) ?: return
        runCatching { adapter?.cancelDiscovery() }
        _status.value = if (d.createBond()) "Pairing with ${d.name ?: address}… confirm the code on both screens." else "Pairing didn't start."
    }

    /** When "Pair a new phone" last sent the owner to Fisker's screen (0: not pairing). */
    @Volatile private var pairingSince = 0L

    /**
     * Pairing a new phone. Fisker's app catches every Bluetooth pairing request (PAIRING_REQUEST at priority 1000,
     * then abortBroadcast) and only its own screen can confirm the code, so Android's Bluetooth settings never show
     * the code and pairing from there hangs. So Fisker's app comes to the front, where the owner pairs the phone;
     * once it is paired Nova comes back and connects it.
     */
    fun openPairing(context: Context) {
        // Fisker's launcher hidden (or not on this car): no Fisker screen to send the owner to, and its pairing
        // receiver isn't active either, so the phone is paired from here (the car made visible, then the list)
        if (!org.oceanlive.nova.icc.BackButtonService.fiskerOpenable(context)) {
            pairingSince = 0L
            makeVisible(context)
            scan()
            if (_scanning.value) _status.value = "Make the car visible, then pick your phone in the list and confirm the code on both screens."
            return
        }
        pairingSince = System.currentTimeMillis()
        val shown = org.oceanlive.nova.icc.BackButtonService.showFisker() ||
            context.packageManager.getLaunchIntentForPackage("com.tomtom.ivi.fisker.product.fiskerapp")?.let {
                runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
            } == true
        _status.value = if (shown) "In Fisker's screen: Settings, Connectivity, Bluetooth, add the phone and confirm the code " +
            "on both screens. Driftwood comes back by itself once it's paired."
            else "Open Fisker's Settings, Connectivity, Bluetooth to pair the phone, then tap Connect here."
    }

    /** Pure: whether a new bond finishes a pairing Nova sent the owner to Fisker's screen for (within 10 minutes). */
    fun pairingDone(since: Long, now: Long): Boolean = since > 0 && now - since in 0..10 * 60_000L

    /** Pure: whether a device can play into the car: a phone, or one that offers an A2DP source or a hands-free gateway. */
    fun playsAudio(majorClass: Int?, uuids: List<String>): Boolean =
        majorClass == 0x0200 /* BluetoothClass.Device.Major.PHONE */ ||
            uuids.any { u -> AUDIO_SOURCES.any { u.startsWith(it, ignoreCase = true) } }

    /** Service ids: A2DP source, headset gateway, hands-free gateway. */
    private val AUDIO_SOURCES = listOf("0000110a-", "00001112-", "0000111f-")

    /** Lets phones find the car for 2 minutes (Android asks to confirm). */
    fun makeVisible(context: Context) {
        runCatching {
            context.startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
