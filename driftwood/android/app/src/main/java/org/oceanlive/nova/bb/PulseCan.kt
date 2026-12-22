package org.oceanlive.nova.bb

// ---------------------------------------------------------------------------
// The Pulse head unit's data types (CanSnapshot, LeadCar, ChgInfo) and BatteryBuddy's helpers around them
// (EventLog, CanDiag, TripKeep).
//
// Nova port: BatteryBuddy's listen-only CAN reader for the Pulse came from the sunnypilot "oceanfront-view" project
// (Haibin Wen and SUNNYPILOT LLC, custom licence requiring written permission for commercial use; see NOTICE). Nova
// does not include that reader or its frame decoding; PulseCan below only keeps the names the dashboard uses.
// Nothing here sends anything to the car.
// ---------------------------------------------------------------------------

import android.content.Context
import java.io.File

/** Ported into Nova (org.oceanlive.nova.bb): receive-only, no root, no transmit. */
const val NOVA_PORT = true
/** What every removed control says (climate, seats, wheel, defrost, charge target). */
const val NOVA_NO_TX = "Not available in Driftwood"

/** The car in front, from the car's ADAS object list. gapM = metres ahead of the front bumper, latM = metres to the right of the car's centre line (negative = left). */
data class LeadCar(
    val id: Int, val gapM: Double, val latM: Double, val widthM: Double, val cls: Int, val brake: Boolean,
    val src: Int,                     // how it was picked: 2 = the car's own leading-vehicle ID (0x353), 1 = the cruise-control target (0x31C), 0 = nearest car in our lane
    val rawX: Double, val rawY: Double,   // as decoded, before the calibration (for the log)
    val oncoming: Boolean = false,    // worked out by the app: the object is coming toward us (its own speed along the road is toward us), not reported by the car
)

/** Latest decoded values. null = not received yet, or the car marks it invalid. */
/** What the car says about charging. null = not received. All from the Oceanfront view's DBC, not yet checked on the car. */
data class ChgInfo(
    val gunAc: Int? = null,        // 0x236 VCU_ACChrgDchaGunCnctnSts (byte 2 bits 4-2): 1 not connected, 2 connected, 3 V2V adapter, 4 V2L adapter
    val gunDc: Int? = null,        // 0x236 VCU_DCChrgDchaGunCnctnSts (byte 1 bits 5-4): 1 not connected, 2 connected
    val sts: Int? = null,          // 0x269 VCU_ChrgSts (byte 7 bits 7-5): 1 connected not charging, 2 AC charging, 3 DC charging, 4 complete, 5 fault
    val mode: Int? = null,         // 0x269 VCU_VehChrgDchgMod (byte 6 bits 2-0): 1 DC charging, 4 AC charging, 5 V2L trunk
    val obcV: Double? = null,      // 0x269 VCU_DCVoltCmd_OBC (bytes 2-3, 0.02 V)
    val obcA: Double? = null,      // 0x269 VCU_DCCrtCmd_OBC (bytes 4-5, 0.02 A)
    val lamp: Int? = null,         // 0x554 VCU_ACChrgDchaIndcrLampSts (byte 1 bits 7-5): port light colour
    val setLvl: Int? = null,       // 0x610 ICC_SetACChrgLmtCrt (byte 6 bits 1-0): 1 = 25 %, 2 = 50 %, 3 = 100 % of the maximum allowed
    val setSoc: Int? = null,       // 0x610 ICC_SetChrgEndSOC (byte 7 bits 6-0): the target level the screen set, %
    val upper: Int? = null,        // 0x634 VCU_ACChrgCrtUpprLmt (byte 3 bits 6-0): AC charging current upper limit (unit not given)
    val nowSoc: Int? = null,       // 0x511 VCU_VehCrtChrgEndSOC (byte 5 bits 6-0): cut-off level in force now, %
    val tboxSoc: Int? = null,      // 0x4F8 TBOX_SetChrgEndSOC (byte 4 bits 6-0): the target level the app/TBOX set, %
    val acMin: Int? = null,        // 0x630 VCU_ACRmngChrgTi (bytes 6-7): AC charging time left, minutes
    val dcMin: Int? = null,        // 0x580 VCU_DCChrgRmngTi (bytes 4-5): DC charging time left, minutes
    val at: Long = 0L,
)

