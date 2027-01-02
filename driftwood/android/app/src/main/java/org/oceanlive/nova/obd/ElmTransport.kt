// Ported from Fisker-Ocean-Apps: android/app/src/main/java/com/justicemw/oceanlive/obd/ElmTransport.kt (at 3a41b91).
// Keep the two in sync. Changes here: package; plain-text messages; every command goes through
// ReadOnly.check first (the launcher only reads); the watch-mode set-up is left out; [paired] lists the
// box's paired adapters for the picker. Ocean Live talks to adapters over Bluetooth LE only (no classic
// SPP/RFCOMM), and so does this port.
package org.oceanlive.nova.obd

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/** An adapter for the picker: seen in a search ([rssi]) or paired with the box ([paired], rssi 0). */
data class FoundAdapter(val address: String, val name: String, val rssi: Int, val paired: Boolean = false)

/** The device connected but has no characteristic pair an OBD adapter would use. */
class NotObdAdapter(message: String) : IllegalStateException(message)

/**
 * Talks to an ELM327-style Bluetooth LE OBD adapter (vLinker, OBDLink CX, generic clones), read-only:
 * every command passes [ReadOnly] first. Works out the adapter's UART service by looking for a
 * characteristic pair that can notify and be written, so it doesn't depend
 * on any one vendor's UUIDs.
 */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
class ElmTransport(context: Context) {
    private val appContext = context.applicationContext
    private val adapter = appContext.getSystemService(BluetoothManager::class.java)?.adapter

    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
    private var ready: CompletableDeferred<Unit>? = null
    private var reply: CompletableDeferred<String>? = null
    private val buffer = StringBuilder()
    private val lock = Any()
    /** A command that timed out (or was cancelled) before its ">": the late answer must not be taken for the next command's. */
    private var late: CompletableDeferred<Unit>? = null
    /** How long the next command waits for [late] (see [lateWaitMs]). */
    private var lateWait = LATE_ANSWER_MS
    private val commandMutex = Mutex()
    private var scanCallback: ScanCallback? = null

    /** Called (on a Bluetooth thread) if the adapter drops the connection. */
    var onDisconnected: (() -> Unit)? = null

    val bluetoothOn: Boolean get() = adapter?.isEnabled == true
    val connected: Boolean get() = writeChar != null

