package org.oceanlive.nova.icc

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.oceanlive.nova.car.CarKeys
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/** The car's own codes for charging: its state (VCU_CHRGSTS) and which way the power goes (VCU_VEHCHRGDCHGMOD). */
object ChargeCodes {
    /** Whether they were compared with a car at the cable (docs/vhal-confirmed.md); until then what is said by them is marked (OwnerPreview.tellsGuess). */
    const val CONFIRMED = false

    // the state
    const val AC = 2
    const val DC = 3
    const val FINISHED = 4
    const val ERROR = 5
    val STATES = mapOf(0 to "Not charging", 1 to "Plugged in, not charging", AC to "Charging (AC)", DC to "Charging (DC)", FINISHED to "Finished", ERROR to "Error")

    // the way the power goes
    const val OUT = 2
    const val OTHER_CAR = 3
    const val TRUNK = 5
    val MODES = mapOf(1 to "In (DC)", OUT to "Out of the charge port", OTHER_CAR to "To another car", 4 to "In (AC)", TRUNK to "Trunk outlet")

    /** How often the car charged slow and fast, by the names of its two counters. */
    const val SLOW_COUNT = "FISKER_BUS2_VCU_SCCHRGCNT"
    const val FAST_COUNT = "FISKER_BUS2_VCU_FCCHRGCNT"

    /** The two counters, read now (off the main thread): slow, fast; null unless both answer. */
    fun counts(read: (List<VhalProps.Prop>) -> List<VhalBridge.Result> = { VhalBridge.readBatch(it) }): Pair<Int, Int>? {
        val res = read(listOf(SLOW_COUNT, FAST_COUNT).map { VhalProps.byName.getValue(it) })
        val n = res.map { r -> (r as? VhalBridge.Result.Ok)?.value?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..1e6 }?.roundToInt() }
        return (n.getOrNull(0) ?: return null) to (n.getOrNull(1) ?: return null)
    }
}

/**
 * The car's live data through the owner's VHAL bridge (VhalBridge.kt), for the whole app: Home, Battery, Charge, Car,
 * Climate and Quick settings read it from [LiveCarData.values] (ui/LiveCar.kt plugs it in).
 *
 * Read-only: every reading is an entry of [VhalProps] (the non-forbidden list), read through [VhalBridge.read] only
 * (paced, never on the main thread). Nothing about driving, brakes, steering, driver assistance, the drive motors,
 * crashes or updates. Nothing is ever written from here.
 *
 * Without the bridge (every car but the owner's) the poller finds [VhalBridge.available] false, publishes nothing and
 * every screen shows what it showed before.
 *
 * Only screens use it, and only while one is shown: the polling stops when no screen watches. The code without a
 * screen (NavEnergy, RoutePlanner, AbrpLink, TripLog, VoiceActions) keeps reading Hub.signals on purpose, since it can
 * run when no screen is open and these values would be missing or old then. What it needs comes from BackgroundCar.kt, which
 * takes this reading's values ([LiveCarData.latest]) while a screen watches.
 *
 * Confidence: [Confidence.CONFIRMED] only for what docs/vhal-confirmed.md records; [Confidence.FISKER] when the name,
 * unit and scale were observed on the car; [Confidence.GUESS] for the rest, including any reading whose scale or
 * codes haven't been observed yet.
 */
object LiveCatalog {
    enum class Group(val title: String) {
        BATTERY("Battery"), CHARGING("Charging"), ENERGY("Range and trip"), CLIMATE("Climate"),
        BODY("Windows and doors"), TELEMATICS("Connection and clock"),
    }

    /** How sure we are of a reading's meaning and scale. [GUESS] readings show an "unconfirmed" hint. */
    enum class Confidence { CONFIRMED, FISKER, GUESS }

    /** How a raw value becomes a number and words. */
    sealed interface Kind

    /** A number: [valid] on the raw value, then [map] (scaling, clamping), shown with [decimals] and the unit or [text]. */
    class Num(val decimals: Int = 0, val valid: (Double) -> Boolean = { true }, val map: (Double) -> Double = { it },
              val text: ((Double) -> String)? = null) : Kind

    /** What a [Mapped] value outside its map becomes. */
    enum class Other { CODE, INVALID, TEXT }

    /**
     * A code with names. [levels]: the number for a code (else the code itself). Outside the map: "code N" ([Other.CODE]),
     * invalid ([Other.INVALID]), or [otherText] with [otherLevel] ([Other.TEXT]).
     */
    class Mapped(val names: Map<Int, String>, val levels: Map<Int, Double> = emptyMap(), val other: Other = Other.CODE,
                 val otherText: String = "", val otherLevel: Double = 0.0) : Kind

    /** On when the raw value is 1 (or any non-zero with [nonZero]); 1.0 / 0.0. */
    class OnOff(val on: String = "On", val off: String = "Off", val nonZero: Boolean = false) : Kind

    /** A window's position as % open: [full] raw = fully down; [reversed]: raw [full] = closed, 0 = fully down. */
    class Window(val full: Double, val reversed: Boolean = false, val maxRaw: Double = 100.0) : Kind

    /** A small window's position as % open, on the scale this car has ([glassScale]), whose open end is [down] where 0 is closed; the car's own number while that isn't known. */
    class Glass(val down: Double) : Kind
    /** Which scale this car's small windows have: what it has shown so far (icc/OpenWatch.kt). */
    @Volatile var glassScale: () -> OpenParts.Scale? = { OpenWatch.seenScale() }

    /** Minutes, shown "1 h 25 min"; [invalid] codes mean "not known". */
    class Minutes(val invalid: Set<Int>) : Kind

    const val FAST = 1          // every tick (2 s)
    const val NORMAL = 5        // every 10 s
    const val SLOW = 30         // every minute