data class CanSnapshot(
    val avgTempC: Double? = null,      // pack average temperature (frame 0x382, byte 5)
    val cellMinC: Double? = null,      // coolest cell (0x382, byte 2)
    val cellMaxC: Double? = null,      // hottest cell (0x382, byte 4)
    val cellDiffC: Double? = null,     // spread between cells (0x382, byte 3)
    val thermalDemand: Int? = null,    // 0 starting up, 1 heating, 2 cooling, 3 cycling (0x382, byte 6)
    val socUsable: Int? = null,        // % (0x2F5, byte 0)
    val socReal: Int? = null,          // % (0x2F5, byte 6)
    val socRealRaw: Int? = null,       // the raw byte, kept so an invalid value can be shown
    val sohPct: Int? = null,           // % (0x2F5, byte 5)
    val packCapKwh: Double? = null,    // full pack capacity the BMS reports, kWh (0x2F5, bytes 3-4, 0.01)
    val packVolts: Double? = null,     // V (0xE9 on IBUS2, bytes 6-7)  needs the chip filters opened
    val packAmps: Double? = null,      // A (0xE9 on IBUS2, bytes 4-5, signed)
    val limit: Int? = null,            // road speed limit the car knows, in limitMph units (0x311 on IBUS2, byte 6); null = none
    val chg: ChgInfo = ChgInfo(),      // charging, read-only test (0x236, 0x269, 0x511, 0x580, 0x630 on IBUS2; 0x554, 0x610, 0x4F8 on IBUS1)
    val ccSts: Int? = null,            // regular cruise control status (0x358 VCU_Sts_CC_ICC on IBUS1, byte 4 low nibble): 0 off, 2 standby, 3 active, 4 override, 7 off by brake, 8 off other, 9/10 fault
    val ccAt: Long = 0L,
    val ccSet: Int? = null,            // cruise set speed (0x358 VCU_CcTrgSpdDisp, byte 3); null when 0 or 255
    val ccMph: Boolean = false,        // the set speed is in mph (0x358 VCU_DispSpdUnit_CC, byte 4 bit 7)
    val ccIcon: Int = 0,               // VCU_CCIconDisp, byte 4 bits 6-4
    val tsrMode: Int? = null,          // where the car gets the limit: 2 camera + map, 3 camera, 4 map, 1 off, 5 error (0x313 ADAS_TSRSts, byte 6 bits 5-3)
    val bsdLeft: Int = 0,              // blind spot, left: 0 none, 1 threat, 2 threat + indicator on, 3 critical (0x315 ADAS_BSD_CID_LeDispReq, byte 5 bits 2-0)
    val bsdRight: Int = 0,             // the same on the right (byte 5 bits 5-3)
    val dowLeft: Int = 0,              // door-open warning, left: 1-4 = a threat is approaching (0x315 ADAS_DOW_CID_LeDispReq, byte 2 bits 2-0)
    val doorBits: Int? = null,         // doors open (0x343 BCM on IBUS1, every 50 ms): bit0 driver, bit1 passenger, bit2 rear left, bit3 rear right
    val doorAt: Long = 0L,
    val hatchOpen: Boolean? = null,    // 0x471 PLGM (IBUS1, 100 ms) PLGM_TrSts, byte 6 bit 1: 0 closed, 1 open (the chip filters are opened for it)
    val hatchPos: Int? = null,         // PLGM_LeTrPosn, byte 1: 0-100 %
    val hatchLatch: Int? = null,       // PLGM_TrLtchStsIndcn, byte 4 bits 7-5: 0 latched, 1 half latched, 2 open, 3 initialising
    val hatchAt: Long = 0L,
    val lead: LeadCar? = null,         // the car ahead, from the ADAS object list on IBUS2 (0x33B etc.), with the Oceanfront view's calibration applied
    val others: List<LeadCar> = emptyList(),   // the other objects around the car (not the lead): src = 3
    val leadAt: Long = 0L,
    val laneRadiusM: Double? = null,   // the radius of the lane we are in, from the car's lane camera (0x340 ADAS_LaneCrvt, IBUS2): + = curving left, 0 = straight, null = no lane seen
    val laneAt: Long = 0L,
    val dowRight: Int = 0,             // the same on the right (byte 2 bits 5-3)
    val bsdAt: Long = 0L,              // when 0x315 was last seen (ms), so old values can be ignored
    val uss: List<Int>? = null,        // 16 parking-sensor zones (0x352): rear 0-3, front 4-7, left 8-11, right 12-15; 0 off, 1-8 zone, 9 clear, 15 fault
    val ussAt: Long = 0L,
    val limitMph: Boolean = false,     // true if that limit is in mph, false for km/h (0x311 byte 3 bit 6)
    val hold: Boolean? = null,         // auto hold is holding the car (0x332 on IBUS2, byte 2 bit 2)
    val holdEsp: Boolean? = null,      // ESP is holding the car with brake pressure (0x1B8 on IBUS1, byte 2 bit 0)
    val ready: Boolean? = null,        // READY lamp: ready to drive (0x234 on IBUS1, byte 1 bit 4)
    val capKwh: Double? = null,        // energy left in the HV battery, kWh (0x580 on IBUS2, bytes 6-7, 0.01)
    val cabinC: Double? = null,        // cabin temperature, C (0x582 on IBUS2, byte 0, 0.5 per bit, -48)
    val outsideC: Double? = null,      // outside temperature, C (0x373 on IBUS1, byte 5, 0.5 per bit, -48)
    val solarW: Int? = null,           // solar roof power, W (0x6DD on IBUS1, 10 bits from byte 0)
    val solarAt: Long = 0L,
    val solarLifeKwh: Int? = null,     // BMS_PVIU_EnergyOverall: energy the roof has gathered over the car's life (0x6DD, 24 bits from byte 2; the DBC says kWh)
    val volts12: Double? = null,       // 12V battery voltage (0x507 on IBUS1, bytes 6-7, 0.001 V)
    val soc12: Double? = null,         // 12V battery state of charge, % (0x2AC on IBUS1, byte 0, 0.5)
    val soh12: Double? = null,         // 12V battery state of health, % (0x2AC on IBUS1, byte 1, 0.5)
    val rangeKm: Double? = null,       // estimated range left, km (0x504 on IBUS2, bytes 5-6, 0.1 per bit)
    val rangeEstimated: Boolean = false, // rangeKm is Nova's estimate from the energy left (shown with "≈"), not the car's own
    val beamsOn: Boolean? = null,      // low or high beam on (0x335 byte 5 bits 3-4); the position / daytime lamps do not count: the dashboard theme follows this
    val highBeamOn: Boolean? = null,   // high beam on (0x335 byte 5 bit 3, seen as 0x68 while the stalk is held; the low beam is bit 4, 0x70)
    val headlights: Boolean? = null,   // low beam, high beam or position lamps on (0x335 on IBUS1, byte 5 bits 6-3)
    val lightColor: Int? = null,       // traffic light the car sees ahead: 1 red, 2 amber, 3 green (0x210 on IBUS2); null = none
    val lightDistM: Int? = null,       // distance to it in metres (0x351 on IBUS2, byte 6)
    val brakeBcm: Boolean? = null,     // brake lamp output command (0x335 on IBUS1, byte 5 bit 7)
    val brakeVcu: Boolean? = null,     // stop lamp request from the drive unit (0x234 on IBUS1, byte 1 bit 6)
    val gear: Int? = null,             // 1 P, 2 N, 3 R, 4 D, 6 E, 7 S (0x234 on IBUS1, byte 3 low nibble = VCU_GearSig, valid when byte 2 bits 7-6 = 1)
    val driveMode: Int? = null,        // 0 Earth, 1 Fun, 2 Hyper (0x234 on IBUS1, byte 7 bits 5-3)
    val regenKwh: Double = 0.0,        // energy put back into the battery while moving, this drive (from 0xE9 and 0x318)
    val headingDeg: Double? = null,    // compass heading, degrees from north (0x179 on IBUS1, bytes 2-3, 0.01 per bit)
    val speedKmh: Double? = null,      // vehicle speed, km/h (0x318 on IBUS1, bytes 5-6, 0.1 per bit)
    val climateKw: Double? = null,     // total power the climate system draws, kW (0x1A9 on IBUS2, bytes 2-3)
    val compState: Int? = null,        // heat-pump compressor: 0 standby, 1 working, 2 fault (0x491 on IBUS2, byte 2)
    val compWatts: Double? = null,     // heat-pump compressor power, W (0x491 on IBUS2, bytes 6-7)
    // trip, counted by this app since the last reset (speed from 0x318, power from 0xE9)
    val tripKm: Double = 0.0,          // distance driven
    val tripKwh: Double = 0.0,         // net energy used (regen taken off); idle use counts only while the car is READY
    val tripMoveSecs: Double = 0.0,    // seconds spent moving
    val tripStartMs: Long = 0L,        // when this trip started
    val tripSecs: Double? = null,      // Nova port: the seconds the trip was counted for (NovaFeed); null = since tripStartMs
    val anyDoorOpen: Boolean? = null,  // Nova port: a door, the tailgate or the frunk is open (the car data says only that one is)
    // the car's own trip figures
    val carTripKm: Double? = null,         // trip distance, km (0x5EA on IBUS2, bytes 2-3, 0.1 per bit)
    val carTripWhKm: Int? = null,          // trip average consumption, Wh/km (0x5EA, byte 4 and the top 2 bits of byte 5)
    val carInstKwh100: Double? = null,     // instantaneous consumption, kWh/100 km (0x505 on IBUS2, bytes 2-3, 0.01, offset -100)
    // climate status as the car's A/C unit reports it (0x373), read-only
    val climSeen: Boolean = false,         // at least one 0x373 frame decoded
    val climAc: Boolean = false,
    val climAuto: Boolean = false,
    val climSync: Boolean = false,
    val climHeat: Boolean = false,
    val climAirClean: Boolean = false,
    val climOuterAir: Boolean = false,     // false = recirculating inside air
    val climMaxDefrost: Boolean = false,
    val climFan: Int = 0,                  // 0-7
    val climDrvT: Double? = null,          // driver set temperature, C (null = inactive)
    val climPassT: Double? = null,
    val climDrvMode: Int = 0,              // 1 face, 2 face+foot, 3 foot, 4 foot+window, 5 window
    val climPassMode: Int = 0,             // 1 face, 2 face+foot, 3 foot, 4 foot+window
    val climRearMode: Int = 0,             // 0 rear face, 1 face+foot, 2 foot, 3 cut off
    val climState: Int = 0,                // ECC_CrtSts
    val climAdvice: Int = 0,               // ECC_InfoSysWrmColdDisp: 0 none, 1 natural, 2 cold, 3 hot
    val climFault: Boolean = false,
    val climLimited: Boolean = false,
    val climRemote: Int = 0,               // 0 standby, 1 remote A/C working, 2 fault
    val leftInd: Boolean = false,          // left turn signal lamp lit right now (0x335 byte 4 bit 6; flashes with the car, both sides for hazards)
    val rightInd: Boolean = false,         // right turn signal lamp lit right now (0x335 byte 4 bit 7)
    val rearDefrost: Boolean? = null,      // rear window heater on (0x335 BCM_ReDefrstHeatgCmd, IBUS1), status only
    val wheelHeat: Boolean? = null,        // heated steering wheel on (0x386 BCM_HeatedSteerWhlSt, IBUS1); null = not received
    val packKw: Double? = null,            // battery power, kW, positive = drawing (0xE9 on IBUS2, or 0x2F4 on IBUS1 when 0xE9 is filtered out)
    val seatDrv: Int? = null,              // seat heating level 0 off, 1 low, 2 medium, 3 high (0x518 / 0x512, IBUS1); null = not received
    val seatPass: Int? = null,
    val seatRL: Int? = null,
    val seatRR: Int? = null,
)

