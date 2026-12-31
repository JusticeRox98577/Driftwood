package org.oceanlive.nova.icc

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Turning the Ocean's centre screen ("Revolve") between portrait and landscape: the pure part (ScreenRotationTest).
 *
 * Confirmed on the owner's car (2026-12-18, docs/vhal-confirmed.md):
 *   FISKER_BUS1_ICC_CID_TARGET_POSITION (559941074, float) 90.0, then FISKER_BUS1_ICC_CID_COMMAND_VALID (557843921) 1:
 *   the screen turns to landscape; 0.0 then COMMAND_VALID 1: back to portrait.
 *   FISKER_BUS1_ROTATOR_POS_ROTATOR (557843081) reads 1 portrait, 7 moving, 2 landscape (ROTATOR_POSSTS stays 0.0).
 *   Android then needs accelerometer_rotation 0 and user_rotation 1 (landscape, the picture upright) or 0 (portrait).
 * In a right-hand-drive car the screen turns the other way round: there landscape needs user_rotation 3, with 1 the
 * picture is upside down (seen on a right-hand-drive car; [otherWay]).
 *
 * Rules: the driver's own turn not while the car is known to drive (an unknown gear is fine, car/Driving.knownDriving),
 * the one after a start (icc/ScreenAtStart.kt) in Park only; VhalBridge.writeProp checks both again; only exactly 0.0
 * or 90.0 then 1; never CID_ROT_SPEED, never CID_POS_LEARN (the screen's calibration: WriteRules.DENY keeps both off
 * the write list). After a turn Driftwood waits for POS_ROTATOR to read the target (about 10 s at most) before it tells
 * Android; on a timeout it says so and sets Android to what POS_ROTATOR reads.
 */
object ScreenRotation {
    const val TARGET = "FISKER_BUS1_ICC_CID_TARGET_POSITION"
    const val COMMAND = "FISKER_BUS1_ICC_CID_COMMAND_VALID"
    const val POSITION = "FISKER_BUS1_ROTATOR_POS_ROTATOR"

    const val PORTRAIT_POS = 1
    const val LANDSCAPE_POS = 2
    const val MOVING_POS = 7

    const val NOT_DRIVING = "Not while driving"

    /** How long Driftwood waits for the screen to get there. */
    const val TIMEOUT_MS = 10_000L
    /** How often POS_ROTATOR is read while it turns. */
    const val POLL_MS = 300L

    enum class Orientation(val target: String, val label: String) {
        PORTRAIT("0.0", "portrait"),
        LANDSCAPE("90.0", "landscape");
        val other: Orientation get() = if (this == PORTRAIT) LANDSCAPE else PORTRAIT
    }

    /** Pure: POS_ROTATOR's reading as an orientation (null: moving, not read, anything else). */
    fun fromPosition(pos: Int?): Orientation? = when (pos) {
        PORTRAIT_POS -> Orientation.PORTRAIT
        LANDSCAPE_POS -> Orientation.LANDSCAPE
        else -> null
    }

    /** Pure: the writes for a turn to [o], in order: the target position, then command valid 1. Nothing else ever. */
    fun writes(o: Orientation): List<Pair<String, String>> = listOf(TARGET to o.target, COMMAND to "1")

    /** Pure: whether ([prop], [value]) is one of the turn's writes (the runner sends nothing that isn't). */
    fun allowed(prop: String, value: String): Boolean =
        (prop == TARGET && (value == "0.0" || value == "90.0")) || (prop == COMMAND && value == "1")

    sealed interface Decision {
        data class Go(val to: Orientation) : Decision
        data class Refuse(val why: String) : Decision
    }

    /**
     * Pure: what a "rotate" request does: [drives] the car is known to drive (an unknown gear isn't), [busy] a turn already
     * running, [pos] POS_ROTATOR now. Toggles from the position read; refuses while driving, while moving or turning,
     * and when the position isn't read (nothing is sent then).
     */
    fun request(drives: Boolean, busy: Boolean, pos: Int?): Decision {
        if (drives) return Decision.Refuse(NOT_DRIVING)
        if (busy) return Decision.Refuse("The screen is already turning")
        if (pos == MOVING_POS) return Decision.Refuse("The screen is already turning")
        val now = fromPosition(pos) ?: return Decision.Refuse("Screen position not read: nothing sent")
        return Decision.Go(now.other)
    }

    sealed interface Wait {
        data object Waiting : Wait
        /** There: set Android to [o]. */
        data class Done(val o: Orientation) : Wait
        /** Timed out: tell the owner, and set Android to [androidTo] (what POS_ROTATOR reads; null: leave it). */
        data class TimedOut(val androidTo: Orientation?) : Wait
    }

    /** Pure: one poll while waiting for [target], [elapsedMs] after the command, POS_ROTATOR reading [pos]. */
    fun poll(target: Orientation, elapsedMs: Long, pos: Int?): Wait = when {
        fromPosition(pos) == target -> Wait.Done(target)
        elapsedMs >= TIMEOUT_MS -> Wait.TimedOut(fromPosition(pos))
        else -> Wait.Waiting
    }