    data class Reading(
        val prop: String, val group: Group, val label: String, val unit: String, val confidence: Confidence, val kind: Kind,
        val every: Int = NORMAL,
        /** Shown in lists (helpers such as the "valid" flags are read but not listed on their own). */
        val listed: Boolean = true,
    ) {
        val unconfirmed: Boolean get() = confidence == Confidence.GUESS
    }

    const val DASH = "—"

    private val G = Confidence.GUESS
    private val F = Confidence.FISKER
    private val C = Confidence.CONFIRMED
    private fun pct(v: Double) = v in 0.0..100.0
    private val dead16 = setOf(65535.0)
    private val doorNames = mapOf(0 to "Closed", 1 to "Open")

    val ALL: List<Reading> = listOf(
        // ---- battery ----
        Reading("FISKER_BUS1_BMS_BAT_SOC_USABLE", Group.BATTERY, "Battery (usable)", "%", F, Num(0, ::pct), NORMAL),
        Reading("FISKER_BUS1_BMS_PWRBATTRMNGCPSOC", Group.BATTERY, "Battery (as the car shows it)", "%", F,
            Num(0, ::pct, map = { it.toInt().toDouble() }), NORMAL),
        Reading("FISKER_BUS1_BMS_BAT_ACTUAL_PACK_CAPACITY", Group.BATTERY, "Reported pack energy", "kWh", F, Num(1, { it > 0 }), SLOW),
        Reading("FISKER_BUS2_VCU_PWRBATTAVLEGY", Group.BATTERY, "Energy left in pack", "kWh", G, Num(1, { it >= 0 && it < 6553.5 }), NORMAL),
        Reading("FISKER_BUS2_BMS_BAT_HVMEASURE_V_PACK", Group.BATTERY, "Pack voltage", "V", G, Num(0, { it > 0 && it <= 1000 }), NORMAL),
        Reading("FISKER_BUS2_BMS_BAT_HVMEASURE_CURRENT", Group.BATTERY, "Pack current", "A", G, Num(0, { kotlin.math.abs(it) <= 2000 }), FAST),
        // in watts, above 0 while the car uses it: 2575 beside 6.7 A in Park (owner, 2026-12-27)
        Reading("FISKER_BUS1_BMS_BAT_MEASURE_POWER", Group.BATTERY, "Pack power", "kW", C, Num(1, { kotlin.math.abs(it) <= 1_000_000 }, map = { it / 1000 }), FAST),
        Reading("FISKER_BUS1_BMS_BATTAVRGT", Group.BATTERY, "Pack temperature (average)", "°C", G, Num(0, { it != 255.0 }), SLOW),
        Reading("FISKER_BUS1_BMS_BAT_BUS_MEASURE_TEMPERATURE", Group.BATTERY, "Pack busbar temperature", "°C", G, Num(0, { it != 255.0 }), SLOW),
        Reading("FISKER_BUS1_IBS_STATEOFCHARGE", Group.BATTERY, "12 V battery charge", "%", F, Num(0, ::pct), SLOW),
        Reading("FISKER_BUS1_AMP_INTVOLT", Group.BATTERY, "12 V supply (at the amplifier)", "V", F, Num(1, { it > 0 && it <= 20 }), SLOW),
        Reading("FISKER_BUS1_VCU_BATTVOLT", Group.BATTERY, "12 V battery voltage", "V", G, Num(1, { it > 0 && it <= 20 }), NORMAL),

        // ---- charging ----
        Reading("FISKER_BUS2_VCU_CHRGSTS", Group.CHARGING, "Charging state", "", F, Mapped(ChargeCodes.STATES), FAST),
        Reading("FISKER_BUS2_VCU_VEHCHRGDCHGMOD", Group.CHARGING, "Charge / discharge mode", "", F, Num(0, { it in 0.0..6.0 }, text = { m -> ChargeCodes.MODES[m.toInt()] ?: "mode ${m.toInt()}" }), NORMAL),
        // signed: + = into the battery (charging), - = out (another owner's CAN captures)
        Reading("FISKER_BUS1_VCU_HVBATTACTPWR", Group.CHARGING, "Charging power", "kW", F, Num(1), FAST),
        Reading("FISKER_BUS2_VCU_VEHCRTCHRGENDSOC", Group.CHARGING, "Charge limit", "%", F, Num(0, ::pct), NORMAL),
        Reading("FISKER_BUS2_BMS_RMCHRGTI_TRGTSOC", Group.CHARGING, "Time to charge limit", "min", G, Minutes(setOf(65535, 1023)), NORMAL),
        Reading("FISKER_BUS2_BMS_RMCHRGTI_FULLCHRG", Group.CHARGING, "Time to full", "min", G, Minutes(setOf(65535, 1023)), NORMAL),
        Reading("FISKER_BUS1_VCU_CHRGMODVEHTOTCHRGEGY", Group.CHARGING, "Energy added this session", "kWh", F, Num(1, { it >= 0 }), NORMAL),
        Reading("FISKER_BUS2_VCU_MILGCHRGRATE_ADD", Group.CHARGING, "Range added per hour", "km/h", G, Num(0, { it >= 0 && it < 6553.5 }), NORMAL),
        Reading("FISKER_BUS2_VCU_MILGCHRG_ADD", Group.CHARGING, "Range added", "km", G, Num(0, { it >= 0 && it !in dead16 }), NORMAL),
        Reading("FISKER_BUS2_VCU_CHRGPWRLIM", Group.CHARGING, "Charging power limit", "", G, Num(0), SLOW),
        // 2 = fully connected (AC or DC); 1 and 0 = not plugged in (another owner's CAN captures); 3 / 4 = the V2V / V2L
        // adapter (not a charging cable). 1.0 = plugged in.
        Reading("FISKER_BUS2_VCU_CHRGGUNSTRT", Group.CHARGING, "Charge cable", "", G,
            Mapped(mapOf(0 to "Not plugged in", 1 to "Not plugged in", 2 to "Plugged in", 3 to "V2V adapter", 4 to "V2L adapter"),
                mapOf(0 to 0.0, 1 to 0.0, 2 to 1.0, 3 to 0.0, 4 to 0.0)), NORMAL),
        // on a DC charger the reading above can stay at "not plugged in": the car's charge-connection lamp says it too (see resolve)
        Reading(ChargeStartStop.CONNECT_LAMP, Group.CHARGING, "Charger connected", "", G, OnOff("Yes", "No", nonZero = true), NORMAL, listed = false),

        // ---- range and trip ----
        Reading("FISKER_BUS2_VCU_DRVGMILG", Group.ENERGY, "Range", "km", F, Num(0, { it >= 0 && it < 6553.5 }), NORMAL),
        Reading("FISKER_BUS2_VCU_DRVRNGVLD", Group.ENERGY, "Range valid", "", F, OnOff("Yes", "No"), NORMAL, listed = false),
        Reading("FISKER_BUS1_VCU_TRIPMILG", Group.ENERGY, "Trip distance", "km", F, Num(1, { it >= 0 }), NORMAL),
        Reading("FISKER_BUS1_VCU_NOTCHRGMODVEHDRVCNSEEGY", Group.ENERGY, "Trip energy used", "kWh", F, Num(1, { it >= 0 }), NORMAL),
        // The car's own figure has no known scale: the row shows trip energy / trip distance instead (see resolve).
        Reading("FISKER_BUS1_VCU_TRIPAVGEGYCONSMD", Group.ENERGY, "Trip average consumption", "kWh/100 km", F, Num(0, { it !in dead16 }), NORMAL),
        Reading("FISKER_BUS2_VCU_INSNTEGYCNSE", Group.ENERGY, "Consumption now", "kWh/100 km", G, Num(1, { it >= 0 && it < 6553.5 }), NORMAL),
        Reading("FISKER_BUS2_VCU_SUBTOLEGYCNSE", Group.ENERGY, "Total energy used", "kWh", G, Num(1, { it >= 0 }), SLOW),

        // ---- climate ----
        Reading("FISKER_BUS1_ECC_OUTDT", Group.CLIMATE, "Outside temperature", "°C", F, Num(0), SLOW),
        Reading("FISKER_BUS1_ECC_OUTDTVLD", Group.CLIMATE, "Outside temperature valid", "", F, OnOff("Yes", "No", nonZero = true), SLOW, listed = false),
        Reading("FISKER_BUS1_ECC_DRVRTSETSTS", Group.CLIMATE, "Driver set temperature", "°C", G,
            Num(1, { it in 17.5..32.5 }), FAST),
        Reading("FISKER_BUS1_ECC_PASSTSETSTS", Group.CLIMATE, "Passenger set temperature", "°C", G,
            Num(1, { it in 17.5..32.5 }), FAST),
        Reading("FISKER_BUS1_ECC_WINDSPDSTS", Group.CLIMATE, "Fan", "", F,
            Num(0, { it in 0.0..7.0 }, text = { if (it == 0.0) "Off" else "${it.toInt()} of 7" }), FAST),
        Reading("FISKER_BUS1_ECC_ACSTS", Group.CLIMATE, "A/C", "", F, OnOff(), FAST),
        Reading("FISKER_BUS1_ECC_AUTOSTS", Group.CLIMATE, "Auto climate", "", F, OnOff(), FAST),
        Reading("FISKER_BUS1_ECC_CIRCSTS", Group.CLIMATE, "Recirculation", "", F, OnOff("Fresh air", "Recirculating"), FAST),
        Reading("FISKER_BUS1_ECC_ICCSYSSWTCMDFB", Group.CLIMATE, "Climate on", "", F, OnOff(), NORMAL),
        Reading("FISKER_BUS1_ECC_SYNCSTS", Group.CLIMATE, "Temperatures linked", "", F, OnOff("Linked", "Separate"), NORMAL),
        Reading("FISKER_BUS1_ECC_MAXFRNTDEFRST", Group.CLIMATE, "Front defrost", "", F, OnOff(), FAST),
        Reading("FISKER_BUS1_BCM_REDEFRSTHEATGCMD", Group.CLIMATE, "Rear defrost", "", F, OnOff(), FAST),
        Reading("FISKER_BUS1_ECC_DRVRAIROUTLMOD", Group.CLIMATE, "Air direction", "", F, Mapped(mapOf(0 to "None", 1 to "Face",
            2 to "Face and feet", 3 to "Feet", 4 to "Feet and windscreen", 5 to "Windscreen"), other = Other.INVALID), NORMAL),
        // assumed order (not yet traced or checked on the car): 4 = off, 3 = low, 2 = medium, 1 = high
        Reading("FISKER_BUS1_DSMC_DRVRSEATHEATGSTS", Group.CLIMATE, "Driver seat heat", "", G, seatHeat(), NORMAL),
        Reading("FISKER_BUS1_PSM_PASSSEATHEATGSTS", Group.CLIMATE, "Passenger seat heat", "", G, seatHeat(), NORMAL),
        Reading("FISKER_BUS1_BCM_HEATEDSTEERWHLST", Group.CLIMATE, "Steering wheel heat", "", F,
            Mapped(mapOf(0 to "Off", 1 to "On"), other = Other.INVALID), NORMAL),
        Reading("FISKER_BUS2_ECC_PARTICLECONC", Group.CLIMATE, "Cabin particles (PM2.5)", "µg/m³", G, Num(0, { it >= 0 && it !in dead16 }), NORMAL),
        Reading("FISKER_BUS1_ECC_PARTICLECONCVLD", Group.CLIMATE, "Cabin particles valid", "", G, OnOff("Yes", "No", nonZero = true), NORMAL, listed = false),
        Reading("FISKER_BUS1_ECC_AIRCLNSTS", Group.CLIMATE, "Air purifier", "", G, OnOff(), NORMAL),

        // ---- windows and doors ----
        Reading("FISKER_BUS2_BCM_AP_FL_LEFRNTWINPOSNINFO", Group.BODY, "Front left window", "%", C, Window(96.5), NORMAL),
        Reading("FISKER_BUS2_BCM_AP_FL_RIFRNTWINPOSNINFO", Group.BODY, "Front right window", "%", C, Window(96.5), NORMAL),
        Reading("FISKER_BUS2_BCM_AP_FL_LEREWINPOSNINFO", Group.BODY, "Rear left window", "%", C, Window(96.5), NORMAL),
        Reading("FISKER_BUS2_BCM_AP_FL_RIREWINPOSNINFO", Group.BODY, "Rear right window", "%", C, Window(96.5), NORMAL),
        // cars have two scales for these three: the one this car showed (OpenParts.Scale), the bare number until it did
        Reading("FISKER_BUS2_BCM_AP_TL_LEREWINPOSNINFO", Group.BODY, "Left doggy window", "%", C, Glass(OpenParts.ZERO_DOWN), NORMAL),
        Reading("FISKER_BUS2_BCM_AP_TL_LEREWINSTS", Group.BODY, "Left doggy window, status", "", G, Num(0), NORMAL, listed = false),
        Reading("FISKER_BUS2_BCM_AP_TL_RIREWINPOSNINFO", Group.BODY, "Right doggy window", "%", C, Glass(OpenParts.ZERO_DOWN), NORMAL),
        Reading("FISKER_BUS2_BCM_AP_TL_RIREWINSTS", Group.BODY, "Right doggy window, status", "", G, Num(0), NORMAL, listed = false),
        Reading("FISKER_BUS2_BCM_AP_RW_WINPOSNINFO", Group.BODY, "Tailgate glass", "%", C, Glass(OpenParts.TAILGATE_DOWN), NORMAL),
        Reading("FISKER_BUS1_BCM_DRFRNTDOORSTS", Group.BODY, "Driver door", "", C, Mapped(doorNames), NORMAL),
        Reading("FISKER_BUS1_BCM_PASFRNTDOORSTS", Group.BODY, "Passenger door", "", C, Mapped(doorNames), NORMAL),
        Reading("FISKER_BUS1_BCM_LEREDOORSTS", Group.BODY, "Rear left door", "", C, Mapped(doorNames), NORMAL),
        Reading("FISKER_BUS1_BCM_RIREDOORSTS", Group.BODY, "Rear right door", "", C, Mapped(doorNames), NORMAL),
        Reading("FISKER_BUS1_BCM_CENLOCKSWTSTS", Group.BODY, "Central locking", "", C, Mapped(mapOf(0 to "Locked", 1 to "Unlocked")), NORMAL),

        // ---- connection and clock ----
        Reading("FISKER_BUS1_TBOX_4GSIGIND", Group.TELEMATICS, "Mobile signal", "", F, Mapped(mapOf(1 to "Weak", 2 to "Good", 3 to "Full"),
            levels = mapOf(1 to 1.0, 2 to 2.0, 3 to 3.0), other = Other.TEXT, otherText = "No signal"), SLOW),
        Reading("FISKER_BUS1_TBOX_CONN_TYP", Group.TELEMATICS, "Network type", "", G, Mapped(mapOf(1 to "3G", 2 to "4G", 5 to "5G", 6 to "5G", 7 to "5G"),
            other = Other.TEXT, otherText = "None", otherLevel = 0.0), SLOW),
        Reading("FISKER_BUS1_TBOX_WIFI_CONNECTSTS", Group.TELEMATICS, "Car Wi-Fi", "", G, OnOff("Connected", "Not connected"), SLOW),
        Reading("FISKER_BUS1_TBOX_WIFI_CONNECTSTRGTHSTS", Group.TELEMATICS, "Car Wi-Fi strength", "", G, Num(0), SLOW),
        // the clock: hour and minute together in one row, the date in another (see resolve)
        Reading("FISKER_BUS1_TBOX_CRTTI_HR", Group.TELEMATICS, "Car clock", "", F, Num(0, { it in 0.0..23.0 }), NORMAL),
        Reading("FISKER_BUS1_TBOX_CRTTI_MINS", Group.TELEMATICS, "Car clock minute", "", F, Num(0, { it in 0.0..59.0 }), NORMAL, listed = false),
        Reading("FISKER_BUS1_TBOX_CRTTI_DAY", Group.TELEMATICS, "Car date", "", G, Num(0, { it in 1.0..31.0 }), SLOW),
        Reading("FISKER_BUS1_TBOX_CRTTI_MTH", Group.TELEMATICS, "Car date month", "", G, Num(0, { it in 1.0..12.0 }), SLOW, listed = false),
        Reading("FISKER_BUS1_TBOX_CRTTI_YR", Group.TELEMATICS, "Car date year", "", G, Num(0, { it >= 0 }), SLOW, listed = false),
        // for what is open on the car (OpenParts)
        Reading(OpenParts.Part.TRUNK.prop, Group.BODY, "Trunk", "", C, Mapped(doorNames), NORMAL),
        Reading(OpenParts.Part.ROOF.prop, Group.BODY, "Roof", "%", C, Window(100.0), NORMAL),
    )

