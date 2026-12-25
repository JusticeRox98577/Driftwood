package org.oceanlive.nova.link

/** Nova link message types and payloads (docs/software.md, "Nova link"; fw/lib/novalink/include/novalink.h). */
object Msg {
    const val HELLO = 0x01
    const val HEARTBEAT = 0x02
    const val STATUS = 0x03
    const val CAN_FRAMES = 0x10
    const val CAN_FILTER = 0x11
    const val VEHICLE = 0x20
    const val CARD = 0x21
    const val TAP = 0x22
    const val TAP_CTL = 0x23
    const val SHUTDOWN_REQ = 0x30
    const val SHUTDOWN_ACK = 0x31
    const val TX_REQ = 0x40

    // bootloader (fw/lib/novaboot, docs/updates.md)
    const val BOOT_ENTER = 0x50
    const val BL_HELLO = 0x51
    const val BL_RESULT = 0x55
    const val BL_RUN = 0x58
    const val BL_TOKEN = 0x59
    const val CARD_BL = 0x5A        // to the supervisor: a message for the video card's bootloader
    const val CARD_BL_REPLY = 0x5B  // from it: the card bootloader's answer or HELLO
    const val NRF_STATUS = 0x24
    const val NRF_PAIR = 0x25
    const val NRF_PAIR_RESULT = 0x26
    const val NRF_COMMAND = 0x27
    /**
     * SMARC -> sup, every 100 ms while Nova wants the driver display: uptime ms u32, alive u8 (1 = the
     * driver-display UI drew a frame in the last [org.oceanlive.nova.link.Session.CLUSTER_STALE_MS]).
     * TODO(firmware): not in fw/lib/novalink yet. The supervisor should route the second video card's relay
     * to Nova only while alive = 1 arrives at least every 500 ms, and drop it back to the stock cluster
     * otherwise (docs/nova-app.md, "Driver display", fail-safe). Older firmware ignores the unknown type.
     */
    const val CLUSTER_HEARTBEAT = 0x28
    /**
     * The supervisor's firmware version (HELLO) from which it knows [CLUSTER_HEARTBEAT] and puts the car's own driver display
     * back without it. Null: none does yet, so Driftwood isn't the driver display on the road (cluster/RoadUse.kt).
     */
    val CLUSTER_SINCE: Int? = null
    const val TX_RESULT = 0x41
    const val TARGET_SUPERVISOR = 1
    const val TARGET_CARD = 2
    const val TARGET_NRF = 3

    const val PROTOCOL_VERSION = 1

    const val BUS_TAP_CAN = 4
    const val BUS_TAP_SERIAL = 5
    const val TAPC_RESCAN = 0x01
    const val TAPC_ALL = 0x02
}

private fun ByteArray.u8(i: Int) = this[i].toInt() and 0xFF
private fun ByteArray.u16(i: Int) = u8(i) or (u8(i + 1) shl 8)
private fun ByteArray.u32(i: Int): Long = (u16(i).toLong()) or (u16(i + 2).toLong() shl 16)

private class Out(size: Int) {
    val b = ByteArray(size)
    var i = 0
    fun u8(v: Int) = apply { b[i++] = v.toByte() }
    fun u16(v: Int) = apply { u8(v); u8(v shr 8) }
    fun u32(v: Long) = apply { u16(v.toInt()); u16((v shr 16).toInt()) }
}

/** The supervisor's power state (fw/lib/power). */
enum class PowerState { SLEEP, BOOT, RUN, SHUTDOWN, UNKNOWN }

/** Why the factory picture is on screen (fw/lib/safety, enum nova_why). */
enum class Why(val text: String) {
    NONE("Driftwood is on screen"),
    NOT_RUNNING("Driftwood is starting"),
    REVERSE("Reverse: the camera is on the factory screen"),
    REVERSE_HOLD("Just left reverse"),
    GEAR_STALE("No gear signal from the car"),
    NO_HEARTBEAT("The supervisor isn't hearing from this app"),
    NOT_REQUESTED("Factory screen chosen"),
    CARD_NOT_READY("The video card isn't ready"),
    DISPLAY_UNLOCKED("The display link isn't locked"),
    DIP_DISABLED("Takeover switched off on the video card (DIP 4)"),
    UNKNOWN("Unknown");

