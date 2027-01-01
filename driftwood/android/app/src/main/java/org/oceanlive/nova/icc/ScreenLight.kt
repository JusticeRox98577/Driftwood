package org.oceanlive.nova.icc

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * "Automatic brightness": how bright the car's screens are for the light around the car. Fisker's launcher did it from the car's
 * own light sensor; with that launcher hidden nobody does. All pure (ScreenLightTest); ScreenLightRunner reads the car and sets
 * the screens.
 *
 * As a phone does it: a curve from the light to a level, which the driver moves as a whole with the brightness slider; brighter
 * soon, darker slowly, never in a jump while the car drives through shadows, and never darker for a light that isn't known.
 */
object ScreenLight {
    /** The body computer's light sensor, in lux. */
    const val SENSOR = "FISKER_BUS1_BCM_VEHAMBBRI"

    /** Pure: the sensor's reading in lux, or null (not read, junk, or more than it can measure: that may be a "not valid", and no sun). */
    fun lux(raw: String?): Int? = ClimatePages.intOf(raw, -LUX_MAX..LUX_MAX)?.let { abs(it) }
    /** Where the sensor's range ends. */
    const val LUX_MAX = 25_400

    /** The curve: the light (lux) and the level that goes with it (percent); between them it follows the eye, not the number. */
    private val LIGHT = intArrayOf(0, 20, 100, 400, 1_000, 5_000, 10_000, 20_000)
    private val LEVEL = intArrayOf(14, 18, 28, 46, 60, 78, 88, 100)
    private val AT = DoubleArray(LIGHT.size) { eye(LIGHT[it].toDouble()) }

    /** The light as the eye tells it apart. */
    internal fun eye(lux: Double): Double = ln(1 + lux.coerceAtLeast(0.0))

    /** Pure: the level (percent) for the light [e] ([eye]). */
    fun curve(e: Double): Double {
        if (e <= AT.first()) return LEVEL.first().toDouble()
        for (i in 1 until AT.size) if (e <= AT[i]) return LEVEL[i - 1] + (LEVEL[i] - LEVEL[i - 1]) * (e - AT[i - 1]) / (AT[i] - AT[i - 1])
        return LEVEL.last().toDouble()
    }

    /** By itself the center screen never gets darker than this; the slider may. */
    const val FLOOR = 10
    /** How far the slider moves the curve, up or down. */
    const val SHIFT = 70

    /**
     * While the sun is up the curve goes no lower than this, whatever the sensor says: nobody has compared it with a car yet, and the
     * rear camera's picture is on the same screen. The driver's own slider still goes below it.
     */
    const val DAY_LEVEL = 40

    /** Pure: [curve], by [day] not below [DAY_LEVEL]. */
    fun curve(e: Double, day: Boolean): Double = curve(e).let { if (day) it.coerceAtLeast(DAY_LEVEL.toDouble()) else it }

    /** Pure: the level for the light [e] with the driver's own [shift]; [day]: the sun is up. */
    fun level(e: Double, shift: Int, day: Boolean = false): Int = (curve(e, day) + shift).roundToInt().coerceIn(FLOOR, 100)

    /**
     * The driver display's ten steps, all of them: it goes as low as the center screen does. It was held at the middle one or above
     * until the owner had seen it follow in the car, and found that too bright at night (2026-12-30). It is only ever given a level
     * the driver sees on the center screen at the same moment.
     */
    val DRIVER_STEPS = 1..10
    /** Pure: the driver display's step for a [level] of the center screen (percent). */
    fun driver(level: Int): Int = ((level.coerceIn(0, 100) + 9) / 10).coerceIn(DRIVER_STEPS)

    /** Follows the light. One thread at a time; the times come in (ms). [shift]: the driver's own, kept by the caller. */
    class Follow(shift: Int = 0) {
        var shift = shift.coerceIn(-SHIFT, SHIFT)
            private set
        /** The light, calmed down ([eye]); null: not known. */
        private var light: Double? = null
        private var at = 0L
        private var zeroSince: Long? = null
        /** The level set last, by this or by hand; null: none yet. */
        var set: Int? = null
            private set
        /** The curve's own level when the driver moved the slider: until the light really changes, theirs stays. */
        private var hand: Double? = null
        /** The sun was up at the last look. */
        private var day = false
        /** Whether the light is known. */
        val known: Boolean get() = light != null

        /** The light reads [lux] (null: not read) at [now]; [shows]: what the screen has now; [day]: the sun is up. The level to set, or null: as it is. */
        fun look(lux: Int?, now: Long, shows: Int? = set, day: Boolean = false): Int? {
            this.day = day
            // the car's 0 may only mean that nothing was measured yet: it counts once it stays
            if (lux == 0) { if (zeroSince == null) zeroSince = now } else zeroSince = null
            val reads = lux != null && (lux > 0 || now - zeroSince!! >= ZERO_MS)
            if (!reads && now - at > LOST_MS) light = null
            val before = light
            if (!reads) {
                // the screen just came on, and by all it says it is dark: not as bright as by day until that is certain
                val half = level(eye(HALF_LUX), shift, day)
                if (lux != 0 || before != null || shows == null || shows - half < STEP) return null
                set = half; hand = null
                return half
            }
            val e = eye(lux!!.toDouble())
            val since = now - at
            at = now
            val l = if (before == null || since > LOST_MS) e
                else before + (e - before) * (1 - exp(-since / (if (e > before) BRIGHTER_MS else DARKER_MS)))
            light = l
            hand?.let { if (abs(curve(l, day) - it) < HAND_HOLDS) return null else hand = null }
            val want = level(l, shift, day)
            val was = set
            // the screen just came on, or nobody has set it yet: at once; else in steps that nobody notices
            val next = if (was == null || before == null) want else if (abs(want - was) < STEP) return null
                else was + (want - was).coerceIn(-DOWN, UP)
            if (next == was) return null
            set = next
            return next
        }

        /** The driver (or somebody else) set [level]: the whole curve moves there. Returns the new [shift]. */
        fun byHand(level: Int): Int {
            set = level
            light?.let { shift = (level - curve(it, day)).roundToInt().coerceIn(-SHIFT, SHIFT); hand = curve(it, day) }
            return shift
        }

        /** The screens were dark: the light is another one by now, and the first reading counts at once. */
        fun rest() { light = null; zeroSince = null }
        /** Another driver display, or a start: what was set last isn't known. */
        fun forget() { set = null; hand = null; rest() }
    }

    /** How often the light is looked at. */
    const val LOOK_MS = 3_000L
    private const val ZERO_MS = 10_000L
    /** The light of a level between day and night. */
    private const val HALF_LUX = 200.0
    private const val LOST_MS = 30_000L
    /** A tunnel's end is seen within a few seconds; its beginning, or a tree, only slowly. */
    private const val BRIGHTER_MS = 3_000.0
    private const val DARKER_MS = 12_000.0
    /** Less than this many percent isn't worth a change. */
    private const val STEP = 3
    /** The most in one look, down and up. */
    private const val DOWN = 8
    private const val UP = 20
    /** The light has really changed once the curve would go this many percent elsewhere. */
    private const val HAND_HOLDS = 6.0
}
