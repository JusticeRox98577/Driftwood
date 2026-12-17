package org.oceanlive.nova.link

/** Everything the app knows from the supervisor. Immutable: each change makes a new one. */
data class NovaState(
    val linkUp: Boolean = false,
    val supervisorVersion: Int? = null,
    val status: Status? = null,
    val vehicle: Vehicle? = null,
    val card: Card? = null,
    val tap: Tap? = null,
    val goodFrames: Long = 0,
    val badFrames: Long = 0,
    val shutdownIn: Int? = null,
    /** The supervisor bootloader's last start-up report (developer certificate, lease, firmware). */
    val bootHello: BootHello? = null,
    /** The same from the video card's bootloader (relayed by the supervisor). */
    val cardBootHello: BootHello? = null,
    /** SuperNova's nRF9151 (only on its own link). */
    val nrf: NrfStatus? = null,
    /** Last phone pairing answer from the nRF9151: slot (-1 = full) and its device ID. */
    val pairSlot: Int? = null,
    val nrfUid: String? = null,
    /** How many pairing answers have arrived (to tell a new one from the last). */
    val pairAnswers: Int = 0,
    /** The peer's device ID from its HELLO (the nRF9151 sends it). */
    val peerUid: String? = null,
)

/**
 * The app's side of the Nova link, without any Android or I/O: bytes in through [receive], time through
 * [tick], bytes out through [send]. Runs on one thread (NovaService).
 *
 * Rules (docs/software.md): a heartbeat every 100 ms carries whether the app wants Nova on screen; the
 * supervisor drops to the factory picture by itself if heartbeats stop for 500 ms, so a hung app is safe.
 * On SHUTDOWN_REQ the app acknowledges, then the system shuts down; the supervisor cuts power after that.
 */