    companion object {
        fun of(v: Int) = entries.getOrElse(v) { UNKNOWN }
    }
}

enum class Gear(val letter: String) {
    UNKNOWN("–"), P("P"), R("R"), N("N"), D("D");

    companion object {
        fun of(v: Int) = entries.getOrElse(v) { UNKNOWN }
    }
}

data class Status(val power: PowerState, val novaOnScreen: Boolean, val why: Why, val v12mV: Int, val cardFlags: Int) {
    companion object {
        fun parse(p: ByteArray): Status? = if (p.size < 6) null else Status(
            PowerState.entries.getOrElse(p.u8(0)) { PowerState.UNKNOWN },
            p.u8(1) != 0, Why.of(p.u8(2)), p.u16(3), p.u8(5),
        )
    }
}

/** speed in 0.01 km/h. */
data class Vehicle(val gear: Gear, val speedCentiKmh: Int, val ignition: Boolean) {
    val speedKmh: Double get() = speedCentiKmh / 100.0

    companion object {
        /**
         * Whether the supervisor sends the car's speed. It doesn't yet: its firmware always writes 0
         * (fw/app/supervisor/src/main.c, report_state), as the frame isn't identified. The driver display therefore shows
         * no speed on a box rather than that 0 (cluster/ClusterModel.kt). Set to true with the firmware that sends it,
         * and then give it half a second at most without a new one, as any speed has (car/Signals.kt, longestMs): this message counts for one.
         */
        const val SPEED_SENT = false

        fun parse(p: ByteArray): Vehicle? =
            if (p.size < 4) null else Vehicle(Gear.of(p.u8(0)), p.u16(1), p.u8(3) != 0)
    }
}

data class Card(val flags: Int, val dip: Int, val iccPclkKhz: Long, val iccMode: Int) {
    val ready get() = flags and 0x01 != 0
    val iccLocked get() = flags and 0x02 != 0
    val displayLocked get() = flags and 0x04 != 0
    val relaysOn get() = flags and 0x08 != 0
    val takeoverOff get() = flags and 0x10 != 0
    /** Display wake line (cable #28): the card is putting 12 V on it (only while Nova has the screen). */
    val wakeDriven get() = flags and 0x20 != 0
    /** Cable #28 reads high at the card: Nova's 12 V or the ICC's. */
    val wakeHigh get() = flags and 0x40 != 0
    /** The card drives 12 V but the line stays low: shorted, or something pulls it down. */
    val wakeFault get() = flags and 0x80 != 0

    companion object {
        fun parse(p: ByteArray): Card? = if (p.size < 7) null else Card(p.u8(0), p.u8(1), p.u32(2), p.u8(6))
    }
}

/** Tap discovery result on cable #28 (struct nl_tap). */
data class Tap(
    val state: Int, val kind: Int, val line: Int, val flags: Int, val rate: Long, val mV: List<Int>,
    val confidence: Int, val lineKind: List<Int>, val dataRate: Long, val count: Long, val dutyPct: Int,
) {
    companion object {
        val STATES = listOf("off", "measuring voltages", "timing edges", "trying CAN bit rates", "live", "nothing found")
        val KINDS = listOf("–", "no activity (low)", "no activity (high)", "CAN", "LIN", "serial (UART)", "PWM",
            "fast bus (not decoded)", "activity, no pattern")
        val LINES = listOf("TAP_A", "TAP_B", "TAP_C", "CAN pair (B = CAN-H, C = CAN-L)")

        fun parse(p: ByteArray): Tap? = if (p.size < 27) null else Tap(
            p.u8(0), p.u8(1), p.u8(2), p.u8(3), p.u32(4), listOf(p.u16(8), p.u16(10), p.u16(12)), p.u8(14),
            listOf(p.u8(15), p.u8(16), p.u8(17)), p.u32(18), p.u32(22), p.u8(26),
        )
    }
}