    /** Whether [r] is shown as a guess: its meaning, or that of its codes, wasn't compared with a car yet. */
    fun marked(r: Reading): Boolean = r.unconfirmed || (r.prop == CHARGE_STATE || r.prop == CHARGE_MODE) && org.oceanlive.nova.OwnerPreview.tellsGuess(ChargeCodes.CONFIRMED)

    private fun seatHeat() = Mapped(mapOf(4 to "Off", 3 to "Level 1", 2 to "Level 2", 1 to "Level 3"),
        levels = mapOf(4 to 0.0, 3 to 1.0, 2 to 2.0, 1 to 3.0), other = Other.INVALID)

    val byProp: Map<String, Reading> = ALL.associateBy { it.prop }
    fun inGroup(g: Group): List<Reading> = ALL.filter { it.group == g && it.listed }

    // names used by the screens
    const val SOC_USABLE = "FISKER_BUS1_BMS_BAT_SOC_USABLE"
    const val SOC_SHOWN = "FISKER_BUS1_BMS_PWRBATTRMNGCPSOC"
    const val CAPACITY = "FISKER_BUS1_BMS_BAT_ACTUAL_PACK_CAPACITY"
    const val PACK_V = "FISKER_BUS2_BMS_BAT_HVMEASURE_V_PACK"
    const val PACK_A = "FISKER_BUS2_BMS_BAT_HVMEASURE_CURRENT"
    const val PACK_KW = "FISKER_BUS1_BMS_BAT_MEASURE_POWER"
    const val PACK_TEMP = "FISKER_BUS1_BMS_BATTAVRGT"
    const val V12_SOC = "FISKER_BUS1_IBS_STATEOFCHARGE"
    const val V12_VOLTS = "FISKER_BUS1_VCU_BATTVOLT"
    const val V12_AMP = "FISKER_BUS1_AMP_INTVOLT"
    const val CHARGE_STATE = "FISKER_BUS2_VCU_CHRGSTS"
    const val CHARGE_MODE = "FISKER_BUS2_VCU_VEHCHRGDCHGMOD"
    const val CHARGE_KW = "FISKER_BUS1_VCU_HVBATTACTPWR"
    const val CHARGE_LIMIT = "FISKER_BUS2_VCU_VEHCRTCHRGENDSOC"
    const val TIME_TO_LIMIT = "FISKER_BUS2_BMS_RMCHRGTI_TRGTSOC"
    const val TIME_TO_FULL = "FISKER_BUS2_BMS_RMCHRGTI_FULLCHRG"
    const val CHARGE_ADDED = "FISKER_BUS1_VCU_CHRGMODVEHTOTCHRGEGY"
    const val RANGE_ADDED = "FISKER_BUS2_VCU_MILGCHRG_ADD"
    const val CABLE = "FISKER_BUS2_VCU_CHRGGUNSTRT"
    const val RANGE = "FISKER_BUS2_VCU_DRVGMILG"
    const val RANGE_VALID = "FISKER_BUS2_VCU_DRVRNGVLD"
    const val TRIP_KM = "FISKER_BUS1_VCU_TRIPMILG"
    const val TRIP_KWH = "FISKER_BUS1_VCU_NOTCHRGMODVEHDRVCNSEEGY"
    const val TRIP_AVG = "FISKER_BUS1_VCU_TRIPAVGEGYCONSMD"
    const val OUTSIDE = "FISKER_BUS1_ECC_OUTDT"
    const val OUTSIDE_VALID = "FISKER_BUS1_ECC_OUTDTVLD"
    const val DRIVER_SET = "FISKER_BUS1_ECC_DRVRTSETSTS"
    const val PASSENGER_SET = "FISKER_BUS1_ECC_PASSTSETSTS"
    const val FAN = "FISKER_BUS1_ECC_WINDSPDSTS"
    const val PARTICLES = "FISKER_BUS2_ECC_PARTICLECONC"
    const val PARTICLES_VALID = "FISKER_BUS1_ECC_PARTICLECONCVLD"
    const val CLOCK_HR = "FISKER_BUS1_TBOX_CRTTI_HR"
    const val CLOCK_MIN = "FISKER_BUS1_TBOX_CRTTI_MINS"
    const val DATE_DAY = "FISKER_BUS1_TBOX_CRTTI_DAY"
    const val DATE_MTH = "FISKER_BUS1_TBOX_CRTTI_MTH"
    const val DATE_YR = "FISKER_BUS1_TBOX_CRTTI_YR"