class Session(
    private val send: (ByteArray) -> Unit,
    private val firmware: String,
    private val onState: (NovaState) -> Unit = {},
    private val onCan: (List<CanFrame>) -> Unit = {},
    private val onShutdown: (seconds: Int) -> Unit = {},
    private val onBootHello: (BootHello) -> Unit = {},
) {
    companion object {
        const val HEARTBEAT_MS = 100L
        const val LINK_TIMEOUT_MS = 1000L
        const val HELLO_MS = 2000L
        /** Waiting this long between asks to restart the supervisor for pending tokens. */
        const val ENTER_RETRY_MS = 30_000L
        /** The driver display counts as alive while its UI drew a frame this recently. */
        const val CLUSTER_STALE_MS = 400L
    }

    /* Lease renewals / revocations from the server, for the bootloader. They go in at the bootloader's
     * next HELLO: every supervisor start has a 300 ms window for them. A revocation asks for that start
     * at once (BOOT_ENTER); a renewal waits until the factory picture is on screen anyway. */
    private class Pending(val tokens: ArrayList<ByteArray> = ArrayList(), var urgent: Boolean = false, var lastEnter: Long = Long.MIN_VALUE / 2)
    private val pending = mapOf(Msg.TARGET_SUPERVISOR to Pending(), Msg.TARGET_CARD to Pending(), Msg.TARGET_NRF to Pending())

    /** Tokens for the chip whose device ID is in them (bytes 12..23); unknown chips are dropped. */
    fun deliverTokens(tokens: List<ByteArray>) {
        for (t in tokens) {
            if (t.size != 96) continue
            val uid = t.copyOfRange(12, 24).joinToString("") { "%02x".format(it) }
            val target = when (uid) {
                state.bootHello?.uid -> state.bootHello!!.target
                state.cardBootHello?.uid -> Msg.TARGET_CARD
                else -> continue
            }
            val p = pending.getValue(target)
            if (p.tokens.none { it.contentEquals(t) }) p.tokens += t
            if (t[5].toInt() == 2) p.urgent = true
        }
    }

    val tokensPending get() = pending.values.sumOf { it.tokens.size }

    /** A firmware update in progress (link/Flasher.kt), if any. */
    var flasher: Flasher? = null
        private set

    /** Start updating a chip with a signed image; [onDone] is called on the link thread. */
    fun flash(target: Int, image: ByteArray, now: Long, onDone: (Boolean, String) -> Unit) {
        val f = Flasher(target, image, { type, p -> toBootloader(target, type, p) }) { ok, why ->
            flasher = null
            onDone(ok, why)
        }
        flasher = f
        f.start(now)
    }

    /** A bootloader message to the chip: straight for the supervisor, wrapped for the card. */
    private fun toBootloader(target: Int, type: Int, payload: ByteArray = ByteArray(0)) {
        if (target != Msg.TARGET_CARD) out(type, payload) else out(Msg.CARD_BL, byteArrayOf(type.toByte()) + payload)
    }

    private fun bootHelloSeen(h: BootHello) {
        val p = pending[h.target] ?: return
        if (p.tokens.isEmpty()) return
        for (t in p.tokens) toBootloader(h.target, Msg.BL_TOKEN, t)
        p.tokens.clear()
        p.urgent = false
        // in the start window RUN is harmless; after BOOT_ENTER it starts the app. Not during an update.
        if (flasher?.target != h.target) toBootloader(h.target, Msg.BL_RUN)
    }

    var state = NovaState()
        private set

    /** Whether the user and the app want Nova on screen; the supervisor still decides. */
    @Volatile var wantsNova = true

    /**
     * Driver display fail-safe (docs/nova-app.md, "Driver display"). [clusterWanted]: a driver display is
     * there and the driver wants Nova on it. [clusterFrameAt]: when (the [tick] clock) its UI last drew a
     * frame. While wanted, a CLUSTER_HEARTBEAT goes out every 100 ms saying whether the UI is alive; once it
     * isn't (hung, crashed, closed) the supervisor drops the relay back to the stock cluster.
     */
    @Volatile var clusterWanted = false
    @Volatile var clusterFrameAt = Long.MIN_VALUE / 2
    private var lastClusterBeat = Long.MIN_VALUE / 2
    private var clusterSentAlive = false

    /** Pure: whether the driver display counts as alive at [now]. */
    fun clusterAlive(now: Long): Boolean =
        clusterWanted && !shuttingDown && now - clusterFrameAt in 0..CLUSTER_STALE_MS

    private var seq = 0
    private var lastRx = Long.MIN_VALUE / 2
    private var lastHeartbeat = Long.MIN_VALUE / 2
    private var lastHello = Long.MIN_VALUE / 2
    private var shuttingDown = false
    private var nowMs = 0L
    private val reader = FrameReader(::frame)

    private fun out(type: Int, payload: ByteArray = ByteArray(0)) {
        send(Frame.encode(type, seq, payload))
        seq = (seq + 1) and 0xFF
    }

    fun request(type: Int, payload: ByteArray) = out(type, payload)

    private fun update(s: NovaState) {
        if (s != state) {
            state = s
            onState(s)
        }
    }

    fun receive(data: ByteArray, len: Int, now: Long) {
        nowMs = now
        reader.push(data, len)
        update(state.copy(goodFrames = reader.good, badFrames = reader.bad))
    }

    private fun frame(f: Frame.Decoded) {
        lastRx = nowMs
        var s = state.copy(linkUp = true)
        when (f.type) {
            Msg.HELLO -> if (f.payload.size >= 2) {
                s = s.copy(supervisorVersion = (f.payload[0].toInt() and 0xFF) or ((f.payload[1].toInt() and 0xFF) shl 8))
                if (f.payload.size >= 18) s = s.copy(peerUid = f.payload.copyOfRange(6, 18).joinToString("") { "%02x".format(it) })
            }
            Msg.STATUS -> Status.parse(f.payload)?.let { s = s.copy(status = it) }
            Msg.VEHICLE -> Vehicle.parse(f.payload)?.let { s = s.copy(vehicle = it) }
            Msg.CARD -> Card.parse(f.payload)?.let { s = s.copy(card = it) }
            Msg.TAP -> Tap.parse(f.payload)?.let { s = s.copy(tap = it) }
            Msg.CAN_FRAMES -> CanFrame.parseBatch(f.payload)?.let(onCan)
            Msg.BL_RESULT -> flasher?.let { it.onResult(it.target, f.payload, nowMs) }
            Msg.NRF_STATUS -> NrfStatus.parse(f.payload)?.let { s = s.copy(nrf = it) }
            Msg.NRF_PAIR_RESULT -> if (f.payload.size >= 13) {
                s = s.copy(pairAnswers = state.pairAnswers + 1, pairSlot = f.payload[0].toInt(), nrfUid = f.payload.copyOfRange(1, 13).joinToString("") { "%02x".format(it) })
            }
            Msg.BL_HELLO -> BootHello.parse(f.payload)?.let { h ->
                s = s.copy(bootHello = h)
                flasher?.onHello(h, nowMs)
                bootHelloSeen(h)
                onBootHello(h)
            }
            Msg.CARD_BL_REPLY -> if (f.payload.isNotEmpty() && (f.payload[0].toInt() and 0xFF) == Msg.BL_RESULT) {
                flasher?.onResult(Msg.TARGET_CARD, f.payload.copyOfRange(1, f.payload.size), nowMs)
            } else if (f.payload.isNotEmpty() && (f.payload[0].toInt() and 0xFF) == Msg.BL_HELLO) {
                BootHello.parse(f.payload.copyOfRange(1, f.payload.size))?.let { h ->
                    s = s.copy(cardBootHello = h)
                    flasher?.onHello(h, nowMs)
                    bootHelloSeen(h)
                    onBootHello(h)
                }
            }
            Msg.SHUTDOWN_REQ -> {
                val seconds = if (f.payload.size >= 2) f.payload[1].toInt() and 0xFF else 5
                out(Msg.SHUTDOWN_ACK)
                if (!shuttingDown) {
                    shuttingDown = true
                    onShutdown(seconds)
                }
                s = s.copy(shutdownIn = seconds)
            }
            else -> Unit // unknown types are ignored: either side may be newer
        }
        update(s)
    }

    /** Call often (every 10-50 ms). */
    fun tick(now: Long) {
        nowMs = now
        flasher?.tick(now)
        if (now - lastHeartbeat >= HEARTBEAT_MS) {
            lastHeartbeat = now
            out(Msg.HEARTBEAT, Build.heartbeat(now, wantsNova && !shuttingDown, if (shuttingDown) 2 else 1))
        }
        // keep sending while wanted, and once more after, so "not alive" reaches the supervisor at once
        if ((clusterWanted || clusterSentAlive) && now - lastClusterBeat >= HEARTBEAT_MS) {
            lastClusterBeat = now
            clusterSentAlive = clusterAlive(now)
            out(Msg.CLUSTER_HEARTBEAT, Build.clusterHeartbeat(now, clusterSentAlive))
        }
        if (state.supervisorVersion == null && now - lastHello >= HELLO_MS) {
            lastHello = now
            out(Msg.HELLO, Build.hello(firmware))
        }
        if (state.linkUp && now - lastRx > LINK_TIMEOUT_MS) update(state.copy(linkUp = false))
        for ((target, p) in pending) {
            if (p.tokens.isNotEmpty() && flasher == null && now - p.lastEnter >= ENTER_RETRY_MS &&
                (p.urgent || state.status?.novaOnScreen == false)
            ) {
                p.lastEnter = now
                toBootloader(target, Msg.BOOT_ENTER, byteArrayOf(target.toByte()))
            }
        }
    }
}
