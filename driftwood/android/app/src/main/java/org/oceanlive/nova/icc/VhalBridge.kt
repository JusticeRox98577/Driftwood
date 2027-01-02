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
 * - Reads only for the properties in [VhalProps] (the owner's list of vendor properties), with one narrow exception:
 *   ADAS: read-only exception for the Road view (VhalProps.ADAS_VIEW), never written, never used to drive anything.
 *   They are not in VhalProps.ALL/byName/byId (so not readable through [read], the Car data list or remote
 *   diagnostics); the Road view reads them only through [readAdasView] and [readAdasViewBatch] (GET lines only). Those are the driver-assist status signals the Road view (beta) draws: tracked objects, lane lines, cruise gap.
 * - The reviewed read-only tier (VhalProps.READ_ONLY: vehicle state, gear, speed, faults, odometer, ADAS status…) is
 *   read through the same paths as everything else and is never written: [WriteRules.writable] refuses every id in
 *   VhalProps.READ_ONLY_IDS. Stay-off and unknown properties are not in [VhalProps] at all.
 * - Writes only through [writeProp] (and the climate/volume/light helpers), and only what [WriteRules] allows, with
 *   the gear known to be P: the head unit's own non-forbidden commands ([WriteRules.writable]: climate, seats,
 *   lights, windows, audio, charge schedule…, minus [WriteRules.DENY]). The 12 reviewed gated-write properties (the
 *   camera view request and cancel pulse, workshop mode, speed unit, chimes, camera overlay and touch) go out only
 *   through icc/GatedWrites.kt ([sendGated], its single writer). Never another module's signals, never a forbidden
 *   property, never [WriteRules.NEVER_WRITE]. Everything else is refused before anything is sent. While the car
 *   reports a software update being flashed (TBOX_FLSFLG) every write is refused ([flashing]).
 * - "SH" (a newer bridge runs a shell command as the system user): only the two fixed lines of
 *   FiskerLauncher.Command, through [fiskerLauncher] (after a confirmation). No other SH line exists.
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
    /**
     * How many of Driftwood's connections may be at the bridge at once. It answers one after the other and lets only a few
     * wait: one too many isn't turned away, it is tried again by the system a whole second later. The rest wait here, so there
     * is always room for what somebody presses ([urgent]).
     */
    const val PLACES = 3
    /** A bridge that answered this short a time ago is there, whatever the last request said ([lately]). */
    const val LATELY_MS = 15_000L
    const val NOT_AVAILABLE = "bridge not available"
    /** The bridge closed the connection without a reply line. */
    const val NO_RESPONSE = "no response"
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

    const val OLD_BRIDGE = "the car data bridge couldn't read that number"

    /** Pure: one reply line from the bridge. */
    fun parse(line: String?): Result {
        val l = line?.trim() ?: return Result.Err(NO_RESPONSE)
        return when {
            l == "OK" -> Result.Ok(null)
            l.startsWith("OK ") -> Result.Ok(l.substring(3).trim().ifEmpty { null })
            l == "ERR" -> Result.Err("error")
            // the first bridge, which can't read all that Driftwood sends, or a number written the wrong way (ClimateControl.tempText)
            l.startsWith("ERR") && "NumberFormatException" in l -> Result.Err(OLD_BRIDGE)
            l.startsWith("ERR ") || l.startsWith("ERR:") -> Result.Err(l.substring(4).trim().ifEmpty { "error" })
            l.isEmpty() -> Result.Err(NO_RESPONSE)
            else -> Result.Err("unexpected reply: ${l.take(80)}")
        }
    }

    /**
     * Pure: whether a write's error [message] means that no (clear) answer came: the bridge may have carried it out all
     * the same. Not so for a refusal of Driftwood's own or the bridge's ERR.
     */
    fun unanswered(message: String): Boolean =
        message == NOT_AVAILABLE || message == NO_RESPONSE || message == NO_REPLY || message.startsWith("unexpected reply")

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
     * Two lists: the head unit's own commands ([writable], Park only, [writeProp]); and the climate lists, any gear:
     * ClimateControl.Control (VhalBridge.writeClimate; airflow mode ICC_DRVRBLOWMODREQ 1..5 added after the in-car
     * test of 2026-12-18) and ClimateControl.Temp ([writeTemp], set temperatures, confirmed in the car the same day),
     * ClimateControl.StockControl and VentControl ([writeStock], [writeVent]),
     * plus the amplifier's media volume ([VOLUME_SET] 0..40, [writeVolume], confirmed the same day) and its mute
     * ([MUTE_SET] 0 or 1, [writeMute]: on the owner's own car alone, [ownerBuild]), and the two outer tones of its
     * equalizer ([writeTone]). One more, Park only, on a list of its own: the centre screen's sleep time ([SLEEP_SET],
     * [writeSleep]).
     * docs/vhal-confirmed.md has the tests. The gated-write tier (the camera view request among them) is not here:
     * icc/GatedWrites.kt is its only writer.
     */
    object WriteRules {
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

        /**
         * Ids never written on any path, whatever list they are on: the centre screen rotator's position calibration
         * and speed (FISKER_BUS1_ICC_CID_POS_LEARN, FISKER_BUS1_ICC_CID_ROT_SPEED).
         */
        val NEVER_WRITE: Set<Int> = setOf(557843920, 557843923)

        /**
         * Non-forbidden head-unit commands that are written only together with a gated property, by icc/GatedWrites.kt:
         * FISKER_BUS1_ICC_DISPUNIT goes out with FISKER_BUS1_ICC_DISPVEHSPDUNIT, always to the same value (as Fisker
         * does), never on its own.
         */
        val GATED_COMPANIONS: Set<String> = setOf("FISKER_BUS1_ICC_DISPUNIT")

        /**
         * Pure: whether [p] (an exact [VhalProps] entry) is a head-unit command Driftwood may set. Never a reviewed
         * read-only or gated property (VhalProps.READ_ONLY_IDS, VhalProps.GATED_IDS), never [NEVER_WRITE], never a
         * [GATED_COMPANIONS] entry.
         */
        fun writable(p: VhalProps.Prop): Boolean =
            VhalProps.byId[p.id] == p && ICC_PREFIXES.any { p.name.startsWith(it) } && (p.t == "I" || p.t == "F") &&
                DENY.none { it in p.name } && p.id !in VhalProps.READ_ONLY_IDS && p.id !in VhalProps.GATED_IDS &&
                p.id !in VhalProps.DRIVER_WARNING_IDS && p.id !in NEVER_WRITE && p.name !in GATED_COMPANIONS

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
        const val CALL_SET = "FISKER_BUS1_ICC_HFTVOLSET"
        const val CALL_STATUS = "FISKER_BUS1_AMP_HFTVOLSETSTS"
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

        // ---- warning-only driver aids (icc/DriverWarnings.kt) ----

        /**
         * The driver-warning tier ([VhalProps.DRIVER_WARNING]): the ISA chime and the other alert-only ADAS settings
         * the stock launcher's menu lets the driver switch off. Writable to 0 or 1 only, Park only, through
         * [VhalBridge.writeWarning] alone — never braking or steering (AEB/RAEB, FACM/BACM, LKA/ELKA, ACC, APA are on
         * the stay-off/read-only lists and stay refused). 0 is off, 1 the warning that is only shown.
         */
        val WARNING_IDS: Set<Int> get() = VhalProps.DRIVER_WARNING_IDS
        val WARNING_VALUES = setOf(0, 1)

        /** Pure: null when driver-warning setting [id] may be set to [value] now (Park only, not Demo), else why not. */
        fun checkWarning(id: Int, value: Int, gear: Gear?, demo: Boolean): String? = when {
            demo -> "not in Demo"
            id !in WARNING_IDS -> "not a driver-warning setting"
            value !in WARNING_VALUES -> "value $value not allowed (0 or 1)"
            gear != Gear.P -> "only in Park (gear ${gear?.letter ?: "unknown"})"
            else -> null
        }

        // ---- the regenerative braking level (icc/RegenLevel.kt) ----

        /**
         * Pure: null when the regenerative braking level may be set to [value] now, else why not. Fisker's launcher sends the
         * same property. Park only: it changes how the car slows down when the pedal is let go. Written through
         * [VhalBridge.writeRegen] alone; for every other path it stays read-only (VhalProps.READ_ONLY_IDS).
         */
        fun checkRegen(value: Int, gear: Gear?, demo: Boolean): String? = when {
            demo -> "not in Demo"
            value !in RegenLevel.LEVELS -> "value $value not allowed (${RegenLevel.LEVELS.first}..${RegenLevel.LEVELS.last})"
            gear != Gear.P -> "only in Park (gear ${gear?.letter ?: "unknown"})"
            else -> null
        }

        /** Pure: the set command for a regenerative braking level (a global INT: no area). */
        fun regenCommand(value: Int): String = "SETI ${VhalProps.byName.getValue(RegenLevel.SET).id} $value"

        /** Pure: the set command for a driver-warning setting (a global INT: no area). */
        fun warningCommand(id: Int, value: Int): String = "SETI $id $value"

        /**
         * Pure: null when the amplifier may be muted ([on]) or unmuted now (any gear, like the volume), otherwise why not. The
         * sound may always come back. Until [MUTE_CONFIRMED] it is muted only on the [owner]'s car.
         */
        fun checkMute(on: Boolean, demo: Boolean, owner: Boolean): String? = when {
            demo -> "not in Demo"
            on && !mayMute(owner) -> "it may silence the car's chimes: only on the owner's car until that was heard"
            !writable(VhalProps.byName.getValue(MUTE_SET)) -> "not a head-unit command"
            else -> null
        }

        /** Pure: the amplifier's mute command (a global INT: no area; 1 mute, 0 unmute). */
        fun muteCommand(on: Boolean): String = "SETI ${VhalProps.byName.getValue(MUTE_SET).id} ${if (on) 1 else 0}"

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

        /**
         * Pure: null when ambient lighting may be switched off now (Fisker's setAmbientLightOn(false): the open command
         * 0), otherwise why not. Park only, for camping mode and by voice ([writeAmbientOff]): the generic
         * path keeps to [AMBIENT_OPEN_VALUES]. Not yet tested on the car.
         */
        fun checkAmbientOff(gear: Gear?, demo: Boolean): String? = when {
            demo -> "not in Demo"
            gear != Gear.P -> "only in Park (gear ${gear?.letter ?: "unknown"})"
            !writable(VhalProps.byName.getValue(AMBIENT_OPEN_CMD)) -> "not a head-unit command"
            else -> null
        }

        /** Pure: ambient lighting's off command (a global INT: no area). */
        fun ambientOffCommand(): String = "SETI ${VhalProps.byName.getValue(AMBIENT_OPEN_CMD).id} 0"

        // ---- the centre screen's sleep time (Park only; icc/ScreenSleep.kt) ----

        /**
         * How long the centre screen stays ready after the driver left the car, in seconds; read back from
         * [SLEEP_STATUS]. Both INT and global. Not seen to work in a car yet (ScreenSleep.CONFIRMED, docs/vhal-confirmed.md).
         * Not on the list of ordinary head-unit commands ([writable]): only [writeSleep] sends it, and only [SLEEP_VALUES].
         */
        const val SLEEP_SET = "FISKER_SET_ENERGY_SAVING_MODE"
        const val SLEEP_STATUS = "FISKER_GET_ENERGY_SAVING_MODE"
        /** 10 s to 24 h; the times Fisker's launcher has (10, 30, 1800, 7200, 86400) are all among them. */
        val SLEEP_VALUES = listOf(10, 30, 60, 120, 300, 600, 900, 1800, 3600, 7200, 14400, 28800, 43200, 86400)

        /** Pure: null when the sleep time may be set to [value] now, otherwise why not. */
        fun checkSleep(value: Int, gear: Gear?, demo: Boolean): String? = when {
            demo -> "not in Demo"
            value !in SLEEP_VALUES -> "screen sleep time $value isn't on the list"
            gear != Gear.P -> "only in Park (gear ${gear?.letter ?: "unknown"})"
            else -> null
        }

        /** Pure: the set command for an allowed sleep time (a global INT: no area). */
        fun sleepCommand(value: Int): String = "SETI ${VhalProps.byName.getValue(SLEEP_SET).id} $value"

        // ---- quiet and dark for camping mode (icc/CampingCar.kt; Park only, see docs/vhal-confirmed.md). The mute is the
        // strip's speaker too, in any gear ([writeMute]) ----

        /**
         * The amplifier's mute: 1 mute, 0 unmute (absolute, not a toggle: Fisker's setVolumeMute sends toInt(on), and
         * confirmed in the owner's car); read back as AMP_MUTECTRLSTS (non-zero: muted, as Fisker reads it).
         */
        const val MUTE_SET = "FISKER_BUS1_ICC_MUTECTRL"
        /**
         * Whether the indicator, the seat belt chime and the parking sounds were heard in a car while muted
         * (docs/vhal-confirmed.md, amplifier volume, test 2). Until then speakers off is the level 0 everywhere but on the
         * owner's own car. Camping mode's own mute (Park only) doesn't ask this.
         */
        const val MUTE_CONFIRMED = false
        /** Pure: whether speakers off may be the amplifier's mute. [owner]: the owner's car ([ownerBuild]). */
        fun mayMute(owner: Boolean): Boolean = MUTE_CONFIRMED || owner
        const val MUTE_STATUS = "FISKER_BUS1_AMP_MUTECTRLSTS"
        /**
         * The chime and alert volumes. Fisker's app has no code that sends them, so their encoding is not confirmed:
         * only the amplifier's own scale ([VOLUME_RANGE], Fisker's audio service stops below 40) ever goes out, read
         * back as AMP_CHIMEVOLSETSTS / AMP_ALERTVOLSETSTS.
         */
        const val CHIME_VOLUME_SET = "FISKER_BUS1_ICC_CHIMEVOLSET"
        const val CHIME_VOLUME_STATUS = "FISKER_BUS1_AMP_CHIMEVOLSETSTS"
        const val ALERT_VOLUME_SET = "FISKER_BUS1_ICC_ALERTVOLSET"
        const val ALERT_VOLUME_STATUS = "FISKER_BUS1_AMP_ALERTVOLSETSTS"
        /**
         * How long the interior lamps stay on: Fisker's AmbientLightDelay, sent as 1 = off, 2 = 15 s, 3 = 30 s,
         * 4 = 45 s, 5 = 1 min (toSignal) and reported by the body computer one lower, 0 = off .. 4 = 1 min
         * (BCM_INTLAMPTISETSTS, toAmbientLightDelay).
         */
        const val LAMP_TIMER_SET = "FISKER_BUS1_ICC_INTRLAMPTISET"
        const val LAMP_TIMER_STATUS = "FISKER_BUS1_BCM_INTLAMPTISETSTS"
        val LAMP_TIMER_RANGE = 1..5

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
         * The electric steering column (icc/SteeringAdjust.kt): 1 up, 2 down, 3 out, 4 in, each until the 0 (Park only);
         * 0 = stop (any gear: it can only end a move).
         */
        const val STEER_ADJUST = "FISKER_BUS1_ICC_STEERWHLELECADJSWTSTS"
        /**
         * Charging in the cheap hours (icc/OffPeak.kt): the hour and minute the charge may start and has to end, then 1 keep to
         * them, 2 don't. Not seen to work in a car yet. Park only.
         */
        const val OFFPEAK_SET = "FISKER_BUS2_ICC_RESVACCHRGSTRTSET"
        const val OFFPEAK_ON = 1
        const val OFFPEAK_OFF = 2
        const val OFFPEAK_START_HR = "FISKER_BUS1_ICC_SCHEDULECHARG_START_HR"
        const val OFFPEAK_START_MIN = "FISKER_BUS1_ICC_SCHEDULECHARG_START_MINS"
        const val OFFPEAK_END_HR = "FISKER_BUS1_ICC_SCHEDULECHARG_END_HR"
        const val OFFPEAK_END_MIN = "FISKER_BUS1_ICC_SCHEDULECHARG_END_MINS"
        private val OFFPEAK = setOf(OFFPEAK_SET, OFFPEAK_START_HR, OFFPEAK_START_MIN, OFFPEAK_END_HR, OFFPEAK_END_MIN)

        /** Pure: why [plan] can't go out as the cheap hours, or null: only these five, and the 1 only after all four numbers. */
        fun checkOffPeak(plan: List<Pair<String, Int>>, gear: Gear?): String? = when {
            plan.isEmpty() || plan.any { it.first !in OFFPEAK } || plan.last().first != OFFPEAK_SET || plan.count { it.first == OFFPEAK_SET } != 1 -> "not the cheap hours"
            plan.last().second == OFFPEAK_ON && plan.map { it.first }.toSet() != OFFPEAK -> "the hours are missing"
            else -> plan.firstNotNullOfOrNull { (name, v) -> checkProp(VhalProps.byName.getValue(name), v.toString(), gear) }
        }

        /** Surround sound (media/CarSound.kt): 1 on, 0 off, read back as AMP_SURRNDCTRLSTS. Not seen to work in a car yet. Park only. */
        const val SURROUND_SET = "FISKER_BUS1_ICC_SURRNDCTRL"

        // ---- the two outer sliders of the equalizer (any gear, like the volume; media/CarSound.kt) ----

        /**
         * The deep bass and the high treble of the biggest sound system: a level from -10 to 10 goes out plus 10. Read back as
         * AMP_SUBBASSFRQAUDIOSETSTS and AMP_HITREBFRQAUDIOSETSTS. Not seen to work in a car yet.
         */
        const val SUB_BASS_SET = "FISKER_BUS1_ICC_SUBBASSFRQAUDIOSET"
        const val HIGH_TREBLE_SET = "FISKER_BUS1_ICC_HITREBFRQAUDIOSET"
        val TONE_LEVELS = -10..10
        const val TONE_MIDDLE = 10
        private val TONE_VALUES = 0..20

        /** Pure: null when the outer tone [name] may be set to [level] now (any gear), otherwise why not. */
        fun checkTone(name: String, level: Int, demo: Boolean): String? = when {
            demo -> "not in Demo"
            name != SUB_BASS_SET && name != HIGH_TREBLE_SET || !writable(VhalProps.byName.getValue(name)) -> "not an outer tone"
            level !in TONE_LEVELS -> "level $level out of range (${TONE_LEVELS.first}..${TONE_LEVELS.last})"
            else -> null
        }

        /** Pure: the set command for an allowed level (a global INT: no area). */
        fun toneCommand(name: String, level: Int): String = "SETI ${VhalProps.byName.getValue(name).id} ${level + TONE_MIDDLE}"

        /** Momentary requests whose release (0, the idle value) may go out in any gear: it can only end a press. */
        val PULSE_RELEASE = setOf(TPMS_RESET, CHARGE_STOP_BTN, CHARGE_START_BTN, STEER_ADJUST)

        /** Head-unit commands whose whole-number values are bounded tighter than 0..65535, on every write path. */
        val RANGES: Map<String, IntRange> = mapOf(VOLUME_SET to VOLUME_RANGE, CALL_SET to VOLUME_RANGE, CHARGE_RATE_SET to CHARGE_RATE_RANGE, BACKLIGHT_SET to BACKLIGHT_RANGE,
            AMBIENT_BRI_SET to AMBIENT_BRI_RANGE, CHIME_VOLUME_SET to VOLUME_RANGE, ALERT_VOLUME_SET to VOLUME_RANGE,
            LAMP_TIMER_SET to LAMP_TIMER_RANGE, SUB_BASS_SET to TONE_VALUES, HIGH_TREBLE_SET to TONE_VALUES, OFFPEAK_START_HR to 0..23, OFFPEAK_START_MIN to 0..59, OFFPEAK_END_HR to 0..23, OFFPEAK_END_MIN to 0..59)

        val EXACT: Map<String, Set<String>> = mapOf(
            "FISKER_BUS1_ICC_CID_TARGET_POSITION" to setOf("0.0", "90.0"),
            "FISKER_BUS1_ICC_CID_COMMAND_VALID" to setOf("1"),
            CHARGE_LIMIT_SET to CHARGE_LIMIT_VALUES,
            TPMS_RESET to setOf("0", "1"),
            CHARGE_STOP_BTN to setOf("0", "1"),
            CHARGE_START_BTN to setOf("0", "1"),
            STEER_ADJUST to setOf("0", "1", "2", "3", "4"),
            AMBIENT_OPEN_CMD to AMBIENT_OPEN_VALUES.map { it.toString() }.toSet(),
            MUTE_SET to setOf("0", "1"),
            OFFPEAK_SET to setOf(OFFPEAK_ON.toString(), OFFPEAK_OFF.toString()),
            SURROUND_SET to setOf("0", "1"),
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
         * The requests whose write-back (the value the car reported before a change) is allowed in any gear: the charge
         * limit, and what camping mode changed (sounds, interior lamp timer), so that leaving Park gives the car its
         * chimes and alerts back. The charge rate isn't one: its status isn't read, so nothing is ever written back.
         */
        val RESTORABLE = setOf(CHARGE_LIMIT_SET, MUTE_SET, CHIME_VOLUME_SET, ALERT_VOLUME_SET, LAMP_TIMER_SET)

        /**
         * Pure: null when setting [p] to [raw] is allowed now, otherwise why not. Outside Park only two writes are let
         * through, both of which can only end something Driftwood started in Park: 0 for [PULSE_RELEASE] (the idle
         * value, the release of a momentary request: the tire reset, the charging Stop / Start buttons, the steering column's stop) and, for [RESTORABLE], exactly [restore] (the value the car reported before a
         * change that is being checked; null: none pending). And the centre screen's turn, when the driver asked for it and the
         * car isn't known to drive ([driverTurns]).
         */
        fun checkProp(p: VhalProps.Prop, raw: String, gear: Gear?, restore: String? = null, driverTurns: Boolean = false): String? {
            if (!writable(p)) return "not a head-unit command Driftwood may set"
            val v = value(p, raw) ?: return EXACT[p.name]?.let { "only ${it.joinToString(" or ")} allowed for ${p.name}" }
                ?: RANGES[p.name]?.let { "needs a whole number from ${it.first} to ${it.last}" }
                ?: if (p.t == "F") "needs a number from -100 to 1000" else "needs a whole number from 0 to 65535"
            if (gear != Gear.P) {
                if (driverTurns && (p.name == ScreenRotation.TARGET || p.name == ScreenRotation.COMMAND)) return null
                if (p.name in PULSE_RELEASE && v == "0") return null
                if (p.name in RESTORABLE && restore != null && v == restore) return null
                return "only in Park (gear ${gear?.letter ?: "unknown"})"
            }
            return null
        }

        /** Pure: the set command for an allowed head-unit command (all of them are global: no area). */
        fun propCommand(p: VhalProps.Prop, v: String): String = if (p.t == "F") "SETF ${p.id} $v" else "SETI ${p.id} $v"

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
        /** The same, but [ok] is asked once more when the line could go out (connected and signed in); no: [NotWanted]. */
        fun exchange(line: String, ok: () -> Boolean): String? { if (!ok()) throw NotWanted(); return exchange(line) }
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

    /** The bridge's port; tests have a bridge of their own. */
    @Volatile internal var port = PORT
    /** How long a bridge that signs its clients in gets to greet: it is on this screen and greets at once. */
    private const val GREETING_MS = 300
    /** A bridge that didn't greet is an older one, which takes the command as it is; it is believed this long. */
    private const val PLAIN_MS = 60_000L
    /** Until when the bridge is taken for one that doesn't greet (System.nanoTime); null: not known. */
    @Volatile private var plainUntil: Long? = null
    internal fun forgetGreeting() { plainUntil = null }

    private fun openBridge(s: Socket, timeoutMs: Int = TIMEOUT_MS): Pair<BufferedReader, java.io.OutputStream> {
        s.connect(InetSocketAddress(HOST, port), TIMEOUT_MS)
        s.soTimeout = TIMEOUT_MS
        s.tcpNoDelay = true
        val out = s.getOutputStream()
        val r = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8), 256)
        auth(s, r, out)
        s.soTimeout = timeoutMs                            // pm can take a few seconds before it answers
        return r to out
    }

    /**
     * Signs in where the bridge asks for it ([BridgeAuthClient]). The older bridge, still in cars, says nothing until it has its
     * command: waiting for its greeting would run every request into the time-out, so after [GREETING_MS] it gets the command as
     * before, and is not waited for again for [PLAIN_MS].
     */
    private fun auth(s: Socket, reader: BufferedReader, out: java.io.OutputStream) {
        plainUntil?.let { if (System.nanoTime() - it < 0) return }
        s.soTimeout = GREETING_MS
        val greeting = try { reader.readLine() } catch (e: java.net.SocketTimeoutException) {
            plainUntil = System.nanoTime() + PLAIN_MS * 1_000_000
            return
        } ?: throw java.io.IOException("closed before the greeting")
        plainUntil = null
        s.soTimeout = TIMEOUT_MS
        if (!BridgeAuthClient.handshake(greeting, reader, out)) logOnce("auth", "bridge auth not approved, safe commands only")
    }

    /** A greeting where a reply belongs: the bridge was replaced by one that signs in. The next request does. */
    private fun reply(line: String?): String? {
        if (line?.startsWith(BridgeAuthClient.GREETING) == true) { plainUntil = null; throw java.io.IOException("the bridge asks to sign in") }
        return line
    }

    internal val socketTransport = object : Transport {
        override fun exchange(line: String): String? = Socket().use { s ->
            val (r, out) = openBridge(s)
            out.write((line + "\n").toByteArray(Charsets.US_ASCII))
            out.flush()
            reply(reading { r.readLine() })
        }

        override fun exchange(line: String, ok: () -> Boolean): String? = Socket().use { s ->
            val (r, out) = openBridge(s)
            if (!ok()) throw NotWanted()
            out.write((line + "\n").toByteArray(Charsets.US_ASCII))
            out.flush()
            reply(reading { r.readLine() })
        }

        override fun exchangeAll(lines: List<String>): List<String?> = Socket().use { s ->
            val (r, out) = openBridge(s)
            val sb = StringBuilder(lines.size * 16)
            for (l in lines) sb.append(l).append('\n')
            out.write(sb.toString().toByteArray(Charsets.US_ASCII))
            out.flush()
            val replies = ArrayList<String?>(lines.size)
            for (i in lines.indices) {
                val l = reply(reading { r.readLine() })
                replies.add(l)
                if (l == null) break
            }
            replies
        }

        override fun exchangeReply(line: String): List<String> = Socket().use { s ->
            val (r, out) = openBridge(s, REPLY_TIMEOUT_MS)
            out.write((line + "\n").toByteArray(Charsets.US_ASCII))
            out.flush()
            readReply { timeoutMs -> s.soTimeout = timeoutMs; reply(r.readLine()) }
        }

        override fun exchangeInto(batch: Batch, replies: Array<String?>): Unit = Socket().use { s ->
            replies.fill(null)
            val (_, out) = openBridge(s)
            out.write(batch.bytes)
            out.flush()
            reading { readLinesInto(s.getInputStream(), replies) }
            reply(replies.firstOrNull())
            Unit
        }
    }

    /** It wasn't sent: no longer wanted by the time it could have been. */
    class NotWanted : java.io.IOException("not wanted any more")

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
    internal fun readLinesInto(inp: java.io.InputStream, replies: Array<String?>, count: Int = replies.size) {
        val buf = ByteArray(512)
        var filled = 0
        var start = 0
        var got = 0
        while (got < count) {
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
    /** The gear for the writes ([writeProp], GatedWrites): the head unit's real reading only (see [writeGear]; on a car with the bridge it takes the car's gear signal first, BridgeGear), never Hub's (Demo writes P there). */
    @Volatile internal var gear: () -> Gear? = {
        runCatching {
            val (v, at) = org.oceanlive.nova.CarFeed.lastHeadUnitVehicle()
            writeGear(v, at?.let { android.os.SystemClock.elapsedRealtime() - it }, org.oceanlive.nova.Demo.on.value)
        }.getOrNull()
    }
    @Volatile internal var log: (String) -> Unit = { m -> runCatching { Log.i(TAG, m) } }

    private val places = java.util.concurrent.Semaphore(PLACES, true)
    /** [talk] with the bridge, once there is room for one more connection ([PLACES]). */
    private inline fun <T> placed(talk: () -> T): T { places.acquire(); try { return talk() } finally { places.release() } }

    private val probeCommand = "GETI ${VhalProps.byName["FISKER_POWER_MODE"]?.id ?: 557844999}"
    @Volatile private var probe = newProbe()
    @Volatile private var pacer = Pacer(MIN_GAP_MS) { now() }
    private val logged = java.util.Collections.synchronizedSet(HashSet<String>())
    private val writeLock = Any()
    /** The volume's and the mute's own: a climate command that a slow car holds up must not hold them up too. */
    private val volumeLock = Any()
    /** One SH command at a time; separate from [writeLock] so a slow pm never holds up climate or the car's buttons. */
    private val shLock = Any()

    private fun newProbe() = Probe(PROBE_TTL_MS, { now() }, PROBE_DOWN_TTL_MS) {
        val wait = pacer.reserve()                  // the probe counts toward the ~20 a second too
        if (wait > 0) sleep(wait)
        val r = placed { runCatching { transport.exchange(probeCommand) }.getOrNull()?.trim() }
        (r != null && (r.startsWith("OK") || r.startsWith("ERR"))).also { if (it) repliedAt = now() }
    }
    /** When the bridge last answered anything ([now]'s clock). */
    @Volatile private var repliedAt = Long.MIN_VALUE / 2
    private fun replied() { repliedAt = now(); probe.up() }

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

    /**
     * Whether the bridge is there or was a moment ago ([LATELY_MS]): for whose a press is. One request that didn't get through
     * must not make the volume keys nobody's until the next look. Never blocks.
     */
    fun lately(): Boolean = probe.cached() == true || now() - repliedAt in 0..LATELY_MS

    /** [available] for a press: a bridge known to be there isn't asked again first (the press itself finds out). */
    fun atHand(): Boolean = probe.cached() == true || available()

    /** Asks again at the next [available] (the Developer tools' "Check again"). */
    fun recheck() = probe.forget()

    /**
     * A request failed with [e]: no connection (or a broken one) marks the bridge as gone until the next probe; only a
     * missing reply doesn't (a slow property, or the car's own service busy), it says so and has the bridge itself
     * asked before the next request. Nor does a connection that took too long: where nobody listens it is refused at once,
     * so somebody does and has too much to do.
     */
    private fun failed(e: Exception): Result.Err = when (e) {
        is NoReplyException, is java.net.SocketTimeoutException -> { probe.doubt(); Result.Err(NO_REPLY) }
        // our thread is asked to stop, which says nothing about the bridge
        is InterruptedException -> { Thread.currentThread().interrupt(); Result.Err(NO_REPLY) }
        else -> { probe.down(); Result.Err(NOT_AVAILABLE) }
    }

    /** One request, paced; see [failed] for one that doesn't go through. */
    private fun send(line: String): Result { pace(); return placed { sendNow(line) } }
    /** One request that somebody waits for with a finger on the key: it counts toward the ~20 a second, but waits for nobody. */
    private fun urgent(line: String): Result { pacer.reserve(); return sendNow(line) }
    private fun pace() { val wait = pacer.reserve(); if (wait > 0) sleep(wait) }
    private fun sendNow(line: String): Result {
        return try {
            parse(transport.exchange(line)).also { replied() }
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
            placed { transport.exchangeAll(cmds) }.also { replied() }
        } catch (e: Exception) {
            val f = failed(e)
            return props.map { f }
        }
        return props.indices.map { parse(replies.getOrNull(it)) }
    }

    /** [readBatch] for a press that has to know something first: it waits for nobody, and a bridge known to be there isn't asked first. */
    fun readForPress(props: List<VhalProps.Prop>): List<Result> {
        val cmds = batchCommands(props) ?: return props.map { Result.Err("not a readable property") }
        if (onMainThread()) return props.map { Result.Err("not on the main thread") }
        if (!atHand()) return props.map { Result.Err(NOT_AVAILABLE) }
        pacer.reserve()
        val replies = try { transport.exchangeAll(cmds).also { replied() } } catch (e: Exception) { val f = failed(e); return props.map { f } }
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
            placed { transport.exchangeInto(batch, replies) }
            replied()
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
     * Batches again and again over ONE connection that stays open, for buttons whose taps are shorter than a new connection now and
     * then takes (icc/RearPanelRunner.kt). The rules of [readBatchInto], but it takes no turn: its owner
     * keeps the pace. A bridge that serves one connection at a time would leave everybody else waiting: when nobody else had an
     * answer for [ALONE_MS] another connection is tried, and if that one hears nothing this one closes for good ([works]). One thread's.
     */
    class Kept : java.io.Closeable {
        private var s: Socket? = null
        private var out: java.io.OutputStream? = null
        private var aloneAt = 0L
        var works = true
            private set

        fun read(batch: Batch, replies: Array<String?>, into: IntArray): Int {
            if (!works || replies.size < batch.size || into.size < batch.size || onMainThread()) return BATCH_NOT_READ
            if (!available()) { close(); return BATCH_NOT_READ }
            try {
                val sock = s ?: Socket().also { n -> s = n; out = openBridge(n).second; aloneAt = now() }
                if (now() - maxOf(repliedAt, aloneAt) > ALONE_MS && !othersToo(batch)) { works = false; close(); logOnce("kept", "one connection at a time here: none is kept open"); return BATCH_NOT_READ }
                replies.fill(null, 0, batch.size)
                out!!.run { write(batch.bytes); flush() }
                reading { readLinesInto(sock.getInputStream(), replies, batch.size) }
                if (reply(replies.firstOrNull()) == null) throw java.io.IOException("closed")
            } catch (e: Exception) {
                close()                                               // opened anew the next time
                if (e is InterruptedException) Thread.currentThread().interrupt()
                return BATCH_NOT_READ
            }
            var ok = 0
            for (i in 0 until batch.size) { into[i] = okInt(replies[i]); if (into[i] != Int.MIN_VALUE) ok++ }
            return ok
        }
        private fun othersToo(batch: Batch): Boolean {
            aloneAt = now()
            return try { placed { transport.exchange(batch.lines.first()) } != null } catch (e: java.io.IOException) { false }
        }
        override fun close() { runCatching { s?.close() }; s = null; out = null }
    }
    internal const val ALONE_MS = 6_000L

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
            placed { transport.exchangeAll(cmds) }.also { replied() }
        } catch (e: Exception) {
            val f = failed(e)
            return props.map { f }
        }
        return props.indices.map { parse(replies.getOrNull(it)) }
    }

    /**
     * The single writer of the reviewed gated-write tier: icc/GatedWrites.kt calls this, and nothing else does
     * (GatedWritesTest scans the sources). GatedWrites has already checked the value whitelist, Park, stationary,
     * the tap, the rate limit, the update flag and the order; this re-checks what it can on its own: only a
     * [GatedWrites.Target] id with one of its values, never [WriteRules.NEVER_WRITE], never on the main thread, only
     * while the bridge answers. One global SETI. [first]: read right before it, when nothing is waited for any more;
     * [why] says from its answer, and how long that took (ms), why the write doesn't go out after all, or null.
     */
    internal fun sendGated(id: Int, value: Int, first: VhalProps.Prop? = null, why: (Result, Long) -> String? = { _, _ -> null }): Result = synchronized(writeLock) {
        val t = GatedWrites.Target.byId(id)
        if (t == null || !t.allows(value) || id in WriteRules.NEVER_WRITE) {
            logOnce("gated:$id:$value", "gated write refused: $id=$value isn't on GatedWrites' list")
            return Result.Err("refused: not on the gated write list")
        }
        if (onMainThread()) {
            logOnce("main-write", "write refused on the main thread (${t.propName})")
            return Result.Err("not on the main thread")
        }
        if (!available()) return Result.Err(NOT_AVAILABLE)
        pace()
        if (first != null) {
            val cmd = readCommand(first, 0) ?: return Result.Err("refused: ${first.name} can't be read")
            val began = now()
            val seen = sendNow(cmd)
            why(seen, now() - began)?.let { return Result.Err("refused: $it") }
            pacer.reserve()                              // it counts, but the write doesn't wait for it
        }
        sendNow("SETI $id $value")
    }

    /**
     * Sets one head-unit command ([WriteRules.writable]) to [raw], after the owner confirmed it in Car data (VHAL).
     * Park only (the head unit's own gear, at speed 0, never Demo); refused without sending anything otherwise.
     * Each write that is sent is logged with its answer. [driverTurns]: the driver turns the centre screen, which only
     * waits while the car is known to drive (icc/ScreenRotation.kt).
     */
    fun writeProp(p: VhalProps.Prop, raw: String, driverTurns: Boolean = false): Result = synchronized(writeLock) {
        // a direction of the steering column runs until its 0: only from where that 0 always follows ([steer])
        if (p.name == WriteRules.STEER_ADJUST && WriteRules.value(p, raw).let { it != null && it != "0" }) {
            logOnce("writep:${p.name}:steer", "write refused: ${p.name}=$raw: only from the Steering wheel card")
            return Result.Err("refused: only from Car, Controls, Steering wheel, which also stops it")
        }
        val g = gear()
        val why = whyNot(p, raw, g, driverTurns)
        if (why != null) {
            logOnce("writep:${p.name}:$why", "write refused: ${p.name}=$raw: $why")
            return Result.Err("refused: $why")
        }
        notNow(p.name)?.let { return it }
        // asking the bridge may have taken seconds: the same check once more, with the gear as it is now
        whyNot(p, raw, gear(), driverTurns)?.let { why2 ->
            logOnce("writep:${p.name}:$why2", "write refused: ${p.name}=$raw: $why2")
            return Result.Err("refused: $why2")
        }
        val v = WriteRules.value(p, raw)!!
        val r = send(WriteRules.propCommand(p, v))
        log("write ${p.name}=$v gear=${g?.letter} -> ${r.text()}")
        r
    }

    /**
     * How a [steer] went: the car took it; it was refused or not sent; a direction went out without a clear answer, so
     * the car may still get it, even after the next command; or it wasn't sent, no longer wanted.
     */
    enum class Steer { SENT, FAILED, UNANSWERED, CANCELLED }
    /** The steering column's own lock, for directions only: the 0 waits for no write that a slow car holds up, not even for a direction's answer. */
    private val steerLock = Any()

    /**
     * The steering column ([WriteRules.STEER_ADJUST], icc/SteeringAdjust.kt). 0 (stop) goes out at once, in any gear and
     * in Demo: no remembered "bridge is away", update flag, pacing or other write holds it back (without a bridge the
     * connection is refused at once, and the caller tries again). A direction has [writeProp]'s checks, and right before
     * sending it must still be [wanted]: a button let go while the bridge was slow moves nothing.
     */
    fun steer(code: Int, wanted: () -> Boolean = { true }): Steer {
        if (code != 0) return synchronized(steerLock) { steerTo(code, wanted) }
        val p = VhalProps.byName[WriteRules.STEER_ADJUST] ?: return Steer.FAILED
        if (onMainThread()) { logOnce("main-write", "write refused on the main thread (${p.name})"); return Steer.FAILED }
        val r = sendNow(WriteRules.propCommand(p, "0"))
        log("write ${p.name}=0 -> ${r.text()}")
        return if (r.isOk) Steer.SENT else Steer.FAILED
    }

    private fun steerTo(code: Int, wanted: () -> Boolean): Steer {
        val p = VhalProps.byName[WriteRules.STEER_ADJUST] ?: return Steer.FAILED
        val raw = code.toString()
        fun refused(why: String): Steer { logOnce("steer:$why", "write refused: ${p.name}=$raw: $why"); return Steer.FAILED }
        if (demo()) return refused("not in Demo")
        whyNot(p, raw, gear())?.let { return refused(it) }
        notNow(p.name)?.let { return Steer.FAILED }
        pace()
        // all that may have taken seconds: the gear, and whether it is still wanted, as they are now
        whyNot(p, raw, gear())?.let { return refused(it) }
        if (!wanted()) return Steer.CANCELLED
        // ... and once more when the bridge can have it: connecting and signing in take their time too
        val r = try { parse(transport.exchange(WriteRules.propCommand(p, raw)) { whyNot(p, raw, gear()) == null && wanted() }).also { replied() } }
            catch (e: NotWanted) { return Steer.CANCELLED } catch (e: Exception) { failed(e) }
        log("write ${p.name}=$raw -> ${r.text()}")
        return if (r.isOk) Steer.SENT else if (unanswered((r as Result.Err).message)) Steer.UNANSWERED else Steer.FAILED
    }

    /** [writeProp]'s check in gear [g] (null: may be sent), the same one before the bridge is asked and right before sending. */
    private fun whyNot(p: VhalProps.Prop, raw: String, g: Gear?, driverTurns: Boolean = false): String? =
        WriteRules.checkProp(p, raw, g, pendingRestore[p.name], driverTurns && !drives())
            // the any-gear releases: never in Demo, except steering adjust's 0 (it only stops a move) and an armed write-back
            // (it only gives the car back what it had: Demo switched on meanwhile must not leave its chimes off)
            ?: if (g != Gear.P && demo() && !steerAdjustOff(p, raw) && !armedRestore(p, raw)) "not in Demo" else null

    /** Whether the car is known to drive. */
    @Volatile internal var drives: () -> Boolean = { org.oceanlive.nova.car.Driving.knownDriving(org.oceanlive.nova.Hub.state.value.vehicle) }

    /** Steering adjust's 0: it only stops the column, so it may go out in Demo too (Demo turned on mid-session). */
    private fun steerAdjustOff(p: VhalProps.Prop, raw: String): Boolean =
        p.name == WriteRules.STEER_ADJUST && WriteRules.value(p, raw) == "0"

    /** Exactly the value [armRestore] keeps for [p]. */
    private fun armedRestore(p: VhalProps.Prop, raw: String): Boolean =
        p.name in WriteRules.RESTORABLE && pendingRestore[p.name]?.let { it == WriteRules.value(p, raw) } == true

    /** The write-back each [WriteRules.RESTORABLE] request may get in any gear while its change is checked ([armRestore]). */
    private val pendingRestore = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * Before a change made in Park (ChargeTireEngine.step, CampingCar): lets [writeProp] write [raw], the value the car
     * reported, back to [name] even if the gear leaves Park. null clears it (done after the check, or the write-back).
     * Only [WriteRules.RESTORABLE] properties and values [WriteRules.value] accepts are kept.
     */
    fun armRestore(name: String, raw: String?) {
        if (name !in WriteRules.RESTORABLE) return
        val p = VhalProps.byName[name] ?: return
        val v = raw?.let { WriteRules.value(p, it) }
        if (v == null) pendingRestore.remove(name) else pendingRestore[name] = v
    }

    /** The brightness camping mode has to switch the ambient lighting back on at: [writeAmbient] takes it in Demo too. */
    @Volatile var ambientRestore: Int? = null

    /** What every ordinary write asks right before sending ([what] for the log): null, or why nothing is sent. [press]: [atHand]. */
    private fun notNow(what: String, press: Boolean = false): Result.Err? {
        if (onMainThread()) {
            logOnce("main-write", "write refused on the main thread ($what)")
            return Result.Err("not on the main thread")
        }
        if (flashing()) {
            logOnce("flashing", "writes refused: the car reports a software update being flashed (TBOX_FLSFLG)")
            return Result.Err("refused: $FLASHING")
        }
        return if (if (press) atHand() else available()) null else Result.Err(NOT_AVAILABLE)
    }

    const val FLASHING = "the car is installing a software update"
    /** TBOX_FLSFLG: ECUs are being flashed. Read at most every [FLASH_TTL_MS] for the ordinary writes. */
    const val FLASH_FLAG = "FISKER_BUS1_TBOX_FLSFLG"
    const val FLASH_TTL_MS = 5_000L
    @Volatile private var flashAt = Long.MIN_VALUE / 2
    @Volatile private var flashSeen = false
    private val flashLock = Any()   // the whole check (the TTL test and the read) is one critical section
    /**
     * A non-zero value the flag had while the car was being driven: no update is flashed then, so it isn't one. Kept on
     * the car ([keepFlashIdle]), so a restart of Driftwood in Park doesn't stop every write until the next drive.
     */
    @Volatile private var flashIdle: Double? = null
    /** Saves [flashIdle] (null: it is 0 after all); null: nowhere to save it (tests, before the service starts). */
    @Volatile private var saveFlashIdle: ((Double?) -> Unit)? = null

    /** Loads the idle value learned earlier and saves what is learned from now on (NovaService, before anything writes). */
    fun keepFlashIdle(context: android.content.Context) {
        val p = context.applicationContext.getSharedPreferences(CAR_STATE_PREFS, android.content.Context.MODE_PRIVATE)
        keepFlashIdle(p.getString(KEY_FLASH_IDLE, null)?.toDoubleOrNull()) { v ->
            p.edit().apply { if (v == null) remove(KEY_FLASH_IDLE) else putString(KEY_FLASH_IDLE, v.toString()) }.apply()
        }
    }
    internal fun keepFlashIdle(saved: Double?, save: (Double?) -> Unit) {
        if (saveFlashIdle != null) return
        if (flashIdle == null) flashIdle = saved?.takeIf { it.isFinite() && it != 0.0 }
        saveFlashIdle = save
    }
    private fun learnFlashIdle(v: Double?) { flashIdle = v; runCatching { saveFlashIdle?.invoke(v) } }

    /** What this car has told Driftwood, kept on this car only (in no backup): the flag's idle value, an open side camera. */
    const val CAR_STATE_PREFS = "car_state"
    private const val KEY_FLASH_IDLE = "flash_idle"

    /** The car is being driven: the head unit's last gear is D or R, or it moves. */
    @Volatile internal var driven: () -> Boolean = { carDriven() }
    private fun carDriven(): Boolean = runCatching {
        val (v, at) = org.oceanlive.nova.CarFeed.lastHeadUnitVehicle()
        v != null && at != null && android.os.SystemClock.elapsedRealtime() - at in 0..GEAR_FRESH_MS &&
            (v.gear == Gear.D || v.gear == Gear.R || v.speedCentiKmh > HeadUnit.MOVING_CENTI_KMH)
    }.getOrDefault(false)

    /**
     * Whether the car reports a software update being flashed: every write is refused then. For the ordinary writes
     * (head-unit commands, climate, volume, lights) only a flag that reads non-zero counts, until it reads 0 again (a
     * read that fails in between changes nothing; a car or bridge that can't read it at all keeps working as before).
     * What the flag reads when idle isn't confirmed on a car, so a value it has while the car is driven never counts:
     * the climate must keep working on the road; the last value seen on the road is the idle one, also after a restart of
     * Driftwood ([keepFlashIdle]). icc/GatedWrites.kt is stricter: its writes need exactly 0.
     * Read off the main thread at most every [FLASH_TTL_MS].
     */
    private val carFlashFlag: () -> Boolean = {
        synchronized(flashLock) {
        val t = now()
        if (t - flashAt >= FLASH_TTL_MS) {
            flashAt = t
            takeFlash((read(FLASH_FLAG) as? Result.Ok)?.value)
        }
        flashSeen
        }
    }
    /** What the flag read ([raw]; null, or not a number: it says nothing). Inside [flashLock]. */
    private fun takeFlash(raw: String?) {
        val v = raw?.trim()?.toDoubleOrNull() ?: return
        if (v != (flashIdle ?: 0.0) && driven()) {
            learnFlashIdle(v.takeIf { it != 0.0 })           // 0 on the road: the other value wasn't idle after all
            flashLog("TBOX_FLSFLG reads $v while driving: that is its idle value, not a software update")
        }
        val set = v != 0.0 && v != flashIdle
        if (set != flashSeen) flashLog("TBOX_FLSFLG reads $v: writes ${if (set) "stop" else "go on"}")
        flashSeen = set
    }
    /** The flag came along with something else that was read just now ([r]): the next press needn't ask for it first. */
    fun flashRead(r: Result?) {
        val raw = (r as? Result.Ok)?.value ?: return
        synchronized(flashLock) { flashAt = now(); takeFlash(raw) }
    }
    private fun flashLog(m: String) { log(m); runCatching { DriveLog.add(m) } }
    @Volatile internal var flashing: () -> Boolean = carFlashFlag

    /** Back to reading the car's own flag (tests: [resetForTest] turns it off). */
    internal fun useCarFlashFlag() {
        flashAt = Long.MIN_VALUE / 2; flashSeen = false; flashIdle = null; saveFlashIdle = null; flashing = carFlashFlag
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
        notNow(c.label)?.let { return it }
        var r: Result = Result.Ok(null)
        // the one button whose press depends on how it is now: read right before, so a press always goes the other way
        val cmds = if (c != ClimateControl.Control.REAR_DEFROST) ClimateControl.commands(c, value) else ClimateControl.rearDefrostCommands(
            when ((read(ClimateControl.REAR_DEFROST_STATUS) as? Result.Ok)?.value?.trim()?.toDoubleOrNull()) { 1.0 -> true; 0.0 -> false; else -> null })
        for (cmd in cmds) {
            r = send(cmd)
            if (r is Result.Err) break
        }
        log("climate ${c.label}=$value -> ${r.text()}")
        if (r is Result.Ok) { climateSent?.let { l -> runCatching { l(c, value) } }; if (c !in WARMTH) counted() }
        r
    }

    // ---- who set the climate: icc/OwnClimate.kt leaves it alone once somebody in the car did ----

    /** The heat of the seats and the wheel is nothing a saved climate would undo, and automatic seat heat sends it too. */
    private val WARMTH = setOf(ClimateControl.Control.DRIVER_SEAT_HEAT, ClimateControl.Control.PASSENGER_SEAT_HEAT, ClimateControl.Control.WHEEL_HEAT)
    private val own = ThreadLocal<Boolean>()
    /** How many climate commands went out because somebody tapped or asked, and how many by themselves ([byItself]), since the process started. */
    @Volatile var byHand = 0
        private set
    @Volatile var alone = 0
        private set
    /** Told of each one by hand, inside the write lock: kept over a restart of Driftwood (CarProfiles.settle). */
    @Volatile internal var onByHand: (() -> Unit)? = null
    private fun counted() { if (own.get() == true) alone++ else { byHand++; onByHand?.let { runCatching(it) } } }       // inside the write lock

    /** What [job] sends on this thread goes out by itself: nobody asked for it just now. */
    fun <T> byItself(job: () -> T): T { own.set(true); try { return job() } finally { own.set(null) } }

    /** The owner's own car: only there the amplifier's own mute goes out ([writeMute]), as it may silence the car's chimes. */
    @Volatile internal var ownerBuild: () -> Boolean = { org.oceanlive.nova.OwnerPreview.untriedCommands }

    /**
     * One of the stock climate page's other controls (ClimateControl.StockControl): its one value alone. The rules of
     * [writeClimate]: any gear, never in Demo, never on the main thread, only that list's properties and values. Each one
     * is logged. StockClimate, its only caller, looks whether the car followed.
     */
    fun writeStock(c: ClimateControl.StockControl, value: Int): Result = synchronized(writeLock) {
        val why = ClimateControl.checkStock(c, value, demo())
        if (why != null) {
            logOnce("stock:${c.name}:$why", "climate refused: ${c.label}=$value: $why")
            return Result.Err("refused: $why")
        }
        notNow(c.label)?.let { return it }
        val r = send(ClimateControl.stockCommand(c, value))
        log("climate ${c.label}=$value -> ${r.text()}")
        if (r is Result.Ok) counted()
        r
    }

    /**
     * What the rear passengers' panel shows, or the rear air direction asked for there (icc/RearPanel.kt, its [RearPanel.Out] list and
     * values alone). The rules of [writeStock]. Only the air direction is a change of the climate by hand.
     */
    fun writeRear(o: RearPanel.Out, value: Double): Result = synchronized(writeLock) {
        val why = if (demo()) "not in Demo" else if (!o.takes(value)) "value $value not allowed for the rear panel's ${o.label}" else null
        if (why != null) {
            logOnce("rear:${o.name}:$why", "climate refused: rear panel ${o.label}: $why")
            return Result.Err("refused: $why")
        }
        notNow("rear panel")?.let { return it }
        val r = send(o.command(value))
        log("rear panel ${o.label}=$value -> ${r.text()}")
        if (o == RearPanel.Out.AIR && r is Result.Ok) counted()
        r
    }

    /**
     * One air vent (ClimateControl.VentControl): [upDown] first, then [leftRight]; closed
     * is ClimateControl.VENT_CLOSED left-right alone. The rules of [writeStock]. Stops at the first error; logged.
     * [again]: from "Open the vents again" (icc/VentsAtStart.kt), which asks [ventMoved] whether anybody else was there after it.
     */
    fun writeVent(v: ClimateControl.VentControl, upDown: Int?, leftRight: Int, again: Boolean = false): Result = synchronized(writeLock) {
        val why = ClimateControl.checkVent(v, upDown, leftRight, demo())
        if (why != null) {
            logOnce("vent:${v.name}:$why", "climate refused: ${v.label}: $why")
            return Result.Err("refused: $why")
        }
        notNow(v.label)?.let { return it }
        if (again) ventsMoved -= v
        var r: Result = Result.Ok(null)
        for (cmd in ClimateControl.ventCommands(v, upDown, leftRight)) {
            r = send(cmd)
            if (r is Result.Err) break
        }
        log("climate ${v.label}=${upDown ?: "-"}/$leftRight -> ${r.text()}")
        ventSentAt = now()
        if (r is Result.Ok) { counted(); if (!again) ventsMoved += v }
        r
    }
    @Volatile private var ventSentAt = Long.MIN_VALUE / 2
    /** Whether no vent was sent anywhere in the last [ms]. */
    fun ventsStill(ms: Long): Boolean = now() - ventSentAt >= ms
    /** The vents that were moved since [writeVent] last sent them something with its "again" (or since the process started). */
    private val ventsMoved: MutableSet<ClimateControl.VentControl> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    fun ventMoved(v: ClimateControl.VentControl): Boolean = v in ventsMoved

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
        notNow("${t.label} temperature")?.let { return it }
        val p = VhalProps.byName.getValue(t.prop)
        val r = send(WriteRules.propCommand(p, ClimateControl.tempText(celsius)))
        log("climate ${t.label} temperature=${ClimateControl.tempText(celsius)} -> ${r.text()}")
        if (r is Result.Ok) counted()
        r
    }

    /**
     * Sets the car's media volume (the amplifier's, [WriteRules.VOLUME_SET]) to [value]: a single SETI, exactly as
     * confirmed in the owner's car. Any gear, like the climate controls; never in Demo, never on the main thread, only
     * [WriteRules.VOLUME_RANGE] ([WriteRules.checkVolume]). Each one is logged. It waits neither for the climate's writes nor for
     * its turn among the readings: somebody has a finger on the key.
     */
    fun writeVolume(value: Int): Result = synchronized(volumeLock) {
        val why = WriteRules.checkVolume(value, demo())
        if (why != null) {
            logOnce("volume:$why", "volume refused: $value: $why")
            return Result.Err("refused: $why")
        }
        notNow("volume", press = true)?.let { return it }
        val r = urgent(WriteRules.volumeCommand(value))
        log("volume=$value -> ${r.text()}")
        r
    }

    /** The hands-free level, 0 to 40 as the media one; taken and read back in a car (2027-01-01). Never send a media level here. */
    internal fun callLevel(to: Int, active: () -> Boolean): Result = synchronized(volumeLock) {
        val p = VhalProps.byName.getValue(WriteRules.CALL_SET)
        if (!AmpVolume.phoneEnabled() || !WriteRules.writable(p) || WriteRules.checkVolume(to, demo()) != null)
            return Result.Err("refused")
        notNow("volume", press = true)?.let { return it }
        if (!active()) return Result.Err("refused")
        val r = urgent(WriteRules.propCommand(p, to.toString()))
        log("HFT volume=$to -> ${r.text()}")
        r
    }

    /** Whether [writeMute] may mute now; if not, speakers off is the level 0 ([WriteRules.MUTE_CONFIRMED]). */
    fun mayMute(): Boolean = WriteRules.mayMute(ownerBuild())

    /**
     * The cheap hours ([WriteRules.checkOffPeak], icc/OffPeak.kt): [plan]'s commands in their order, each with [writeProp]'s own
     * checks (Park only, exact values, never in Demo). Stops at the first error.
     */
    fun writeOffPeak(plan: List<Pair<String, Int>>): Result = synchronized(writeLock) {
        val why = if (demo()) "not in Demo" else WriteRules.checkOffPeak(plan, gear())
        if (why != null) {
            logOnce("offpeak:$why", "cheap hours refused: $why")
            return Result.Err("refused: $why")
        }
        var r: Result = Result.Ok(null)
        for ((name, v) in plan) {
            r = writeProp(VhalProps.byName.getValue(name), v.toString())
            if (r is Result.Err) break
        }
        r
    }

    /** Surround sound [on] or off ([WriteRules.SURROUND_SET], media/CarSound.kt), by [writeProp]'s rules (Park only, never in Demo). */
    fun writeSurround(on: Boolean): Result =
        if (demo()) Result.Err("refused: not in Demo") else writeProp(VhalProps.byName.getValue(WriteRules.SURROUND_SET), if (on) "1" else "0")

    /**
     * One of the equalizer's outer tones ([WriteRules.SUB_BASS_SET], [WriteRules.HIGH_TREBLE_SET]) to [level], -10 to 10: a single
     * SETI, by the volume's rules (any gear, never in Demo, never on the main thread). Each one is logged.
     */
    fun writeTone(name: String, level: Int): Result = synchronized(writeLock) {
        val why = WriteRules.checkTone(name, level, demo())
        if (why != null) {
            logOnce("tone:$name:$why", "tone refused: $name=$level: $why")
            return Result.Err("refused: $why")
        }
        notNow("tone")?.let { return it }
        val r = send(WriteRules.toneCommand(name, level))
        log("tone $name=$level -> ${r.text()}")
        r
    }

    /**
     * Mutes the amplifier ([on]) or unmutes it ([WriteRules.MUTE_SET]): a single SETI, as confirmed in the owner's car. The
     * volume's rules: any gear, never in Demo, never on the main thread; muting only where [mayMute]. Each one is logged. Sent
     * by CarButtonsRunner (the strip's speaker, volume up while muted); camping mode mutes through [writeProp].
     */
    fun writeMute(on: Boolean): Result = synchronized(volumeLock) {
        val why = WriteRules.checkMute(on, demo(), ownerBuild())
        if (why != null) {
            logOnce("mute:$why", "mute refused: $on: $why")
            return Result.Err("refused: $why")
        }
        notNow("mute", press = true)?.let { return it }
        val r = urgent(WriteRules.muteCommand(on))
        log("mute=$on -> ${r.text()}")
        r
    }

    /**
     * The hotspot for the car's modem ([CarWifi]): its messages in their order, [CarWifi.GAP_MS] apart, up to the first that
     * isn't taken. Only by [CarWifi.send], which looks at Park first. The log has how many went out, never what is in them,
     * and the answer never carries the bridge's words back, as those may repeat what was sent.
     */
    internal fun writeCarWifi(name: String, password: String): Result = synchronized(writeLock) {
        val why = when {
            demo() -> "not in Demo"
            !ownerBuild() -> "only in the owner's build"
            CarWifi.check(name, password) != null -> "not a Wi-Fi's name and password"
            else -> null
        }
        if (why != null) return Result.Err("refused: $why")
        notNow("car wifi", press = true)?.let { return it }
        val lines = CarWifi.commands(name, password)
        for ((i, line) in lines.withIndex()) {
            val r = urgent(line)
            if (r is Result.Err) {
                log("car wifi: message ${i + 1} of ${lines.size} not taken")
                return Result.Err(when {
                    r.message == OLD_BRIDGE -> OLD_BRIDGE
                    "unknown" in r.message -> "unknown command"
                    else -> "not taken"
                })
            }
            sleep(CarWifi.GAP_MS)
        }
        log("car wifi: ${lines.size} messages sent")
        Result.Ok(null)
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
        notNow("backlight")?.let { return it }
        val r = send(WriteRules.backlightCommand(value))
        log("backlight=$value -> ${r.text()}")
        r
    }

    /**
     * Switches the cabin's ambient lighting on at [brightness]: SETI [WriteRules.AMBIENT_BRI_SET] then SETI
     * [WriteRules.AMBIENT_OPEN_CMD] 1, as confirmed in the owner's car (the open command only if the brightness went
     * through). Any gear (interior illumination); never in Demo, never on the main thread, only
     * [WriteRules.AMBIENT_BRI_RANGE] ([WriteRules.checkAmbient]). Each one is logged. Sent by icc/AmbientLightRunner.kt,
     * and by icc/CampingCar.kt to put back what it switched off ([ambientRestore]: in Demo too).
     */
    fun writeAmbient(brightness: Int): Result = synchronized(writeLock) {
        val why = WriteRules.checkAmbient(brightness, demo() && brightness != ambientRestore)
        if (why != null) {
            logOnce("ambient:$why", "ambient refused: $brightness: $why")
            return Result.Err("refused: $why")
        }
        notNow("ambient")?.let { return it }
        var r: Result = Result.Ok(null)
        for (cmd in WriteRules.ambientCommands(brightness)) {
            r = send(cmd)
            if (r is Result.Err) break
        }
        log("ambient brightness=$brightness open=1 -> ${r.text()}")
        r
    }

    /**
     * Switches the cabin's ambient lighting off (Fisker's own off: the open command 0) for camping mode
     * (icc/CampingCar.kt) and the driver's own word (voice/CarVoice.kt). Park only, never in Demo, never on the main thread
     * ([WriteRules.checkAmbientOff]); logged. [writeAmbient] switches it back on, in any gear.
     */
    fun writeAmbientOff(): Result = synchronized(writeLock) {
        val why = WriteRules.checkAmbientOff(gear(), demo())
        if (why != null) {
            logOnce("ambient-off:$why", "ambient off refused: $why")
            return Result.Err("refused: $why")
        }
        notNow("ambient off")?.let { return it }
        val r = send(WriteRules.ambientOffCommand())
        log("ambient open=0 -> ${r.text()}")
        r
    }

    /**
     * Sets one warning-only driver aid ([WriteRules.WARNING_IDS], e.g. the ISA chime) to [value] (0 or 1): a single
     * SETI, the way Fisker's own ADAS settings menu does. The only path that writes these ids; the generic head-unit
     * path refuses them ([WriteRules.writable] excludes [VhalProps.DRIVER_WARNING_IDS]). Park only (the head unit's own
     * gear, at speed 0, never Demo; unknown is not Park), never on the main thread, only 0 or 1
     * ([WriteRules.checkWarning]), re-checked with the gear as it is right before sending. Each one is logged. Sent by
     * icc/DriverWarnings.kt alone. "refused: ..." always means nothing went out.
     */
    fun writeWarning(id: Int, value: Int): Result = synchronized(writeLock) {
        fun why(): String? = WriteRules.checkWarning(id, value, gear(), demo())
        fun refused(w: String): Result.Err {
            logOnce("warn:$id:$w", "driver warning refused: $id=$value: $w")
            return Result.Err("refused: $w")
        }
        why()?.let { return refused(it) }
        notNow("driver warning")?.let { return it }
        // asking the bridge may have taken seconds: the same check once more, with the gear as it is now
        why()?.let { return refused(it) }
        val r = send(WriteRules.warningCommand(id, value))
        log("driver warning $id=$value gear=${gear()?.letter} -> ${r.text()}")
        r
    }

    /**
     * Sets the regenerative braking level ([RegenLevel.LEVELS]): a single SETI, as Fisker's own settings send it. The only path
     * that writes it. Park only (the head unit's own gear, at speed 0, never Demo; unknown is not Park), never on the main
     * thread ([WriteRules.checkRegen]), checked again right before sending. Each one is logged. Sent by icc/RegenLevel.kt
     * alone. "refused: ..." always means nothing went out.
     */
    fun writeRegen(value: Int): Result = synchronized(writeLock) {
        fun why(): String? = WriteRules.checkRegen(value, gear(), demo())
        fun refused(w: String): Result.Err {
            logOnce("regen:$w", "regen level refused: $value: $w")
            return Result.Err("refused: $w")
        }
        why()?.let { return refused(it) }
        notNow("regen level")?.let { return it }
        // asking the bridge may have taken seconds: the same check once more, with the gear as it is now
        why()?.let { return refused(it) }
        val r = send(WriteRules.regenCommand(value))
        log("regen level=$value gear=${gear()?.letter} -> ${r.text()}")
        r
    }

    /**
     * Sets how long the centre screen stays ready after the driver left ([WriteRules.SLEEP_SET]) to [value] seconds: a
     * single SETI. Park only, never in Demo, never on the main thread, only [WriteRules.SLEEP_VALUES]
     * ([WriteRules.checkSleep]). Each one is logged. Sent by
     * icc/ScreenSleep.kt alone, which knows what Fisker's launcher can read. "refused: ..." always means that nothing went
     * out, also with no bridge there to take it; any other missing answer may mean that it did ([unanswered]).
     */
    fun writeSleep(value: Int): Result = synchronized(writeLock) {
        fun why(): String? = WriteRules.checkSleep(value, gear(), demo())
        fun refused(why: String): Result.Err {
            logOnce("sleep:$why", "screen sleep time refused: $value: $why")
            return Result.Err("refused: $why")
        }
        why()?.let { return refused(it) }
        notNow("screen sleep time")?.let { return if (it.message == NOT_AVAILABLE) refused(NOT_AVAILABLE) else it }
        // asking the bridge may have taken seconds: the same check once more, with the gear as it is now
        why()?.let { return refused(it) }
        pace()
        val r = try {
            parse(transport.exchange(WriteRules.sleepCommand(value))).also { replied() }
        } catch (e: java.net.ConnectException) {
            probe.down(); return refused(NOT_AVAILABLE)                // gone since it was last asked: no line was sent
        } catch (e: Exception) { failed(e) }
        log("screen sleep time=$value -> ${r.text()}")
        r
    }

    /**
     * Sends one of [FiskerLauncher.Command]'s two fixed lines (Settings, Fisker's launcher), after the owner confirmed
     * it. Takes only that enum: there is no way to send any other "SH" line. Any gear, never in Demo,
     * never on the main thread; refused without sending anything otherwise.
     * Each one sent is logged with the first line of its answer. Holds its own lock (one at a time), not the write
     * lock: the other writes go on while pm runs. Sent but unanswered is [FiskerLauncher.Outcome.NoAnswer], not a
     * bridge failure (the bridge stays marked up).
     */
    fun fiskerLauncher(c: FiskerLauncher.Command): FiskerLauncher.Outcome = synchronized(shLock) {
        if (onMainThread()) {
            logOnce("main-sh", "fisker launcher refused on the main thread")
            return FiskerLauncher.Outcome.Refused("Not on the main thread")
        }
        if (demo()) return FiskerLauncher.Outcome.Refused(FiskerLauncher.NOT_IN_DEMO)
        if (!available()) return FiskerLauncher.Outcome.BridgeDown
        val wait = pacer.reserve()
        if (wait > 0) sleep(wait)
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

    /** Driftwood's own package, set once from a real context (Grants, NovaService): the only package [grant] may grant. */
    @Volatile var ownPackage: String? = null

    /**
     * Runs one grant line through the bridge's system shell (the bridge runs "SH" as the system user, which survives
     * the car's adbd closing and can grant what the plain shell can't; icc/Grants.kt routes the setup grants here).
     * [line] must be one of [Grants.bridgeGrantLines] for [ownPackage] (Driftwood's own package, never a caller's
     * choice), and anything else is refused without being sent, so this is never a general "run any command" door and
     * can only ever grant Driftwood its own permissions. Off the main thread (refused otherwise), any gear (a `pm grant`
     * of Driftwood's own permissions is harmless); holds [shLock] (one SH at a time), not the write lock. Returns true
     * only when the bridge ran it and reported exit 0 with no error line.
     */
    fun grant(line: String): Boolean = synchronized(shLock) {
        if (onMainThread()) { logOnce("main-sh", "grant refused on the main thread"); return false }
        val pkg = ownPackage ?: run { logOnce("grant-pkg", "grant refused: own package not set"); return false }
        if (line !in Grants.bridgeGrantLines(pkg)) { logOnce("grant-bad", "refused a line that isn't an allowed grant"); return false }
        if (!available()) return false
        val wait = pacer.reserve()
        if (wait > 0) sleep(wait)
        val reply = try {
            transport.exchangeReply(line)
        } catch (e: NoReplyException) {
            log("grant ${line.substringAfterLast(' ')} -> no answer in time"); return false
        } catch (e: Exception) {
            probe.down(); return false
        }
        val lines = reply.map { it.trim() }.filter { it.isNotEmpty() }
        // the bridge answers "OK exit=<n>"; only exit 0 with no Error/Failure/Exception line is a real grant
        val first = lines.firstOrNull()
        val ok = first != null && (first == "OK" || first == "OK exit=0") && lines.none { FiskerLauncher.failed(it) }
        log("grant ${line.substringAfterLast(' ')} -> ${first ?: "no connection"}")
        ok
    }

    /** Back to a fresh state, with the real socket and clock (tests). */
    internal fun resetForTest() {
        transport = socketTransport
        now = { System.nanoTime() / 1_000_000 }
        sleep = { Thread.sleep(it) }
        onMainThread = { false }
        gear = { null }
        demo = { false }; drives = { false }
        ownerBuild = { org.oceanlive.nova.OwnerPreview.untriedCommands }
        flashing = { false }
        driven = { false }                                           // not whatever another test left in CarFeed
        ambientRestore = null; onByHand = null; byHand = 0; alone = 0; ventsMoved.clear(); ventSentAt = Long.MIN_VALUE / 2
        ownPackage = null
        log = { }
        probe = newProbe(); pacer = Pacer(MIN_GAP_MS) { now() }; repliedAt = Long.MIN_VALUE / 2
        logged.clear(); pendingRestore.clear()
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