class PulseCan(
    private val context: Context,
    private val onStatus: (String) -> Unit,
    @Suppress("UNUSED_PARAMETER") onUpdate: (CanSnapshot) -> Unit,
) {
    // Nova port: BatteryBuddy's CAN reader (the canbridge helper's output parsed and decoded here, frame by frame) follows
    // the sunnypilot "oceanfront-view" project, whose custom licence needs written permission for commercial use. It is
    // NOT in Nova: start() reads nothing, and the Pulse-only values (battery health, 12 V SOH/SOC, ADAS objects, climate
    // and charging state from CAN) stay "--". Nova's own data comes from its read-only OBD reader through NovaFeed. The
    // class keeps BatteryBuddy's names so the rest of the ported dashboard compiles unchanged.
    @Volatile var frames = 0L          // frames received, for the event log (always 0 in Nova)
    /** Safe mode: never touch the CAN chips' filters. Set by the app. (Nothing is touched in Nova either way.) */
    @Volatile var safeMode = false

    /** When a frame last CHANGED on any bus (never, in Nova). */
    @Volatile var lastChangeAt = 0L
        private set

    /** Set by the app: true if the pack current sign is the other way round (see Settings). */
    @Volatile var flipPower = false
    // trip counters (in Nova, NovaFeed counts the trip from Nova's own speed and power; these only survive a rebuild)
    @Volatile private var regenWh = 0.0
    @Volatile private var tripKm = 0.0
    @Volatile private var tripWh = 0.0
    @Volatile private var tripMoveSecs = 0.0
    @Volatile private var tripStartMs = System.currentTimeMillis()

    // the trip counters survive the screen being rebuilt for a layout change (kept in memory for a minute)
    init {
        TripKeep.take(context)?.let { k ->
            regenWh = k.regenWh; tripKm = k.tripKm; tripWh = k.tripWh; tripMoveSecs = k.moveSecs; tripStartMs = k.startMs
        }
    }
    fun saveTrip() { TripKeep.put(context, TripKeep.Data(regenWh, tripKm, tripWh, tripMoveSecs, tripStartMs, System.currentTimeMillis())) }

    /** Start the trip again from zero: regen, distance, energy and time. */
    fun resetDrive() {
        regenWh = 0.0; tripKm = 0.0; tripWh = 0.0; tripMoveSecs = 0.0
        tripStartMs = System.currentTimeMillis()
    }

    companion object {
        private fun present(): Set<String> =
            listOf("can0", "can1", "can2").filter { File("/sys/class/net/$it").exists() }.toSet()

        /** True on a device that has CAN interfaces (the Pulse). */
        fun available(): Boolean = present().isNotEmpty()

        /**
         * Which interface carries which bus. Orange Pi 5 Pro units: IBUS1 = can1, IBUS2 = can2.
         * Radxa Rock 5C units: IBUS1 = can0, IBUS2 = can1.
         */
        fun interfaces(): Pair<String, String> {
            val p = present()
            return if ("can2" in p || "can0" !in p) "can1" to "can2" else "can0" to "can1"
        }
    }

    /** Nova port: the CAN reader is not part of Nova (see above), so nothing is started. */
    fun start() {
        onStatus("The Pulse CAN reader is not part of Driftwood: Pulse-only values stay blank")
    }

    fun stop() {}

    // ---------------------------------------------------------------------------------------------------------------
    // Nova port: every transmit path of the original (charge target 0x610, rear defrost 0x4E, fan / temperature / air
    // direction / buttons 0x530, climate power 0x534, heated wheel and seats 0x528) is REMOVED. Nova never sends anything
    // on the car's CAN bus. The functions stay (same names) so the rest of the ported code compiles unchanged; they only
    // return this message.
    // ---------------------------------------------------------------------------------------------------------------
    fun sendChargeTarget(@Suppress("UNUSED_PARAMETER") soc: Int, @Suppress("UNUSED_PARAMETER") kmh: Double?): String = NOVA_NO_TX
    fun sendRearDefrost(@Suppress("UNUSED_PARAMETER") on: Boolean): String = NOVA_NO_TX
    fun sendFan(@Suppress("UNUSED_PARAMETER") level: Int): String = NOVA_NO_TX
    /** Called when the car never confirmed the heated wheel (never happens in Nova: nothing is sent). */
    var onWheelFail: (() -> Unit)? = null
    fun sendWheelHeat(): String = NOVA_NO_TX
    fun sendClimatePower(@Suppress("UNUSED_PARAMETER") on: Boolean): String = NOVA_NO_TX
    fun sendTemp(@Suppress("UNUSED_PARAMETER") driver: Boolean, @Suppress("UNUSED_PARAMETER") tempC: Double, @Suppress("UNUSED_PARAMETER") sync: Boolean): String = NOVA_NO_TX
    fun sendAirMode(@Suppress("UNUSED_PARAMETER") mode: Int): String = NOVA_NO_TX
    fun sendButton(@Suppress("UNUSED_PARAMETER") kind: Int): String = NOVA_NO_TX
    fun sendSeatHeat(@Suppress("UNUSED_PARAMETER") which: Int, @Suppress("UNUSED_PARAMETER") level: Int): String = NOVA_NO_TX
}

