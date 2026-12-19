package org.oceanlive.nova.icc

/**
 * Settings, Car buttons, "Button lights" (ICC only): the floating buttons' backlight. Fisker's launcher used to send the
 * level (ICC_BACKGNDBRILVL, VhalBridge.WriteRules.BACKLIGHT_SET); with it hidden the buttons stayed dark. Confirmed in
 * the owner's car: 255 lights them and the owner wants it kept there. There is no usable readback (the BCM's
 * confirmation always reads 0), and the level may not survive the car's sleep, so Driftwood sends it:
 *  - once the bridge answers after Driftwood's service started, or again after it was down, or after the car slept;
 *  - whenever the level (or on/off) changes;
 *  - as a keep-alive every [KEEP_ALIVE_MS] while the car is awake.
 * Off sends nothing (never 0). Never in Demo; any gear (interior illumination). The decisions here are pure and
 * unit-tested; ButtonLightsRunner does the sending on its own thread.
 */
object ButtonLights {
    /** On by default on the ICC, at Max. */
    const val DEFAULT_ON = true
    const val DEFAULT_LEVEL = 255
    val RANGE = VhalBridge.WriteRules.BACKLIGHT_RANGE

    /** The light keep-alive while the car is awake: one cheap write. */
    const val KEEP_ALIVE_MS = 5 * 60_000L
    /** How often the runner looks (bridge up? setting changed?). Each look is a cached probe at most, never a write. */
    const val TICK_MS = 10_000L
    /**
     * A gap this long between two looks (on the clock that counts sleep) means the head unit slept in between: the
     * level is sent again at once.
     */
    const val WAKE_GAP_MS = 3 * TICK_MS
    /** After a failed send: wait this long before trying again (the bridge being up). */
    const val RETRY_MS = 30_000L

    enum class Preset(val label: String, val level: Int) { LOW("Low", 40), MEDIUM("Medium", 120), HIGH("High", 200), MAX("Max", 255) }

    data class Settings(val on: Boolean = DEFAULT_ON, val level: Int = DEFAULT_LEVEL)

    /** Pure: [s] with the level kept within 0..255. */
    fun sanitize(s: Settings): Settings = s.copy(level = s.level.coerceIn(RANGE))

    /** Pure: the preset at exactly [level] (null: a custom level). */
    fun presetOf(level: Int): Preset? = Preset.entries.firstOrNull { it.level == level }

    /** Pure: how the level reads in Settings. */
    fun label(level: Int): String = presetOf(level)?.label ?: "Custom ($level)"

    /**
     * What the runner remembers between looks. [sentLevel]/[sentAt]: the last level the car accepted and when (null:
     * nothing sent since start, wake, the bridge coming back, or a change). [bridgeUp]: the bridge answered at the last
     * look. [lastLook]: when the last look was (null: none yet). [failedAt]: the last send that failed (null: none since).
     */
    data class State(
        val sentLevel: Int? = null, val sentAt: Long? = null, val bridgeUp: Boolean = false,
        val lastLook: Long? = null, val failedAt: Long? = null,
    )

    /** One look: the clock (counting sleep), whether the bridge answers, the settings, Demo. */
    data class Obs(val now: Long, val bridgeUp: Boolean, val settings: Settings, val demo: Boolean)

    enum class Why { START, BRIDGE_BACK, WAKE, CHANGED, KEEP_ALIVE, RETRY }

    /** The decision: [send] the level to send now (null: nothing), why, and the state to keep. */
    data class Step(val state: State, val send: Int? = null, val why: Why? = null)

    /** Pure: what to do at one look. */
    fun decide(s: State, o: Obs): Step {
        val slept = s.lastLook != null && o.now - s.lastLook >= WAKE_GAP_MS
        val cfg = sanitize(o.settings)
        // off, Demo, or no bridge: nothing sent, and the next send starts afresh
        if (!cfg.on || o.demo || !o.bridgeUp)
            return Step(State(bridgeUp = o.bridgeUp, lastLook = o.now))
        val base = s.copy(bridgeUp = true, lastLook = o.now)
        val why = when {
            slept -> Why.WAKE
            s.lastLook == null -> Why.START
            !s.bridgeUp -> Why.BRIDGE_BACK
            s.sentLevel == null && s.failedAt != null -> if (o.now - s.failedAt >= RETRY_MS) Why.RETRY else null
            s.sentLevel == null -> Why.START
            s.sentLevel != cfg.level -> Why.CHANGED
            s.sentAt == null || o.now - s.sentAt >= KEEP_ALIVE_MS ->
                if (s.failedAt != null && o.now - s.failedAt < RETRY_MS) null else Why.KEEP_ALIVE
            else -> null
        } ?: return Step(base)
        return Step(base, cfg.level, why)
    }

    /** Pure: the state after the send [step] asked for went through ([ok]) or not. */
    fun sent(s: State, level: Int, now: Long, ok: Boolean): State =
        if (ok) s.copy(sentLevel = level, sentAt = now, failedAt = null)
        else s.copy(sentLevel = null, sentAt = null, failedAt = now)
}
