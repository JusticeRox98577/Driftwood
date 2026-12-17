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
    fun isCruiseName(name: String): Boolean =
        Regex("""(?i)cruise""").containsMatchIn(name) ||
            Regex("""(?:^|[a-z_])(?:Acc|ACC)(?!ESS|EL|OUNT)(?=[A-Z_0-9]|$)""").containsMatchIn(name)

    /** Pure: one log line -> the cruise values it carries (empty if none). */
    fun parseLog(line: String): Map<String, Double> {
        val m = EVENT.find(line) ?: return emptyMap()
        val name = m.groupValues[1]
        if (!isCruiseName(name)) return emptyMap()
        val raw = m.groupValues[2].trim()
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
        val t = raw.trim().lowercase().replace(Regex("""^[a-z_ ]*[a-z][a-z0-9_ ]*[.:]\s*"""), "") // "AccState.ACTIVE", "state: active"
        fun has(words: String) = Regex("""(?:^|[^a-z])(?:$words)(?:[^a-z]|$)""").containsMatchIn(t)
        return when {
            has("fault|error|failed|failure|unavailable|malfunction") -> Status.FAULT
            has("override|overridden|driver_?override") -> Status.OVERRIDE
            has("off|false|disabled|inactive|not_?active") || t.toDoubleOrNull() == 0.0 -> Status.OFF
            has("active|engaged|controlling|control|resume|hold|on_?active") -> Status.ACTIVE
            has("standby|ready|available|enabled|armed|on|true|main_?on") -> Status.STANDBY
            else -> null
        }
    }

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
    fun note(line: String) {
        val m = EVENT.find(line) ?: return
        if (isCruiseName(m.groupValues[1])) names[m.groupValues[1]] = m.groupValues[2].take(60)
    }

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