    val WINDOWS = listOf("FISKER_BUS2_BCM_AP_FL_LEFRNTWINPOSNINFO", "FISKER_BUS2_BCM_AP_FL_RIFRNTWINPOSNINFO",
        "FISKER_BUS2_BCM_AP_FL_LEREWINPOSNINFO", "FISKER_BUS2_BCM_AP_FL_RIREWINPOSNINFO",
        "FISKER_BUS2_BCM_AP_TL_LEREWINPOSNINFO", "FISKER_BUS2_BCM_AP_TL_RIREWINPOSNINFO")
    val DOORS = listOf("FISKER_BUS1_BCM_DRFRNTDOORSTS", "FISKER_BUS1_BCM_PASFRNTDOORSTS", "FISKER_BUS1_BCM_LEREDOORSTS",
        "FISKER_BUS1_BCM_RIREDOORSTS")

    /** The status reading that shows each climate control's state (ui/ClimateControls.kt). */
    val CLIMATE_STATUS: Map<ClimateControl.Control, String> = mapOf(
        ClimateControl.Control.AC to "FISKER_BUS1_ECC_ACSTS",
        ClimateControl.Control.AUTO to "FISKER_BUS1_ECC_AUTOSTS",
        ClimateControl.Control.RECIRC to "FISKER_BUS1_ECC_CIRCSTS",
        ClimateControl.Control.FRONT_DEFROST to "FISKER_BUS1_ECC_MAXFRNTDEFRST",
        ClimateControl.Control.REAR_DEFROST to "FISKER_BUS1_BCM_REDEFRSTHEATGCMD",
        ClimateControl.Control.WHEEL_HEAT to "FISKER_BUS1_BCM_HEATEDSTEERWHLST",
        ClimateControl.Control.DRIVER_SEAT_HEAT to "FISKER_BUS1_DSMC_DRVRSEATHEATGSTS",
        ClimateControl.Control.PASSENGER_SEAT_HEAT to "FISKER_BUS1_PSM_PASSSEATHEATGSTS",
        ClimateControl.Control.FAN to FAN,
        // airflow mode: the climate module's reading follows ICC_DRVRBLOWMODREQ 1..5 (docs/vhal-confirmed.md)
        ClimateControl.Control.AIRFLOW to ClimateControl.AIRFLOW_DRIVER_STATUS,
    )

