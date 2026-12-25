package org.oceanlive.nova.icc

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.car.CarRange
import org.oceanlive.nova.car.RangeCheck
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.Vehicle
import kotlin.math.roundToInt

/**
 * Car data from the head unit Nova runs on, through its Android Automotive Car API (the Fisker Ocean's
 * ICC, Android 8.1). An ordinary app gets the CarSensorManager readings (the car probe showed which):
 * speed, odometer, gear and ignition. Climate, battery and the car maker's own values need permissions
 * only the maker's apps have. Read-only: nothing is sent to the car.
 *
 * Through reflection, because android.car is not in the public SDK.
 */
object HeadUnit {
    // CarSensorManager (Android 8) sensor types and values.
    private const val SPEED = 2          // float m/s
    private const val ODOMETER = 4       // float km
    private const val GEAR = 7           // int (CarSensorEvent): 0 neutral, 1..9 gears, 100 drive, 101 park, 102 reverse
    private const val PARKING_BRAKE = 6  // boolean (PARKING_BRAKE_ON): logged only (an applied brake is not Park), never used
    private const val CURRENT_GEAR = 13  // int, passed through unconverted: logged only (see gearOf), never used
    private const val IGNITION = 22      // int: 0 undefined, 1 lock, 2 off, 3 acc, 4 on, 5 start

    /** Values Fisker's own service writes to the system log (needs READ_LOGS, granted through ADB):
     *  battery %, energy, range, charge/discharge power, pack voltage. Updated by [LogReader]. */
    @Volatile private var fromLog: Map<String, Double> = emptyMap()
    @Volatile private var logLines = 0L
    @Volatile private var logHits = 0L

    /** For Settings: what the log reader has seen. */
    fun logStatus(): String = when {
        car == null -> "Not reading the car (Car data isn't set to this car)"
        logLines == 0L -> "No log lines yet (Driftwood needs \"Give Driftwood extra permissions\" in ADB on this car, then a restart)"
        logHits == 0L -> "Reading the log ($logLines lines), no battery values from Fisker's service yet"
        else -> "From the car's log: " + fromLog.entries.joinToString { "${it.key}=${"%.1f".format(it.value)}" } +
            (carRange?.let { ", car range=${"%.1f".format(it.km)} km" } ?: "") +
            (logGear?.let { ", gear=${it.letter}" } ?: "")
    }
    private var logThread: Thread? = null
    @Volatile private var logProcess: Process? = null

    /**
     * Pure: one log line -> the values it carries (empty if none). Tested. Only the car's own range line sets
     * [CarKeys.RANGE_KM]; the navigation app's "RemainingRange" is its own profile's guess (seen about 5x too high)
     * and goes to [NAV_RANGE_KM], which no screen reads.
     */
    fun parseLog(line: String, cruise: Cruise.Event? = Cruise.event(line)): Map<String, Double> {
        val out = HashMap<String, Double>()
        fun num(word: String, re: Regex) = if (word in line) re.find(line)?.groupValues?.get(1)?.toDoubleOrNull() else null
        num("levelPercentage: ", LOG_SOC)?.let { out[CarKeys.SOC] = it }
        num("batterRangeMetersOut", LOG_RANGE)?.let { m ->
            // Metres as text, not a raw field: no "no reading" codes (65535 m is a real 65.5 km); validKm drops the rest.
            RangeCheck.validKm(m * 0.001)?.let { out[CarKeys.RANGE_KM] = it; out[CarKeys.RANGE_ESTIMATED] = 0.0 }
        }
        num("RemainingRange:", LOG_NAV_RANGE)?.takeIf { it > 1000 }?.let { out[NAV_RANGE_KM] = it / 1000.0 }
        num("onBatteryChargeRatePluggedChanged", LOG_POWER)?.let { out[CarKeys.POWER_KW] = it }
        num("onDcDCInputVoltageChanged", LOG_VOLTS)?.let { out[HV_VOLTS] = it }
        num("derived batteryCharge", LOG_ENERGY)?.let { out[ENERGY_KWH] = it }
        // The tire warning: the Ocean's TPMS works from the ABS wheel speeds, so there are no pressures, only the warning.
        tireWarning(line)?.let { out[TIRE_WARNING] = if (it) 1.0 else 0.0 }
        cruise?.let { out.putAll(Cruise.parse(it)) }   // the car's own adaptive cruise (read-only)
        return out
    }
    // made once: a car start replays thousands of lines
    private val LOG_SOC = Regex("""levelPercentage: ([0-9.]+)""")
    private val LOG_RANGE = Regex("""batterRangeMetersOut: updated: ([0-9.]+)""")
    private val LOG_NAV_RANGE = Regex("""RemainingRange:([0-9.]+)""")
    private val LOG_POWER = Regex("""onBatteryChargeRatePluggedChanged\((-?[0-9.]+)\)""")
    private val LOG_VOLTS = Regex("""onDcDCInputVoltageChanged\((-?[0-9.]+)\)""")
    private val LOG_ENERGY = Regex("""derived batteryCharge: ([0-9.]+) \[kWh\]""")

    /** One log line's parts, as "logcat -v time" writes them, with or without "-v uid": who wrote it, and what. */
    internal data class LogHead(val tag: String, val uid: Int?, val text: String)

    /**
     * "12-14 08:01:02.345 D/Tag     (10043: 3660): text". A tag may hold anything, also a made-up "(1000: 1): …": a line
     * with more than one such part is not read as having a known writer.
     */
    private val LOG_HEAD = Regex("""^\d\d-\d\d \d\d:\d\d:\d\d\.\d\d\d [A-Z]/(.*?)\s*\(\s*(?:([^\s():]+):)?\s*\d+\): ?(.*)$""")
    private val LOG_WRITER = Regex("""\(\s*(?:[^\s():]+:)?\s*\d+\): """)

    internal fun head(line: String): LogHead? {
        val m = LOG_HEAD.find(line) ?: return null
        if (LOG_WRITER.findAll(line).take(2).count() > 1) return null
        return LogHead(m.groupValues[1], uidOf(m.groupValues[2]), m.groupValues[3])
    }

    /**
     * Pure: the uid "logcat -v uid" writes: a number, or a name of at most 5 letters ("root", "shell", "u0_a7"); null: none.
     * A name that starts like an app's ("u0_i3": an app's isolated process) is never one of the car's own ([OTHER_UID]);
     * any other name is one of Android's own system users (below 10000).
     */
    fun uidOf(written: String): Int? {
        if (written.isEmpty()) return null
        written.toIntOrNull()?.let { return it }
        APP_UID.matchEntire(written)?.let { m -> return m.groupValues[1].toInt() * 100_000 + 10_000 + m.groupValues[2].toInt() }
        if (USER_UID.containsMatchIn(written)) return OTHER_UID
        return when (written) { "root" -> 0; "shell" -> 2000; else -> 1000 }
    }
    private val APP_UID = Regex("""u(\d+)_a(\d+)""")
    private val USER_UID = Regex("""^u\d+_""")
    /** The first uid of the isolated processes: no package has it, so it is never trusted. */
    const val OTHER_UID = 99_000

    /** What the lines with the gear signal start with ([LOG_GEAR], [LOG_GEAR_ROTATION]), whether "FSR: <service>" is the tag or "FSR" alone. */
    private val GEAR_LINE = Regex(
        """^(?:FSR: )?(?:FiskerVehicleVHALService\w*: event=onGearSignalChanged\(|FiskerSystemUiHost: .*?vhal gear position: |RotationMediator: init: gearSignal: )""")