/** SuperNova's nRF9151 (struct nl_nrf_status). */
data class NrfStatus(
    val firmwareVersion: Long, val lte: Int, val rsrpDbm: Int, val fix: Boolean, val lat: Double, val lon: Double,
    val time: Long, val lastCheckinAgeS: Long, val cmdCounter: Long, val phones: Int, val lastCmdAction: Int, val lastCmdResult: Int,
) {
    val lteText get() = listOf("off", "searching", "connected", "roaming", "refused").getOrElse(lte) { "?" }

    companion object {
        fun parse(p: ByteArray): NrfStatus? = if (p.size < 31) null else NrfStatus(
            p.u32(0), p.u8(4), p.u16(5).toShort().toInt(), p.u8(7) != 0, p.u32(8).toInt() / 1e7, p.u32(12).toInt() / 1e7,
            p.u32(16), p.u32(20), p.u32(24), p.u8(28), p.u8(29), p.u8(30),
        )
    }
}

/** What the supervisor's bootloader reports at every start (nb_hello). */
data class BootHello(
    val target: Int,
    val uid: String, val firmwareValid: Boolean, val certSerial: Long, val firmwareVersion: Long, val developerFirmware: Boolean,
    val devStarts: Long, val leaseUntil: Long, val certLease: Int, val startCheck: Int, val raw: ByteArray,
) {
    val hasCertificate get() = certSerial != 0L
    val version get() = "${firmwareVersion ushr 24}.${(firmwareVersion ushr 16) and 0xFF}.${firmwareVersion and 0xFFFF}"

    override fun equals(other: Any?) = other is BootHello && raw.contentEquals(other.raw)
    override fun hashCode() = raw.contentHashCode()

    companion object {
        fun parse(p: ByteArray): BootHello? = if (p.size < 35 || p.u8(0) != 1) null else BootHello(
            p.u8(1), p.copyOfRange(2, 14).joinToString("") { "%02x".format(it) }, p.u8(14) == 1, p.u32(15), p.u32(19),
            p.u8(23) == 1, p.u32(24), p.u32(28), p.u16(32), p.u8(34), p.copyOf(35),
        )
    }
}

class CanFrame(val bus: Int, val flags: Int, val id: Long, val tsMs: Long, val data: ByteArray) {
    val extended get() = flags and 0x01 != 0
    val fd get() = flags and 0x02 != 0
    val serial get() = flags and 0x08 != 0

    companion object {
        private val DLC = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 12, 16, 20, 24, 32, 48, 64)

        /** A CAN_FRAMES payload; null if it is malformed. */
        fun parseBatch(p: ByteArray): List<CanFrame>? {
            if (p.isEmpty()) return null
            val out = ArrayList<CanFrame>(p.u8(0))
            var off = 1
            repeat(p.u8(0)) {
                if (off + 11 > p.size) return null
                val n = DLC[p.u8(off + 10) and 0x0F]
                if (off + 11 + n > p.size) return null
                out += CanFrame(p.u8(off), p.u8(off + 1), p.u32(off + 2), p.u32(off + 6), p.copyOfRange(off + 11, off + 11 + n))
                off += 11 + n
            }
            return out
        }
    }
}

object Build {
    fun hello(fw: String): ByteArray {
        val s = fw.encodeToByteArray().take(64).toByteArray()
        return Out(2).u16(Msg.PROTOCOL_VERSION).b + s
    }

    /** app state: 0 starting, 1 running, 2 shutting down. */
    fun heartbeat(uptimeMs: Long, wantsNova: Boolean, appState: Int): ByteArray =
        Out(6).u32(uptimeMs and 0xFFFFFFFFL).u8(if (wantsNova) 1 else 0).u8(appState).b

    /** The driver display's heartbeat ([Msg.CLUSTER_HEARTBEAT]). */
    fun clusterHeartbeat(uptimeMs: Long, alive: Boolean): ByteArray =
        Out(5).u32(uptimeMs and 0xFFFFFFFFL).u8(if (alive) 1 else 0).b

    /** Which car CAN frames the supervisor forwards: (id, mask) pairs on one bus. Empty = none. */
    fun canFilter(bus: Int, filters: List<Pair<Long, Long>>): ByteArray {
        require(filters.size <= 60)
        val o = Out(2 + filters.size * 8).u8(bus).u8(filters.size)
        for ((id, mask) in filters) o.u32(id).u32(mask)
        return o.b
    }

    fun tapCtl(bits: Int): ByteArray = byteArrayOf(bits.toByte())
}