    // ---- pure conversion ----

    /** A converted reading: [number] null when the raw value is invalid (then [text] is [DASH]). */
    data class Converted(val number: Double?, val text: String)

    private fun fmt(v: Double, decimals: Int): String = String.format(Locale.ROOT, "%.${decimals}f", v)

    /** "31%", "21.5°C", "398 V", "12.4 kWh": no space before % and °. */
    fun withUnit(n: String, unit: String): String = when {
        unit.isEmpty() -> n
        unit.startsWith("%") || unit.startsWith("°") -> n + unit
        else -> "$n $unit"
    }

    /** "1 h 25 min", "40 min". */
    fun minutesText(m: Int): String = if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"

    private fun open(percent: Double): Converted {
        val pc = percent.coerceIn(0.0, 100.0)
        val whole = pc.roundToInt()
        return Converted(pc, when { whole <= 0 -> "Closed"; whole >= 100 -> "Fully open"; else -> "$whole% open" })
    }

    /** Pure: [raw] (the bridge's value text) for [r]. Invalid, unreadable or missing -> (null, [DASH]). */
    fun convert(r: Reading, raw: String?): Converted {
        val bad = Converted(null, DASH)
        val v = raw?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return bad
        return when (val k = r.kind) {
            is Num -> {
                if (!k.valid(v)) bad else {
                    val n = k.map(v)
                    Converted(n, k.text?.invoke(n) ?: withUnit(fmt(n, k.decimals), r.unit))
                }
            }
            is Mapped -> {
                val code = v.toInt()
                if (code.toDouble() != v) return bad
                val name = k.names[code]
                when {
                    name != null -> Converted(k.levels[code] ?: code.toDouble(), name)
                    k.other == Other.CODE -> Converted(code.toDouble(), "code $code")
                    k.other == Other.TEXT -> Converted(k.otherLevel, k.otherText)
                    else -> bad
                }
            }
            is OnOff -> {
                val on = if (k.nonZero) v != 0.0 else v == 1.0
                Converted(if (on) 1.0 else 0.0, if (on) k.on else k.off)
            }
            is Window -> {
                if (v < 0 || v > k.maxRaw) bad else {
                    open((if (k.reversed) (k.full - v) / k.full else v / k.full) * 100)
                }
            }
            is Glass -> if (v < 0 || v > 130) bad else when (val scale = glassScale()) {
                null -> Converted(v, fmt(v, 1))
                else -> OpenParts.glass(v, scale, k.down)?.let(::open) ?: bad
            }
            is Minutes -> {
                val m = v.toInt()
                if (m < 0 || m in k.invalid) bad else Converted(m.toDouble(), minutesText(m))
            }
        }
    }