    /**
     * Pure: whether a line with the car's gear signal was really written by the car maker's own software. Any app can
     * write to the log, and a made-up P would open what waits for Park: so the line must start exactly as the car's
     * does, and its writer ([uid] of a "-v uid" line) must be [trusted] (an app of the car's own system). [uids]: whether this
     * logcat writes the uid; one that can't has only the form to go by. The lines must be cut by [LogText], or a made-up
     * one inside an app's own line passes as another.
     */
    fun gearLineTrusted(line: String, uids: Boolean, trusted: (Int) -> Boolean): Boolean {
        if (!LogText.whole(line)) return false
        val h = head(line) ?: return false
        if (!GEAR_LINE.containsMatchIn("${h.tag}: ${h.text}")) return false
        return if (uids) h.uid != null && trusted(h.uid) else true
    }

    /** Driftwood's own log tags whose lines name car signals. */
    private val OWN_TAGS = setOf("HeadUnit", "VhalBridge", "ChargeTire")

    /**
     * Pure: whether a log line comes from Fisker's own services, by its content, and not from Driftwood itself ([ownUid]):
     * Driftwood notes its own commands ("write FISKER_BUS1_ICC_ITPMSRESETSIG=1 … -> OK"), which must never read as the car's
     * answer (here: as "tire warning OK").
     */
    fun fromFisker(line: String, ownUid: Int = -1): Boolean {
        if ("Fisker" !in line && "FSR" !in line) return false
        val h = head(line) ?: return LogText.whole(line)
        return h.tag !in OWN_TAGS && (h.uid == null || h.uid != ownUid)
    }

    /**
     * Pure: [sig] with a range that passes [RangeCheck]. A believable range in [sig] stays; otherwise an estimate
     * (always marked [CarKeys.RANGE_ESTIMATED], shown with "≈") from the energy left times [kmPerKwh], which is
     * learned from the car's own range (it already allows for cold, heating and the driver); with nothing learned
     * yet, Ocean Live's 210 Wh per km.
     */
    fun withEstimate(sig: Map<String, Double>, kmPerKwh: Double? = null): Map<String, Double> {
        val soc = sig[CarKeys.SOC]; val kwh = sig[ENERGY_KWH]
        RangeCheck.validKm(sig[CarKeys.RANGE_KM], soc, kwh)?.let { return sig + (CarKeys.RANGE_KM to it) }
        val est = RangeCheck.estimateKm(soc, kwh, kmPerKwh) ?: return sig - CarKeys.RANGE_KM - CarKeys.RANGE_ESTIMATED
        return sig + mapOf(CarKeys.RANGE_KM to est, CarKeys.RANGE_ESTIMATED to 1.0)
    }

    /**
     * Pure: what is published: the car's own range while it is fresh ([RangeCheck.fresh]: under 15 min old and the
     * battery % within 3 points), else the estimate. [sig] never carries a range of its own here.
     */
    fun publishRange(sig: Map<String, Double>, car: CarRange?, kmPerKwh: Double?, nowMs: Long): Map<String, Double> {
        val s = sig - CarKeys.RANGE_KM - CarKeys.RANGE_ESTIMATED
        RangeCheck.fresh(car, s[CarKeys.SOC], nowMs, s[ENERGY_KWH])?.let { return s + mapOf(CarKeys.RANGE_KM to it, CarKeys.RANGE_ESTIMATED to 0.0) }
        return withEstimate(s, kmPerKwh)
    }

    /**
     * Pure: what is published: the head unit's own readings ([own]) and the log's ([log]) with [bridge]'s in their place,
     * which were read just now (BackgroundCar; empty: as without it). The range is the bridge's while it makes sense, else as
     * [publishRange] has it. An energy the log said long ago ([energyAtMs]) says nothing about the battery % of now.
     */
    fun publishWith(bridge: Map<String, Double>, own: Map<String, Double>, log: Map<String, Double>, car: CarRange?, kmPerKwh: Double?, nowMs: Long, energyAtMs: Long): Map<String, Double> {
        if (bridge.isEmpty()) return publishRange(own + log, car, kmPerKwh, nowMs)
        val kept = if (CarKeys.SOC in bridge && nowMs - energyAtMs !in 0..RangeCheck.STALE_MS) log - ENERGY_KWH else log
        val s = own + kept + bridge
        RangeCheck.validKm(bridge[CarKeys.RANGE_KM], s[CarKeys.SOC], s[ENERGY_KWH])?.let { return s }
        return publishRange(s, car, kmPerKwh, nowMs)
    }

    /**
     * Pure: the wall-clock time of a "logcat -v time" line ("12-13 04:12:29.123 I/..."), in this time zone, or null
     * (other formats). The year is not in the line: a date more than a day ahead is last year's.
     */
    fun lineTimeMs(line: String, nowMs: Long, tz: java.util.TimeZone = java.util.TimeZone.getDefault()): Long? {
        val m = LINE_TIME.find(line) ?: return null
        val (mo, d, h, mi, s, ms) = m.destructured
        val cal = java.util.Calendar.getInstance(tz).apply {
            timeInMillis = nowMs
            set(get(java.util.Calendar.YEAR), mo.toInt() - 1, d.toInt(), h.toInt(), mi.toInt(), s.toInt())
            set(java.util.Calendar.MILLISECOND, ms.toInt())
        }
        if (cal.timeInMillis > nowMs + 86_400_000L) cal.add(java.util.Calendar.YEAR, -1)
        return cal.timeInMillis
    }
    private val LINE_TIME = Regex("""^(\d\d)-(\d\d) (\d\d):(\d\d):(\d\d)\.(\d\d\d)""")

    private val TIRE_WORD = Regex("""(?i)tpms|\btires?\b|\btyres?\b""")      // "Tpms" also inside names like onTpmsWarningChanged
    private val TIRE_CLEAR = Regex("""(?i)\b(inactive|cleared?|off|false|normal|ok)\b""")
    private val TIRE_ON = Regex("""(?i)\b(warning|warn|low|alert|active|on|true|fault)\b""")

    /** Pure: from a log line about the tire warning, whether it's on (true), cleared (false), or nothing (null). */
    fun tireWarning(line: String): Boolean? {
        if (!TIRE_WORD.containsMatchIn(line)) return null
        return when { TIRE_CLEAR.containsMatchIn(line) -> false; TIRE_ON.containsMatchIn(line) -> true; else -> null }
    }

    /**
     * Pure: the time from which the next read of the log starts (wall clock, for logcat -T): when the last good read
     * started, by the clock now and by the clock then, whichever is earlier (the car's clock is set some time after it
     * starts), less [READ_OVERLAP_MS]. Not the last line's time: with nothing new to read that would stand still.
     */
    fun readFrom(lastReadWallMs: Long, lastReadSinceBootMs: Long, nowWallMs: Long, nowSinceBootMs: Long): Long =
        minOf(lastReadWallMs, nowWallMs - (nowSinceBootMs - lastReadSinceBootMs)) - READ_OVERLAP_MS
    private const val READ_OVERLAP_MS = 2_000L

    /** Pure: the wait before the log is read again after [fails] failed reads in a row: 5 s, doubling to 60 s. */
    fun logRetryMs(fails: Int): Long = (5_000L shl (fails - 1).coerceIn(0, 4)).coerceAtMost(60_000L)

    /** Pure: one reading's km per kWh from the car's own range and the energy left, or null if they don't make sense. */
    fun learnedKmPerKwh(sig: Map<String, Double>): Double? {
        if (sig[CarKeys.RANGE_ESTIMATED] == 1.0) return null
        val km = sig[CarKeys.RANGE_KM] ?: return null
        val kwh = RangeCheck.energyKwh(sig[CarKeys.SOC], sig[ENERGY_KWH]) ?: return null
        return RangeCheck.learn(null, km, 0L, kwh, 0L)
    }

    @Volatile private var kmPerKwh: Double? = null
    private var prefs: android.content.SharedPreferences? = null
    /** The car's own range, with when it was logged and the battery % then; never kept in [fromLog]. */
    @Volatile private var carRange: CarRange? = null
    @Volatile private var energyAtMs = 0L
    @Volatile private var learnedFrom = -1L

