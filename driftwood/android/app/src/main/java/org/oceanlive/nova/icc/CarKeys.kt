package org.oceanlive.nova.icc

/**
 * The car's hardware keys that reach Android as key events (seen on the owner's car: CarInputService logs "HK event",
 * then dispatches a KeyEvent to the focused window). The pure part, tested without Android (CarKeysTest): the codes,
 * the owner's choices, and which events Driftwood takes.
 *
 * Seen on the car (2026-12-18):
 *   287 / 288  the volume roller under the centre screen, up / down
 *   291 / 292  the left steering-wheel scroll wheel, up / down
 *   289        the left scroll wheel pressed
 *   290        the right scroll wheel pressed (the right wheel's rolling is the cruise speed: the car's own)
 *   286 / 284  the left steering pad's inner / outer buttons (seen 2026-12-18 in the CarKeys log; the order is the
 *              owner's press order, so inner = 286 = next track, outer = 284 = previous track; swappable in learn mode)
 *   285        the left pad's other button, seen 2026-12-19 next to 286 in the owner's presses: previous track too
 * Any other code the owner can give an action in Settings, Car buttons (learn mode); a code nobody mapped is never
 * taken.
 *
 * Where they are handled: the car hands the event to the focused window only, so Driftwood's windows get it while one of
 * them is in front. With another app in front the same press is read from the car's log (icc/CarKeyLog.kt). Both go
 * through [Path], and a press that comes both ways acts once (icc/CarKeyOnce.kt). An accessibility key filter doesn't see
 * these keys at all (icc/CarKeysService.kt).
 */
object CarKeys {
    const val VOLUME_UP = 287
    const val VOLUME_DOWN = 288
    const val LEFT_WHEEL_PRESS = 289
    const val RIGHT_WHEEL_PRESS = 290
    const val LEFT_WHEEL_UP = 291
    const val LEFT_WHEEL_DOWN = 292
    const val LEFT_PAD_INNER = 286
    const val LEFT_PAD_OUTER = 284
    const val LEFT_PAD_OTHER = 285

    /** Android's media key codes (android.view.KeyEvent, kept here so the pure part needs no Android). */
    const val MEDIA_PLAY_PAUSE = 85
    const val MEDIA_NEXT = 87
    const val MEDIA_PREVIOUS = 88
    const val MEDIA_PLAY = 126
    const val MEDIA_PAUSE = 127

    /** What each media key does on its own (the media session's meaning). */
    val MEDIA_KEYS: Map<Int, CarButtons.Action> = mapOf(
        MEDIA_NEXT to CarButtons.Action.NEXT_TRACK,
        MEDIA_PREVIOUS to CarButtons.Action.PREVIOUS_TRACK,
        MEDIA_PLAY_PAUSE to CarButtons.Action.PLAY_PAUSE,
        MEDIA_PLAY to CarButtons.Action.PLAY_PAUSE,
        MEDIA_PAUSE to CarButtons.Action.PLAY_PAUSE,
    )

    /** The car's own keys and the defaults (the right wheel press: nothing, the car's cruise control is near it). */
    val DEFAULTS: Map<Int, CarButtons.Action> = mapOf(
        VOLUME_UP to CarButtons.Action.VOLUME_UP,
        VOLUME_DOWN to CarButtons.Action.VOLUME_DOWN,
        LEFT_WHEEL_UP to CarButtons.Action.VOLUME_UP,
        LEFT_WHEEL_DOWN to CarButtons.Action.VOLUME_DOWN,
        LEFT_WHEEL_PRESS to CarButtons.Action.PLAY_PAUSE,
        RIGHT_WHEEL_PRESS to CarButtons.Action.NOTHING,
        LEFT_PAD_INNER to CarButtons.Action.NEXT_TRACK,
        LEFT_PAD_OUTER to CarButtons.Action.PREVIOUS_TRACK,
        LEFT_PAD_OTHER to CarButtons.Action.PREVIOUS_TRACK,
    ) + MEDIA_KEYS

    /** Pure: a key's name for Settings ("Left scroll wheel up", "Media next", "Key 301"). */
    fun label(code: Int): String = when (code) {
        VOLUME_UP -> "Volume roller up"
        VOLUME_DOWN -> "Volume roller down"
        LEFT_PAD_INNER -> "Left pad inner"
        LEFT_PAD_OUTER -> "Left pad outer"
        LEFT_PAD_OTHER -> "Left pad (285)"
        LEFT_WHEEL_PRESS -> "Left scroll wheel press"
        RIGHT_WHEEL_PRESS -> "Right scroll wheel press"
        LEFT_WHEEL_UP -> "Left scroll wheel up"
        LEFT_WHEEL_DOWN -> "Left scroll wheel down"
        MEDIA_NEXT -> "Media next (left pad inner?)"
        MEDIA_PREVIOUS -> "Media previous (left pad outer?)"
        MEDIA_PLAY_PAUSE -> "Media play / pause"
        MEDIA_PLAY -> "Media play"
        MEDIA_PAUSE -> "Media pause"
        else -> "Key $code"
    }