    /** Pure: the text for [r] and [raw]; [DASH] when invalid. */
    fun format(r: Reading, raw: String?): String = convert(r, raw).text

    private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    /**
     * Pure: what depends on more than one reading: the range only while the car says it is valid, the outside
     * temperature and the particles only with their valid flags, the charge cable also from the connection lamp (DC),
     * the clock's hour and minute in one row, the date's day, month and year in one, and the trip average worked out
     * from the trip's energy and distance.
     */
    fun resolve(values: Map<String, LiveCarData.Value>): Map<String, LiveCarData.Value> {
        val out = values.toMutableMap()
        fun invalidate(name: String) { out[name]?.let { out[name] = it.copy(number = null, text = DASH) } }
        fun flag(name: String): Double? = values[name]?.number
        if (RANGE in out && flag(RANGE_VALID) != 1.0) invalidate(RANGE)
        if (OUTSIDE in out && flag(OUTSIDE_VALID) != 1.0) invalidate(OUTSIDE)
        if (PARTICLES in out && flag(PARTICLES_VALID) != 1.0) invalidate(PARTICLES)
        // "not plugged in" only while the lamp doesn't say otherwise; an adapter (V2V, V2L) stays what it is
        out[CABLE]?.let { c ->
            val code = c.raw.trim().toDoubleOrNull()
            if ((code == 0.0 || code == 1.0) && flag(ChargeStartStop.CONNECT_LAMP) == 1.0) out[CABLE] = c.copy(number = 1.0, text = "Plugged in")
        }
        out[CLOCK_HR]?.let { h ->
            val hr = h.number; val min = values[CLOCK_MIN]?.number
            out[CLOCK_HR] = if (hr == null || min == null) h.copy(number = null, text = DASH)
                else h.copy(text = String.format(Locale.ROOT, "%02d:%02d", hr.toInt(), min.toInt()))
        }
        out[DATE_DAY]?.let { d ->
            val day = d.number; val mth = values[DATE_MTH]?.number; val yr = values[DATE_YR]?.number
            out[DATE_DAY] = if (day == null || mth == null) d.copy(number = null, text = DASH) else {
                val year = yr?.toInt()?.let { if (it < 100) 2000 + it else it }?.takeIf { it in 2000..2100 }
                d.copy(text = "${day.toInt()} ${MONTHS[mth.toInt() - 1]}" + (year?.let { " $it" } ?: ""))
            }
        }
        out[TRIP_AVG]?.let { a ->
            val km = values[TRIP_KM]?.number; val kwh = values[TRIP_KWH]?.number
            out[TRIP_AVG] = if (km != null && kwh != null && km >= 1.0) {
                val per100 = kwh / km * 100
                a.copy(number = per100, text = withUnit(fmt(per100, 1), "kWh/100 km"))
            } else a.copy(number = null, text = DASH)
        }
        return out
    }