    /** Lists advertising adapters until [stopScan]. [onFailed] gets Android's error code if the search couldn't run. */
    fun startScan(onFound: (FoundAdapter) -> Unit, onFailed: (Int) -> Unit) {
        stopScan()
        val scanner = adapter?.bluetoothLeScanner ?: run { onFailed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR); return }
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                found(result)?.let(onFound)
            }

            override fun onScanFailed(errorCode: Int) {
                // Only this search's own failure; a newer search may have replaced it.
                if (scanCallback !== this) return
                stopScan()
                onFailed(errorCode)
            }
        }
        scanCallback = callback
        try {
            scanner.startScan(null, scanSettings(), callback)
        } catch (e: Exception) {
            // Bluetooth turned off as the search started, or the permission was just taken away.
            scanCallback = null
            onFailed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR)
        }
    }

    /**
     * One search that ends at the first adapter [stopAt] accepts, or after [timeoutMs]. Returns
     * that adapter, or null. Only listens: nothing is connected and nothing reaches the car.
     * The search is always stopped before this returns, unless a newer one has taken over.
     * With the screen off it only looks for adapters advertising one of [names]. [gentle]: the radio has breaks
     * in between for what else it does (CarPlay, music).
     */
    suspend fun scanOnce(timeoutMs: Long, names: Set<String>, gentle: Boolean = false, stopAt: (FoundAdapter) -> Boolean): FoundAdapter? {
        stopScan()
        // Android pauses a search without a filter while the screen is off (a locked phone, Android Auto),
        // so search by name then. With the screen on, list everything as Find adapter does and let
        // stopAt check the name: some phones' name filters miss a name sent only in the scan response.
        val filters = if (screenOn() || names.isEmpty()) null else names.map { ScanFilter.Builder().setDeviceName(it).build() }
        val scanner = adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner ?: return null
        val result = CompletableDeferred<FoundAdapter?>()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, r: ScanResult) {
                val a = found(r) ?: return
                if (stopAt(a)) result.complete(a)
            }

            override fun onScanFailed(errorCode: Int) {
                result.complete(null)
            }
        }
        scanCallback = callback
        try {
            scanner.startScan(filters, scanSettings(gentle), callback)
            return withTimeoutOrNull(timeoutMs) { result.await() }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            // Bluetooth turned off as the search started.
            return null
        } finally {
            if (scanCallback === callback) stopScan()
        }
    }

    /**
     * Adapters already paired with this box (Android's Bluetooth settings). Only Bluetooth LE or dual-mode
     * ones: a classic-only adapter can't be used. Needs BLUETOOTH_CONNECT on Android 12 and newer.
     */
    fun paired(): List<FoundAdapter> = try {
        adapter?.bondedDevices.orEmpty()
            .filter { it.type == BluetoothDevice.DEVICE_TYPE_LE || it.type == BluetoothDevice.DEVICE_TYPE_DUAL }
            .mapNotNull { d -> d.name?.takeIf { it.isNotBlank() }?.let { FoundAdapter(d.address, it, 0, paired = true) } }
    } catch (_: SecurityException) {
        emptyList()
    }

    private fun found(result: ScanResult): FoundAdapter? {
        val name = result.scanRecord?.deviceName ?: result.device.name
        if (name.isNullOrBlank()) return null
        return FoundAdapter(result.device.address, name, result.rssi)
    }

    private fun scanSettings(gentle: Boolean = false): ScanSettings =
        ScanSettings.Builder().setScanMode(if (gentle) ScanSettings.SCAN_MODE_BALANCED else ScanSettings.SCAN_MODE_LOW_LATENCY).build()

    private fun screenOn(): Boolean = appContext.getSystemService(PowerManager::class.java)?.isInteractive != false

    fun stopScan() {
        val callback = scanCallback ?: return
        scanCallback = null
        try {
            adapter?.bluetoothLeScanner?.stopScan(callback)
        } catch (_: Exception) {
        }
    }

    /**
     * Connects and finds the UART characteristics. Retries the usual Android GATT 133 failures, up to [tries] times in
     * all (an automatic reconnect asks for one: its own backoff, ReconnectPolicy, does the rest).
     */
    suspend fun connect(address: String, tries: Int = 3) {
        stopScan()
        closeGatt()   // a stale GATT client from a dropped link would otherwise be leaked and keep the adapter "connected"
        val device = adapter?.getRemoteDevice(address) ?: error("Bluetooth is not available.")
        var lastError: Throwable? = null
        for (attempt in 1..tries.coerceAtLeast(1)) {
            try {
                connectOnce(device)
                return
            } catch (e: Throwable) {
                lastError = e
                closeGatt()
                if (attempt < tries) delay(600L * attempt)
            }
        }
        throw lastError ?: IllegalStateException("Could not connect to the adapter.")
    }

    private suspend fun connectOnce(device: BluetoothDevice) {
        val done = CompletableDeferred<Unit>()
        ready = done
        gatt = device.connectGatt(appContext, false, callback, BluetoothDevice.TRANSPORT_LE)
        withTimeout(15_000) { done.await() }
    }

    /** Sends one command and waits for the ELM327 ">" prompt. Commands never overlap. */
    suspend fun send(command: String, timeoutMs: Long = 4_000): String = commandMutex.withLock {
        ReadOnly.check(command)
        val g = gatt ?: error("Not connected.")
        val c = writeChar ?: error("Not connected.")
        synchronized(lock) { late }?.let { l ->
            withTimeoutOrNull(lateWait) { l.await() }
            synchronized(lock) { if (late === l) late = null }
            if (gatt !== g) error("Not connected.")   // it dropped meanwhile
        }
        val waiter = CompletableDeferred<String>()
        synchronized(lock) {
            buffer.setLength(0)
            reply = waiter
        }
        val bytes = "$command\r".toByteArray(Charsets.UTF_8)
        val ok = if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(c, bytes, writeType) == android.bluetooth.BluetoothStatusCodes.SUCCESS
        } else {
            c.writeType = writeType
            c.value = bytes
            g.writeCharacteristic(c)
        }
        if (!ok) {
            synchronized(lock) { reply = null }
            error("Write to adapter failed.")
        }
        try {
            withTimeout(timeoutMs) { waiter.await() }
        } finally {
            synchronized(lock) {
                reply = null
                if (!waiter.isCompleted) { late = CompletableDeferred(); lateWait = lateWaitMs(timeoutMs) }
            }
        }
    }

    suspend fun initialize() {
        for (command in Elm.initCommands) {
            if (command == "ATZ") {
                var retried = false
                try {
                    send(command, 6_000)
                } catch (_: TimeoutCancellationException) {
                    // A just-woken adapter can miss the first reset. One more try, nothing else is repeated.
                    currentCoroutineContext().ensureActive()
                    // A late answer to the first reset that arrives now, with nothing waiting, is dropped.
                    delay(1_000)
                    send(command, 6_000)
                    retried = true
                }
                // After a second reset, let it finish first: a late answer from either one must not
                // be taken as the answer to the next command, or echo could stay on.
                delay(if (retried) 1_500 else 300)
            } else {
                send(command, 4_000)
            }
        }
    }

    fun disconnect() {
        stopScan()
        closeGatt()
    }

    private fun closeGatt() {
        writeChar = null
        val g = gatt
        gatt = null
        try {
            g?.disconnect()
            g?.close()
        } catch (_: Exception) {
        }
        synchronized(lock) {
            reply?.completeExceptionally(IllegalStateException("Disconnected."))
            reply = null
            late?.complete(Unit)
            late = null
        }
    }

    private fun onData(bytes: ByteArray) {
        synchronized(lock) {
            buffer.append(String(bytes, Charsets.UTF_8))
            val end = buffer.indexOf(">")
            if (end >= 0) {
                val text = buffer.substring(0, end)
                buffer.setLength(0)
                val waiting = reply
                if (waiting != null) waiting.complete(text) else late?.complete(Unit)   // nobody waits: a late answer, dropped
            }
        }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (gatt != null && g != gatt) return
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                val wasConnected = writeChar != null
                ready?.completeExceptionally(IllegalStateException("Adapter disconnected (status $status)."))
                closeGatt()
                if (wasConnected) onDisconnected?.invoke()
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                ready?.completeExceptionally(IllegalStateException("Service discovery failed."))
                return
            }
            var notify: BluetoothGattCharacteristic? = null
            var write: BluetoothGattCharacteristic? = null
            for (service in g.services) {
                val short = service.uuid.toString().substring(4, 8).lowercase()
                if (service.uuid.toString().endsWith(BASE_UUID_SUFFIX) && short in STANDARD_SERVICES) continue
                var n: BluetoothGattCharacteristic? = null
                var w: BluetoothGattCharacteristic? = null
                for (c in service.characteristics) {
                    val p = c.properties
                    if (n == null && p and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) n = c
                    if (p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) {
                        if (w == null || w.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE == 0) w = c
                    } else if (w == null && p and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) {
                        w = c
                    }
                }
                if (n != null && w != null) {
                    notify = n
                    write = w
                    break
                }
            }
            if (notify == null || write == null) {
                ready?.completeExceptionally(NotObdAdapter("This doesn't look like an OBD adapter."))
                return
            }
            writeType = if (write.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) {
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            } else {
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            }
            pendingWrite = write
            g.setCharacteristicNotification(notify, true)
            val cccd = notify.getDescriptor(CCCD)
            if (cccd == null) {
                writeChar = write
                ready?.complete(Unit)
                return
            }
            val value = if (notify.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) {
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            } else {
                BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            }
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeDescriptor(cccd, value)
            } else {
                    cccd.value = value
                    g.writeDescriptor(cccd)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (descriptor.uuid != CCCD) return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                writeChar = pendingWrite
                ready?.complete(Unit)
            } else {
                ready?.completeExceptionally(IllegalStateException("Could not subscribe to the adapter."))
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            onData(value)
        }

        @Deprecated("Used on Android 12 and older")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            c.value?.let { onData(it) }
        }
    }

    private var pendingWrite: BluetoothGattCharacteristic? = null

    internal companion object {
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val BASE_UUID_SUFFIX = "-0000-1000-8000-00805f9b34fb"
        /** How long the next command waits for a timed-out one's late answer, at the least. */
        const val LATE_ANSWER_MS = 1_000L
        /** An answer can still come this long after its command. */
        const val ANSWER_LIMIT_MS = 5_000L
        private val STANDARD_SERVICES = setOf("1800", "1801", "180a", "180f")

        /**
         * Pure: how long the next command waits for the late answer of one that was given up after [timeoutMs]. The
         * survey gives up after 0.6 s: a slow module's answer would else be taken for the next question's.
         */
        fun lateWaitMs(timeoutMs: Long): Long = (ANSWER_LIMIT_MS - timeoutMs).coerceAtLeast(LATE_ANSWER_MS)
    }
}
