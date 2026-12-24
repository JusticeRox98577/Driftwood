package org.oceanlive.nova.icc

/**
 * Settings, Car buttons, "Ambient lighting" (ICC only): the cabin's ambient lamps. Fisker's launcher used to switch
 * them on; with it hidden they stayed off. Confirmed in the owner's car (docs/vhal-confirmed.md): SETI
 * ICC_SETATMLAMPBRI <b> then SETI ICC_ATMLAMPOPENCMD 1 turns them on, and the overhead console reports it
 * (OHC_FCTCRTSTS reads 1 when on, OHC_CRTBRI the applied brightness). The brightness field is 4 bits: 0..15 read back
 * exactly, anything larger keeps only its low 4 bits (31 -> 15, 50 -> 2, 100 -> 4), so only 0..15 is ever sent.
 * The owner likes 4. Unknown whether it survives the car's sleep: Driftwood assumes not and sends it:
 *  - once the bridge answers after Driftwood's service started, after it was down, or after the car slept;
 *  - whenever the brightness (or on/off) changes;
 *  - as a keep-alive every [KEEP_ALIVE_MS] while the car is awake.
 * Each send is confirmed by reading the console back; not confirmed: tried again after [RETRY_MS], at most
 * [FAST_TRIES] times in a row, then only at the keep-alive pace. Off sends nothing (never OPENCMD 0). Never in Demo;
 * any gear (interior illumination). The decisions here are pure and unit-tested; AmbientLightRunner does the sending
 * on its own thread.
 */
object AmbientLight {
    /** On by default on the ICC, at the owner's "good brightness". */
    const val DEFAULT_ON = true
    const val DEFAULT_BRIGHTNESS = 4
    /** Where both are saved, and their keys in SettingsProvider. */
    const val ON_KEY = "ambientLightOn"
    const val BRIGHTNESS_KEY = "ambientLightBrightness"
    val RANGE = VhalBridge.WriteRules.AMBIENT_BRI_RANGE

    const val KEEP_ALIVE_MS = 5 * 60_000L
    /** How often the runner looks (bridge up? setting changed?). Each look is a cached probe at most, never a write. */
    const val TICK_MS = 10_000L
    /** A gap this long between two looks (on the clock that counts sleep) means the head unit slept in between. */
    const val WAKE_GAP_MS = 3 * TICK_MS
    /** After a send the car didn't confirm: wait this long before trying again. */
    const val RETRY_MS = 30_000L
    /** Unconfirmed sends in a row that are retried after [RETRY_MS]; after that, one try per [KEEP_ALIVE_MS]. */
    const val FAST_TRIES = 4
    /** After the two writes: how long to give the console before reading it back. */
    const val CONFIRM_DELAY_MS = 1_500L

    data class Settings(val on: Boolean = DEFAULT_ON, val brightness: Int = DEFAULT_BRIGHTNESS)

    /** Pure: [s] with the brightness kept within 0..15. */
    fun sanitize(s: Settings): Settings = s.copy(brightness = s.brightness.coerceIn(RANGE))

    /** Pure: what the car applies when [sent] is written to the 4-bit brightness field (its low 4 bits). */
    fun carBrightness(sent: Int): Int = sent and 0xF

    /** What the overhead console reported: [status] FCTCRTSTS (1 = on), [brightness] CRTBRI; null: not read. */
    data class Reading(val status: Int?, val brightness: Int?) {
        val on: Boolean? get() = status?.let { it == 1 }
    }

    /** Pure: the console's reading as Settings shows it. */
    fun describe(r: Reading?): String = when {
        r == null || r.status == null -> "The car's ambient lighting: not read yet"
        r.on == true -> "The car reports: on" + (r.brightness?.let { ", brightness $it" } ?: "")
        else -> "The car reports: off"
    }

    /** Pure: the car confirms ambient lighting on at exactly [brightness]. */
    fun confirms(r: Reading?, brightness: Int): Boolean = r != null && r.status == 1 && r.brightness == brightness

    /**
     * What the runner remembers between looks. [target]: the brightness last sent (null: nothing since start, wake, the
     * bridge coming back, or switching on). [confirmedAt]: when the car last confirmed [target] (null: not confirmed).
     * [failedAt]/[misses]: the last unconfirmed send and how many in a row. [bridgeUp]/[lastLook]: the last look.
     */
    data class State(
        val target: Int? = null, val confirmedAt: Long? = null, val failedAt: Long? = null, val misses: Int = 0,
        val bridgeUp: Boolean = false, val lastLook: Long? = null,
    )

    /** One look: the clock (counting sleep), whether the bridge answers, the settings, Demo. */
    data class Obs(val now: Long, val bridgeUp: Boolean, val settings: Settings, val demo: Boolean)

    enum class Why { START, BRIDGE_BACK, WAKE, CHANGED, KEEP_ALIVE, RETRY }

    /** The decision: [send] the brightness to send now (null: nothing), why, and the state to keep. */
    data class Step(val state: State, val send: Int? = null, val why: Why? = null)

    /** Pure: what to do at one look. */
    fun decide(s: State, o: Obs): Step {
        val slept = s.lastLook != null && o.now - s.lastLook >= WAKE_GAP_MS
        val cfg = sanitize(o.settings)
        // off, Demo, or no bridge: nothing sent, and the next send starts afresh
        if (!cfg.on || o.demo || !o.bridgeUp) return Step(State(bridgeUp = o.bridgeUp, lastLook = o.now))
        val base = s.copy(bridgeUp = true, lastLook = o.now)
        val why = when {
            slept -> Why.WAKE
            s.lastLook == null -> Why.START
            !s.bridgeUp -> Why.BRIDGE_BACK
            s.target == null -> Why.START
            s.target != cfg.brightness -> Why.CHANGED
            s.confirmedAt != null -> if (o.now - s.confirmedAt >= KEEP_ALIVE_MS) Why.KEEP_ALIVE else null
            s.failedAt != null -> {
                val wait = if (s.misses < FAST_TRIES) RETRY_MS else KEEP_ALIVE_MS
                if (o.now - s.failedAt >= wait) (if (s.misses < FAST_TRIES) Why.RETRY else Why.KEEP_ALIVE) else null
            }
            else -> Why.START
        } ?: return Step(base)
        val fresh = why == Why.START || why == Why.BRIDGE_BACK || why == Why.WAKE || why == Why.CHANGED
        return Step(if (fresh) base.copy(misses = 0) else base, cfg.brightness, why)
    }

    /**
     * Pure: the state after a send of [brightness] at [now]: [writesOk] both writes went through, [reading] what the
     * console then reported (null: not read). Confirmed only when it reports on at exactly [brightness].
     */
    fun sent(s: State, brightness: Int, now: Long, writesOk: Boolean, reading: Reading?): State =
        if (writesOk && confirms(reading, brightness)) s.copy(target = brightness, confirmedAt = now, failedAt = null, misses = 0)
        else s.copy(target = brightness, confirmedAt = null, failedAt = now, misses = s.misses + 1)
}