    /** The keys Settings lists before anything is learned (the car's keys, then the left pad's likely media keys). */
    val LISTED: List<Int> = listOf(VOLUME_UP, VOLUME_DOWN, LEFT_WHEEL_UP, LEFT_WHEEL_DOWN, LEFT_WHEEL_PRESS,
        RIGHT_WHEEL_PRESS, MEDIA_NEXT, MEDIA_PREVIOUS)

    // ---- the owner's choices ----

    /** The saved keys ("nova" prefs): carKeys.<code> = the action's name. */
    const val PREFIX = "carKeys."
    fun key(code: Int) = PREFIX + code

    /** The owner's map: only what the owner chose; everything else falls back to [DEFAULTS] ([action]). */
    data class Config(val chosen: Map<Int, CarButtons.Action> = emptyMap()) {
        /** Pure: the action for [code], or null when nobody mapped it (then it is never taken). */
        fun action(code: Int): CarButtons.Action? = chosen[code] ?: DEFAULTS[code]
        fun with(code: Int, a: CarButtons.Action) = copy(chosen = chosen + (code to a))
        /** Pure: every code with an action, listed first, then learned ones in code order. */
        fun codes(): List<Int> = (LISTED + chosen.keys.sorted()).distinct()
    }

    /** Pure: the config from saved strings (junk ignored: that code falls back to its default). */
    fun fromSaved(saved: Map<String, String?>): Config {
        val m = HashMap<Int, CarButtons.Action>()
        for ((k, v) in saved) {
            if (!k.startsWith(PREFIX)) continue
            val code = k.removePrefix(PREFIX).toIntOrNull()?.takeIf { it in 1..0xFFFF } ?: continue
            val a = CarButtons.Action.entries.firstOrNull { it.name == v } ?: continue
            m[code] = a
        }
        return Config(m)
    }

    fun toSaved(c: Config): Map<String, String> = c.chosen.entries.associate { (code, a) -> key(code) to a.name }

    // ---- what happens to one event ----

    enum class Decision {
        /** Not Driftwood's: it goes on to the app in front / the media session, untouched. */
        PASS,
        /** Driftwood does [CarButtons.Action] and takes the event (down and up both). */
        CONSUME,
        /** A media key while Driftwood's own player is the source: to it, and taken. */
        IN_APP,
    }

    /**
     * Pure: what happens to key [code]. Unmapped: passes. Mapped to Nothing: passes (Driftwood does nothing, so it never
     * hides a key from the car or another app). A media key doing its own thing (next, previous, play/pause) passes to
     * the media session, except while Driftwood's own player is the source ([mediaToInApp]: CarButtons.mediaToInApp),
     * when it goes there. Anything else the owner or the defaults mapped: Driftwood takes it.
     */
    fun decide(code: Int, config: Config, mediaToInApp: Boolean): Decision {
        val a = config.action(code) ?: return Decision.PASS
        if (a == CarButtons.Action.NOTHING) return Decision.PASS
        val natural = MEDIA_KEYS[code]
        if (natural != null && natural == a) return if (mediaToInApp) Decision.IN_APP else Decision.PASS
        return Decision.CONSUME
    }

    /**
     * Pure: whether one event of a taken key acts: the first down, and a held key's repeats only for actions that
     * repeat (volume, temperature, fan). Ups never act (they are only taken, so the app in front never sees half a key).
     */
    fun acts(down: Boolean, repeatCount: Int, action: CarButtons.Action): Boolean =
        down && (repeatCount == 0 || action.repeats)

    /** One key press's choice, made on its first down and kept for its repeats and its up. */
    data class Pick(val decision: Decision, val action: CarButtons.Action?) {
        val taken: Boolean get() = decision != Decision.PASS
        companion object { val PASS = Pick(Decision.PASS, null) }
    }

    /**
     * Keeps each held key's [Pick] from its first down (repeatCount 0) to its up, so a key is taken or passed as a
     * whole: a play/pause that flips "playing" on its own down, or a remap in learn mode while the key is held, never
     * splits a press (a down taken and its up passed leaves an orphan up; a down passed and its up taken leaves the
     * app in front with a stuck key). A repeat or an up whose first down wasn't seen here passes.
     */
    class Latch {
        private val held = HashMap<Int, Pick>()

        /** Pure (but for the held map): the pick for this event; [fresh] is asked only on a first down. */
        @Synchronized fun on(code: Int, down: Boolean, repeatCount: Int, fresh: () -> Pick): Pick = when {
            down && repeatCount == 0 -> fresh().also { held[code] = it }
            down -> held[code] ?: Pick.PASS
            else -> held.remove(code) ?: Pick.PASS
        }