/**
 * A small log of what the app did and how the Pulse was doing, written to the flash with a sync after every line
 * so it survives a hard reset. After a crash, Settings > "Show event log" shows what happened just before.
 */
object EventLog {
    private var file: java.io.File? = null
    private val fmt = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US)

    @Synchronized fun init(ctx: Context) {
        val f = java.io.File(ctx.filesDir, "bb_events.log")
        file = f
        if (f.length() > 1_500_000) try { io.execute { trim(f) } } catch (e: Exception) { /* ignore */ }     // not on the main thread
    }

    @Synchronized private fun trim(f: java.io.File) {
        try { f.writeText(f.readLines().takeLast(8000).joinToString("\n") + "\n") } catch (e: Exception) { /* ignore */ }
    }

    // writes go through one background thread, so logging never waits on storage (and no forced disk sync per line)
    private val io = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "eventlog").apply { isDaemon = true } }
    /** A flush is on its way (only touched on [io]). */
    private var flushing = false

    // the lines go to the file at once, but the system keeps them in memory for up to 30 s, so a restart of the Pulse lost the last seconds of the log.
    // A second after a line is written the file is flushed to the disk, so the log reaches to within a second of a restart.
    // (Nova port: only then, not on a timer: Driftwood's process lives on without a dashboard, and nothing should tick for it.)
    private fun flushSoon() {
        if (flushing) return
        flushing = true
        io.schedule({
            flushing = false
            file?.let { f -> try { java.io.FileOutputStream(f, true).use { it.fd.sync() } } catch (e: Exception) { /* ignore */ } }
        }, 1, java.util.concurrent.TimeUnit.SECONDS)
    }

    fun add(msg: String) {
        val f = file ?: return
        val line = "${stamp()} $msg\n"
        try { io.execute { write(f, line); flushSoon() } } catch (e: Exception) { /* ignore */ }
    }

    // (a lock of its own: whoever logs a line must not wait for the file being read or trimmed)
    private fun stamp(): String = synchronized(fmt) { fmt.format(java.util.Date()) }

    @Synchronized private fun write(f: java.io.File, line: String) {
        try { java.io.FileOutputStream(f, true).use { o -> o.write(line.toByteArray()) } } catch (e: Exception) { /* ignore */ }
    }

    /** Deletes the saved log for good; lines logged afterwards start a fresh file. */
    fun clear() {
        val f = file ?: return
        try { io.submit { }.get(1, java.util.concurrent.TimeUnit.SECONDS) } catch (e: Exception) { }      // let lines already queued land first, so none appear after the wipe
        truncate(f)
        add("log cleared")
    }

    @Synchronized private fun truncate(f: java.io.File) { try { f.writeText("") } catch (e: Exception) { } }

    @Synchronized fun allLines(): List<String> = try { file?.readLines() ?: emptyList() } catch (e: Exception) { emptyList() }

    @Synchronized fun text(maxLines: Int = 4000): String = try {
        file?.readLines()?.takeLast(maxLines)?.joinToString("\n") ?: ""
    } catch (e: Exception) { "" }

    /** Load, free memory and the hottest temperature sensor: what a crash from heat or memory would show. */
    fun system(): String {
        fun rd(p: String) = try { java.io.File(p).readText().trim() } catch (e: Exception) { "" }
        val load = rd("/proc/loadavg").split(" ").take(3).joinToString("/")
        val mem = Regex("MemAvailable:\\s+(\\d+)").find(rd("/proc/meminfo"))?.groupValues?.get(1)?.toLongOrNull()?.div(1024)
        var hot = 0
        try {
            java.io.File("/sys/class/thermal").listFiles()?.filter { it.name.startsWith("thermal_zone") }?.forEach {
                val t = rd(it.path + "/temp").toIntOrNull() ?: 0
                if (t > hot) hot = t
            }
        } catch (e: Exception) { /* ignore */ }
        return "load=$load free=${mem ?: "?"}MB hottest=${if (hot > 1000) hot / 1000 else hot}C"
    }
}


