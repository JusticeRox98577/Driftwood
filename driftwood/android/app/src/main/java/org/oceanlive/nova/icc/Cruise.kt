package org.oceanlive.nova.icc

import org.oceanlive.nova.car.CarKeys

/**
 * The car's own adaptive cruise, as the ICC reports it. ICC software only, and read-only: Nova never sends a
 * speed, gap or brake request. The factory system does the driving; Nova shows what it is doing.
 *
 * Source: Fisker's vehicle service writes every car event to the system log as
 * `event=on<Name>Changed(<value>)` (the same lines [HeadUnit.parseLog] reads the battery from). The cruise
 * events' exact names aren't confirmed on a car yet, so names are matched by what they contain (ACC, cruise,
 * set speed, gap, lead), and every cruise event seen is kept in [seen] for the "Listen to cruise" capture
 * (Settings, ADB), which confirms which ones are real.
 */
object Cruise {
    /** [CarKeys.CRUISE_STATE] values. */
    enum class Status(val code: Int, val label: String) {
        OFF(0, "Cruise off"),
        STANDBY(1, "Cruise ready"),
        ACTIVE(2, "Cruise on"),
        OVERRIDE(3, "Driver override"),
        FAULT(4, "Cruise unavailable");

        companion object {
            fun of(code: Double?): Status? = code?.toInt()?.let { c -> entries.firstOrNull { it.code == c } }
        }
    }

    /** Fisker's event lines. The name group must mention cruise; the value is whatever is in the brackets. */
    private val EVENT = Regex("""event=on([A-Za-z0-9_]+?)(?:Changed|Update[d]?)?\(([^)]*)\)""")

    /**
     * Pure: whether an event name is about adaptive cruise. "Acc" counts only as its own word part
     * (AccStatus, ACC_SET_SPEED), never inside Accel, Accessory or Account.
     */
    fun isCruiseName(name: String): Boolean = name.contains("cruise", ignoreCase = true) || ACC_NAME.containsMatchIn(name)
    private val ACC_NAME = Regex("""(?:^|[a-z_])(?:Acc|ACC)(?!ESS|EL|OUNT)(?=[A-Z_0-9]|$)""")

    /** One cruise event from the log: its name and what was in its brackets. */
    data class Event(val name: String, val raw: String)

    /** Pure: the cruise event [line] carries, or null. The log reader looks once per line, for [parse] and [note]. */
    fun event(line: String): Event? {
        if ("event=on" !in line) return null
        val m = EVENT.find(line) ?: return null
        return if (isCruiseName(m.groupValues[1])) Event(m.groupValues[1], m.groupValues[2]) else null
    }

    /** Pure: one log line -> the cruise values it carries (empty if none). */
    fun parseLog(line: String): Map<String, Double> = event(line)?.let { parse(it) } ?: emptyMap()

    /** Pure: the values an event carries (empty if none). */
    fun parse(event: Event): Map<String, Double> {
        val name = event.name
        val raw = event.raw.trim()
        val num = raw.toDoubleOrNull()
        val n = name.lowercase()
        val out = HashMap<String, Double>()
        when {
            "setspeed" in n || "targetspeed" in n || "set_speed" in n || "cruisespeed" in n ->
                num?.let { speedKmh(n, it) }?.takeIf { it in 0.0..250.0 }?.let { out[CarKeys.CRUISE_SET_KMH] = it }
            "gap" in n || "headway" in n || "followdist" in n || "distancelevel" in n || "timegap" in n ->
                num?.takeIf { it in 0.0..10.0 }?.let { out[CarKeys.CRUISE_GAP] = it }
            ("lead" in n || "target" in n || "object" in n) && ("distance" in n || "range" in n) ->
                num?.takeIf { it in 0.0..300.0 }?.let { out[CarKeys.LEAD_DISTANCE_M] = it }
            "lead" in n || "targetdetect" in n || "vehicleahead" in n ->
                flag(raw)?.let { out[CarKeys.LEAD_SEEN] = if (it) 1.0 else 0.0 }
            "fault" in n || "error" in n || "unavailable" in n ->
                flag(raw)?.let { if (it) out[CarKeys.CRUISE_STATE] = Status.FAULT.code.toDouble() }
            "override" in n -> flag(raw)?.let { if (it) out[CarKeys.CRUISE_STATE] = Status.OVERRIDE.code.toDouble() }
            else -> status(raw)?.let { out[CarKeys.CRUISE_STATE] = it.code.toDouble() }
        }
        return out
    }