    /**
     * Pure: the head unit's / OBD's signals with the car's own live values in their place where they are valid
     * (battery %: the figure the car's own screen shows, as the head unit's is; range; outside temperature). Everything else, and every value the bridge doesn't give, stays as it was.
     */
    fun overlay(signals: Map<String, Double>, live: Map<String, LiveCarData.Value>): Map<String, Double> {
        if (live.isEmpty()) return signals
        val out = signals.toMutableMap()
        (live[SOC_SHOWN]?.number ?: live[SOC_USABLE]?.number)?.let { out[CarKeys.SOC] = it }
        live[RANGE]?.number?.let { out[CarKeys.RANGE_KM] = it; out.remove(CarKeys.RANGE_ESTIMATED) }
        live[OUTSIDE]?.number?.let { out[CarKeys.OUTSIDE_C] = it }
        return out
    }

    /** Pure: the readings of [group] that have a value, in catalog order (for the screens' lists); not the roof's where it can't open ([roof] false). */
    fun present(group: Group, live: Map<String, LiveCarData.Value>, roof: Boolean = true): List<Pair<Reading, LiveCarData.Value>> =
        inGroup(group).filter { roof || it.prop != OpenParts.Part.ROOF.prop }.mapNotNull { r -> live[r.prop]?.let { r to it } }
}

/**
 * The live readings of [LiveCatalog.ALL], polled every [TICK_MS] through [VhalBridge.read] on a background thread
 * while the app's UI is in front and at least one screen watches (ui/LiveCar.kt subscribes on the screen's ON_START
 * and lets go on ON_STOP). With no screen watching it keeps going for [GRACE_MS] (moving between tabs), then stops.
 */
object LiveCarData {
    const val TICK_MS = 2_000L
    const val GRACE_MS = 10_000L
    /** How long the bridge may be missing before the values are cleared (longer than one failed socket's 30 s). */
    const val ABSENT_MS = 60_000L

    /** One reading: [number] (converted; null when invalid), its words, and when it was read ([at], [Engine]'s clock). */
    data class Value(val raw: String, val number: Double?, val text: String, val at: Long) {
        fun ageMs(now: Long): Long = now - at
    }