    /** Pure: the strip's note after the screen got to [o]; [androidSet] whether Android's rotation was set. */
    fun doneNote(o: Orientation, androidSet: Boolean): String =
        if (androidSet) "Screen ${o.label}" else "Screen turned ${o.label}, but Android's rotation couldn't be set"

    /**
     * Pure: the strip's note after a turn to [target] timed out: [androidTo] what POS_ROTATOR read (null: not read),
     * [androidSet] whether Android was set to it (null: not tried).
     */
    fun timeoutNote(target: Orientation, androidTo: Orientation?, androidSet: Boolean?): String {
        val head = "The screen didn't report ${target.label} in time"
        return when {
            androidTo == null -> "$head: position not read"
            androidSet == true -> "$head: set to ${androidTo.label}"
            else -> "$head; Android's rotation couldn't be set to ${androidTo.label}"
        }
    }

    /** Pure: what the car's own label says about its steering wheel: at the right, not at the right, or nothing (any other text). */
    fun wheelRight(label: String?): Boolean? = label?.trim()?.let { if (it.startsWith("right", ignoreCase = true)) true else if (it.startsWith("left", ignoreCase = true)) false else null }

    /** Pure: the same of the car's own setting, which only ever says yes for sure: 1 is the right. */
    fun setRight(setting: String?): Boolean? = if (setting?.trim() == "1") true else null

    /**
     * Pure: whether this car's screen turns the other way round: what the driver [chosen] ("Turn it round" in Settings),
     * else where the car itself says its wheel is ([right]; null: it doesn't say), else Driftwood's Driving side ([rhd]).
     */
    fun otherWay(chosen: Boolean?, right: Boolean?, rhd: Boolean): Boolean = chosen ?: right ?: rhd

    /**
     * Pure: the Android settings for [o]: accelerometer_rotation off, user_rotation 0 portrait, 1 landscape, or 3 where
     * the screen turns the [otherWay] round.
     */
    fun androidSettings(o: Orientation, otherWay: Boolean): List<Pair<String, Int>> =
        listOf("accelerometer_rotation" to 0, "user_rotation" to if (o == Orientation.PORTRAIT) 0 else if (otherWay) 3 else 1)

    /** Pure: the same as one shell command (the ADB fallback). */
    fun shellCommand(o: Orientation, otherWay: Boolean): String =
        androidSettings(o, otherWay).joinToString("; ") { (k, v) -> "settings put system $k $v" }
}

/** Runs a turn (Home held, the "Rotate screen" action): off the main thread, one at a time. */
object ScreenRotator {
    private val busy = AtomicBoolean(false)
    private val statusState = MutableStateFlow<String?>(null)
    val status: StateFlow<String?> get() = statusState

    private fun drives(): Boolean = org.oceanlive.nova.car.Driving.knownDriving(org.oceanlive.nova.Hub.state.value.vehicle)

    @Volatile private var manual = 0
    /** Turns the owner started (Home held); icc/ScreenAtStart.kt stops when this changes. */
    val manualTurns: Int get() = manual

    /** One turn at a time, shared with icc/ScreenAtStart.kt: true when the caller now holds it (then [release]). */
    internal fun hold(): Boolean = busy.compareAndSet(false, true)
    internal fun release() = busy.set(false)

    /** POS_ROTATOR now (null: not read). Off the main thread. */
    internal fun position(): Int? = readPos()

    /**
     * The turn's writes to [to], exactly ScreenRotation.writes (target 0.0 / 90.0, then command valid 1), through
     * VhalBridge.writeProp (which checks the gear again): null when both were sent, otherwise why not. Shared with
     * icc/ScreenAtStart.kt, whose turns nobody asked for just now ([byDriver] false: Park only).
     */
    internal fun send(to: ScreenRotation.Orientation, byDriver: Boolean = false): String? {
        for ((name, value) in ScreenRotation.writes(to)) {
            if (!ScreenRotation.allowed(name, value)) return "Screen turn refused"
            val prop = VhalProps.byName[name] ?: return "Screen turn not available"
            val r = VhalBridge.writeProp(prop, value, driverTurns = byDriver)
            if (r is VhalBridge.Result.Err) return "Screen turn: ${r.message}"
        }
        return null
    }

    private fun readPos(): Int? =
        (runCatching { VhalBridge.read(ScreenRotation.POSITION) }.getOrNull() as? VhalBridge.Result.Ok)?.value
            ?.let { CarButtons.rawValue(it) }?.takeIf { it != CarButtons.UNREAD }

    private fun say(text: String, c: Context?) {
        statusState.value = text
        ClimateOverlay.flash(text, c, refresh = false, icon = org.oceanlive.nova.message.MessageIcon.SCREEN)
    }

