package org.oceanlive.nova.icc

import android.os.Looper
import android.util.Log
import org.oceanlive.nova.link.Gear
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Driftwood's client for the owner's VHAL bridge: a small server on the head unit that listens on
 * 127.0.0.1:8899 and takes one text command per connection (adapted from the owner's Vhal.kt):
 *
 *   global property (no area; with one the bridge throws):  GETI/GETF <propId>          SETI/SETF <propId> <value>
 *   zoned property:                                          GETI/GETF <propId> <areaId>
 *   replies: "OK <value>", "OK" or "ERR <message>"   (seen on the car, 2026-12-16: "GETI 557842752" -> "OK 1")
 *
 * Only the owner's car has the bridge. Without it (connection refused, timeout) every call returns [Result.Err]
 * ([NOT_AVAILABLE]) and Driftwood behaves exactly as before: nothing is shown to the user and nothing is logged
 * (the probe's "not answering" is logged once per process).
 *
 * Rules, enforced here and unit-tested (VhalBridgeTest):
 * - Reads only for the properties in [VhalProps] (the owner's list of non-forbidden vendor properties). Nothing
 *   classified "forbidden" (driving, brakes, steering, ADAS, powertrain) is ever requested, with one narrow exception:
 *   ADAS: read-only exception for the Road view (VhalProps.ADAS_VIEW), never written, never used to drive anything.
 *   They are not in VhalProps.ALL/byName/byId (so not readable through [read], the Car data list or remote
 *   diagnostics); the Road view reads them only through [readAdasView] and [readAdasViewBatch] (GET lines only). Those are the driver-assist status signals the Road view (beta) draws: tracked objects, lane lines, cruise gap.
 * - Writes only through [write] and [writeProp], and only what [WriteRules] allows, only with the gear known to be P:
 *   the owner-approved camera view request (ICC_VIEWREQ 0/2/3 and the
 *   ICC_SVS_CAMVWCNCLREQ pulse 1 then 0), and the head unit's own non-forbidden commands ([WriteRules.writable]:
 *   climate, seats, lights, windows, audio, charge schedule…, minus [WriteRules.DENY]). Never another module's
 *   signals, never a forbidden property. Everything else is refused before anything is sent.
 * - "SH" (a newer bridge runs a shell command as the system user): only the two fixed lines of
 *   FiskerLauncher.Command, through [fiskerLauncher] (Park only, after a confirmation). No other SH line exists.
 * - Never on the main thread (refused), connect and read time out after [TIMEOUT_MS], at most ~20 requests a second.
 *
 * The regular screens read the car through icc/LiveData.kt (LiveCarData: a curated, read-only list polled every 2 s
 * while a screen watches; values not yet checked on the car show "unconfirmed"). Developer tools, "Car data (VHAL)"
 * (ui/VhalScreen.kt), is how the owner checks what each value means. Earlier notes on first candidates:
 * - FISKER_BUS1_ECC_AUTOSTS (climate Auto on/off, for the climate strip),
 * - FISKER_BUS1_BMS_BAT_SOC_USABLE (usable state of charge, for Home and the battery dashboard),
 * - door status: FISKER_BUS1_BCM_DRFRNTDOORSTS, FISKER_BUS1_BCM_PASFRNTDOORSTS, FISKER_BUS1_BCM_LEREDOORSTS,
 *   FISKER_BUS1_BCM_RIREDOORSTS, FISKER_BUS1_BCM_FRNTDRDOORLOCKSTS (Car screen),
 * - FISKER_POWER_MODE and FISKER_THERMAL_STATUS (car awake / ready state).
 */
object VhalBridge {
    private const val TAG = "VhalBridge"
    const val HOST = "127.0.0.1"
    const val PORT = 8899
    const val TIMEOUT_MS = 1500
    const val PROBE_TTL_MS = 30_000L
    /**
     * How long a "not answering" is believed: short, so the bridge (re)started (re-injected, the head unit just woke)
     * is found within ~2 s, not after [PROBE_TTL_MS] (the car's buttons took ~30 s to start working). Asking a bridge
     * that isn't there is a refused local connection: cheap.
     */
    const val PROBE_DOWN_TTL_MS = 2_000L
    /** At most ~20 requests a second, whoever asks. */
    const val MIN_GAP_MS = 50L
    const val NOT_AVAILABLE = "bridge not available"
    /** The bridge is there but this request got no answer in time (a write may still have reached the car). */
    const val NO_REPLY = "no reply from the car"
    /** How long [FiskerLauncher]'s command may take to answer, and how many reply lines are kept. */
    const val REPLY_TIMEOUT_MS = 20_000
    /** Once the first reply line is in: how long to wait for each next one before taking the reply as complete. */
    const val REPLY_IDLE_MS = 1500
    const val MAX_REPLY_LINES = 50

    sealed class Result {
        data class Ok(val value: String?) : Result()
        data class Err(val message: String) : Result()
        val isOk: Boolean get() = this is Ok
        /** The value for display: the reply's value, "OK" for a bare OK, "ERR …" for an error. */
        fun text(): String = when (this) { is Ok -> value ?: "OK"; is Err -> "ERR $message" }
    }

    /** Pure: one reply line from the bridge. */
    fun parse(line: String?): Result {
        val l = line?.trim() ?: return Result.Err("no response")
        return when {
            l == "OK" -> Result.Ok(null)
            l.startsWith("OK ") -> Result.Ok(l.substring(3).trim().ifEmpty { null })
            l == "ERR" -> Result.Err("error")
            l.startsWith("ERR ") || l.startsWith("ERR:") -> Result.Err(l.substring(4).trim().ifEmpty { "error" })
            l.isEmpty() -> Result.Err("no response")
            else -> Result.Err("unexpected reply: ${l.take(80)}")
        }
    }

    /**
     * Pure: whether an ERR means "this bridge doesn't know GETG/SETG" (then the typed command with area 0 is used).
     * Only command-level wording counts: a property-level error ("unsupported property", "not available") doesn't.
     */
    fun unsupportedCommand(message: String): Boolean {
        val m = message.trim().lowercase()
        if (m.startsWith("usage")) return true
        // the owner's bridge only takes GETI/GETF/GETB/SETI/SETF/SETB: an error that names the command is about it
        if (Regex("\\b(getg|setg)\\b").containsMatchIn(m)) return true
        return listOf("unknown command", "unknown cmd", "bad command", "invalid command", "unsupported command",
            "unrecognized command", "unrecognised command").any { it in m }
    }

    /** How old the head unit's gear may be for a write (it polls every 0.5 s). */
    const val GEAR_FRESH_MS = 3_000L

    /**
     * Pure: the gear a write goes by. Only the head unit's own reading ([headUnit], taken [ageMs] ago while its link
     * was up), never the Demo car's sample state (it says P whatever the car does): null (refused) while Demo is on,
     * without a reading, with a stale one, or while moving (P with a speed isn't trusted either).
     */
    fun writeGear(headUnit: org.oceanlive.nova.link.Vehicle?, ageMs: Long?, demo: Boolean): Gear? {
        if (demo || headUnit == null || ageMs == null || ageMs !in 0..GEAR_FRESH_MS) return null
        if (headUnit.speedCentiKmh != 0) return null
        return headUnit.gear
    }

    /**
     * Pure: the read command for [prop] (which must come from [VhalProps]); null when it can't be read with this
     * bridge (bytes and int arrays). The owner's bridge (seen on the car): a global property is read without an
     * area ("GETI <id>"; with an area it throws), a zoned one with its area ("GETI <id> <area>").
     */
    fun readCommand(prop: VhalProps.Prop, area: Int): String? {
        if (!readable(prop)) return null
        return command(prop, area)
    }

    /** Pure: the read command for an entry of [VhalProps.ADAS_VIEW] (the Road view's read-only path), else null. */
    fun adasViewCommand(prop: VhalProps.Prop): String? {
        if (!adasViewReadable(prop)) return null
        return command(prop, 0)
    }

    private fun command(prop: VhalProps.Prop, area: Int): String? {
        val verb = when (prop.t) { "I" -> "GETI"; "F" -> "GETF"; else -> return null }
        return if (prop.global) "$verb ${prop.id}" else "$verb ${prop.id} $area"
    }

    /** Pure: only the exact entries of [VhalProps] are readable (never a forbidden property, never a made-up id). */
    fun readable(prop: VhalProps.Prop): Boolean = VhalProps.byId[prop.id] == prop
    fun readable(id: Int): Boolean = VhalProps.byId.containsKey(id)
    /** Pure: the exact entries of [VhalProps.ADAS_VIEW] (the Road view only, via [readAdasView]). */
    fun adasViewReadable(prop: VhalProps.Prop): Boolean = VhalProps.adasViewById[prop.id] == prop

    // ---- the allowlist for writes ----

    /**
     * Three lists: [ALL] (the camera view request, Park only, [write]); the head unit's own commands ([writable], Park
     * only, [writeProp]); and the climate list, any gear: ClimateControl.Control (VhalBridge.writeClimate; airflow mode
     * ICC_DRVRBLOWMODREQ 1..5 added after the in-car test of 2026-12-18) and ClimateControl.Temp ([writeTemp], set
     * temperatures, confirmed in the car the same day), plus the amplifier's media volume ([VOLUME_SET] 0..40,
     * [writeVolume], confirmed the same day). docs/vhal-confirmed.md has the tests.
     */
    object WriteRules {
        data class Rule(val name: String, val id: Int, val values: Set<Int>)
        val VIEW_REQ = Rule("ICC_VIEWREQ", 0x21400794, setOf(0, 2, 3))              // 0 none, 2 left flank, 3 right flank
        val CAM_CANCEL = Rule("ICC_SVS_CAMVWCNCLREQ", 0x21401091, setOf(1, 0))       // the stock cancel pulse: 1, then 0
        val ALL = listOf(VIEW_REQ, CAM_CANCEL)

        fun ruleFor(name: String): Rule? {
            val n = name.trim().uppercase()
            return ALL.firstOrNull { n == it.name || n == "FISKER_BUS2_${it.name}" }
        }

        /**
         * Pure: null when the write is allowed, otherwise why not. [cancelPending]: a cancel 1 was sent and its 0
         * hasn't been yet (the 0 is only allowed then, so the pulse is always 1 then 0).
         */
        fun check(name: String, value: Int, gear: Gear?, cancelPending: Boolean): String? {
            val r = ruleFor(name) ?: return "not on the write allowlist"
            if (value !in r.values) return "value $value not allowed for ${r.name}"
            if (gear != Gear.P) return "only in Park (gear ${gear?.letter ?: "unknown"})"
            if (r == CAM_CANCEL && value == 0 && !cancelPending) return "cancel 0 only after a cancel 1"
            return null
        }

        // ---- the head unit's own commands (owner: "all of the ok commands") ----

        /** Only what the head unit itself sends on the bus: its settings and requests, never another module's signals. */
        private val ICC_PREFIXES = listOf("FISKER_BUS1_ICC_", "FISKER_BUS2_ICC_")

        /**
         * Words that keep a head-unit command off the write list even though it isn't on the forbidden list: raw and
         * reserved frames, power/wake/shutdown timing, telematics mode and remote-request replies, the pedestrian
         * warning sound, and anything about gear, torque, brakes, crash or driver assistance.
         */
        val DENY = listOf("RESERVED", "_0X", "VEHFLAMEOUT", "CALIFMOD", "REMREQ", "POWER", "PWR", "WAKE", "GEAR",
            "TORQ", "BRAKE", "BRK", "CRASH", "AIRBAG", "ADAS", "DRVMOD", "DRIVEMODE", "VSPCTRL",
            // the centre screen's rotator: its position calibration (CID_POS_LEARN) and speed are never written;
            // only the exact turn recipe of icc/ScreenRotation.kt (target 0.0 / 90.0, then command valid 1)
            "POS_LEARN", "ROT_SPEED")

        /** Pure: whether [p] (an exact [VhalProps] entry) is a head-unit command Driftwood may set. */
        fun writable(p: VhalProps.Prop): Boolean =
            VhalProps.byId[p.id] == p && ICC_PREFIXES.any { p.name.startsWith(it) } && (p.t == "I" || p.t == "F") &&
                DENY.none { it in p.name }

        val WRITABLE: List<VhalProps.Prop> by lazy { VhalProps.ALL.filter(::writable) }

        /**
         * Head-unit commands that take only exact values, on every write path (the generic VHAL screen and remote
         * included): the centre screen's rotator turns only to 0.0 (portrait) or 90.0 (landscape), confirmed by
         * command valid 1, exactly as tested in the car (docs/vhal-confirmed.md, icc/ScreenRotation.kt).
         */
        // ---- the amplifier's media volume (any gear, like the climate controls) ----

        /**
         * The car's media volume is the amplifier's: ICC_MAIVOLSET (557843777, INT), read back as AMP_MAIVOLSETSTS
         * (557842824). Confirmed in the owner's car 2026-12-18 with Fisker's launcher hidden: SETI 10 -> 11 -> 10, the
         * status followed within 1 s and stayed (docs/vhal-confirmed.md). Android's STREAM_MUSIC doesn't change what
         * is heard. The car doesn't report a range: Driftwood sends only [VOLUME_RANGE], on every write path.
         */
        const val VOLUME_SET = "FISKER_BUS1_ICC_MAIVOLSET"
        const val VOLUME_STATUS = "FISKER_BUS1_AMP_MAIVOLSETSTS"
        val VOLUME_RANGE = 0..40

        /** Pure: null when the amplifier volume may be set to [value] now (any gear), otherwise why not. */
        fun checkVolume(value: Int, demo: Boolean): String? = when {
            demo -> "not in Demo"
            value !in VOLUME_RANGE -> "volume $value out of range (${VOLUME_RANGE.first}..${VOLUME_RANGE.last})"
            !writable(VhalProps.byName.getValue(VOLUME_SET)) -> "not a head-unit command"
            else -> null
        }

        /** Pure: the set command for an allowed volume (a global INT: no area). */
        fun volumeCommand(value: Int): String = "SETI ${VhalProps.byName.getValue(VOLUME_SET).id} $value"

        // ---- the floating buttons' backlight (any gear: interior illumination; icc/ButtonLights.kt) ----

        /**
         * The floating buttons' backlight level: ICC_BACKGNDBRILVL (557843853, INT). Fisker's launcher used to send it;
         * with that launcher hidden the buttons stayed dark. Confirmed in the owner's car: SETI 255 lit them (the owner
         * wants 255 kept). The BCM's confirmation (BCM_BACKGNDBRILVL_CFM) read 0 whatever was sent: no readback.
         */
        const val BACKLIGHT_SET = "FISKER_BUS1_ICC_BACKGNDBRILVL"
        val BACKLIGHT_RANGE = 0..255

        /** Pure: null when the backlight level may be set to [value] now (any gear), otherwise why not. */
        fun checkBacklight(value: Int, demo: Boolean): String? = when {
            demo -> "not in Demo"
            value !in BACKLIGHT_RANGE -> "backlight $value out of range (${BACKLIGHT_RANGE.first}..${BACKLIGHT_RANGE.last})"
            !writable(VhalProps.byName.getValue(BACKLIGHT_SET)) -> "not a head-unit command"
            else -> null
        }

        /** Pure: the set command for an allowed backlight level (a global INT: no area). */
        fun backlightCommand(value: Int): String = "SETI ${VhalProps.byName.getValue(BACKLIGHT_SET).id} $value"

        // ---- the cabin's ambient lighting (any gear: interior illumination; icc/AmbientLight.kt) ----

        /**
         * Ambient lighting: ICC_SETATMLAMPBRI (557843819, INT) then ICC_ATMLAMPOPENCMD (557843822, INT) = 1 turns it on,
         * confirmed in the owner's car with Fisker's launcher hidden; the overhead console reports OHC_FCTCRTSTS
         * (557842827) 1 when on and OHC_CRTBRI (557842835) the applied brightness. The brightness field is 4 bits (0..15
         * read back exactly; 31 -> 15, 50 -> 2, 100 -> 4): only [AMBIENT_BRI_RANGE] is sent, and the open command only
         * [AMBIENT_OPEN_VALUES] (never 0: untested), on every write path.
         */
        const val AMBIENT_BRI_SET = "FISKER_BUS1_ICC_SETATMLAMPBRI"
        const val AMBIENT_OPEN_CMD = "FISKER_BUS1_ICC_ATMLAMPOPENCMD"
        const val AMBIENT_STATUS = "FISKER_BUS1_OHC_FCTCRTSTS"
        const val AMBIENT_BRI_STATUS = "FISKER_BUS1_OHC_CRTBRI"
        val AMBIENT_BRI_RANGE = 0..15
        val AMBIENT_OPEN_VALUES = setOf(1)

        /** Pure: null when ambient lighting may be switched on at [brightness] now (any gear), otherwise why not. */
        fun checkAmbient(brightness: Int, demo: Boolean): String? = when {
            demo -> "not in Demo"
            brightness !in AMBIENT_BRI_RANGE ->
                "ambient brightness $brightness out of range (${AMBIENT_BRI_RANGE.first}..${AMBIENT_BRI_RANGE.last})"
            !writable(VhalProps.byName.getValue(AMBIENT_BRI_SET)) || !writable(VhalProps.byName.getValue(AMBIENT_OPEN_CMD)) ->
                "not a head-unit command"
            else -> null
        }

        /** Pure: the two set commands for an allowed brightness, in order: the brightness first, then open = 1. */
        fun ambientCommands(brightness: Int): List<String> = listOf(
            "SETI ${VhalProps.byName.getValue(AMBIENT_BRI_SET).id} $brightness",
            "SETI ${VhalProps.byName.getValue(AMBIENT_OPEN_CMD).id} ${AMBIENT_OPEN_VALUES.single()}",
        )

        // ---- charging and the tire pressure reset (icc/ChargeTire.kt; candidates, not yet tested in the car) ----

        /**
         * AC charge current request (ICC_SetACChrgLmtCrt), a 2-bit code, not amps (another owner's CAN captures):
         * 1 = 8 A, 2 = 16 A, 3 = 32 A; 0 = no request, never sent. Only 1..3 pass, so an old amps value can't go out. Park only.
         */
        const val CHARGE_RATE_SET = "FISKER_BUS1_ICC_SETACCHRGLMTCRT"
        val CHARGE_RATE_RANGE = 1..3
        /** Charge limit request, % in 5 % steps 50..100 (encoding not confirmed on the car). Park only. */
        const val CHARGE_LIMIT_SET = "FISKER_BUS1_ICC_SETCHRGENDSOC"
        val CHARGE_LIMIT_VALUES: Set<String> = (50..100 step 5).map { it.toString() }.toSet()
        /** Indirect TPMS calibration request: a momentary 1, then 0 (ChargeTire.pulsePlan). Park only. */
        const val TPMS_RESET = "FISKER_BUS1_ICC_ITPMSRESETSIG"
        /**
         * The stock charging screen's Stop and Start buttons (icc/ChargeStartStop.kt): a momentary 1, then 0. Park only,
         * the release 0 in any gear.
         */
        const val CHARGE_STOP_BTN = "FISKER_BUS1_ICC_STOPCHRGBTN"
        const val CHARGE_START_BTN = "FISKER_BUS1_ICC_STARTCHRGBTN"
        /**
         * The head unit's "electric steering column adjust" switch (icc/SteeringAdjust.kt; candidate, not yet tested in
         * the car): 1 = adjust mode on (Park only), 0 = off (any gear: it can only end adjust mode).
         */
        const val STEER_ADJUST = "FISKER_BUS1_ICC_STEERWHLELECADJSWTSTS"
        /** Momentary requests whose release (0, the idle value) may go out in any gear: it can only end a press. */
        val PULSE_RELEASE = setOf(TPMS_RESET, CHARGE_STOP_BTN, CHARGE_START_BTN, STEER_ADJUST)

        /** Head-unit commands whose whole-number values are bounded tighter than 0..65535, on every write path. */
        val RANGES: Map<String, IntRange> = mapOf(VOLUME_SET to VOLUME_RANGE, CHARGE_RATE_SET to CHARGE_RATE_RANGE, BACKLIGHT_SET to BACKLIGHT_RANGE,
            AMBIENT_BRI_SET to AMBIENT_BRI_RANGE)

        val EXACT: Map<String, Set<String>> = mapOf(
            "FISKER_BUS1_ICC_CID_TARGET_POSITION" to setOf("0.0", "90.0"),
            "FISKER_BUS1_ICC_CID_COMMAND_VALID" to setOf("1"),
            CHARGE_LIMIT_SET to CHARGE_LIMIT_VALUES,
            TPMS_RESET to setOf("0", "1"),
            CHARGE_STOP_BTN to setOf("0", "1"),
            CHARGE_START_BTN to setOf("0", "1"),
            STEER_ADJUST to setOf("0", "1"),
            AMBIENT_OPEN_CMD to AMBIENT_OPEN_VALUES.map { it.toString() }.toSet(),
        )

        /**
         * Pure: [raw] as the value to send for [p] (an INT 0..65535, a FLOAT -100..1000, or one of [EXACT]'s values for
         * those properties), or null when it isn't one.
         */
        fun value(p: VhalProps.Prop, raw: String): String? {
            val t = raw.trim()
            val v = when (p.t) {
                "I" -> t.toIntOrNull()?.takeIf { it in 0..0xFFFF }?.toString()
                "F" -> t.toFloatOrNull()?.takeIf { it.isFinite() && it in -100f..1000f }?.toString()
                else -> null
            } ?: return null
            RANGES[p.name]?.let { r -> if (v.toIntOrNull()?.let { it in r } != true) return null }
            val exact = EXACT[p.name] ?: return v
            return v.takeIf { it in exact }
        }

        /**
         * The charge requests whose write-back (the value the car reported before a change) is allowed in any gear. The
         * charge rate isn't one: its status isn't read, so nothing is ever written back for it.
         */
        val RESTORABLE = setOf(CHARGE_LIMIT_SET)

        /**
         * Pure: null when setting [p] to [raw] is allowed now, otherwise why not. Outside Park only two writes are let
         * through, both of which can only end something Driftwood started in Park: 0 for [PULSE_RELEASE] (the idle
         * value, the release of a momentary request: the tire reset, the charging Stop / Start buttons, the end of steering adjust mode) and, for [RESTORABLE], exactly [restore] (the value the car reported before a
         * change that is being checked; null: none pending).
         */
        fun checkProp(p: VhalProps.Prop, raw: String, gear: Gear?, restore: String? = null): String? {
            if (!writable(p)) return "not a head-unit command Driftwood may set"
            val v = value(p, raw) ?: return EXACT[p.name]?.let { "only ${it.joinToString(" or ")} allowed for ${p.name}" }
                ?: RANGES[p.name]?.let { "needs a whole number from ${it.first} to ${it.last}" }
                ?: if (p.t == "F") "needs a number from -100 to 1000" else "needs a whole number from 0 to 65535"
            if (gear != Gear.P) {
                if (p.name in PULSE_RELEASE && v == "0") return null
                if (p.name in RESTORABLE && restore != null && v == restore) return null
                return "only in Park (gear ${gear?.letter ?: "unknown"})"
            }
            return null
        }

        /** Pure: the set command for an allowed head-unit command (all of them are global: no area). */
        fun propCommand(p: VhalProps.Prop, v: String): String = if (p.t == "F") "SETF ${p.id} $v" else "SETI ${p.id} $v"

        /** Pure: the set command for an allowed rule (both are global INT properties). */
        fun command(rule: Rule, value: Int): String = "SETI ${rule.id} $value"
    }

    // ---- availability ----

    /**
     * Answers whether the bridge is there, asking it at most once per [ttlMs] while it answers and once per [downTtlMs]
     * while it doesn't (so a bridge that comes back is found quickly).
     */
    class Probe(private val ttlMs: Long, private val now: () -> Long, private val downTtlMs: Long = ttlMs,
                private val check: () -> Boolean) {
        /** The last answer and when (null: not asked yet, or forgotten). Read without a lock: [cached] never waits. */
        private class Answer(val value: Boolean, val at: Long)
        @Volatile private var answer: Answer? = null
        /** Serializes the asking only (one probe at a time); the socket exchange never holds what [cached] needs. */
        private val asking = Any()

        fun available(): Boolean {
            fresh()?.let { return it }
            synchronized(asking) {
                fresh()?.let { return it }          // another thread just asked
                val t = now()
                val v = try { check() } catch (e: InterruptedException) {
                    // our thread is asked to stop, which says nothing about the bridge: nothing kept, the caller sees it
                    Thread.currentThread().interrupt()
                    return false
                } catch (e: Exception) { false }
                answer = Answer(v, t)
                return v
            }
        }
        private fun fresh(): Boolean? = answer?.takeIf { now() - it.at < (if (it.value) ttlMs else downTtlMs) }?.value
        /** The last answer without asking (null: not asked yet). Never blocks (safe on the main thread). */
        fun cached(): Boolean? = answer?.value
        /** A request just failed to connect: count the bridge as gone until the next probe. */
        fun down() { answer = Answer(false, now()) }
        /** Connected, but no reply came: [cached] keeps the last answer, and the next [available] asks the bridge itself. */
        fun doubt() { answer = answer?.let { Answer(it.value, now() - maxOf(ttlMs, downTtlMs)) } }
        /**
         * A request just got a reply: the bridge is there. A "down" (or no answer yet) turns "up" at once; an "up" keeps
         * its time (the bridge is still asked every [ttlMs]).
         */
        fun up() { if (answer?.value != true) answer = Answer(true, now()) }
        fun forget() { answer = null }
    }

    /** Spaces requests at least [gapMs] apart; returns how long the caller must wait first. */
    class Pacer(private val gapMs: Long, private val now: () -> Long) {
        private var next = Long.MIN_VALUE
        @Synchronized fun reserve(): Long {
            val t = now()
            val start = if (next == Long.MIN_VALUE || next <= t) t else next
            next = start + gapMs
            return start - t
        }
    }

    // ---- plumbing (replaceable in tests) ----

    /**
     * Sends one command line and returns the reply line (null: closed without one). Throws when unreachable.
     * [exchangeAll]: several command lines on ONE connection, one reply line each, in order (the bridge answers each
     * line it reads); the default sends them one by one (tests, a transport without batching).
     */
    fun interface Transport {
        fun exchange(line: String): String?
        fun exchangeAll(lines: List<String>): List<String?> = lines.map { exchange(it) }
        /**
         * One command whose reply may be several lines (the bridge's "OK exit=<n>" then the output), read until the
         * reply is complete ([readReply]). Only [fiskerLauncher] uses it. The default: the single reply line. Throws
         * [NoReplyException] when the line was sent but nothing came back in time.
         */
        fun exchangeReply(line: String): List<String> = listOfNotNull(exchange(line))
        /**
         * [batch]'s lines on ONE connection, the reply lines into [replies] (index i: line i; null: no reply). The
         * default goes through [exchangeAll]; the socket transport sends the prepared bytes and reads with a small
         * fixed buffer (the car's buttons call this ~5-12 times a second: no per-tick readers, decoders or strings
         * beyond the replies themselves).
         */
        fun exchangeInto(batch: Batch, replies: Array<String?>) {
            val r = exchangeAll(batch.lines)
            for (i in replies.indices) replies[i] = r.getOrNull(i)
        }
    }

    /** A checked batch of read commands, worked out once ([prepareBatch]) and reused every tick. */
    class Batch internal constructor(val lines: List<String>) {
        internal val bytes: ByteArray = buildString { for (l in lines) append(l).append('\n') }.toByteArray(Charsets.US_ASCII)
        val size: Int get() = lines.size
    }

    /** Connected and sent, then no reply line in time: a [NoReplyException] (a connect that times out stays as it is). */
    private inline fun <T> reading(read: () -> T): T =
        try { read() } catch (e: java.net.SocketTimeoutException) { throw NoReplyException() }

    private val socketTransport = object : Transport {
        override fun exchange(line: String): String? = Socket().use { s ->
            s.connect(InetSocketAddress(HOST, PORT), TIMEOUT_MS)
            s.soTimeout = TIMEOUT_MS
            s.tcpNoDelay = true
            val out = s.getOutputStream()
            out.write((line + "\n").toByteArray(Charsets.US_ASCII))
            out.flush()
            reading { BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8)).readLine() }
        }

        override fun exchangeAll(lines: List<String>): List<String?> = Socket().use { s ->
            s.connect(InetSocketAddress(HOST, PORT), TIMEOUT_MS)
            s.soTimeout = TIMEOUT_MS
            s.tcpNoDelay = true
            val out = s.getOutputStream()
            val sb = StringBuilder(lines.size * 16)
            for (l in lines) sb.append(l).append('\n')
            out.write(sb.toString().toByteArray(Charsets.US_ASCII))
            out.flush()
            val r = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8), 256)
            val replies = ArrayList<String?>(lines.size)
            for (i in lines.indices) {
                val l = reading { r.readLine() }
                replies.add(l)
                if (l == null) break                       // closed early: the rest count as "no response"
            }
            replies
        }

        override fun exchangeReply(line: String): List<String> = Socket().use { s ->
            s.connect(InetSocketAddress(HOST, PORT), TIMEOUT_MS)
            s.soTimeout = REPLY_TIMEOUT_MS                  // pm can take a few seconds before it answers
            s.tcpNoDelay = true
            val out = s.getOutputStream()
            out.write((line + "\n").toByteArray(Charsets.US_ASCII))
            out.flush()
            val r = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            readReply { timeoutMs -> s.soTimeout = timeoutMs; r.readLine() }
        }

        override fun exchangeInto(batch: Batch, replies: Array<String?>) = Socket().use { s ->
            replies.fill(null)
            s.connect(InetSocketAddress(HOST, PORT), TIMEOUT_MS)
            s.soTimeout = TIMEOUT_MS
            s.tcpNoDelay = true
            val out = s.getOutputStream()
            out.write(batch.bytes)
            out.flush()
            reading { readLinesInto(s.getInputStream(), replies) }
        }
    }

    /**
     * The command was sent but no reply line came in time ([TIMEOUT_MS]; the SH line: [REPLY_TIMEOUT_MS]): it may have
     * run (not a bridge failure).
     */
    class NoReplyException : java.io.IOException("sent, no reply in time")

    /**
     * Reads [fiskerLauncher]'s reply with [next] (one line, waiting at most the given ms; null: closed; throws
     * SocketTimeoutException). The first line may take up to [REPLY_TIMEOUT_MS] (pm can take seconds; none: a
     * [NoReplyException]); an "ERR ..." first line is the whole reply. After "OK exit=<n>" it stops at pm's last line
     * (FiskerLauncher.replyEnds), when the bridge closes, after [REPLY_IDLE_MS] without a line, or at
     * [MAX_REPLY_LINES]: the bridge keeps the connection open, so it never waits for the close. Internal for tests.
     */
    internal fun readReply(next: (timeoutMs: Int) -> String?): List<String> {
        val replies = ArrayList<String>()
        val first = try { next(REPLY_TIMEOUT_MS) } catch (e: java.net.SocketTimeoutException) { throw NoReplyException() }
            ?: return replies
        replies.add(first)
        if (!first.trim().startsWith("OK")) return replies
        while (replies.size < MAX_REPLY_LINES) {
            val l = try { next(REPLY_IDLE_MS) } catch (e: java.net.SocketTimeoutException) { break } ?: break
            replies.add(l)
            if (FiskerLauncher.replyEnds(l)) break
        }
        return replies
    }

    /**
     * Reads up to replies.size ASCII lines from [inp] into [replies] with one small buffer ("\r\n" or "\n"); stops at
     * the end of the stream or a line longer than the buffer (the rest stay null). Internal for tests.
     */
    internal fun readLinesInto(inp: java.io.InputStream, replies: Array<String?>) {
        val buf = ByteArray(512)
        var filled = 0
        var start = 0
        var got = 0
        while (got < replies.size) {
            var nl = -1
            for (k in start until filled) if (buf[k] == '\n'.code.toByte()) { nl = k; break }
            if (nl >= 0) {
                var end = nl
                if (end > start && buf[end - 1] == '\r'.code.toByte()) end--
                replies[got++] = String(buf, start, end - start, Charsets.US_ASCII)
                start = nl + 1
                continue
            }
            if (start > 0) { System.arraycopy(buf, start, buf, 0, filled - start); filled -= start; start = 0 }
            if (filled == buf.size) break
            val n = inp.read(buf, filled, buf.size - filled)
            if (n < 0) break
            filled += n
        }
    }

    @Volatile internal var transport: Transport = socketTransport
    @Volatile internal var now: () -> Long = { System.nanoTime() / 1_000_000 }
    @Volatile internal var sleep: (Long) -> Unit = { Thread.sleep(it) }
    @Volatile internal var onMainThread: () -> Boolean =
        { runCatching { Looper.getMainLooper()?.thread === Thread.currentThread() }.getOrDefault(false) }
    /** The gear for [write]: the head unit's real reading only (see [writeGear]), never Hub's (Demo writes P there). */
    @Volatile internal var gear: () -> Gear? = {
        runCatching {
            val (v, at) = org.oceanlive.nova.CarFeed.lastHeadUnitVehicle()
            writeGear(v, at?.let { android.os.SystemClock.elapsedRealtime() - it }, org.oceanlive.nova.Demo.on.value)
        }.getOrNull()
    }
    @Volatile internal var log: (String) -> Unit = { m -> runCatching { Log.i(TAG, m) } }

    private val probeCommand = "GETI ${VhalProps.byName["FISKER_POWER_MODE"]?.id ?: 557844999}"
    @Volatile private var probe = newProbe()
    @Volatile private var pacer = Pacer(MIN_GAP_MS) { now() }
    @Volatile private var cancelPending = false
    private val logged = java.util.Collections.synchronizedSet(HashSet<String>())
    private val writeLock = Any()
    /** One SH command at a time; separate from [writeLock] so a slow pm never holds up climate or the car's buttons. */
    private val shLock = Any()

    private fun newProbe() = Probe(PROBE_TTL_MS, { now() }, PROBE_DOWN_TTL_MS) {
        val wait = pacer.reserve()                  // the probe counts toward the ~20 a second too
        if (wait > 0) sleep(wait)
        val r = runCatching { transport.exchange(probeCommand) }.getOrNull()?.trim()
        r != null && (r.startsWith("OK") || r.startsWith("ERR"))
    }

    private fun logOnce(key: String, message: String) { if (logged.add(key)) log(message) }

    /** Whether the bridge answers (asks it at most every 30 s). Off the main thread only (false there). */
    fun available(): Boolean {
        if (onMainThread()) return probe.cached() ?: false
        val a = probe.available()
        if (!a) logOnce("absent", "no VHAL bridge on $HOST:$PORT; VHAL features stay off")
        return a
    }

    /** The last availability answer without asking (null: not asked yet). Safe on the main thread. */
    fun availableCached(): Boolean? = probe.cached()

    /** Asks again at the next [available] (the Developer tools' "Check again"). */
    fun recheck() = probe.forget()

    /**
     * A request failed with [e]: no connection (or a broken one) marks the bridge as gone until the next probe; only a
     * missing reply doesn't (a slow property, or the car's own service busy), it says so and has the bridge itself
     * asked before the next request.
     */
    private fun failed(e: Exception): Result.Err =
        if (e is NoReplyException) { probe.doubt(); Result.Err(NO_REPLY) } else { probe.down(); Result.Err(NOT_AVAILABLE) }

    /** One request, paced; see [failed] for one that doesn't go through. */
    private fun send(line: String): Result {
        val wait = pacer.reserve()
        if (wait > 0) sleep(wait)
        return try {
            parse(transport.exchange(line)).also { probe.up() }
        } catch (e: Exception) {
            failed(e)
        }
    }

    // ---- the API ----

    /** Reads the [VhalProps] property called [name]. Off the main thread. */
    fun read(name: String, area: Int = 0): Result {
        val prop = VhalProps.byName[name] ?: run {
            logOnce("read-unknown:$name", "read refused: $name isn't in VhalProps")
            return Result.Err("not a readable property")
        }
        return read(prop, area)
    }

    /** Reads [prop], which must be an entry of [VhalProps]. Off the main thread. */
    fun read(prop: VhalProps.Prop, area: Int = 0): Result {
        if (!readable(prop)) {
            logOnce("read-unknown:${prop.id}", "read refused: ${prop.name} (${prop.hex}) isn't in VhalProps")
            return Result.Err("not a readable property")
        }
        if (onMainThread()) {
            logOnce("main-read", "read refused on the main thread (${prop.name})")
            return Result.Err("not on the main thread")
        }
        if (!available()) return Result.Err(NOT_AVAILABLE)
        val cmd = readCommand(prop, area) ?: return Result.Err("type ${prop.t} can't be read through this bridge")
        return send(cmd)
    }

    /** The most reads one [readBatch] sends (the car's buttons: 13). */
    const val MAX_BATCH = 16

    /**
     * Pure: the read commands for a batch: null (the whole batch refused) when [props] is empty, longer than
     * [MAX_BATCH], or holds anything that isn't an exact global INT/FLOAT entry of [VhalProps].
     */
    fun batchCommands(props: List<VhalProps.Prop>): List<String>? {
        if (props.isEmpty() || props.size > MAX_BATCH) return null
        if (props.any { !readable(it) || !it.global }) return null
        return props.map { readCommand(it, 0) ?: return null }
    }

    /**
     * Reads several [VhalProps] entries on ONE connection (one paced request, one reply line each), for the car's
     * buttons (icc/CarButtons.kt), polled many times a second. Read-only, same rules as [read]: exact VhalProps
     * entries only (else the whole batch is refused and nothing is sent), never on the main thread, only while the
     * bridge answers. Returns one result per prop, in order; a failed connection marks the bridge gone and gives
     * [NOT_AVAILABLE] for every entry, a missing reply [NO_REPLY].
     */
    fun readBatch(props: List<VhalProps.Prop>): List<Result> {
        val cmds = batchCommands(props) ?: run {
            logOnce("batch-refused", "batch read refused: not all exact VhalProps entries (or too many)")
            return props.map { Result.Err("not a readable property") }
        }
        if (onMainThread()) {
            logOnce("main-read", "read refused on the main thread (batch)")
            return props.map { Result.Err("not on the main thread") }
        }
        if (!available()) return props.map { Result.Err(NOT_AVAILABLE) }
        val wait = pacer.reserve()                    // one connection: one request toward the ~20 a second
        if (wait > 0) sleep(wait)
        val replies = try {
            transport.exchangeAll(cmds).also { probe.up() }
        } catch (e: Exception) {
            val f = failed(e)
            return props.map { f }
        }
        return props.indices.map { parse(replies.getOrNull(it)) }
    }

    /** The [batchCommands] of [props], checked once and kept for [readBatchInto]; null when the batch is refused. */
    fun prepareBatch(props: List<VhalProps.Prop>): Batch? = batchCommands(props)?.let { Batch(it) }

    /** What [readBatchInto] returns when nothing was asked (refused, main thread, bridge not there or gone). */
    const val BATCH_NOT_READ = -1

    /**
     * Pure: an "OK <int>" reply (also "OK 2.0") as its whole number, else [Int.MIN_VALUE] (an error, no reply, a bare
     * OK, a fraction). No allocation.
     */
    fun okInt(line: String?): Int {
        val l = line ?: return Int.MIN_VALUE
        var i = 0
        val n = l.length
        while (i < n && l[i] == ' ') i++
        if (n - i < 4 || l[i] != 'O' || l[i + 1] != 'K' || l[i + 2] != ' ') return Int.MIN_VALUE
        i += 3
        while (i < n && l[i] == ' ') i++
        var neg = false
        if (i < n && (l[i] == '-' || l[i] == '+')) { neg = l[i] == '-'; i++ }
        var v = 0L
        var digits = 0
        while (i < n && l[i] in '0'..'9') { v = v * 10 + (l[i] - '0'); digits++; i++; if (v > 1_000_000) return Int.MIN_VALUE }
        if (digits == 0) return Int.MIN_VALUE
        if (i < n && l[i] == '.') { i++; while (i < n && l[i] == '0') i++ }
        while (i < n && (l[i] == ' ' || l[i] == '\r')) i++
        if (i != n) return Int.MIN_VALUE
        return (if (neg) -v else v).toInt()
    }

    /**
     * The allocation-light form of [readBatch] for the car's buttons: one paced request on ONE connection for a
     * [prepareBatch]ed batch, each reply as a whole number into [out] (index i: line i; [Int.MIN_VALUE] where it
     * wasn't a number), [replies] a caller-owned scratch array of [Batch.size]. Same rules as [readBatch]: read-only,
     * never on the main thread, only while the bridge answers. Returns how many replies were numbers, or
     * [BATCH_NOT_READ] (nothing sent, or the connection failed: the bridge then counts as gone).
     */
    fun readBatchInto(batch: Batch, replies: Array<String?>, out: IntArray): Int {
        if (replies.size < batch.size || out.size < batch.size) return BATCH_NOT_READ
        if (onMainThread()) {
            logOnce("main-read", "read refused on the main thread (batch)")
            return BATCH_NOT_READ
        }
        if (!available()) return BATCH_NOT_READ
        val wait = pacer.reserve()
        if (wait > 0) sleep(wait)
        try {
            transport.exchangeInto(batch, replies)
            probe.up()
        } catch (e: Exception) {
            failed(e)
            return BATCH_NOT_READ
        }
        var ok = 0
        for (i in 0 until batch.size) {
            val v = okInt(replies[i])
            out[i] = v
            if (v != Int.MIN_VALUE) ok++
        }
        return ok
    }

    /**
     * The Road view's read path (road/RoadPoller.kt, nothing else): reads [prop] only when it is an exact entry of
     * [VhalProps.ADAS_VIEW]. Read-only; same thread, availability and pacing rules as [read].
     */
    fun readAdasView(prop: VhalProps.Prop): Result {
        if (!adasViewReadable(prop)) {
            logOnce("read-adas-unknown:${prop.id}", "read refused: ${prop.name} (${prop.hex}) isn't in VhalProps.ADAS_VIEW")
            return Result.Err("not a readable property")
        }
        if (onMainThread()) {
            logOnce("main-read", "read refused on the main thread (${prop.name})")
            return Result.Err("not on the main thread")
        }
        if (!available()) return Result.Err(NOT_AVAILABLE)
        val cmd = adasViewCommand(prop) ?: return Result.Err("type ${prop.t} can't be read through this bridge")
        return send(cmd)
    }

    /**
     * The most GET lines one [readAdasViewBatch] sends on one connection. The owner's drive recorder
     * (scratchpad drvrec.sh) read 35 values per connection every 0.2 s on the car without trouble.
     */
    const val ADAS_MAX_BATCH = 32

    /**
     * Pure: the GET lines for a Road view batch: null (the whole batch refused, nothing sent) when [props] is empty,
     * longer than [ADAS_MAX_BATCH], or holds anything that isn't an exact global INT/FLOAT entry of
     * [VhalProps.ADAS_VIEW]. Only GETI/GETF are ever built here.
     */
    fun adasViewBatchCommands(props: List<VhalProps.Prop>): List<String>? {
        if (props.isEmpty() || props.size > ADAS_MAX_BATCH) return null
        if (props.any { !adasViewReadable(it) || !it.global }) return null
        return props.map { adasViewCommand(it) ?: return null }
    }

    /**
     * The Road view's batched read path (road/RoadPoller.kt, nothing else): reads several [VhalProps.ADAS_VIEW] entries
     * on ONE connection (one paced request), so every field of an object slot comes from the same moment. Read-only,
     * the same rules as [readAdasView]: exact ADAS_VIEW entries only (else the whole batch is refused and nothing is
     * sent), never on the main thread, only while the bridge answers. One result per prop, in order.
     */
    fun readAdasViewBatch(props: List<VhalProps.Prop>): List<Result> {
        val cmds = adasViewBatchCommands(props) ?: run {
            logOnce("adas-batch-refused", "Road view batch refused: not all exact VhalProps.ADAS_VIEW entries (or too many)")
            return props.map { Result.Err("not a readable property") }
        }
        if (onMainThread()) {
            logOnce("main-read", "read refused on the main thread (Road view batch)")
            return props.map { Result.Err("not on the main thread") }
        }
        if (!available()) return props.map { Result.Err(NOT_AVAILABLE) }
        val wait = pacer.reserve()                    // one connection: one request toward the ~20 a second
        if (wait > 0) sleep(wait)
        val replies = try {
            transport.exchangeAll(cmds).also { probe.up() }
        } catch (e: Exception) {
            val f = failed(e)
            return props.map { f }
        }
        return props.indices.map { parse(replies.getOrNull(it)) }
    }

    /**
     * The only way Driftwood writes to the car. Refuses (without sending anything) whatever [WriteRules] doesn't
     * allow: another property, another value, a gear other than P (unknown included), a cancel 0 without its 1.
     * A refusal is logged once per reason; each write that is sent is logged.
     */
    fun write(name: String, value: Int): Result = synchronized(writeLock) {
        val g = gear()
        val why = WriteRules.check(name, value, g, cancelPending)
        if (why != null) {
            logOnce("write:$name:$why", "write refused: $name=$value: $why")
            return Result.Err("refused: $why")
        }
        val rule = WriteRules.ruleFor(name)!!
        if (onMainThread()) {
            logOnce("main-write", "write refused on the main thread (${rule.name})")
            return Result.Err("not on the main thread")
        }
        if (!available()) return Result.Err(NOT_AVAILABLE)
        if (rule == WriteRules.CAM_CANCEL) cancelPending = value == 1
        val r = send(WriteRules.command(rule, value))
        log("write ${rule.name}=$value gear=${g?.letter} -> ${r.text()}")
        r
    }

    /**
     * Sets one head-unit command ([WriteRules.writable]) to [raw], after the owner confirmed it in Car data (VHAL).
     * Park only (the head unit's own gear, at speed 0, never Demo); refused without sending anything otherwise.
     * Each write that is sent is logged with its answer.
     */
    fun writeProp(p: VhalProps.Prop, raw: String): Result = synchronized(writeLock) {
        val g = gear()
        val why = WriteRules.checkProp(p, raw, g, pendingRestore[p.name])
            ?: if (g != Gear.P && demo() && !steerAdjustOff(p, raw)) "not in Demo" else null   // the any-gear releases/write-backs: never in Demo (except steering adjust's 0, which only ends the mode)
        if (why != null) {
            logOnce("writep:${p.name}:$why", "write refused: ${p.name}=$raw: $why")
            return Result.Err("refused: $why")
        }
        if (onMainThread()) {
            logOnce("main-write", "write refused on the main thread (${p.name})")
            return Result.Err("not on the main thread")
        }
        if (!available()) return Result.Err(NOT_AVAILABLE)
        // asking the bridge may have taken seconds: the same check once more, with the gear as it is now
        leftParkMeanwhile(p, raw)?.let { why2 ->
            logOnce("writep:${p.name}:$why2", "write refused: ${p.name}=$raw: $why2")
            return Result.Err("refused: $why2")
        }
        val v = WriteRules.value(p, raw)!!
        val r = send(WriteRules.propCommand(p, v))
        log("write ${p.name}=$v gear=${g?.letter} -> ${r.text()}")
        r
    }

    /** [writeProp]'s check with the gear read now (null: may be sent). */
    private fun leftParkMeanwhile(p: VhalProps.Prop, raw: String): String? {
        val g = gear()
        return WriteRules.checkProp(p, raw, g, pendingRestore[p.name])
            ?: if (g != Gear.P && demo() && !steerAdjustOff(p, raw)) "not in Demo" else null
    }

    /** Steering adjust's 0: it only ends adjust mode, so it may go out in Demo too (Demo turned on mid-session). */
    private fun steerAdjustOff(p: VhalProps.Prop, raw: String): Boolean =
        p.name == WriteRules.STEER_ADJUST && WriteRules.value(p, raw) == "0"

    /** The write-back each [WriteRules.RESTORABLE] request may get in any gear while its change is checked ([armRestore]). */
    private val pendingRestore = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * Before a charge change (Park only, ChargeTireEngine.step): lets [writeProp] write [raw], the value the car reported,
     * back to [name] even if the gear leaves Park while the change is checked. null clears it (done after the check).
     * Only [WriteRules.RESTORABLE] properties and values [WriteRules.value] accepts are kept.
     */
    fun armRestore(name: String, raw: String?) {
        if (name !in WriteRules.RESTORABLE) return
        val p = VhalProps.byName[name] ?: return
        val v = raw?.let { WriteRules.value(p, it) }
        if (v == null) pendingRestore.remove(name) else pendingRestore[name] = v
    }

    /** Whether Demo is on (climate writes are refused then: there's no real car). */
    @Volatile internal var demo: () -> Boolean = { runCatching { org.oceanlive.nova.Demo.on.value }.getOrDefault(false) }

    /**
     * One climate press (icc/ClimateControl.kt): the climate-request marker, then the control, exactly as Fisker's own
     * climate service sends them. Any gear (ordinary climate controls), never in Demo, never on the main thread; only
     * ClimateControl's properties and values. Stops at the first error; each press is logged.
     */
    fun writeClimate(c: ClimateControl.Control, value: Int): Result = synchronized(writeLock) {
        val why = ClimateControl.check(c, value, demo())
        if (why != null) {
            logOnce("climate:${c.name}:$why", "climate refused: ${c.label}=$value: $why")
            return Result.Err("refused: $why")
        }
        if (onMainThread()) {
            logOnce("main-write", "write refused on the main thread (${c.label})")
            return Result.Err("not on the main thread")
        }
        if (!available()) return Result.Err(NOT_AVAILABLE)
        var r: Result = Result.Ok(null)
        for (cmd in ClimateControl.commands(c, value)) {
            r = send(cmd)
            if (r is Result.Err) break
        }
        log("climate ${c.label}=$value -> ${r.text()}")
        if (r is Result.Ok) climateSent?.let { l -> runCatching { l(c, value) } }
        r
    }

    /**
     * Told after every climate press that went through ([writeClimate]: the control and the value), on the sending
     * thread, inside the write lock (so it must be quick). Automatic heated seats (icc/AutoSeatHeatRunner.kt) use it
     * to notice the owner's own seat and wheel heat presses, whichever screen or button sent them.
     */
    @Volatile var climateSent: ((ClimateControl.Control, Int) -> Unit)? = null

    /**
     * One set temperature (icc/ClimateControl.kt, Temp): a single SETF of the head unit's own request, exactly as
     * confirmed in the owner's car (docs/vhal-confirmed.md). Any gear, like the other climate controls; never in Demo,
     * never on the main thread, only 18..32 on the half degree (ClimateControl.checkTemp: the car's LO / HI ends are
     * read, never sent). Each one is logged.
     */
    fun writeTemp(t: ClimateControl.Temp, celsius: Double): Result = synchronized(writeLock) {
        val why = ClimateControl.checkTemp(t, celsius, demo())
        if (why != null) {
            logOnce("temp:${t.name}:$why", "climate refused: ${t.label} temperature=$celsius: $why")
            return Result.Err("refused: $why")
        }
        if (onMainThread()) {
            logOnce("main-write", "write refused on the main thread (${t.label} temperature)")
            return Result.Err("not on the main thread")
        }
        if (!available()) return Result.Err(NOT_AVAILABLE)
        val p = VhalProps.byName.getValue(t.prop)
        val r = send(WriteRules.propCommand(p, ClimateControl.tempText(celsius)))
        log("climate ${t.label} temperature=${ClimateControl.tempText(celsius)} -> ${r.text()}")
        r
    }

    /**
     * Sets the car's media volume (the amplifier's, [WriteRules.VOLUME_SET]) to [value]: a single SETI, exactly as
     * confirmed in the owner's car. Any gear, like the climate controls; never in Demo, never on the main thread, only
     * [WriteRules.VOLUME_RANGE] ([WriteRules.checkVolume]). Each one is logged.
     */
    fun writeVolume(value: Int): Result = synchronized(writeLock) {
        val why = WriteRules.checkVolume(value, demo())
        if (why != null) {
            logOnce("volume:$why", "volume refused: $value: $why")
            return Result.Err("refused: $why")
        }
        if (onMainThread()) {
            logOnce("main-write", "write refused on the main thread (volume)")
            return Result.Err("not on the main thread")
        }
        if (!available()) return Result.Err(NOT_AVAILABLE)
        val r = send(WriteRules.volumeCommand(value))
        log("volume=$value -> ${r.text()}")
        r
    }

    /**
     * Sets the floating buttons' backlight ([WriteRules.BACKLIGHT_SET]) to [value]: a single SETI, as confirmed in the
     * owner's car. Any gear (interior illumination); never in Demo, never on the main thread, only
     * [WriteRules.BACKLIGHT_RANGE] ([WriteRules.checkBacklight]). Each one is logged. Sent by icc/ButtonLightsRunner.kt.
     */
    fun writeBacklight(value: Int): Result = synchronized(writeLock) {
        val why = WriteRules.checkBacklight(value, demo())
        if (why != null) {
            logOnce("backlight:$why", "backlight refused: $value: $why")
            return Result.Err("refused: $why")
        }
        if (onMainThread()) {
            logOnce("main-write", "write refused on the main thread (backlight)")
            return Result.Err("not on the main thread")
        }
        if (!available()) return Result.Err(NOT_AVAILABLE)
        val r = send(WriteRules.backlightCommand(value))
        log("backlight=$value -> ${r.text()}")
        r
    }

    /**
     * Switches the cabin's ambient lighting on at [brightness]: SETI [WriteRules.AMBIENT_BRI_SET] then SETI
     * [WriteRules.AMBIENT_OPEN_CMD] 1, as confirmed in the owner's car (the open command only if the brightness went
     * through). Any gear (interior illumination); never in Demo, never on the main thread, only
     * [WriteRules.AMBIENT_BRI_RANGE] ([WriteRules.checkAmbient]). Each one is logged. Sent by icc/AmbientLightRunner.kt.
     */
    fun writeAmbient(brightness: Int): Result = synchronized(writeLock) {
        val why = WriteRules.checkAmbient(brightness, demo())
        if (why != null) {
            logOnce("ambient:$why", "ambient refused: $brightness: $why")
            return Result.Err("refused: $why")
        }
        if (onMainThread()) {
            logOnce("main-write", "write refused on the main thread (ambient)")
            return Result.Err("not on the main thread")
        }
        if (!available()) return Result.Err(NOT_AVAILABLE)
        var r: Result = Result.Ok(null)
        for (cmd in WriteRules.ambientCommands(brightness)) {
            r = send(cmd)
            if (r is Result.Err) break
        }
        log("ambient brightness=$brightness open=1 -> ${r.text()}")
        r
    }

    /**
     * Sends one of [FiskerLauncher.Command]'s two fixed lines (Settings, Fisker's launcher), after the owner confirmed
     * it. Takes only that enum: there is no way to send any other "SH" line. Park only (the head unit's own gear, at
     * speed 0, never Demo; unknown is not Park), never on the main thread; refused without sending anything otherwise.
     * Each one sent is logged with the first line of its answer. Holds its own lock (one at a time), not the write
     * lock: the other writes go on while pm runs. Sent but unanswered is [FiskerLauncher.Outcome.NoAnswer], not a
     * bridge failure (the bridge stays marked up).
     */
    fun fiskerLauncher(c: FiskerLauncher.Command): FiskerLauncher.Outcome = synchronized(shLock) {
        if (onMainThread()) {
            logOnce("main-sh", "fisker launcher refused on the main thread")
            return FiskerLauncher.Outcome.Refused("Not on the main thread")
        }
        val g = gear()
        if (g != Gear.P) {
            logOnce("sh-gear:${g?.letter}", "fisker launcher refused: gear ${g?.letter ?: "unknown"}")
            return FiskerLauncher.Outcome.Refused("Only in Park")
        }
        if (!available()) return FiskerLauncher.Outcome.BridgeDown
        val wait = pacer.reserve()
        if (wait > 0) sleep(wait)
        // asking the bridge may have taken seconds: still in Park?
        val still = gear()
        if (still != Gear.P) {
            logOnce("sh-gear:${still?.letter}", "fisker launcher refused: gear ${still?.letter ?: "unknown"}")
            return FiskerLauncher.Outcome.Refused("Only in Park")
        }
        val reply = try {
            transport.exchangeReply(c.line)
        } catch (e: NoReplyException) {
            log("fisker launcher ${c.name} -> no answer in time")
            return FiskerLauncher.Outcome.NoAnswer
        } catch (e: Exception) {
            probe.down()
            null
        }
        log("fisker launcher ${c.name} -> ${reply?.firstOrNull() ?: "no connection"}")
        FiskerLauncher.outcome(c, reply)
    }

    /** Back to a fresh state, with the real socket and clock (tests). */
    internal fun resetForTest() {
        transport = socketTransport
        now = { System.nanoTime() / 1_000_000 }
        sleep = { Thread.sleep(it) }
        onMainThread = { false }
        gear = { null }
        demo = { false }
        log = { }
        probe = newProbe(); pacer = Pacer(MIN_GAP_MS) { now() }
        cancelPending = false; logged.clear()
    }
}

