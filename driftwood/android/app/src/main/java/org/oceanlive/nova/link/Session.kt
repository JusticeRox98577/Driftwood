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
 * On SHUTDOWN_REQ the app asks Android to shut down and acknowledges only once Android really does ([shuttingDownNow]):
 * the supervisor cuts power the seconds it names in SHUTDOWN_REQ after the acknowledgement, and waits up to 30 s
 * without one.
 */
class Session(
    private val send: (ByteArray) -> Unit,
    private val firmware: String,
    private val onState: (NovaState) -> Unit = {},
    private val onCan: (List<CanFrame>) -> Unit = {},
    private val onShutdown: (seconds: Int) -> Unit = {},
    private val onBootHello: (BootHello) -> Unit = {},
    /** Nothing heard for this long: the link counts as lost. */
    private val linkTimeoutMs: Long = LINK_TIMEOUT_MS,
) {
    companion object {
        const val HEARTBEAT_MS = 100L
        const val LINK_TIMEOUT_MS = 1000L
        /** The nRF9151's own link: it reports every 2 s (NRF_STATUS), and nothing else goes over it by itself. */
        const val NRF_LINK_TIMEOUT_MS = 5_000L
        const val HELLO_MS = 2000L
        /** Waiting this long between asks to restart the supervisor for pending tokens. */
        const val ENTER_RETRY_MS = 30_000L
        /** A token goes out again at the bootloader's next HELLO until its answer comes, at most this often. */
        const val TOKEN_SENDS = 3
        /** A revocation the chip refused, or never answered, is taken from the server again at most this often (each
         *  time restarts the chip); then not until the app starts again. */
        const val REVOKE_ROUNDS = 3
        /** Two bootloader HELLOs this close together: it is waiting, not starting the app by itself. */
        const val BOOT_WAIT_MS = 2_000L
        const val RUN_RETRY_MS = 1_000L
        /** The frame counters (diagnostics) alone don't make a new state more often than this. */
        const val COUNTERS_MS = 1_000L
        /** The driver display counts as alive while its UI drew a frame this recently. */
        const val CLUSTER_STALE_MS = 400L
    }

    /* Lease renewals / revocations from the server, for the bootloader. They go in at the bootloader's
     * next HELLO: every supervisor start has a 300 ms window for them. A revocation asks for that start
     * at once (BOOT_ENTER); a renewal waits until the factory picture is on screen anyway. */
    private class Token(val bytes: ByteArray, var sends: Int = 0)
    private class Pending(val tokens: ArrayList<Token> = ArrayList(), var urgent: Boolean = false, var lastEnter: Long = Long.MIN_VALUE / 2) {
        /** Restarts asked for without a HELLO since: each waits twice as long as the last. */
        var enters = 0
        var lastBootHello = Long.MIN_VALUE / 2
        var lastRun = Long.MIN_VALUE / 2
        /** Certificate serials whose revocation this chip has taken: the server sends them at every check-in. */
        val revoked = HashSet<Long>()
        /** How often a serial's revocation was refused or not answered. */
        val refused = HashMap<Long, Int>()
    }
    private val pending = mapOf(Msg.TARGET_SUPERVISOR to Pending(), Msg.TARGET_CARD to Pending(), Msg.TARGET_NRF to Pending())

    private fun isRevocation(t: ByteArray) = t[5].toInt() == 2
    /** The certificate serial a token is about (bytes 8..11, little-endian; fw/lib/novaboot nb_token). */
    private fun tokenSerial(t: ByteArray): Long = (0..3).fold(0L) { v, k -> v or ((t[8 + k].toLong() and 0xFF) shl (8 * k)) }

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
            if (isRevocation(t)) {
                val serial = tokenSerial(t)
                if (serial in p.revoked) continue
                // restarting the chip at once is for the certificate it runs under now; an older one's can wait for its next start
                val now = if (target == Msg.TARGET_CARD) state.cardBootHello else state.bootHello
                if (now?.certSerial == serial) p.urgent = true
            }
            if (p.tokens.none { it.bytes.contentEquals(t) }) p.tokens += Token(t)
        }
    }

    val tokensPending get() = pending.values.sumOf { it.tokens.size }

    /** A firmware update in progress (link/Flasher.kt), if any. */
    var flasher: Flasher? = null
        private set

    /** Start updating a chip with a signed image; [onDone] is called on the link thread. */
    fun flash(target: Int, image: ByteArray, now: Long, onDone: (Boolean, String) -> Unit) {
        val f = try {
            Flasher(target, image, { type, p -> toBootloader(target, type, p) }) { ok, why ->
                flasher = null
                // the bootloader would go on waiting: start what's in the chip, if that is still whole
                if (!ok) toBootloader(target, Msg.BL_RUN)
                onDone(ok, why)
            }
        } catch (e: IllegalArgumentException) {
            onDone(false, e.message ?: "the file is not an update")
            return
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
        val waiting = nowMs - p.lastBootHello <= BOOT_WAIT_MS
        p.lastBootHello = nowMs
        p.enters = 0
        for (t in p.tokens.filter { it.sends >= TOKEN_SENDS }) tokenDone(p, t, taken = false)   // never answered: not for ever
        if (p.tokens.isEmpty()) {
            // Left waiting by a lost RUN or an update that stopped, with nothing wrong: start the app.
            if (waiting && flasher == null && h.firmwareValid && h.startCheck == 0 && nowMs - p.lastRun >= RUN_RETRY_MS) {
                p.lastRun = nowMs
                toBootloader(h.target, Msg.BL_RUN)
            }
            return
        }
        for (t in p.tokens) { t.sends++; toBootloader(h.target, Msg.BL_TOKEN, t.bytes) }
        // in the start window RUN is harmless; after BOOT_ENTER it starts the app. Not during an update.
        if (flasher?.target != h.target) toBootloader(h.target, Msg.BL_RUN)
    }

    /** The bootloader's answer to a token (type, error, ...): they are answered in the order they were sent. */
    private fun tokenAnswered(target: Int, result: ByteArray) {
        if (result.size < 2 || (result[0].toInt() and 0xFF) != Msg.BL_TOKEN) return
        val p = pending[target] ?: return
        p.tokens.firstOrNull { it.sends > 0 }?.let { tokenDone(p, it, taken = result[1].toInt() == 0) }
    }

    /** [t] isn't sent any more. A revocation the chip didn't take ([taken] false) comes again with the next check-in. */
    private fun tokenDone(p: Pending, t: Token, taken: Boolean) {
        p.tokens.remove(t)
        if (isRevocation(t.bytes)) {
            val serial = tokenSerial(t.bytes)
            val n = (p.refused[serial] ?: 0) + if (taken) 0 else 1
            p.refused[serial] = n
            if (taken || n >= REVOKE_ROUNDS) p.revoked += serial
        }
        if (p.tokens.none { isRevocation(it.bytes) }) p.urgent = false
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
    /** When the gear and the supervisor's own state were last heard: each comes ten times a second by itself. */
    private var vehicleAt = Long.MIN_VALUE / 2
    private var statusAt = Long.MIN_VALUE / 2
    private var lastHeartbeat = Long.MIN_VALUE / 2
    private var lastHello = Long.MIN_VALUE / 2
    private var lastCounters = Long.MIN_VALUE / 2
    @Volatile private var shuttingDown = false
    /** When the supervisor's bootloader last said HELLO with nothing from the supervisor's own firmware since. */
    private var bootHeard = Long.MIN_VALUE / 2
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
        // with every chunk of bytes this made a new state, and every screen reading it recomposed ~50 times a second
        if (now - lastCounters >= COUNTERS_MS) {
            lastCounters = now
            update(state.copy(goodFrames = reader.good, badFrames = reader.bad))
        }
    }

    /** Whether the supervisor still wants the shutdown it asked for (it takes it back when the driver returns). */
    val shutdownWanted: Boolean get() = shuttingDown

    /** Android has begun to shut down (not finished: the seconds the supervisor waits after this cover the rest). */
    fun shuttingDownNow() { if (shuttingDown) out(Msg.SHUTDOWN_ACK) }

    private fun shutdownOff(s: NovaState): NovaState { shuttingDown = false; return s.copy(shutdownIn = null) }

    /** The port closed: nothing is known about the car any more, and an update can't go on. */
    fun portClosed() {
        linkLost()
        flasher?.abort("the connection to the box was lost")
    }

    /** No link: what it said about the car is no longer true (gear P above all). The chips' versions and IDs stay. */
    private fun linkLost() = update(shutdownOff(state).copy(linkUp = false, vehicle = null, status = null, card = null, tap = null, nrf = null))

    private fun frame(f: Frame.Decoded) {
        lastRx = nowMs
        if (f.type == Msg.BL_HELLO) bootHeard = nowMs else if (f.type != Msg.BL_RESULT) bootHeard = Long.MIN_VALUE / 2
        var s = state.copy(linkUp = true)
        when (f.type) {
            Msg.HELLO -> if (f.payload.size >= 2) {
                s = s.copy(supervisorVersion = (f.payload[0].toInt() and 0xFF) or ((f.payload[1].toInt() and 0xFF) shl 8))
                if (f.payload.size >= 18) s = s.copy(peerUid = f.payload.copyOfRange(6, 18).joinToString("") { "%02x".format(it) })
            }
            Msg.STATUS -> Status.parse(f.payload)?.let {
                statusAt = nowMs
                s = s.copy(status = it)
                // the supervisor sends SHUTDOWN_REQ before the status of the same step, so a RUN after it is newer: the
                // driver came back
                if (shuttingDown && it.power == PowerState.RUN) s = shutdownOff(s)
            }
            Msg.VEHICLE -> Vehicle.parse(f.payload)?.let { vehicleAt = nowMs; s = s.copy(vehicle = it) }
            Msg.CARD -> Card.parse(f.payload)?.let { s = s.copy(card = it) }
            Msg.TAP -> Tap.parse(f.payload)?.let { s = s.copy(tap = it) }
            Msg.CAN_FRAMES -> CanFrame.parseBatch(f.payload)?.let(onCan)
            Msg.BL_RESULT -> {
                state.bootHello?.let { tokenAnswered(it.target, f.payload) }
                flasher?.let { it.onResult(it.target, f.payload, nowMs) }
            }
            Msg.NRF_STATUS -> NrfStatus.parse(f.payload)?.let { s = s.copy(nrf = it) }
            Msg.NRF_PAIR_RESULT -> if (f.payload.size >= 13) {
                s = s.copy(pairAnswers = state.pairAnswers + 1, pairSlot = f.payload[0].toInt(), nrfUid = f.payload.copyOfRange(1, 13).joinToString("") { "%02x".format(it) })
            }
            Msg.BL_HELLO -> BootHello.parse(f.payload)?.let { h ->
                s = shutdownOff(s).copy(bootHello = h)      // the supervisor has just started again
                flasher?.onHello(h, nowMs)
                bootHelloSeen(h)
                onBootHello(h)
            }
            Msg.CARD_BL_REPLY -> if (f.payload.isNotEmpty() && (f.payload[0].toInt() and 0xFF) == Msg.BL_RESULT) {
                flasher?.onResult(Msg.TARGET_CARD, f.payload.copyOfRange(1, f.payload.size), nowMs)
                tokenAnswered(Msg.TARGET_CARD, f.payload.copyOfRange(1, f.payload.size))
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
                // not acknowledged yet: the power goes [seconds] after that, and Android has yet to begin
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
        // Only its bootloader answers (no working firmware): no heartbeats. It switches the box off after 10 quiet minutes
        // with the ignition off, and anything it hears starts those over, so they would keep the box on for good.
        val inBootloader = now - bootHeard <= BOOT_WAIT_MS
        if (!inBootloader && now - lastHeartbeat >= HEARTBEAT_MS) {
            lastHeartbeat = now
            out(Msg.HEARTBEAT, Build.heartbeat(now, wantsNova && !shuttingDown, if (shuttingDown) 2 else 1))
        }
        // keep sending while wanted, and once more after, so "not alive" reaches the supervisor at once
        if (!inBootloader && (clusterWanted || clusterSentAlive) && now - lastClusterBeat >= HEARTBEAT_MS) {
            lastClusterBeat = now
            clusterSentAlive = clusterAlive(now)
            out(Msg.CLUSTER_HEARTBEAT, Build.clusterHeartbeat(now, clusterSentAlive))
        }
        if (!inBootloader && state.supervisorVersion == null && now - lastHello >= HELLO_MS) {
            lastHello = now
            out(Msg.HELLO, Build.hello(firmware))
        }
        if (state.linkUp && now - lastRx > linkTimeoutMs) linkLost()
        // the link goes on but one of its readings stopped coming: what it said last isn't the car's now any more
        if (state.vehicle != null && now - vehicleAt > linkTimeoutMs) update(state.copy(vehicle = null))
        if (state.status != null && now - statusAt > linkTimeoutMs) update(state.copy(status = null))
        for ((target, p) in pending) {
            // the nRF9151 has no say over the screen (its link carries no STATUS): its restart disturbs nothing
            if (p.tokens.isNotEmpty() && flasher == null && now - p.lastEnter >= ENTER_RETRY_MS shl p.enters.coerceAtMost(7) &&
                (p.urgent || target == Msg.TARGET_NRF || state.status?.novaOnScreen == false)
            ) {
                p.lastEnter = now
                p.enters++
                toBootloader(target, Msg.BOOT_ENTER, byteArrayOf(target.toByte()))
            }
        }
    }
}