    /** Toggles the centre screen (any thread). */
    fun toggle(context: Context) {
        val c = context.applicationContext
        if (drives()) { say(ScreenRotation.NOT_DRIVING, c); return }
        if (busy.get()) { say("The screen is already turning", c); return }
        Thread({ run(c) }, "screen-rotate").apply { isDaemon = true }.start()
    }

    private fun run(c: Context) {
        if (!busy.compareAndSet(false, true)) return
        try {
            val d = ScreenRotation.request(drives(), false, readPos())
            if (d is ScreenRotation.Decision.Refuse) { say(d.why, c); return }
            val to = (d as ScreenRotation.Decision.Go).to
            manual++
            send(to, byDriver = true)?.let { say(it, c); return }
            ScreenAtStartRunner.remember(c, to)       // "Screen orientation", Same as last time
            say("Turning the screen to ${to.label}", c)
            val start = SystemClock.elapsedRealtime()
            while (true) {
                Thread.sleep(ScreenRotation.POLL_MS)
                when (val w = ScreenRotation.poll(to, SystemClock.elapsedRealtime() - start, readPos())) {
                    ScreenRotation.Wait.Waiting -> continue
                    is ScreenRotation.Wait.Done -> {
                        say(ScreenRotation.doneNote(w.o, setAndroid(c, w.o)), c); return
                    }
                    is ScreenRotation.Wait.TimedOut -> {
                        val set = w.androidTo?.let { setAndroid(c, it) }
                        say(ScreenRotation.timeoutNote(to, w.androidTo, set), c)
                        return
                    }
                }
            }
        } catch (_: InterruptedException) {
        } finally {
            busy.set(false)
        }
    }

    /**
     * Tells Android the screen's orientation: Settings.System with the WRITE_SECURE_SETTINGS (or WRITE_SETTINGS)
     * permission Driftwood already holds on the car (icc/Grants.kt, as the brightness slider uses), else the same
     * settings through the car's local ADB (icc/LocalAdb.kt). False when neither worked.
     */
    fun setAndroid(c: Context, o: ScreenRotation.Orientation): Boolean {
        val other = otherWay(c)
        val set = setAndroid(c, o, other)
        // asked after the picture is there, so that nobody waits for it: only a car that says otherwise gets a second one
        if (o == ScreenRotation.Orientation.LANDSCAPE) { askCar(c); if (otherWay(c) != other) return setAndroid(c, o, !other) }
        return set
    }

    private fun setAndroid(c: Context, o: ScreenRotation.Orientation, other: Boolean): Boolean {
        val direct = runCatching {
            for ((k, v) in ScreenRotation.androidSettings(o, other)) Settings.System.putInt(c.contentResolver, k, v)
            true
        }.getOrDefault(false)
        if (direct) return true
        return runCatching { LocalAdb.exec(ScreenRotation.shellCommand(o, other), 10_000); true }.getOrDefault(false)
    }

    /** What the driver chose with [turnRound] (absent: the car decides). */
    private const val KEY_OTHER = "landscapeOtherWay"
    private fun prefs(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)

    /** Whether this car's screen turns the other way round ([ScreenRotation.otherWay]). */
    fun otherWay(c: Context): Boolean {
        DriveSide.init(c)
        val chosen = prefs(c).takeIf { it.contains(KEY_OTHER) }?.getBoolean(KEY_OTHER, false)
        return ScreenRotation.otherWay(chosen, ScreenRotation.wheelRight(handSide) ?: ScreenRotation.setRight(prefs(c).getString(KEY_CAR, null)), DriveSide.rhd)
    }

    /** What the car's own setting said ([askCar]); absent: it wasn't asked yet. */
    private const val KEY_CAR = "wheelSideSetting"
    @Volatile private var asked = false

    /**
     * Asks the car once through its ADB on which side its wheel is, and keeps the answer: an app may not read it itself. Tried
     * once a run while nothing answers; an empty answer changes nothing. Off the main thread.
     */
    private fun askCar(c: Context) {
        if (asked || prefs(c).contains(KEY_CAR)) return
        asked = true
        runCatching { LocalAdb.exec("getprop ro.vehicle.config.Left_hand_or_right_hand_drive", 3_000, waitMs = 1_500, retry = false) }
            .onSuccess { prefs(c).edit().putString(KEY_CAR, it.trim().take(20)).apply() }
    }

    /** The side of the wheel as the car's system has it ("" when an app may not read it). */
    private val handSide: String by lazy { readHandSide() }

    @android.annotation.SuppressLint("PrivateApi")
    private fun readHandSide(): String =
        runCatching { Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, "ro.hardware.hand_side") as? String }
            .getOrNull().orEmpty()

    /**
     * "Turn it round" in Settings: the landscape picture is upside down in this car. Remembered, and at once when the
     * screen lies in landscape now. Android's setting only: the screen itself doesn't move. Off the main thread.
     */
    fun turnRound(c: Context) {
        prefs(c).edit().putBoolean(KEY_OTHER, !otherWay(c)).apply()
        val lies = c.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        if (lies) setAndroid(c, ScreenRotation.Orientation.LANDSCAPE)
    }
}