/** Pure helpers for the Developer tools list (ui/VhalScreen.kt). */
object VhalCatalog {
    val categories: List<String> = VhalProps.ALL.map { it.category }.distinct().sorted()

    /** [VhalProps] entries in [category] (null: all) whose name or hex id contains [query], sorted by name. */
    fun filter(query: String, category: String?): List<VhalProps.Prop> {
        val q = query.trim().uppercase()
        return VhalProps.ALL.filter { p ->
            (category == null || p.category == category) &&
                (q.isEmpty() || p.name.contains(q) || p.hex.uppercase().contains(q) || p.id.toString() == q)
        }.sortedBy { it.name }
    }

    /** Pure: the car refused the read itself (the bridge wraps it): usually a command property, which is write-only. */
    fun refused(value: String?): Boolean = value != null && value.startsWith("ERR") && "InvocationTargetException" in value

    /** Pure: a value as the list shows it (a refused read says why, in words). */
    fun shown(value: String): String = if (refused(value)) "can't be read (a command: use Set)" else value

    /** A row's value while its read is in flight (not copied). */
    const val PENDING = "…"

    /** The props of [props] that have a value read (a read still in flight doesn't count). */
    fun withValues(props: List<VhalProps.Prop>, values: Map<String, String>): List<VhalProps.Prop> =
        props.filter { values[it.name].let { v -> v != null && v != PENDING } }

    /**
     * The text "Copy" puts on the clipboard: [header] with the count, then one line per property of [props] that has
     * a value read so far.
     */
    fun snapshot(props: List<VhalProps.Prop>, values: Map<String, String>, header: String): String = buildString {
        val rows = withValues(props, values)
        append(header).append(" (").append(rows.size).append(" read)").append('\n')
        for (p in rows) {
            // the copy is for sharing: what identifies the car, its keys or phones stays out
            val v = if (VhalPrivate.hidden(p.name)) VhalPrivate.HIDDEN else values.getValue(p.name)
            append(p.name).append(' ').append(p.hex).append(' ').append(p.t).append(' ').append(p.category)
                .append(" = ").append(v).append('\n')
        }
    }
}