/**
 * Runs commands as root. Android's own su (as on the Pulse) does not accept "su -c cmd" and says
 * "invalid uid/gid '-c'", while Magisk-style su wants exactly that, so a few forms are tried once and the
 * one that gives uid=0 is remembered.
 */
object Root {
    // Nova port: Nova never runs a root shell. This stand-in keeps the original's interface so the ported code compiles,
    // but exec() never starts a process: every root path (chip filters, file search, Pulse process checks) just reports "no root".
    class Result(val ok: Boolean, val out: String, val code: Int, val timedOut: Boolean)

    fun describe(): String = "none (not used in Driftwood)"

    /** Always on in Nova: no root commands at all. */
    @Volatile var blocked = true

    fun exec(@Suppress("UNUSED_PARAMETER") cmd: String, @Suppress("UNUSED_PARAMETER") seconds: Long = 10): Result =
        Result(false, "root is not used in Driftwood", -1, false)

    /** Null if root works, otherwise a sentence saying what is wrong. */
    fun check(): String? = "Root is not used in Driftwood."
}

/** CAN health: the counters the kernel keeps for the two CAN interfaces, and a fuller root report for the settings screen. */
object CanDiag {
    private fun rd(path: String): String = try { File(path).readText().trim() } catch (e: Exception) { "?" }