    /** Pure: a set speed in km/h, from the units the event name mentions (km/h when it names none). */
    fun speedKmh(lowerName: String, v: Double): Double = when {
        "mph" in lowerName -> v * 1.609344
        "mps" in lowerName || "meterpersecond" in lowerName || "metrespersecond" in lowerName -> v * 3.6
        else -> v
    }

    /**
     * Pure: a state value. Text first (the clearest); a bare number only for 0 (off), as other codes vary.
     * Off words are checked before on words, so "inactive" and "unavailable" never read as on.
     */
    fun status(raw: String): Status? {
        val t = raw.trim().lowercase().replace(STATE_PREFIX, "")     // "AccState.ACTIVE", "state: active"
        return when {
            FAULT_WORDS.containsMatchIn(t) -> Status.FAULT
            OVERRIDE_WORDS.containsMatchIn(t) -> Status.OVERRIDE
            OFF_WORDS.containsMatchIn(t) || t.toDoubleOrNull() == 0.0 -> Status.OFF
            ACTIVE_WORDS.containsMatchIn(t) -> Status.ACTIVE
            STANDBY_WORDS.containsMatchIn(t) -> Status.STANDBY
            else -> null
        }
    }
    private val STATE_PREFIX = Regex("""^[a-z_ ]*[a-z][a-z0-9_ ]*[.:]\s*""")
    private fun words(any: String) = Regex("""(?:^|[^a-z])(?:$any)(?:[^a-z]|$)""")
    private val FAULT_WORDS = words("fault|error|failed|failure|unavailable|malfunction")
    private val OVERRIDE_WORDS = words("override|overridden|driver_?override")
    private val OFF_WORDS = words("off|false|disabled|inactive|not_?active")
    private val ACTIVE_WORDS = words("active|engaged|controlling|control|resume|hold|on_?active")
    private val STANDBY_WORDS = words("standby|ready|available|enabled|armed|on|true|main_?on")

    private fun flag(raw: String): Boolean? = when (raw.lowercase()) {
        "true", "1", "on", "yes", "detected" -> true
        "false", "0", "off", "no", "none" -> false
        else -> raw.toDoubleOrNull()?.let { it != 0.0 }
    }

    /** Words for the log filter (`grep -iE`): what [HeadUnit]'s reader must let through for [parseLog]. */
    const val LOG_WORDS = "cruise|onAcc|ACC_|adas|headway|setSpeed|TimeGap|LeadVehicle"

    // ---- what has been seen, for the capture and Settings ----
    private val names = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Remembers every cruise event name and its last raw value (only names [isCruiseName] accepts). */
    fun note(line: String) { event(line)?.let { note(it) } }
    fun note(event: Event) { names[event.name] = event.raw.take(60) }

    /** Cruise event names seen since Nova started, with their last value. */
    fun seen(): Map<String, String> = names.toSortedMap()

    /**
     * ADB shell commands for the "Listen to cruise" capture: clear the log, 40 s while the driver uses the
     * cruise buttons as normal (on, set, + / -, gap, cancel), then every cruise, ACC and ADAS line, the event
     * names counted, and the vehicle HAL's properties. Only reads.
     */
    fun listenCommands(seconds: Int = 40): Array<String> = arrayOf(
        "logcat -c; sleep $seconds; logcat -d -v time | grep -vE 'ipcclient|SecureTime' | " +
            "grep -iE '$LOG_WORDS|onPropertyEvent|CarPropertyEvent' | head -500",
        "logcat -d -v brief | grep -oE 'event=on[A-Za-z0-9_]+' | sort | uniq -c | sort -rn | head -120",
        "lshal debug android.hardware.automotive.vehicle@2.0::IVehicle/default 2>&1 | grep -iE 'cruise|acc|adas|0x2[0-9a-f]{3}' | head -200",
        "dumpsys activity service com.android.car --hal 2>&1 | grep -iE -B1 -A2 'cruise|adas|acc' | head -200",
    )
}