        @Synchronized fun clear() = held.clear()
    }

    /** Pure: whether a key mapped to [action] must be left alone: a volume step while the bridge isn't known up. */
    fun volumeNeedsBridge(action: CarButtons.Action?, bridgeUp: Boolean?): Boolean =
        (action == CarButtons.Action.VOLUME_UP || action == CarButtons.Action.VOLUME_DOWN) && bridgeUp != true

    /** The log tag of the key path (adb logcat -s CarKeys): received, decision, action, write result. */
    const val TAG = "CarKeys"

    /**
     * One key event's whole path, without Android (CarButtonsRunner.onKey on the car, CarKeysTest here): the
     * [Latch], the switch ([enabled]: CarButtons.ENABLED_KEY), the owner's map ([config]), [decide], [acts], then
     * [fire]. Every source (Driftwood's activities, the driving overlay's window, the car's log, the car keys service)
     * calls [on] with its name ([where]), and each stage is logged ([log], tag [TAG]) so the car's log shows where a key went.
     * Returns whether Driftwood took the event (the caller then consumes it: nobody else acts on it).
     */
    class Path(
        private val enabled: () -> Boolean,
        private val config: () -> Config,
        private val mediaToInApp: () -> Boolean,
        private val log: (String) -> Unit,
        private val fire: (code: Int, action: CarButtons.Action, repeat: Boolean) -> Unit,
        /**
         * Whether the vehicle-data bridge is known to answer (null: not asked yet). Without it a volume key is not
         * taken: Driftwood can't change what is heard (only the amplifier's volume does, through the bridge).
         */
        private val bridgeUp: () -> Boolean? = { true },
        /**
         * Asked first with every event; true: taken there, whatever the map says (SteeringAdjust.Keys: the left scroll
         * wheel and pad move the steering column while it is being adjusted).
         */
        private val steering: (code: Int, down: Boolean, repeatCount: Int) -> Boolean = { _, _, _ -> false },
        /** Asked next: what the wheel does in a phone call (CallKeys.kt). True: taken there. */
        private val call: (code: Int, down: Boolean, repeatCount: Int) -> Boolean = { _, _, _ -> false },
    ) {
        private val latch = Latch()

        /** [sent]: the repeat count the car gave, where [repeatCount] was put right (CarKeyOnce): the steering column's notches. */
        fun on(where: String, code: Int, down: Boolean, repeatCount: Int, sent: Int = repeatCount): Boolean {
            val first = down && repeatCount == 0
            val what = if (!down) "up" else if (repeatCount == 0) "down" else "repeat $repeatCount"
            if (first || !down) log("received key $code ($what) from $where")
            if (runCatching { steering(code, down, sent) }.getOrDefault(false)) {
                if (first || !down) log("decision key $code: taken (adjusting the steering wheel)")
                return true
            }
            if (runCatching { call(code, down, repeatCount) }.getOrDefault(false)) {
                if (first || !down) log("decision key $code: taken (phone call)")
                return true
            }
            val pick = latch.on(code, down, repeatCount) {
                if (!runCatching(enabled).getOrDefault(true)) {
                    log("decision key $code: passed (\"Use the car's buttons\" is off)")
                    return@on Pick.PASS
                }
                val cfg = config()
                val d = decide(code, cfg, runCatching(mediaToInApp).getOrDefault(false))
                if (d != Decision.PASS && volumeNeedsBridge(cfg.action(code), runCatching(bridgeUp).getOrNull())) {
                    log("decision key $code: passed (volume, and the vehicle-data bridge isn't answering)")
                    return@on Pick.PASS
                }
                val p = if (d == Decision.PASS) Pick.PASS else Pick(d, cfg.action(code))
                log("decision key $code: $d" + (p.action?.let { " -> ${it.name}" } ?: " (action ${cfg.action(code)?.name ?: "none"})"))
                p
            }
            val a = pick.action
            if (a == null || !pick.taken) {
                if (!first && down) return false
                if (!down) log("key $code up: passed")
                return false
            }
            if (acts(down, repeatCount, a)) {
                log("action key $code: ${a.name}" + if (repeatCount > 0) " (repeat $repeatCount)" else "")
                fire(code, a, repeatCount > 0)
            } else if (!down) log("key $code up: taken")
            return true
        }

        fun clear() = latch.clear()
    }

    // ---- learn mode ----

    /** The last thing the owner pressed that Driftwood saw: a key code or a button property. */
    sealed interface Seen {
        val label: String
        data class Key(val code: Int) : Seen { override val label: String get() = "${CarKeys.label(code)} (key $code)" }
        data class Prop(val button: CarButtons.Button) : Seen { override val label: String get() = "${button.label} (${button.prop})" }
    }
}