    /** One log line: its values into [fromLog], the car's range (with the line's time) into [carRange]. */
    private fun take(line: String) {
        val cruise = Cruise.event(line)?.also { Cruise.note(it) }
        val v = parseLog(line, cruise)
        if (v.isEmpty()) return
        logHits++
        val now = System.currentTimeMillis()
        val at = lineTimeMs(line, now)?.takeIf { it <= now + 60_000L } ?: now
        if (ENERGY_KWH in v) energyAtMs = at
        val km = v[CarKeys.RANGE_KM]
        if (km != null) {
            if ((carRange?.atMs ?: Long.MIN_VALUE) <= at) carRange = CarRange(km, at, v[CarKeys.SOC] ?: fromLog[CarKeys.SOC])
            fromLog = fromLog + (v - CarKeys.RANGE_KM - CarKeys.RANGE_ESTIMATED)
        } else fromLog = fromLog + v
        learn()
    }

    /**
     * Learns km per kWh from each car range reading once, paired with an energy reading under a minute apart,
     * smoothed and bounded ([RangeCheck.learn]); kept across restarts.
     */
    private fun learn() {
        val r = carRange ?: return
        val kwh = fromLog[ENERGY_KWH] ?: return
        if (r.atMs == learnedFrom || kotlin.math.abs(r.atMs - energyAtMs) > RangeCheck.PAIR_MS) return
        learnedFrom = r.atMs
        val old = kmPerKwh
        val k = RangeCheck.learn(old, r.km, r.atMs, kwh, energyAtMs) ?: return
        kmPerKwh = k
        if (old == null || kotlin.math.abs(old - k) / old > 0.02) prefs?.edit()?.putFloat("rangeKmPerKwh", k.toFloat())?.apply()
    }

    /** Extra keys for values the screens may show later. */
    const val HV_VOLTS = "hv_volts"
    /** The navigation app's own range guess, km: diagnostics only (not the car's range; see [parseLog]). */
    const val NAV_RANGE_KM = "nav_range_km"
    const val ENERGY_KWH = "energy_kwh"
    /** 1 while the car's tire warning (TPMS) is on, 0 once it clears; absent until the log says either. */
    const val TIRE_WARNING = "tire_warning"

    /**
     * The car's own gear signal, the last one its log said (see [gearFromLog]), and when the log reader last read the
     * log: a gear is only trusted while the reader is still reading ([logGearIfFresh]), so a reader that stopped can
     * never leave an old P standing.
     */
    @Volatile private var logGear: Gear? = null
    @Volatile private var logAliveAtMs = 0L
    /** When the last gear line taken was written (its own time, on the clock since boot; a line read again doesn't count). */
    @Volatile private var logGearAtMs = 0L
    /** The gear lines read lately: one read again (the reads overlap, and a failed one is made up for) isn't taken as new. */
    private val gearLinesSeen = LinkedHashSet<String>()
    private const val GEAR_LINES_KEPT = 500
    /** When the Car API's raw gear last changed (not counting the first reading after a start), since boot; 0: not since. */
    @Volatile private var sensorChangedAtMs = 0L

    /**
     * Pure: when a line written at [lineMs] (wall clock; null: no time in it) was written, on the clock since boot, so
     * it can be compared with the Car API's changes: at least 1 (0 means "never").
     */
    fun lineSinceBootMs(lineMs: Long?, nowWallMs: Long, nowSinceBootMs: Long): Long =
        (nowSinceBootMs - (nowWallMs - (lineMs ?: nowWallMs)).coerceAtLeast(0)).coerceAtLeast(1)

    /**
     * Pure: when a gear line written at [lineMs] was written, since boot, given the one before it in the log ([lastAtMs],
     * 0: none). The log's order decides, not the time in the line (the clock may have been set in between): never before
     * the line before it. A time still to come (the clock was set back since) says no more than that, so a D or R the
     * Car API changed to meanwhile counts.
     */
    fun gearLineAtMs(lineMs: Long?, lastAtMs: Long, nowWallMs: Long, nowSinceBootMs: Long): Long =
        if (lineMs != null && lineMs > nowWallMs + 1_000) lastAtMs.coerceAtLeast(1)
        else maxOf(lineSinceBootMs(lineMs, nowWallMs, nowSinceBootMs), lastAtMs)

    /**
     * Pure (but for [seen], the gear lines read before, which it adds to): the gear after one read of the log and when
     * its line was written ([gearLineAtMs]), or null when the read says nothing new: the last of the gear signal's lines
     * in [lines] (in the log's order) that is [trusted] and wasn't read before.
     */
    fun gearAfter(lines: Sequence<String>, seen: LinkedHashSet<String>, lastAtMs: Long, nowWallMs: Long, nowSinceBootMs: Long,
                  trusted: (String) -> Boolean): Pair<Gear, Long>? {
        val news = lines.filter { gearFromLog(it) != null && it !in seen && trusted(it) }.toList()
        val line = news.lastOrNull() ?: return null
        seen += news
        seen.iterator().let { i -> repeat(seen.size - GEAR_LINES_KEPT) { i.next(); i.remove() } }
        return gearFromLog(line)!! to gearLineAtMs(lineTimeMs(line, nowWallMs), lastAtMs, nowWallMs, nowSinceBootMs)
    }

    /** One read of the log: the car's gear signal in it becomes [logGear] (logged once per change). */
    private fun noteGear(lines: Sequence<String>) {
        val (g, at) = gearAfter(lines, gearLinesSeen, logGearAtMs, System.currentTimeMillis(),
            android.os.SystemClock.elapsedRealtime()) { gearLineTrusted(it, logUids, ::makersUid) } ?: return
        if (g != logGear) android.util.Log.i("HeadUnit", "gear from the car's log: ${g.letter}")
        logGear = g
        logGearAtMs = at
    }

    /** Whether this logcat writes each line's uid (Android 7 and newer), asked once per source. */
    @Volatile private var logUids = false
    @Volatile private var appContext: Context? = null
    private val makersUids = java.util.concurrent.ConcurrentHashMap<Int, Boolean>()

    /** Whether [uid] is Android's own (not the shell's) or an app of the car's system image: what an installed app can never be. */
    private fun makersUid(uid: Int): Boolean = appContext?.let { makersUid(it, uid) } ?: false

    /** The same for the reader of the car's key lines (CarKeyLogReader), which also runs without the car data. */
    internal fun makersUid(context: Context, uid: Int): Boolean = makersUids.getOrPut(uid) {
        val pm = context.packageManager
        if (uid == android.os.Process.myUid()) return@getOrPut false
        if (uid % 100_000 < 10_000) return@getOrPut uid % 100_000 != 2000
        pm.getPackagesForUid(uid).orEmpty().any { p ->
            runCatching { pm.getApplicationInfo(p, 0).flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0 }.getOrDefault(false)
        }
    }

    /** The log words of the lines that carry the car's gear signal ([gearFromLog]), for the on-car grep. */
    private const val GEAR_GREP = "onGearSignalChanged|vhal gear position|init: gearSignal: |carState.gearPosition = "

    private enum class LogSource { NONE, ADB, OWN }
    /** Where the log was last read from: a gear from one source doesn't stand in for the other's. */
    private var logSource = LogSource.NONE

    private fun source(s: LogSource) {
        if (s == logSource) return
        logSource = s
        logGear = null; logGearAtMs = 0L; gearLinesSeen.clear(); logAliveAtMs = 0L
    }

    /** Pure: whether the first line of "logcat -v uid" output carries the writer's uid. */
    fun writesUids(text: String): Boolean = LogText.lines(text).any { head(it)?.uid != null }