    /** The polling, with its clock, reads and thread start replaceable (tests). */
    class Engine(
        private val readings: List<LiveCatalog.Reading>,
        private val read: (VhalProps.Prop) -> VhalBridge.Result,
        private val available: () -> Boolean,
        val now: () -> Long,
        private val launch: (Runnable) -> Unit,
        private val sleep: (Long) -> Unit,
        private val tickMs: Long = TICK_MS,
        private val graceMs: Long = GRACE_MS,
        private val absentMs: Long = ABSENT_MS,
        /** Reads several properties on one connection (VhalBridge.readBatch); null: one [read] each. */
        private val readBatch: ((List<VhalProps.Prop>) -> List<VhalBridge.Result>)? = null,
        /** Whether a property may go in a [readBatch] (exact global entries; the rest are read one by one). */
        private val batchable: (VhalProps.Prop) -> Boolean = { false },
        private val maxBatch: Int = VhalBridge.MAX_BATCH,
    ) {
        private val _values = MutableStateFlow<Map<String, Value>>(emptyMap())
        val values: StateFlow<Map<String, Value>> = _values.asStateFlow()

        private val lock = Any()
        private var subscribers = 0
        private var releasedAt = Long.MIN_VALUE / 2
        private var running = false
        /** Counts the loops started: an older one that ends late never says "stopped" for a newer one. */
        private var loopGen = 0
        /** Raw readings (each converted on its own); [values] is them after [LiveCatalog.resolve]. */
        private var raw: Map<String, Value> = emptyMap()
        private var tick = 0L
        /** Readings tried since this start (one first try each, so a fresh start fills every row at once). */
        private val tried = HashSet<String>()

        val isRunning: Boolean get() = synchronized(lock) { running }
        val subscriberCount: Int get() = synchronized(lock) { subscribers }

        /** One more screen watching; close the handle to let go (closing twice counts once). */
        fun subscribe(): AutoCloseable {
            var start = false
            var gen = 0
            synchronized(lock) {
                subscribers++
                if (!running) {
                    running = true; start = true
                    gen = ++loopGen
                    tick = 0; tried.clear()
                    val n = now()
                    raw = raw.filter { (name, v) -> n - v.at <= staleMs(name) }
                    publish()
                }
            }
            if (start) launch(Runnable { loop(gen) })
            val closed = AtomicBoolean(false)
            return AutoCloseable { if (closed.compareAndSet(false, true)) release() }
        }

        private fun release() = synchronized(lock) {
            subscribers = (subscribers - 1).coerceAtLeast(0)
            if (subscribers == 0) releasedAt = now()
        }

        /** [name] as it was last read, with its real time ([values] may keep an older one); null while nothing polls. */
        fun latest(name: String): Value? = synchronized(lock) { if (running) raw[name] else null }

        private fun wanted(): Boolean = subscribers > 0 || now() - releasedAt < graceMs

        /** How long a reading is kept without a new read: three of its rounds and 10 s more. */
        private fun staleMs(name: String): Long = (LiveCatalog.byProp[name]?.every ?: LiveCatalog.SLOW) * tickMs * 3 + 10_000

        /**
         * The resolved values to the screens, only when one of them really changed: a new read time alone ([Value.at],
         * which no screen shows) used to make a new map every tick, and every screen showing live data recomposed
         * every 2 s. Unchanged, the screens keep the earlier map (its read times a little older).
         */
        private fun publish() {
            val next = LiveCatalog.resolve(raw)
            if (!sameReadings(_values.value, next)) _values.value = next
        }

        /** The loop the background thread runs: a poll each tick while wanted, then it stops. */
        internal fun loop(gen: Int = synchronized(lock) { loopGen }) {
            try {
                while (true) {
                    // "not wanted" and "stopped" in one step: a screen that comes in between starts a new loop
                    synchronized(lock) {
                        if (gen != loopGen) return
                        if (!wanted()) { running = false; return }
                    }
                    val t0 = now()
                    runCatching { pollOnce() }
                    sleep((tickMs - (now() - t0)).coerceAtLeast(0L))
                }
            } finally {
                // also when the thread is interrupted (sleep throws): a later subscribe() starts a new loop
                synchronized(lock) { if (gen == loopGen) running = false }
            }
        }

        /** When the bridge was first found missing in the current outage (null while it answers). */
        private var missingSince: Long? = null

        /**
         * One tick: reads what is due. Without the bridge nothing is read and the values are kept as they are (one
         * failed socket marks the bridge gone for [VhalBridge.PROBE_TTL_MS]); only once it has been missing for longer
         * than [absentMs] are they cleared, and screens fall back to their other sources.
         */
        fun pollOnce() {
            if (!available()) {
                synchronized(lock) {
                    val n = now()
                    val since = missingSince ?: n.also { missingSince = it }
                    if (n - since >= absentMs && raw.isNotEmpty()) { raw = emptyMap(); publish() }
                }
                return
            }
            val due = synchronized(lock) {
                val back = missingSince != null                 // the bridge is back: read everything once
                missingSince = null
                val t = tick++
                readings.withIndex().filter { (i, r) -> back || (t + i) % r.every == 0L || (r.prop !in raw && r.prop !in tried) }.map { it.value }
            }
            val fresh = HashMap<String, Value>()
            fun keep(r: LiveCatalog.Reading, res: VhalBridge.Result?) {
                val text = (res as? VhalBridge.Result.Ok)?.value ?: return       // a failed read keeps the last value
                val c = LiveCatalog.convert(r, text)
                fresh[r.prop] = Value(text, c.number, c.text, now())
            }
            val items = due.mapNotNull { r -> VhalProps.byName[r.prop]?.let { r to it } }
            val rb = readBatch
            val (batched, single) = if (rb == null) emptyList<Pair<LiveCatalog.Reading, VhalProps.Prop>>() to items
                else items.partition { batchable(it.second) }
            var gone = false
            // the batchable ones on one connection per chunk (one pacer slot each), not one socket per property
            for (chunk in batched.chunked(maxBatch.coerceAtLeast(1))) {
                synchronized(lock) { chunk.forEach { tried += it.first.prop } }
                val res = rb!!(chunk.map { it.second })
                if (res.none { it is VhalBridge.Result.Ok } && !available()) { gone = true; break }   // the bridge just went
                for ((k, item) in chunk.withIndex()) keep(item.first, res.getOrNull(k))
            }
            if (!gone) for ((r, prop) in single) {
                synchronized(lock) { tried += r.prop }
                val res = read(prop)
                if (res !is VhalBridge.Result.Ok && !available()) break         // the bridge just went: the rest waits
                keep(r, res)
            }
            synchronized(lock) {
                val n = now()
                raw = (raw + fresh).filter { (name, v) -> n - v.at <= staleMs(name) }
                publish()
            }
        }
    }

    /** Pure: whether [a] and [b] show the same: the same readings with the same raw value, number and words (read times aside). */
    fun sameReadings(a: Map<String, Value>, b: Map<String, Value>): Boolean =
        a.size == b.size && a.all { (k, v) -> b[k]?.let { w -> w.raw == v.raw && w.number == v.number && w.text == v.text } == true }

    private val clock: () -> Long = { System.nanoTime() / 1_000_000 }

    @Volatile internal var engine = newEngine()

    private fun newEngine() = Engine(
        LiveCatalog.ALL, read = { VhalBridge.read(it) }, available = { VhalBridge.available() }, now = clock,
        launch = { r -> Thread(r, "LiveCarData").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start() },
        sleep = { Thread.sleep(it) },
        readBatch = { VhalBridge.readBatch(it) }, batchable = { VhalBridge.batchCommands(listOf(it)) != null },
    )

    /** The live values by property name (empty without the bridge or before the first read). */
    val values: StateFlow<Map<String, Value>> get() = engine.values

    /** Starts the polling while the handle is open (screens do this through ui/LiveCar.kt). */
    fun subscribe(): AutoCloseable = engine.subscribe()

    /** One reading as it was last read, for BackgroundCar; null while no screen watches. */
    fun latest(name: String): Value? = engine.latest(name)

    /** How old [v] is now, in ms. */
    fun ageMs(v: Value): Long = engine.now() - v.at

    /** Whether the polling runs now (a screen watches it, or within its grace); [values] keeps its last map after it stops. */
    val isRunning: Boolean get() = engine.isRunning
}