    /** One line of receive counters per interface. Readable without root, so it is safe to log often. */
    fun quick(): String {
        val (a, b) = PulseCan.interfaces()
        return listOf(a, b).joinToString(" ") { i ->
            val d = "/sys/class/net/$i/statistics/"
            "$i[rx=${rd(d + "rx_packets")} tx=${rd(d + "tx_packets")} drop=${rd(d + "rx_dropped")} err=${rd(d + "rx_errors")} over=${rd(d + "rx_over_errors")} fifo=${rd(d + "rx_fifo_errors")} ${rd("/sys/class/net/$i/operstate")}]"
        }
    }

    /** The full report: interface state and error counters, the chip filters in force, the Pulse's processes. Needs root. */
    fun full(frames: Long, source: String): String {
        val (a, b) = PulseCan.interfaces()
        val p = "/sys/module/mcp251x/parameters"
        val cmd = "for i in $a $b; do echo \"== \$i\"; ip -details -statistics link show \$i 2>&1; done; " +
            "echo; echo '== chip filters (mask0 filter0 mask1 filter1)'; cat $p/rxb_mask_0 $p/rxb_filter_0 $p/rxb_mask_1 $p/rxb_filter_1 2>&1; " +
            "echo; echo '== Pulse processes'; ps -A | grep -i -E 'pulse|oceanlink|ocean' | grep -v grep; " +
            "echo; echo '== CAN totals'; cat /proc/net/can/stats 2>&1 | head -25"
        val r = Root.exec(cmd, 20)
        return "Source: $source\nThis app has received $frames frames.\nCounters: ${quick()}\n\n" + (if (r.ok) r.out else "no root: ${r.out}")
    }
}