    private fun startLogReader() {
        if (logThread != null) return
        logThread = kotlin.concurrent.thread(name = "fisker-log", isDaemon = true) {
            var fails = 0
            while (car != null) {
                // First choice: the head unit's own ADB (the shell user may read the whole log, and it needs
                // neither READ_LOGS nor a restart of Nova), over a connection of its own.
                val read = when {
                    runCatching { LocalAdb.logAvailable() }.getOrDefault(false) -> { source(LogSource.ADB); runCatching { readOverAdb() } }
                    // Without READ_LOGS logcat only ever shows Driftwood's own lines, and never ends: wait for the ADB instead.
                    appContext?.checkSelfPermission(android.Manifest.permission.READ_LOGS) == android.content.pm.PackageManager.PERMISSION_GRANTED -> {
                        source(LogSource.OWN); runCatching { readOwnLogcat() }
                    }
                    else -> null
                }?.getOrDefault(false) ?: false
                fails = if (read) 1 else fails + 1
                if (car != null) Thread.sleep(logRetryMs(fails))      // the ADB went, logcat ended, or no permission
            }
            logThread = null
        }
    }

    /** Reads the log through the head unit's ADB every 10 s until that fails several times. Returns whether it read anything. */
    private fun readOverAdb(): Boolean {
        logUids = runCatching { writesUids(LocalAdb.logExec("logcat -d -v time -v uid -t 5", 15_000)) }.getOrDefault(false)
        val format = if (logUids) "-v time -v uid" else "-v time"
        // The newest gear line first: the gear is logged only when it changes, often before Nova started. Several: the
        // last one may be FiskerHome's P, which isn't taken (gearFromLog).
        runCatching { LocalAdb.logExec("logcat -d $format | grep -E '$GEAR_GREP' | tail -n 50", 15_000) }
            .getOrNull()?.let { noteGear(LogText.lines(it).asSequence()) }
        val own = android.os.Process.myUid()
        val stamp = java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US)
        var lastWall = 0L; var lastBoot = 0L
        var fails = 0
        while (car != null) {
            // Only the lines since the last read (logcat -T <time>), every 10 s: reading 4000 lines every
            // 3 s made the head unit sluggish.
            val wall = System.currentTimeMillis(); val boot = android.os.SystemClock.elapsedRealtime()
            val window = if (lastBoot == 0L) "-t 1500"               // first read kept small: the car is busy starting
                else "-T '${stamp.format(java.util.Date(readFrom(lastWall, lastBoot, wall, boot)))}'"
            val text = runCatching {
                LocalAdb.logExec("logcat -d $format $window | grep -iE 'levelPercentage|batterRange|RemainingRange|onBatteryChargeRate|onDcDCInputVoltage|tpms|tire|tyre|$GEAR_GREP|${Cruise.LOG_WORDS}'", 15_000)
            }.getOrNull()
            if (text == null) {
                // the next good read starts where the last one did, so nothing is missed
                if (++fails >= 3) return lastBoot != 0L
                Thread.sleep(logRetryMs(fails)); continue
            }
            fails = 0; lastWall = wall; lastBoot = boot
            logAliveAtMs = android.os.SystemClock.elapsedRealtime()  // since boot: a time sync never moves it
            val lines = LogText.lines(text)
            logLines += lines.size
            val fiskers = lines.filter { fromFisker(it, own) }
            noteGear(fiskers.asSequence())
            fiskers.forEach { take(it) }
            Thread.sleep(10_000)
        }
        return true
    }

    /**
     * Without the head unit's ADB: Driftwood's own logcat (needs READ_LOGS), until it ends or the ADB answers again
     * (asked every minute). Returns whether it read anything.
     */
    private fun readOwnLogcat(): Boolean {
        logUids = runCatching {
            writesUids(ProcessBuilder("logcat", "-d", "-v", "time", "-v", "uid", "-t", "5").redirectErrorStream(true).start().inputStream.bufferedReader().readText())
        }.getOrDefault(false)
        val format = if (logUids) arrayOf("-v", "time", "-v", "uid") else arrayOf("-v", "time")
        val own = android.os.Process.myUid()
        // The newest gear line in the log so far (see readOverAdb), then the live log.
        runCatching {
            val d = ProcessBuilder("logcat", "-d", *format, "-e", GEAR_GREP).redirectErrorStream(true).start()
            noteGear(LogText.lines(d.inputStream.reader().readText()).asSequence())
        }
        // Every tag: Fisker's lines are tagged "FiskerVehicleVHALServiceBase" and "FSR: <service name>",
        // which a logcat tag filter can't match, so logcat picks the lines by their content (-e, which has no "any case").
        // "-v time": each line carries its time, so an old range line replayed here is not taken as current.
        val p = ProcessBuilder("logcat", *format, "-T", "2000", "-e", LIVE_WORDS).redirectErrorStream(true).start()
        logProcess = p
        val any = java.util.concurrent.atomic.AtomicBoolean()
        val watch = kotlin.concurrent.thread(name = "fisker-log-adb", isDaemon = true) {
            try {
                var looks = 0
                while (p.isAlive) {
                    Thread.sleep(ALIVE_EVERY_MS)
                    // Parked, the car may log none of the lines read here for minutes: logcat still running, and having
                    // shown the car's lines (so it may read them), is a good read too, like an empty one over the ADB.
                    if (any.get() && p.isAlive) logAliveAtMs = android.os.SystemClock.elapsedRealtime()
                    if (++looks % ADB_EVERY_LOOKS == 0 && LocalAdb.logAvailable()) p.destroy()
                }
            } catch (_: InterruptedException) { }
        }
        try {
            LogText.follow(p.inputStream) { line ->
                logLines++
                if (fromFisker(line, own)) {
                    any.set(true)
                    logAliveAtMs = android.os.SystemClock.elapsedRealtime()  // since boot: a time sync never moves it
                    noteGear(sequenceOf(line))
                    take(line)
                }
            }
        } catch (_: java.io.IOException) {                    // destroyed: stopped, or the ADB is back
        } finally { watch.interrupt(); runCatching { p.destroy() } }
        return any.get()
    }
    /** [readOwnLogcat]'s watch: how often it looks whether logcat still runs, and every how many looks it asks for the ADB (a minute). */
    private const val ALIVE_EVERY_MS = 5_000L
    private const val ADB_EVERY_LOOKS = 12

    /** The words of [parseLog], [gearFromLog] and [Cruise] for logcat's own -e filter. */
    private const val LIVE_WORDS = "levelPercentage|batterRange|RemainingRange|onBatteryChargeRate|onDcDCInputVoltage|" +
        "[Tt][Pp][Mm][Ss]|TIRE|[Tt]ire|TYRE|[Tt]yre|onGearSignalChanged|vhal gear position|init: gearSignal: |carState.gearPosition = |" +
        "event=on[A-Za-z0-9_]*(Acc|ACC|[Cc]ruise)"

    @Volatile private var car: Any? = null
    @Volatile private var sensors: Any? = null
    @Volatile private var poll: Runnable? = null
    /** The last raw gear read; starts at a sentinel no reading has, so the first reading after each start logs. */
    @Volatile private var lastRawGear: Int = Int.MIN_VALUE

    /**
     * Pure: whether the raw gear [now] is a change of gear from [last]: two different readings, not the first one, nor a
     * failed one (null). Also any reading after the car service had none to give for [NO_GEAR_MS] ([noGearMs]): it gives
     * none in the Park this car starts in (see [gearOf]), so the first one is the shift out of it.
     */
    fun gearChanged(last: Int, now: Int?, noGearMs: Long = 0L): Boolean =
        now != null && (noGearMs >= NO_GEAR_MS || (last != Int.MIN_VALUE && now != last))
    /** How long the car service must have had no gear before its first one counts as a change. */
    const val NO_GEAR_MS = 3_000L
    /** Since when the car service answers that it has no gear yet (since boot; 0: it has one, or didn't answer). */
    private var noGearSinceMs = 0L

    /** When the car service last gave its sensors (since boot; 0: not since the start), and how long they may be gone before the gear is unknown. */
    @Volatile private var sensorsAtMs = 0L
    private const val SENSORS_GONE_MS = 3_000L
    /** False once the Car API read P while the car moved ([sensorPContradicted]): its P is then not believed. */
    @Volatile private var sensorPTrusted = true
    /** The last [gearSource] line put in the Drive log (null: none since start). */
    @Volatile private var lastGearSource: String? = null
    /** The last [gearReport] line put in the Drive log (null: none since start). */
    @Volatile private var lastGearReport: String? = null
    /** Whether the first reading after this process start (raw gear, speed, ignition) was logged. */
    @Volatile private var firstLogged = false
    /**
     * The sensor poll's own thread: its binder calls (four or more every 500 ms) stay off the main thread, which the
     * screens and the floating overlays share. CarFeed and Hub take updates from any thread.
     */
    private val pollHandler by lazy { Handler(android.os.HandlerThread("headunit-poll").apply { isDaemon = true; start() }.looper) }

    /** Whether this Android has the Car API at all. */
    fun available(): Boolean = runCatching { Class.forName("android.car.Car") }.isSuccess

    /**
     * Pure: the Car API's gear value (sensor 7) as Nova's gear.
     *
     * As observed on the car: sensor 7 is the vehicle HAL's
     * GEAR_SELECTION, and the car service converts every value before an app sees it: the HAL's NEUTRAL 0x1 -> 0,
     * REVERSE 0x2 -> 102, PARK 0x4 -> 101, DRIVE 0x8 -> 100, GEAR_1..GEAR_9 (0x10..0x1000) -> 1..9. A HAL value outside
     * that list is dropped (no event), and the car service then keeps answering with the LAST good event: so a Park
     * the head unit's HAL doesn't send as 0x4 reads as whatever gear came before it (D or R), or nothing after a start.
     * Seen in this car: D reads 100 and R 102; standing in Park reads 0 or the old gear. That is why the car's own gear
     * signal from its log ([gearFromLog]) comes first and this is only the fallback ([bestGear]).
     *
     * The car service never passes the HAL's raw bits through (every value is converted or dropped, as in AOSP),
     * so a 2, 4 or 8 can't be a raw R, P or D: they stay UNKNOWN, which never makes the car count as parked. 1, 3, 5,
     * 6, 7 and 9 (converted GEAR_n, can't happen on an EV) read as D: never Park, which is what matters.
     *
     * This is only the car service's table (AOSP SensorHalService.mMgrGearToHalMap, the same on this ICC): 0 is the
     * HAL's NEUTRAL. Whether a 0 means N or a Park the HAL doesn't send as 0x4 is decided in [sensorGear].
     */
    fun gearOf(v: Int?): Gear = when (v) {
        null -> Gear.UNKNOWN
        101 -> Gear.P
        102 -> Gear.R
        0 -> Gear.N
        100, 1, 3, 5, 6, 7, 9 -> Gear.D
        else -> Gear.UNKNOWN
    }

    /**
     * Pure: the car's own gear signal from one line of its log, or null if the line says nothing about it. The car
     * maker's vehicle service logs each change of the drive unit's gear signal ("event=onGearSignalChanged(gear_P)"),
     * and its system UI logs the same signal when it checks for Park before an update ("vhal gear position: gear_P"):
     * the gear its own update logic trusts. The signal's values: 0 not known yet, 1 P, 2 N, 3 R, 4 D, 6 E and 7 S (the
     * eco and sport drive positions), 5 and 8 reserved.
     */
    fun gearFromLog(line: String): Gear? =
        LOG_GEAR.find(line)?.groupValues?.get(1)?.let { signalGear(it) }
            ?: (LOG_GEAR_ROTATION.find(line)?.groupValues?.get(1)?.let { signalGear(it) }
                ?: LOG_GEAR_POSITION.find(line)?.groupValues?.get(1)?.let { positionGear(it) })
                ?.takeIf { it != Gear.P }      // RotationMediator: never Park evidence, see LOG_GEAR_ROTATION
    /**
     * The lines that carry the VCU's gear signal (vendor property FISKER_BUS1_VCU_GEARSIG, 0x2140019a, decoded by
     * FiskerVehicleVHALServiceImpl to GearSignalState), by the app that logs them; which ones a car writes depends on
     * its software version, so each is read:
     * - "event=onGearSignalChanged(gear_P)": the vehicle service itself, on each change;
     * - "vhal gear position: gear_P, in park?: true": the system UI's update check (FiskerSystemUiHost);
     * - "RotationMediator: init: gearSignal: gear_P": FiskerHome's screen rotation ([LOG_GEAR_ROTATION]).
     */
    private val LOG_GEAR = Regex("""(?:onGearSignalChanged\(|vhal gear position: )(\w+)""")
    /**
     * FiskerHome's RotationMediator line. Its observer is bound to FiskerActivity's lifecycle (LiveData.observe with
     * the activity), so it logs nothing while FiskerHome is in the background, e.g. while Driftwood is on screen: its
     * last line can be a P from before the car was shifted to D. So its N, R and D are read (a stale one only ever
     * means less Park) but its P is ignored ([gearFromLog]): it is never evidence of Park.
     */
    private val LOG_GEAR_ROTATION = Regex("""RotationMediator[^:]*: init: gearSignal: (?!carState)(\w+)""")
    /** FiskerHome's own decode of the same signal, logged right after it: "carState.gearPosition = PARK". */
    private val LOG_GEAR_POSITION = Regex("""RotationMediator[^:]*: init: gearSignal: carState\.gearPosition = (\w+)""")

    /**
     * Pure: FiskerHome's GearPosition (its RotationMediator maps GearSignalState gear_P -> PARK, gear_N -> NEUTRAL,
     * R_gear -> REVERSE, D_gear -> DRIVE, gear_E -> ECHO, gear_S -> SPORT, everything else -> NONE) as Nova's gear.
     */
    fun positionGear(name: String): Gear = when (name) {
        "PARK" -> Gear.P
        "NEUTRAL" -> Gear.N
        "REVERSE" -> Gear.R
        "DRIVE", "ECHO", "SPORT" -> Gear.D
        else -> Gear.UNKNOWN            // "NONE"
    }

    /**
     * Pure: one of the gear signal's names, as the car's log writes them, as Nova's gear. Fisker's GearSignalState
     * (fisker.serviceapi.vhal, raw value -> name): 0 Undefined_initial_value, 1 gear_P, 2 gear_N, 3 R_gear, 4 D_gear,
     * 5 Reserved, 6 gear_E, 7 gear_S, 8 ReservedFuture; anything outside 0..8 is Undefined_initial_value. Fisker's own
     * apps call the car parked only on gear_P (FiskerSystemUiHost "in park?", RotationMediator, the settings pages).
     */
    fun signalGear(name: String): Gear = when (name) {
        "gear_P" -> Gear.P
        "gear_N" -> Gear.N
        "R_gear" -> Gear.R
        "D_gear", "gear_E", "gear_S" -> Gear.D
        else -> Gear.UNKNOWN            // "Undefined_initial_value", "Reserved", "ReservedFuture", "null"
    }

    /** FISKER_BUS1_VCU_GEARSIGVLD: 0 Initializing, 1 Valid, 2 Invalid (Fisker's GearSignalValidity). */
    const val GEARSIG_VALID = 1
    /** FISKER_BUS1_VCU_GEARSIG's raw value for P (Fisker's GearSignalState gear_P). */
    const val GEARSIG_P = 1
    /** ESP's own speed (km/h, valid) above which a P from the gear signal is not believed (same line as [MOVING_CENTI_KMH]). */
    const val GEARSIG_MOVING_KMH = 3.0

    /**
     * Pure: FISKER_BUS1_VCU_GEARSIG's raw value as Fisker's GearSignalState name (0 Undefined_initial_value, 1 gear_P,
     * 2 gear_N, 3 R_gear, 4 D_gear, 5 Reserved, 6 gear_E, 7 gear_S, 8 ReservedFuture; anything else undefined).
     */
    fun gearSigName(code: Int?): String = when (code) {
        1 -> "gear_P"; 2 -> "gear_N"; 3 -> "R_gear"; 4 -> "D_gear"; 5 -> "Reserved"; 6 -> "gear_E"; 7 -> "gear_S"
        8 -> "ReservedFuture"; else -> "Undefined_initial_value"
    }

    /** Pure: the raw gear signal as Nova's gear ([signalGear] of its name): E and S drive; 0, 5, 8 and the rest are UNKNOWN. */
    fun gearSigGear(code: Int?): Gear = signalGear(gearSigName(code))

    /**
     * Pure: the gear from the car's real gear signal read through the bridge (BridgeGear), or null when there is no
     * reading of it (the signal or its validity unread) and the head unit's own logic decides. A validity ([valid]) that
     * reads anything but [GEARSIG_VALID] (Initializing, Invalid) is UNKNOWN: the car itself says the gear isn't known, so
     * no other source's P is believed either. A valid reading is decoded with [gearSigGear] (an undefined or reserved
     * code is UNKNOWN, never P). A P while ESP's valid speed is above [GEARSIG_MOVING_KMH] is distrusted: UNKNOWN.
     */
    fun bridgeGear(sig: Int?, valid: Int?, espKmh: Double?, espValid: Int?): Gear? {
        if (valid != null && valid != GEARSIG_VALID) return Gear.UNKNOWN
        if (valid == null || sig == null) return null
        val g = gearSigGear(sig)
        if (g == Gear.P && espValid == GEARSIG_VALID && espKmh != null && kotlin.math.abs(espKmh) > GEARSIG_MOVING_KMH) return Gear.UNKNOWN
        return g
    }

    /** Pure: [bridgeGear] of a fresh [BridgeGear.Reading] (null: none). */
    fun bridgeGear(r: BridgeGear.Reading?): Gear? = r?.let { bridgeGear(it.sig, it.valid, it.speedKmh, it.speedValid) }

    /**
     * Pure: which source the gear comes from, for the Drive log (one line per change): the car's gear signal through
     * the bridge, or the head unit's own logic and why the signal wasn't used.
     */
    fun gearSource(r: BridgeGear.Reading?, bridgeSeen: Boolean): String {
        val g = bridgeGear(r)
        return when {
            g != null -> "gear source: car gear signal (bridge)" + when {
                g != Gear.UNKNOWN -> ""
                r!!.valid != GEARSIG_VALID -> ", gear unknown: the car says it isn't valid (${when (r.valid) { 0 -> "initializing"; 2 -> "invalid"; else -> "${r.valid}" }})"
                gearSigGear(r.sig) == Gear.P -> ", P not believed while ESP reads moving"
                else -> ", gear unknown: ${BridgeGear.describeSignal(r)}"
            }
            r != null -> "gear source: head unit (gear signal ${if (r.valid == null) "validity unread" else "unread"})"
            bridgeSeen -> "gear source: head unit (gear signal not read lately)"
            else -> "gear source: head unit"
        }
    }

    /** How long after the log reader's last read its gear still counts: the reader reads every 10 s. */
    const val LOG_FRESH_MS = 30_000L

    /**
     * How long after the log reader's last read the "Both" mode still takes the log's values (and the range) from the
     * head unit rather than the OBD adapter. Longer than [LOG_FRESH_MS]: a read on the ADB path can take a 10 s pause
     * plus a 15 s command, and handing the range to the adapter's estimate and back on each slow read makes it jump.
     */
    const val LOG_STALE_MS = 60_000L

    /**
     * Pure: the fields of a reading that came from the car's log ([logKeys], plus the range, which is the log's or
     * estimated from it) once the log reader hasn't read within [LOG_STALE_MS] of [nowMs]: still shown with the car's
     * own data alone, but in the "Both" mode the OBD adapter takes them over (CarFeed.kt). Empty while it reads.
     */
    fun logStaleKeys(logKeys: Set<String>, aliveAtMs: Long, nowMs: Long): Set<String> =
        if (aliveAtMs > 0 && nowMs - aliveAtMs in 0..LOG_STALE_MS) emptySet()
        else logKeys + CarKeys.RANGE_KM + CarKeys.RANGE_ESTIMATED

    /** Pure: [gear] from the log while the reader read it within [LOG_FRESH_MS] of [nowMs], else null. */
    fun logGearIfFresh(gear: Gear?, aliveAtMs: Long, nowMs: Long): Gear? =
        gear?.takeIf { aliveAtMs > 0 && nowMs - aliveAtMs in 0..LOG_FRESH_MS }

    /**
     * 3 km/h, in 0.01 km/h: faster than this, a P reading is stale (a car in Park can't move). The same line as
     * [DriveConfirm.SPEED_CENTI_KMH], so there is no speed where a wrong P keeps the car "parked" and also blocks
     * the drive guard's speed evidence.
     */
    const val MOVING_CENTI_KMH = org.oceanlive.nova.car.DriveConfirm.SPEED_CENTI_KMH

    /** How long the bridge's gear reading may lag behind the Car API's change: a few polls, and its freshness. */
    const val BRIDGE_LAG_MS = 3_000L

    /**
     * Pure: whether the [shown] gear is what the car itself says now: its gear signal through the bridge, its own log while
     * there is no signal, or a change the Car API reported within the last [BRIDGE_LAG_MS]. The Car API's gear alone isn't
     * (its old D can stay after the return to Park): camping mode doesn't end for that at once (icc/CampingMode.kt).
     */
    fun gearConfirmed(shown: Gear, bridge: Gear?, fromLog: Gear?, sensorNewer: Boolean, sensorChangeAgeMs: Long): Boolean =
        shown != Gear.UNKNOWN && (shown == bridge || (bridge == null && shown == fromLog) || (sensorNewer && sensorChangeAgeMs in 0..BRIDGE_LAG_MS))

    /** The last published gear while it is confirmed ([gearConfirmed]), else null. */
    @Volatile var confirmedGear: Gear? = null
        private set

    /**
     * The car service's last speed (0.01 km/h) and when it was read (since boot); null: none. For what has to know that the
     * car stands: in the state for the screens a speed that couldn't be read is a 0 as well.
     */
    @Volatile var speedRead: Pair<Int, Long>? = null
        private set

    /** Pure: whether the Car API's gear changed after the log's gear was last read (0 means "not since start"). */
    fun sensorNewer(sensorChangedAtMs: Long, logGearAtMs: Long): Boolean = sensorChangedAtMs > 0 && sensorChangedAtMs > logGearAtMs

    /**
     * Pure: the gear Nova goes by. The car's own gear signal from its log when there is one ([fromLog], already
     * checked fresh), else the Car API's ([sensor]). Except: a D or R from the Car API that CHANGED after the log's
     * gear was read ([sensorNewer]) wins, so a shift out of Park counts at once even if the log is slow or misses it
     * (a D left over from before parking is older than the log's P, so the log's P still wins). A P while the car is
     * moving faster than [MOVING_CENTI_KMH] is a stale reading and counts as UNKNOWN, so nothing meant for Park ever
     * shows while driving.
     *
     * On a car with the bridge, the car's real gear signal ([bridge], from [bridgeGear]: non-null only when read and
     * fresh) comes before all of this, UNKNOWN included (never replaced by another source's P). Only a D or R the Car
     * API changed to within the last [BRIDGE_LAG_MS] ([sensorChangeAgeMs]) still beats a P from it: a shift out of Park
     * counts at once, while the Car API's old D, which stays after the return to Park, doesn't.
     */
    fun bestGear(sensor: Gear, fromLog: Gear?, speedCentiKmh: Int, sensorNewer: Boolean = false, sensorPTrusted: Boolean = true,
                 bridge: Gear? = null, sensorChangeAgeMs: Long = 0L): Gear {
        val sensorShifted = sensorNewer && (sensor == Gear.D || sensor == Gear.R)
        val useLog = fromLog != null && fromLog != Gear.UNKNOWN && !sensorShifted
        val g = when {
            bridge != null -> if (bridge == Gear.P && sensorShifted && sensorChangeAgeMs <= BRIDGE_LAG_MS) sensor else bridge
            useLog -> fromLog!!
            else -> sensorGear(sensor, speedCentiKmh, sensorPTrusted)
        }
        return if (g == Gear.P && speedCentiKmh > MOVING_CENTI_KMH) Gear.UNKNOWN else g
    }

    /**
     * Pure: the Car API's gear ([gearOf]) as far as it can be believed on its own. Its 0 (the HAL's NEUTRAL) is what
     * this car's car service answers while it stands in PARK on the software versions whose HAL doesn't send PARK as
     * 0x4 (seen in the owner's car, and reported by owners as "Driftwood thinks I'm in neutral when I'm in park"): so
     * standing still, a 0 can't tell P from N and is UNKNOWN ("Gear unknown", never Park). Rolling faster than
     * [MOVING_CENTI_KMH] it can't be Park, so it stays N. A P from a Car API that once read P while the car moved
     * (not [pTrusted], see [sensorPContradicted]) is UNKNOWN: that car's HAL encodes the gear some other way.
     */
    fun sensorGear(sensor: Gear, speedCentiKmh: Int, pTrusted: Boolean = true): Gear = when {
        sensor == Gear.N && speedCentiKmh <= MOVING_CENTI_KMH -> Gear.UNKNOWN
        sensor == Gear.P && !pTrusted -> Gear.UNKNOWN
        else -> sensor
    }

    /**
     * Pure: whether this reading proves the Car API's P wrong: it reads P ([sensor]) while the car moves faster than
     * [MOVING_CENTI_KMH]. Once seen, its P is never believed again until Driftwood restarts (only ever less Park).
     */
    fun sensorPContradicted(sensor: Gear, speedCentiKmh: Int): Boolean = sensor == Gear.P && speedCentiKmh > MOVING_CENTI_KMH

    /**
     * Pure: one line for the Drive log with every gear source's raw value and what Driftwood shows, so an owner can
     * send it: the Car API's sensor 7 (raw and decoded), its CURRENT_GEAR and parking brake (logged only), the car's
     * own gear signal from its log (null: none, or not read lately), and the gear used. Speed is left out: the line
     * is added only when it changes (standing/moving is in it).
     */
    fun gearReport(raw: Int?, currentRaw: Int?, parkingBrake: Boolean?, fromLog: Gear?, logReading: Boolean,
                   speedCentiKmh: Int, sensorPTrusted: Boolean, shown: Gear, bridge: BridgeGear.Reading? = null): String =
        "gear sources: " + (bridge?.let { "gear signal ${BridgeGear.describeSignal(it)} | " } ?: "") + "car api raw=${raw ?: "none"} (${gearOf(raw).name}) current_gear raw=${currentRaw ?: "none"} " +
            "parking brake=${parkingBrake ?: "none"} | car log=${fromLog?.name ?: if (logReading) "no gear line" else "not read"} | " +
            "${if (speedCentiKmh > MOVING_CENTI_KMH) "moving" else "standing"}${if (sensorPTrusted) "" else " | car api P not trusted"} " +
            "-> shown ${if (shown == Gear.UNKNOWN) "Gear unknown" else shown.name}"

    /** Pure: the speed in m/s as the link's 0.01 km/h. */
    private fun centiKmh(speedMs: Float?): Int = ((speedMs ?: 0f) * 3.6f * 100).roundToInt().coerceAtLeast(0)

    /** Pure: the readings as the screens' state and signals. [volts12] goes where the screens show the 12 V. */
    /**
     * Pure: whether the car is on. The Ocean's ICC always reports 0 ("undefined") for ignition, and it only runs while
     * the car is awake, so undefined counts as on; only a real lock (1) or off (2) is off.
     */
    fun ignitionOn(ignition: Int?): Boolean = ignition == null || ignition == 0 || ignition >= 3

    fun toState(speedMs: Float?, gear: Int?, ignition: Int?, volts12: Double? = null, logGear: Gear? = null, sensorNewer: Boolean = false,
                sensorPTrusted: Boolean = true, bridgeGear: Gear? = null, sensorChangeAgeMs: Long = 0L): NovaState = NovaState(
        linkUp = speedMs != null || gear != null || logGear != null || bridgeGear != null,
        vehicle = Vehicle(bestGear(gearOf(gear), logGear, centiKmh(speedMs), sensorNewer, sensorPTrusted, bridgeGear, sensorChangeAgeMs), centiKmh(speedMs), ignitionOn(ignition)),
        status = volts12?.let { org.oceanlive.nova.link.Status(org.oceanlive.nova.link.PowerState.RUN, false, org.oceanlive.nova.link.Why.NONE, (it * 1000).roundToInt(), 0) },
    )

    /** The 12 V system as the audio amplifier measures it (a property Harman's audio service keeps up to
     *  date; 14.4 V while the car charges its 12 V battery). Readable by any app. */
    fun amplifierVolts(): Double? = runCatching {
        (propGet?.invoke(null, "sys.external.amplifier.volt") as String).trim().toDoubleOrNull()
    }.getOrNull()?.takeIf { it in 5.0..20.0 }

    /** SystemProperties.get, looked up once (it was found again twice a second). */
    private val propGet: java.lang.reflect.Method? by lazy {
        runCatching { Class.forName("android.os.SystemProperties").getMethod("get", String::class.java) }.getOrNull()
    }

    fun toSignals(speedMs: Float?, odometerKm: Float?, gear: Int?, logGear: Gear? = null, sensorNewer: Boolean = false,
                  sensorPTrusted: Boolean = true, bridgeGear: Gear? = null, sensorChangeAgeMs: Long = 0L): Map<String, Double> = buildMap {
        odometerKm?.let { put(CarKeys.ODOMETER_KM, it.toDouble()) }
        val moving = (speedMs ?: 0f) > 0.5f
        val g = bestGear(gearOf(gear), logGear, centiKmh(speedMs), sensorNewer, sensorPTrusted, bridgeGear, sensorChangeAgeMs)
        if (gear != null || speedMs != null || logGear != null || bridgeGear != null) put(CarKeys.DRIVE_STATE, if (moving || g == Gear.D || g == Gear.R) 1.0 else 0.0)
    }

    fun activate(context: Context) {
        if (car != null || !available()) return
        val app = context.applicationContext
        appContext = app
        prefs = app.getSharedPreferences("nova", Context.MODE_PRIVATE).also { p ->
            p.getFloat("rangeKmPerKwh", 0f).toDouble().takeIf { it in RangeCheck.MIN_KM_PER_KWH..RangeCheck.MAX_KM_PER_KWH }?.let { kmPerKwh = it }
        }
        runCatching {
            val cls = Class.forName("android.car.Car")
            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    sensors = runCatching { cls.getMethod("getCarManager", String::class.java).invoke(car, "sensor") }.getOrNull()
                    startPolling()
                    startLogReader()
                    BridgeGear.start()          // the car's real gear signal, on cars with the bridge
                    BackgroundCar.start(app)    // and what trips, charging and Navigate need of it
                }
                override fun onServiceDisconnected(name: ComponentName?) { sensors = null }
            }
            car = cls.getMethod("createCar", Context::class.java, ServiceConnection::class.java).invoke(null, app, conn)
            cls.getMethod("connect").invoke(car)
        }.onFailure { car = null }
    }

    fun deactivate() {
        poll?.let { pollHandler.removeCallbacks(it) }
        poll = null
        BridgeGear.stop()
        BackgroundCar.stop()
        runCatching { car?.javaClass?.getMethod("disconnect")?.invoke(car) }
        car = null
        runCatching { logProcess?.destroy() }
        sensors = null
        lastRawGear = Int.MIN_VALUE           // the next first reading is again not a "change"
        sensorsAtMs = 0L
        sensorChangedAtMs = 0L
        noGearSinceMs = 0L
        lastGearReport = null
        lastGearSource = null
        confirmedGear = null
        speedRead = null
    }

    private fun startPolling() {
        // a reconnect of the car service calls this again: the loop already running is replaced, never doubled
        poll?.let { pollHandler.removeCallbacks(it) }
        val r = object : Runnable {
            override fun run() {
                if (poll !== this) return                   // replaced (a reconnect) or stopped (deactivate)
                val s = sensors
                if (s == null) {
                    // the car service went (it restarts now and then): after a moment its last reading isn't the car's any more
                    val since = android.os.SystemClock.elapsedRealtime()
                    if (sensorsAtMs > 0 && since - sensorsAtMs >= SENSORS_GONE_MS) {
                        confirmedGear = null             // the gear published here is unknown: nothing confirms one
                        val bridge = BackgroundCar.signals()
                        org.oceanlive.nova.CarFeed.headUnit(toState(null, null, null, amplifierVolts()),
                            publishWith(bridge, emptyMap(), fromLog, carRange, kmPerKwh, System.currentTimeMillis(), energyAtMs),
                            stale = logStaleKeys(fromLog.keys, logAliveAtMs, since) - bridge.keys)
                    }
                } else {
                    sensorsAtMs = android.os.SystemClock.elapsedRealtime()
                    val speed = float(s, SPEED)
                    val odo = float(s, ODOMETER)
                    val gear = int(s, GEAR)
                    val ign = int(s, IGNITION)
                    val now = System.currentTimeMillis()
                    val sinceBoot = android.os.SystemClock.elapsedRealtime()   // the clock of logAliveAtMs
                    val fromLogGear = logGearIfFresh(logGear, logAliveAtMs, sinceBoot)
                    // the raw values at the first reading after each start, then the gear once per change: shows
                    // what this car's Car API sends in each gear next to the car's own signal from its log
                    if (!firstLogged) {
                        firstLogged = true
                        android.util.Log.i("HeadUnit", "first reading: gear raw=$gear -> ${gearOf(gear)} current_gear raw=${int(s, CURRENT_GEAR)} " +
                            "log gear=${fromLogGear?.letter} speed=$speed ign=$ign")
                    }
                    if (gear == null) { if (noGearSinceMs == 0L && hasNone(s, GEAR)) noGearSinceMs = sinceBoot }
                    else {
                        // the first reading after a start isn't a change: an old D standing from before parking
                        // must not beat the log's P. Nor is a read that failed in between.
                        if (gearChanged(lastRawGear, gear, if (noGearSinceMs > 0) sinceBoot - noGearSinceMs else 0L)) sensorChangedAtMs = sinceBoot
                        noGearSinceMs = 0L
                        if (gear != lastRawGear) {
                            lastRawGear = gear
                            android.util.Log.i("HeadUnit", "gear raw=$gear -> ${gearOf(gear)} current_gear raw=${int(s, CURRENT_GEAR)} log gear=${fromLogGear?.letter}")
                        }
                    }
                    val newer = sensorNewer(sensorChangedAtMs, logGearAtMs)
                    val changeAge = sinceBoot - sensorChangedAtMs      // both since boot, like BridgeGear's readings
                    val centi = centiKmh(speed)
                    if (speed != null) speedRead = centi to sinceBoot
                    if (sensorPTrusted && sensorPContradicted(gearOf(gear), centi)) {
                        sensorPTrusted = false
                        android.util.Log.w("HeadUnit", "the Car API read P while moving: its P is not trusted until restart")
                    }
                    // The car's real gear signal through the bridge (only on cars with it): first, while valid and fresh
                    val bridgeReading = BridgeGear.fresh()
                    val fromBridge = bridgeGear(bridgeReading)
                    val source = gearSource(bridgeReading, BridgeGear.seen)
                    if (source != lastGearSource) {
                        lastGearSource = source
                        runCatching { DriveLog.add(source) }
                        android.util.Log.i("HeadUnit", source)
                    }
                    val state = toState(speed, gear, ign, amplifierVolts(), fromLogGear, newer, sensorPTrusted, fromBridge, changeAge)
                    // Every gear source's raw value in the Drive log, once per change (owners can send it from Drive check)
                    val report = gearReport(gear, int(s, CURRENT_GEAR), bool(s, PARKING_BRAKE), fromLogGear,
                        logAliveAtMs > 0, centi, sensorPTrusted, state.vehicle!!.gear, bridgeReading)
                    if (report != lastGearReport) {
                        lastGearReport = report
                        runCatching { DriveLog.add(report) }
                        android.util.Log.i("HeadUnit", report)
                    }
                    confirmedGear = state.vehicle.gear.takeIf { gearConfirmed(it, fromBridge, fromLogGear, newer, changeAge) }
                    // Through CarFeed: straight to Hub, or merged with the OBD adapter's in the "Both" mode.
                    val bridge = BackgroundCar.signals()      // battery, range, power and charging with nothing plugged in
                    org.oceanlive.nova.CarFeed.headUnit(state,
                        publishWith(bridge, toSignals(speed, odo, gear, fromLogGear, newer, sensorPTrusted, fromBridge, changeAge), fromLog, carRange, kmPerKwh, now, energyAtMs),
                        stale = logStaleKeys(fromLog.keys, logAliveAtMs, sinceBoot) - bridge.keys)
                }
                if (poll === this) pollHandler.postDelayed(this, 500)
            }
        }
        poll = r
        pollHandler.post(r)
    }

    /** The sensor manager's getLatestSensorEvent and the event's value fields, looked up once per class: the poll
     *  (twice a second, on its own thread since) used to list every method of the manager eight times per tick. */
    private var latestMethod: Pair<Class<*>, java.lang.reflect.Method>? = null
    private var floatField: Pair<Class<*>, java.lang.reflect.Field>? = null
    private var intField: Pair<Class<*>, java.lang.reflect.Field>? = null

    private fun latest(s: Any, type: Int): Any? {
        val m = latestMethod?.takeIf { it.first === s.javaClass }?.second
            ?: s.javaClass.methods.first { it.name == "getLatestSensorEvent" }.also { latestMethod = s.javaClass to it }
        return m.invoke(s, type)
    }
    private fun event(s: Any, type: Int): Any? = runCatching { latest(s, type) }.getOrNull()
    /** Whether the car service answers that it has no reading of [type] yet; false when it didn't answer (it throws then). */
    private fun hasNone(s: Any, type: Int): Boolean = runCatching { latest(s, type) == null }.getOrDefault(false)

    private fun field(e: Any, name: String, cached: Pair<Class<*>, java.lang.reflect.Field>?, keep: (Pair<Class<*>, java.lang.reflect.Field>) -> Unit) =
        cached?.takeIf { it.first === e.javaClass }?.second ?: e.javaClass.getField(name).also { keep(e.javaClass to it) }

    /** One read of the sensor (one binder call), not two. */
    private fun float(s: Any, type: Int): Float? = runCatching {
        val e = event(s, type)!!
        (field(e, "floatValues", floatField) { floatField = it }.get(e) as FloatArray).firstOrNull()
    }.getOrNull()

    private fun bool(s: Any, type: Int): Boolean? = runCatching {
        val e = event(s, type)!!
        (field(e, "intValues", intField) { intField = it }.get(e) as IntArray).firstOrNull()?.let { it != 0 }
    }.getOrNull()

    private fun int(s: Any, type: Int): Int? = runCatching {
        val e = event(s, type)!!
        (field(e, "intValues", intField) { intField = it }.get(e) as IntArray).firstOrNull()
    }.getOrNull()
}