/**
 * Holds the trip counters for a moment while the screen is rebuilt (a layout change, or the screen size being switched), so the trip and efficiency do not start
 * again. Kept in memory, and also in a small preferences file in case the whole app is restarted by the system; used only if saved within the last two minutes.
 */
object TripKeep {
    class Data(val regenWh: Double, val tripKm: Double, val tripWh: Double, val moveSecs: Double, val startMs: Long, val savedAt: Long)
    @Volatile private var kept: Data? = null
    private const val WINDOW = 120_000L
    fun put(ctx: Context, d: Data) {
        kept = d
        try {
            ctx.getSharedPreferences("bb_tripkeep", Context.MODE_PRIVATE).edit()
                .putString("regenWh", d.regenWh.toString()).putString("tripKm", d.tripKm.toString()).putString("tripWh", d.tripWh.toString())
                .putString("moveSecs", d.moveSecs.toString()).putLong("startMs", d.startMs).putLong("savedAt", d.savedAt).apply()   // best effort, off the UI thread (no fsync wait)
        } catch (e: Throwable) {}
    }
    fun take(ctx: Context): Data? {
        var d = kept; kept = null
        if (d == null) try {
            val sp = ctx.getSharedPreferences("bb_tripkeep", Context.MODE_PRIVATE)
            if (sp.contains("savedAt")) d = Data(sp.getString("regenWh", "0")!!.toDouble(), sp.getString("tripKm", "0")!!.toDouble(), sp.getString("tripWh", "0")!!.toDouble(),
                sp.getString("moveSecs", "0")!!.toDouble(), sp.getLong("startMs", 0L), sp.getLong("savedAt", 0L))
        } catch (e: Throwable) {}
        try { ctx.getSharedPreferences("bb_tripkeep", Context.MODE_PRIVATE).edit().clear().apply() } catch (e: Throwable) {}
        return if (d != null && System.currentTimeMillis() - d.savedAt < WINDOW) d else null
    }
}


/** The heated wheel button shows what was asked for (red) straight away, while the car's own status (0x386) is awaited; it falls back to the car's status after a few seconds or on a failure. */
object WheelPending {
    @Volatile var want: Boolean? = null
    @Volatile var at = 0L
    fun ask(w: Boolean) { want = w; at = android.os.SystemClock.uptimeMillis() }
    fun clear() { want = null }
    fun on(actual: Boolean?): Boolean {
        val w = want
        if (w != null) {
            if (android.os.SystemClock.uptimeMillis() - at < 7000L && actual != w) return w
            want = null
        }
        return actual == true
    }
}
