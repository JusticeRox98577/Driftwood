package org.oceanlive.nova.icc

import org.oceanlive.nova.link.Gear

/**
 * The single writer of the 12 gated-write properties of the owner-approved review (VhalProps.GATED): the surround-view
 * camera's view request and cancel pulse, its guide-line overlay and 360-view touch (drag to rotate), workshop mode
 * and the KL15 power-off-prevent flag, the speed unit (with its companion FISKER_BUS1_ICC_DISPUNIT) and the
 * lock/liftgate chime settings (ICC_VEHIMOD). Nothing else sends them: they leave through [VhalBridge.sendGated],
 * which only this file calls (GatedWritesTest). None of them changes how the car drives, brakes or steers.
 *
 * Every write, whatever the property: only a value on the property's whitelist ([Target.allows]), and logged
 * ([entries], the Drive log and logcat): time, property, value, reason, speed, gear and the answer.
 *
 * Every write that starts or changes something (all but the [Target.releases]):
 * - only with a [Token] from a user's tap ([tap]), still fresh ([TOKEN_TTL_MS]); settings actions use it up;
 * - never in Demo, never while the car reports a software update being flashed: FISKER_BUS1_TBOX_FLSFLG must read
 *   exactly 0 (set, unread or not a number: refused);
 * - Park, known ([parkReason]): the real gear signal (FISKER_BUS1_VCU_GEARSIG = 1, gear_P, with
 *   FISKER_BUS1_VCU_GEARSIGVLD valid) and the head unit's own fresh gear at speed 0 ([VhalBridge.writeGear]); the two
 *   must agree when both are there. Only a car that reports neither the signal nor its validity goes by the head
 *   unit's gear alone;
 * - stationary: FISKER_BUS1_ESP_VEHSPD with FISKER_BUS1_ESP_VEHSPDVLD valid, below [STATIONARY_KMH]; invalid or
 *   missing counts as moving;
 * - at most one write per [Target.minGapMs] (workshop mode ignores repeats for 2.3 s like Fisker, the KL15 flag one
 *   per 5 s, the settings one per 2 s).
 *
 * One exception (the owner's decision, 2026-12): the camera view request for Driftwood's own Cameras page
 * ([cameraLive], icc/LiveCamera.kt) needs no Park. It has [liveReason] instead: a known gear that isn't reverse, and
 * the car's own valid speed below [LIVE_OPEN_KMH] (Fisker shows its camera views again below that, and closes them
 * above 16 km/h). The tap, Demo and update rules stay. On the owner's car "Side cameras while driving" lifts that limit in a
 * forward gear ([tooFast], icc/DrivingCameras.kt), and only that.
 *
 * And one that needs no tap: the camera view request with the turn signal ([cameraTurn], icc/TurnCamera.kt), once the driver
 * has switched that on. In place of the tap it has a [Signal], which counts for
 * [SIGNAL_TTL_MS] and for its own side alone; in place of Park [turnReason]: the car's own valid signal reads a forward
 * gear, on top of [liveReason].
 *
 * A camera view request looks at the gear signal once more right before it goes out ([lastGearReason]): other writes may
 * have held it up while the driver selected reverse.
 *
 * Workshop mode and the KL15 flag on top of that ([Target.ownerOnly]):
 * - the owner's own build only (OwnerPreview.untriedCommands, [ownerBuild]; not the testers') and after the caller's agreement;
 * - locked ([workshopLocked]) until its bench test in the car is done: [WORKSHOP_BENCH_TESTED] and [EPB_APPLIED];
 * - the owner's confirmation each time ([confirm]), not just a tap;
 * - the gear signal itself, valid, and the head unit's gear (never one of them alone), and the parking brake reading
 *   applied.
 *
 * Releases (they can only end something) go out in any gear, without a tap, in Demo too: the camera view request 0
 * (Fisker closes the view above 16 km/h), the cancel pulse's 0 (only right after its 1), the touch's finger-up 0 and
 * workshop mode 2. Only a flash flag that reads set holds them back (the caller tries again), and only while the car
 * isn't being driven ([driven]: no update is installed then, so a camera view can always be closed on the road); an
 * unread one doesn't.
 *
 * Order for workshop mode ([workshopOn]): only while FISKER_BUS1_VCU_WRKSHPMODAVLBSTS reads available (2, as Fisker
 * reads it); WORKSHOPMODE 1; then the KL15 flag 2 only once FISKER_BUS1_VCU_WRKSHPMODFB reads Active (9), never on its
 * own, never before. Off ([workshopOff]): WORKSHOPMODE 2. The KL15 flag's 1 is never sent: Fisker never sends it, and
 * the review allows it only after a bench test shows that it clears the flag ([powerOffPrevent] reads it).
 */
object GatedWrites {
    const val TOKEN_TTL_MS = 10_000L
    /** A [confirm]ed start may first have to finish the last run's clean-up and wait for the battery reading. */
    const val CONFIRM_TTL_MS = 30_000L
    /** The Cameras page asks for a view only below this (km/h): where Fisker allows its own again after its 16 km/h limit. */
    const val LIVE_OPEN_KMH = 14.0
    /** How long a turn signal's lamp that was seen lit counts: a flash takes about 700 ms. */
    const val SIGNAL_TTL_MS = 700L
    /** The look at the gear right before a camera request: an answer that took longer doesn't count. */
    const val LAST_LOOK_MS = 500L
    /** VCU_GEARSIG's forward gears (D, E, S). */
    val FORWARD = setOf(4, 6, 7)
    /** Below this (km/h, ESP's own speed, valid) the car counts as stationary. */
    const val STATIONARY_KMH = 0.5
    /** Fisker's own 360 view touch encoding (negative drags are sent with this added). */
    const val NEG_OFFSET_XY = 32767
    /** The largest touch coordinate or drag Driftwood sends (pixels; the head unit's screen is smaller). */
    const val MAX_COORD = 4095
    /** How long [workshopOn] waits for the feedback to read Active before it gives up (and sends WORKSHOPMODE 2). */
    const val FEEDBACK_WAIT_MS = 10_000L
    const val FEEDBACK_POLL_MS = 500L
    /** Fisker ignores the feedback this long after a request: until then it may still be the old one. */
    const val FEEDBACK_IGNORE_MS = 2_300L
    /** How long the settings wait before reading their value back. */
    const val READBACK_MS = 700L
    const val MAX_ENTRIES = 200

    const val FLASH_FLAG = "FISKER_BUS1_TBOX_FLSFLG"
    const val GEAR_SIG = "FISKER_BUS1_VCU_GEARSIG"
    const val GEAR_SIG_VLD = "FISKER_BUS1_VCU_GEARSIGVLD"
    const val SPEED = "FISKER_BUS1_ESP_VEHSPD"
    const val SPEED_VLD = "FISKER_BUS1_ESP_VEHSPDVLD"
    const val WORKSHOP_AVAILABLE = "FISKER_BUS1_VCU_WRKSHPMODAVLBSTS"
    const val WORKSHOP_FEEDBACK = "FISKER_BUS1_VCU_WRKSHPMODFB"
    const val SPEED_UNIT_PAIR = "FISKER_BUS1_ICC_DISPUNIT"
    /** Read only: whether the car's camera system sends a view, and which one ([viewSent]). */
    const val VIEW_SHOWN = "FISKER_BUS2_ADASDC_SVS_SHOWREQ"
    const val VIEW_STATUS = "FISKER_BUS2_ADASDC_SVS_VIEWSTS"
    /** Read only (the reviewed read-only tier): the parking brake is never written. */
    const val PARKING_BRAKE = "FISKER_BUS1_ESP_SYSSTS_EPB"

    /**
     * What [PARKING_BRAKE] reads with the parking brake applied. Null: not known yet (docs/vhal-confirmed.md, "Workshop
     * Mode bench test"), so workshop mode stays locked.
     */
    val EPB_APPLIED: Int? = null
    /**
     * Whether the owner has seen in the car, on level ground, what workshop mode does to the park lock and that the car
     * powers down again after it (docs/vhal-confirmed.md). False: workshop mode stays locked.
     */
    const val WORKSHOP_BENCH_TESTED = false

    /** VCU_GEARSIGVLD / ESP_VEHSPDVLD: 1 = valid (Fisker's GearSignalValidity.Valid, ADASService's isSpeedValid). */
    const val VALID = 1
    /** VCU_WRKSHPMODAVLBSTS: Fisker reads 2 as available. */
    const val WORKSHOP_AVAILABLE_VALUE = 2
    /** VCU_WRKSHPMODFB: 9 = Active; 1..8 = Inactive with the failed condition(s). */
    const val FEEDBACK_ACTIVE = 9

    private val COORDS = 0..MAX_COORD
    private val DRAGS: Set<Int> = (0..MAX_COORD).toSet() + ((NEG_OFFSET_XY - MAX_COORD) until NEG_OFFSET_XY).toSet()

    /**
     * The gated properties and their whitelists. [minGapMs]: at most one write per this (0: the bridge's own pacing).
     * [releases]: values that can only end something (any gear, no tap). [ownerOnly]: workshop mode's extra rules.
     * [companion]: not one of the 12; written only together with its gated property.
     */
    enum class Target(
        val propName: String,
        val id: Int,
        val values: Set<Int>,
        val minGapMs: Long,
        val releases: Set<Int> = emptySet(),
        val ownerOnly: Boolean = false,
        val companion: Boolean = false,
    ) {
        WORKSHOP_MODE("FISKER_BUS1_ICC_WORKSHOPMODE", 0x214012a7, setOf(1, 2), 2_300, releases = setOf(2), ownerOnly = true),
        KL15_PREVENT("FISKER_BUS1_ICC_KL15PWROFFPREVFLAG", 0x214012a6, setOf(2), 5_000, ownerOnly = true),
        SPEED_UNIT("FISKER_BUS1_ICC_DISPVEHSPDUNIT", 0x214005ac, setOf(0, 1), 2_000),
        SPEED_UNIT_DISPLAY(SPEED_UNIT_PAIR, 0x21400589, setOf(0, 1), 0, companion = true),
        CHIMES("FISKER_BUS1_ICC_VEHIMOD", 0x214005c2, (0..15).toSet(), 2_000),
        OVERLAY("FISKER_BUS2_ICC_GRAPHICOVERLAYREQ", 0x2140078c, setOf(0, 1), 2_000),
        VIEW_REQ("FISKER_BUS2_ICC_VIEWREQ", 0x21400794, setOf(0, 2, 3), 0, releases = setOf(0)),
        CAM_CANCEL("FISKER_BUS2_ICC_SVS_CAMVWCNCLREQ", 0x21401091, setOf(1, 0), 0, releases = setOf(0)),
        TOUCH_OP("FISKER_BUS2_ICC_OPERATIONTYPE", 0x2140078d, setOf(0, 3), 0, releases = setOf(0)),
        TOUCH_X("FISKER_BUS2_ICC_START_X_COORDINATE", 0x214007a7, COORDS.toSet(), 0),
        TOUCH_Y("FISKER_BUS2_ICC_START_Y_COORDINATE", 0x214007a8, COORDS.toSet(), 0),
        DRAG_X("FISKER_BUS2_ICC_DX_COORDINATE", 0x214007a9, DRAGS, 0),
        DRAG_Y("FISKER_BUS2_ICC_DY_COORDINATE", 0x214007aa, DRAGS, 0);

        fun allows(value: Int): Boolean = value in values
        /** The name without its bus prefix ("ICC_VIEWREQ"). */
        val short: String get() = propName.removePrefix("FISKER_BUS1_").removePrefix("FISKER_BUS2_")

        companion object {
            private val ids = entries.associateBy { it.id }
            fun byId(id: Int): Target? = ids[id]
            /** "ICC_VIEWREQ" or "FISKER_BUS2_ICC_VIEWREQ". */
            fun byName(name: String): Target? {
                val n = name.trim().uppercase()
                return entries.firstOrNull { it.propName == n || it.short == n }
            }
            /** The 12 reviewed gated properties (not the companion). */
            val GATED: List<Target> get() = entries.filter { !it.companion }
        }
    }

    /** Proof of a user's tap: made only by [tap] and [confirm], from a tap or touch handler. Settings actions use it up. */
    class Token internal constructor(val source: String, val at: Long, val confirmed: Boolean = false) {
        @Volatile internal var used = false
    }

    /** Called from the tap (or touch) handler itself, never from a timer or a background job. */
    fun tap(source: String): Token = Token(source, now())

    /** Called from the tap that answers workshop mode's own question, asked at every start (ui/CampingModeSettings.kt). */
    fun confirm(source: String): Token = Token(source, now(), confirmed = true)

    /** Proof that the driver signals to [side]: made only by the turn signal's camera ([signal]), from the lamp itself. */
    class Signal internal constructor(val side: SideCamera.Side, val at: Long)

    /** Called by icc/TurnCamera.kt alone: that side's lamp was seen lit, the other one dark, [at] ([now]'s clock). */
    internal fun signal(side: SideCamera.Side, at: Long): Signal = Signal(side, at)

    /** What the checks see, read just before a write. Null: not read. */
    data class Readings(
        val flashFlag: Int?,
        val gearSig: Int?,
        val gearSigValid: Int?,
        val speedKmh: Double?,
        val speedValid: Int?,
        val headUnitGear: Gear?,
        val demo: Boolean,
        val parkingBrake: Int? = null,
        /** "Side cameras while driving" is on, in the owner's build ([DrivingCameras.allowed]). */
        val fast: Boolean = false,
    )

    // ---- pure checks ----

    fun flashReason(r: Readings): String? = when (r.flashFlag) {
        0 -> null
        null -> "can't read whether a software update is being installed"
        else -> VhalBridge.FLASHING
    }

    /**
     * Pure: the car's own valid signals say it is being driven: a gear other than P, or ESP's speed. A flash flag that
     * isn't 0 is then only what it reads when idle (VhalBridge's flashIdle), not an update.
     */
    fun driven(r: Readings): Boolean =
        (r.gearSigValid == VALID && HeadUnit.gearSigGear(r.gearSig).let { it != Gear.P && it != Gear.UNKNOWN }) ||
            (r.speedValid == VALID && r.speedKmh != null && kotlin.math.abs(r.speedKmh) >= HeadUnit.GEARSIG_MOVING_KMH)

    /**
     * Pure: null when the car is known to be in Park (see the class comment), otherwise why not. [strict]: only both the
     * valid gear signal and the head unit's own gear prove it (workshop mode).
     */
    fun parkReason(r: Readings, strict: Boolean = false): String? = when {
        r.gearSigValid != null && r.gearSigValid != VALID -> "the gear signal isn't valid"
        (strict || r.gearSigValid != null || r.gearSig != null) && (r.gearSigValid == null || r.gearSig == null) -> "can't read the gear signal"
        r.gearSig != null && r.gearSig != HeadUnit.GEARSIG_P -> "only in Park (gear signal ${r.gearSig})"
        r.headUnitGear == Gear.P -> null
        !strict && r.gearSig != null && r.headUnitGear == null -> null
        r.gearSig != null -> "the gear readings disagree"
        else -> "only in Park (gear ${r.headUnitGear?.letter ?: "unknown"})"
    }

    /** Pure: null when ESP's own valid speed says the car is still; invalid or missing counts as moving. */
    fun stationaryReason(r: Readings): String? = when {
        r.speedValid != VALID || r.speedKmh == null || r.speedKmh.isNaN() -> "the speed is unknown (counted as moving)"
        kotlin.math.abs(r.speedKmh) >= STATIONARY_KMH -> "the car is moving"
        else -> null
    }

    /** Pure: the gear as the car itself says it; its signal unread, the head unit's own. Null: not known. */
    fun knownGear(r: Readings): Gear? =
        (HeadUnit.bridgeGear(r.gearSig, r.gearSigValid, r.speedKmh, r.speedValid) ?: r.headUnitGear)?.takeIf { it != Gear.UNKNOWN }

    /**
     * Pure: why Driftwood's own Cameras page may not show a view now, or null. Any gear but reverse, at parking speed:
     * [opening] below [LIVE_OPEN_KMH], then until [SideCamera.CLOSE_KMH]. In reverse the car's own rear camera has the
     * screen and the camera, so Driftwood keeps off both. An unknown gear or speed is a no.
     */
    fun liveReason(r: Readings, opening: Boolean): String? {
        val gear = knownGear(r)
        return when {
            gear == Gear.R -> LIVE_REVERSE
            gear == null -> "Driftwood can't read the gear"
            r.speedValid != VALID || r.speedKmh == null || r.speedKmh.isNaN() -> "Driftwood can't read the speed"
            tooFast(r, opening) -> LIVE_TOO_FAST
            else -> null
        }
    }

    /**
     * Pure: the one place that says when it is too fast for a side camera: from [LIVE_OPEN_KMH] on for [opening] one, above
     * [SideCamera.CLOSE_KMH] for one that is open; a speed that isn't read counts as too fast. Only [Readings.fast] lifts
     * that, and only while the car's own valid signal reads a forward gear.
     */
    fun tooFast(r: Readings, opening: Boolean): Boolean {
        val v = kotlin.math.abs(r.speedKmh ?: return true)
        return (v > SideCamera.CLOSE_KMH || (opening && v >= LIVE_OPEN_KMH)) && !(r.fast && r.gearSigValid == VALID && r.gearSig in FORWARD)
    }

    /** Pure: a view may be open although the car is past parking speed. */
    fun atSpeed(r: Readings): Boolean = r.fast && r.speedKmh.let { it != null && kotlin.math.abs(it) >= LIVE_OPEN_KMH }

    /**
     * Pure: why the turn signal may not open ([opening]) or keep its camera now, or null: only the car's own valid gear
     * signal counts, and only a forward gear; the speed as in [liveReason].
     */
    fun turnReason(r: Readings, opening: Boolean): String? = when {
        inReverse(r) -> LIVE_REVERSE
        r.gearSigValid != VALID || r.gearSig !in FORWARD -> "only in a forward gear"
        else -> liveReason(r, opening)
    }

    /** Pure: reverse, by any reading that says so (the gear signal also while it isn't valid). */
    fun inReverse(r: Readings): Boolean = HeadUnit.gearSigGear(r.gearSig) == Gear.R || knownGear(r) == Gear.R

    /** Pure: null while the turn signal [s] counts for the view [value]. */
    fun signalReason(s: Signal, value: Int, now: Long): String? = when {
        value != s.side.value -> "not this signal's camera"
        now - s.at !in 0..SIGNAL_TTL_MS -> "the signal is over"
        else -> null
    }

    /** Pure: which view the car's camera system sends (2 left, 3 right), 0: none; null: it can't be read. */
    fun viewSent(shown: Int?, status: Int?): Int? = if (shown == null || status == null) null else if (shown == 1 && status in 1..8) status else 0

    /**
     * Pure: why a camera request doesn't go out after all, from the gear signal read right before it ([sig], null: no
     * answer): reverse may have been selected while the request waited its turn. Without an answer only a car that has no such
     * signal ([had] false) goes by the head unit's own gear [now].
     */
    fun lastGearReason(sig: Int?, had: Boolean, now: Gear?): String? = when (if (sig != null || had) HeadUnit.gearSigGear(sig) else now) {
        Gear.R -> LIVE_REVERSE
        null, Gear.UNKNOWN -> "Driftwood can't read the gear"
        else -> null
    }

    const val LIVE_REVERSE = "in reverse the car shows its own rear camera"
    const val LIVE_TOO_FAST = "the cameras work at parking speed"

    fun tokenReason(t: Token?, now: Long): String? = when {
        t == null -> "needs a tap"
        t.used -> "that tap was already used"
        now - t.at !in 0..(if (t.confirmed) CONFIRM_TTL_MS else TOKEN_TTL_MS) -> "the tap is too old"
        else -> null
    }

    /** Null when workshop mode may be asked for at all in this build, otherwise why it is locked. */
    fun workshopLocked(): String? = when {
        !ownerBuild() -> "only in the owner's build"
        !benchTested || epbApplied == null -> "locked until its test in the car is done"
        else -> null
    }

    /** Pure: null when the parking brake reads [applied]. */
    fun brakeReason(r: Readings, applied: Int?): String? = when {
        applied == null -> "the parking brake's reading isn't known yet"
        r.parkingBrake == null -> "can't read the parking brake"
        r.parkingBrake != applied -> "the parking brake isn't on (it reads ${r.parkingBrake})"
        else -> null
    }

    /**
     * Pure: null when writing [value] to [t] passes the common checks (the order rules of the camera pulse and
     * workshop mode come on top, in the actions). [locked]: [workshopLocked]. [epb]: the parking brake's "applied".
     * [lastAt]: when [t] was last written (null: never). [live]: the view request of the Cameras page ([liveReason]
     * instead of Park and standing still; for every other [t] it changes nothing). [signal]: the view request with the
     * turn signal; nothing else is ever sent with one. [dismiss]: the cancel's 1 of [cameraDismiss], which only ends a picture.
     */
    fun check(t: Target, value: Int, r: Readings, token: Token?, locked: String?, lastAt: Long?, now: Long, epb: Int?,
              live: Boolean = false, signal: Signal? = null, dismiss: Boolean = false): String? {
        if (!t.allows(value)) return "value $value not allowed for ${t.short}"
        // a cancel that may stand at 1 goes back to 0 whatever else is known ([camera]: only while one is owed)
        if (t == Target.CAM_CANCEL && value == 0) return null
        if (value in t.releases) return if (r.flashFlag == null || driven(r)) null else flashReason(r)
        if (r.demo) return "not in Demo"
        if (dismiss) return if (t != Target.CAM_CANCEL) "only to close a camera" else dismissReason(r)
        // (a forward gear is the car being driven: no update is being installed then)
        if (signal != null) return if (t != Target.VIEW_REQ) "only for a camera" else signalReason(signal, value, now) ?: turnReason(r, opening = true)
        if (live && t == Target.VIEW_REQ) {
            // while the car is being driven no update is being installed, whatever the flag reads when idle ([driven])
            if (!driven(r)) flashReason(r)?.let { return it }
            return tokenReason(token, now) ?: liveReason(r, opening = true)
        }
        flashReason(r)?.let { return it }
        if (t.ownerOnly) locked?.let { return it }
        tokenReason(token, now)?.let { return it }
        if (t.ownerOnly && token?.confirmed != true) return "needs your confirmation each time"
        parkReason(r, strict = t.ownerOnly)?.let { return it }
        if (t.ownerOnly) brakeReason(r, epb)?.let { return it }
        stationaryReason(r)?.let { return it }
        if (lastAt != null && t.minGapMs > 0 && now - lastAt < t.minGapMs) return "too soon after the last change"
        return null
    }

    /**
     * Pure: the KL15 power-off-prevent flag's order: 2 only after Driftwood sent WORKSHOPMODE 1 and the feedback reads
     * Active now. Nothing else is ever sent.
     */
    fun kl15Reason(value: Int, workshopRequested: Boolean, feedback: Int?): String? = when {
        value != 2 -> "value $value not allowed for ${Target.KL15_PREVENT.short}"
        !workshopRequested -> "only after workshop mode was requested"
        feedback != FEEDBACK_ACTIVE -> "only once workshop mode reads Active"
        else -> null
    }

    /** Pure: workshop mode may be offered (VCU_WRKSHPMODAVLBSTS reads available). */
    fun workshopAvailable(v: Int?): Boolean = v == WORKSHOP_AVAILABLE_VALUE

    /** Pure: the feedback in words (Fisker's WorkshopModeFeedback: 9 Active, 1..8 the failed conditions, else Inactive). */
    fun feedbackText(v: Int?): String = when (v) {
        null -> "unknown"
        FEEDBACK_ACTIVE -> "Active"
        1 -> "Inactive: parking brake"
        2 -> "Inactive: park lock"
        3 -> "Inactive: rear axle clutch"
        in 4..7 -> "Inactive: several conditions not met ($v)"
        8 -> "Inactive: gear"
        else -> "Inactive ($v)"
    }

    /**
     * Pure: ICC_VEHIMOD built like Fisker's vehimodState(): bit 0 = lock chime OFF, bit 1 = liftgate chime OFF (both
     * inverted), bits 2 and 3 = the lock option, copied from [current] (the value read from the car). Null when
     * [current] isn't a 4-bit value (then nothing is written).
     */
    fun chimes(current: Int?, lockChimeOn: Boolean, liftgateChimeOn: Boolean): Int? {
        if (current == null || current !in 0..15) return null
        return (current and 0b1100) or (if (lockChimeOn) 0 else 1) or (if (liftgateChimeOn) 0 else 2)
    }

    /** Pure: Fisker's drag encoding: a negative delta is sent with [NEG_OFFSET_XY] added; clamped to [MAX_COORD]. */
    fun dragValue(delta: Int): Int {
        val d = delta.coerceIn(-MAX_COORD, MAX_COORD)
        return if (d >= 0) d else d + NEG_OFFSET_XY
    }

    /** Pure: a touch coordinate clamped to the view ([size] pixels) and [MAX_COORD]. */
    fun coord(v: Int, size: Int): Int = v.coerceIn(0, (size - 1).coerceIn(0, MAX_COORD))

    /** What the 360 view shows now: the touch is sent only while it is on screen and no automatic parking runs. */
    data class CameraScene(val view360Showing: Boolean, val apaActive: Boolean?)

    fun sceneReason(s: CameraScene): String? = when {
        !s.view360Showing -> "only while the 360 view is on screen"
        s.apaActive != false -> "not while automatic parking may be active"
        else -> null
    }

    // ---- the log ----

    data class Entry(val wallMs: Long, val prop: String, val value: Int, val reason: String, val speedKmh: Double?,
                     val gear: String, val answer: String)

    private val log = ArrayDeque<Entry>()
    /** The last [MAX_ENTRIES] writes sent (and refusals), newest last. */
    fun entries(): List<Entry> = synchronized(log) { log.toList() }

    private fun gearText(r: Readings?): String =
        if (r == null) "unread" else "hu=${r.headUnitGear?.letter ?: "?"} sig=${r.gearSig ?: "?"}/${r.gearSigValid ?: "?"}"

    private fun record(t: Target, value: Int, reason: String, r: Readings?, answer: String) {
        val e = Entry(wallClock(), t.propName, value, reason, r?.speedKmh, gearText(r), answer)
        synchronized(log) { log.addLast(e); while (log.size > MAX_ENTRIES) log.removeFirst() }
        val line = "gated ${t.short}=$value ($reason) speed=${r?.speedKmh ?: "?"} ${gearText(r)} -> $answer"
        runCatching { sink(line) }
    }

    // ---- plumbing (replaceable in tests) ----

    @Volatile internal var now: () -> Long = { System.nanoTime() / 1_000_000 }
    @Volatile internal var wallClock: () -> Long = { System.currentTimeMillis() }
    @Volatile internal var sleep: (Long) -> Unit = { Thread.sleep(it) }
    @Volatile internal var ownerBuild: () -> Boolean = { org.oceanlive.nova.OwnerPreview.untriedCommands }
    @Volatile internal var benchTested = WORKSHOP_BENCH_TESTED
    @Volatile internal var epbApplied: Int? = EPB_APPLIED
    @Volatile internal var sink: (String) -> Unit = { m ->
        runCatching { android.util.Log.i("GatedWrites", m) }
        runCatching { DriveLog.add(m) }
    }

    private val lock = Any()
    private val lastAt = HashMap<Target, Long>()
    @Volatile private var cancelPending = false
    @Volatile private var workshopRequested = false
    /**
     * Workshop mode's 1 went out (or may have: no answer came) and no 2 has been accepted since: the caller still has to
     * turn it off ([workshopOff]).
     */
    @Volatile var workshopAsked = false
        private set
    /** The KL15 flag's 2 went out (or may have) since the last [workshopOn] began. */
    @Volatile var powerOffAsked = false
        private set
    /** The last overlay value sent (the property is write-only). */
    @Volatile var overlay: Int? = null
        private set

    private fun readInt(name: String): Int? =
        (VhalBridge.read(name) as? VhalBridge.Result.Ok)?.value?.trim()?.toDoubleOrNull()?.takeIf { !it.isNaN() }?.toInt()

    /** The KL15 power-off-prevent flag as the car reads it (2 = prevented; null: not read). */
    fun powerOffPrevent(): Int? = readInt(Target.KL15_PREVENT.propName)

    /** The readings, straight from the bridge (one batch), plus the head unit's gear and Demo. */
    fun read(): Readings = readWith(emptyList()).first

    /** [read], with the whole numbers of [more] from the same moment (at most 10 of them; null: not read). */
    fun readWith(more: List<String>): Pair<Readings, List<Int?>> {
        val names = listOf(FLASH_FLAG, GEAR_SIG, GEAR_SIG_VLD, SPEED, SPEED_VLD, PARKING_BRAKE) + more
        val props = names.mapNotNull { VhalProps.byName[it] }
        val res = if (props.size == names.size) VhalBridge.readBatch(props) else names.map { VhalBridge.Result.Err("missing") }
        fun num(i: Int): Double? = (res.getOrNull(i) as? VhalBridge.Result.Ok)?.value?.trim()?.toDoubleOrNull()?.takeIf { !it.isNaN() }
        return Readings(num(0)?.toInt(), num(1)?.toInt(), num(2)?.toInt(), num(3), num(4)?.toInt(),
            runCatching { VhalBridge.gear() }.getOrNull(), runCatching { VhalBridge.demo() }.getOrDefault(true), num(5)?.toInt(), DrivingCameras.allowed) to
            more.indices.map { num(names.size - more.size + it)?.toInt() }
    }

    /** One look for a camera that is open: the readings, and which view the car sends ([viewSent]). */
    fun readCamera(): Pair<Readings, Int?> = readWith(listOf(VIEW_SHOWN, VIEW_STATUS)).let { (r, v) -> r to viewSent(v[0], v[1]) }

    sealed class Outcome {
        data object Done : Outcome()
        data class Refused(val why: String) : Outcome()
        data class Failed(val why: String) : Outcome()
    }

    /**
     * Checks and sends one write (the lock is held). Refusals are logged too, with their reason. [keepsOffReverse]: this
     * camera close doesn't go out in reverse. A camera request and such a close look at the gear once more right before.
     */
    private fun put(t: Target, value: Int, token: Token?, reason: String, r: Readings, live: Boolean = false, signal: Signal? = null,
                    keepsOffReverse: Boolean = false, dismiss: Boolean = false): Outcome {
        val n = now()
        val why = check(t, value, r, token, workshopLocked(), lastAt[t], n, epbApplied, live, signal, dismiss) ?: LIVE_REVERSE.takeIf { keepsOffReverse && inReverse(r) }
        if (why != null) {
            record(t, value, "$reason; refused: $why", r, "not sent")
            return Outcome.Refused(why)
        }
        val opens = t == Target.VIEW_REQ && value !in t.releases
        val res = if (!opens && !keepsOffReverse) VhalBridge.sendGated(t.id, value) else VhalBridge.sendGated(t.id, value, VhalProps.byName[GEAR_SIG]) { seen, took ->
            val sig = (seen as? VhalBridge.Result.Ok)?.value?.trim()?.toDoubleOrNull()?.toInt()
            if (HeadUnit.gearSigGear(sig) == Gear.R) LIVE_REVERSE
            else if (dismiss) lastGearReason(sig.takeIf { took <= LAST_LOOK_MS }, r.gearSig != null, runCatching { VhalBridge.gear() }.getOrNull())
            else if (!opens) null
            // waiting its turn may have outlasted the tap or the signal too, and a late answer says nothing about now
            else lastGearReason(sig.takeIf { took <= LAST_LOOK_MS }, r.gearSig != null, runCatching { VhalBridge.gear() }.getOrNull()) ?: if (signal != null) signalReason(signal, value, now()) else tokenReason(token, now())
        }
        lastAt[t] = n
        record(t, value, reason, r, res.text())
        return if (res is VhalBridge.Result.Err) Outcome.Failed(res.message) else Outcome.Done
    }

    private fun use(token: Token?) { token?.used = true }

    // ---- the actions ----

    /**
     * The camera view request and its cancel pulse: [name] "ICC_VIEWREQ" or "ICC_SVS_CAMVWCNCLREQ". Opening (2 / 3) and
     * the cancel's 1 need a tap and Park; the view request 0 and the cancel's 0 (only right after its 1) are releases.
     * Driftwood itself only sends the releases this way now ([cameraAutoClose], [cameraCancelOff]). Returns a
     * [VhalBridge.Result] ("refused: …" when refused).
     */
    fun camera(name: String, value: Int, token: Token?, reason: String): VhalBridge.Result = camera(name, value, token, reason, false)

    private fun camera(name: String, value: Int, token: Token?, reason: String, keepsOffReverse: Boolean): VhalBridge.Result = synchronized(lock) {
        val t = Target.byName(name)
        if (t != Target.VIEW_REQ && t != Target.CAM_CANCEL) return VhalBridge.Result.Err("refused: not a camera view request")
        if (t == Target.CAM_CANCEL && value == 0 && !cancelPending) return VhalBridge.Result.Err("refused: cancel 0 only after a cancel 1")
        val o = put(t, value, token, reason, read(), keepsOffReverse = keepsOffReverse)
        // a 1 that got no answer may have gone out: its 0 stays allowed until one was taken
        val out = o is Outcome.Done || (o is Outcome.Failed && VhalBridge.unanswered(o.why))
        if (t == Target.CAM_CANCEL) { if (value == 1 && out) cancelPending = true else if (value == 0 && o is Outcome.Done) cancelPending = false }
        result(o)
    }

    /** The view request ([value] 2 or 3) of Driftwood's own Cameras page: a tap, and [liveReason] instead of Park. */
    fun cameraLive(value: Int, token: Token?, reason: String): VhalBridge.Result = synchronized(lock) {
        result(put(Target.VIEW_REQ, value, token, reason, read(), live = true))
    }

    /** The view request of the turn signal [s]: no tap, [turnReason] instead. */
    fun cameraTurn(s: Signal, reason: String): VhalBridge.Result = synchronized(lock) {
        result(put(Target.VIEW_REQ, s.side.value, null, reason, read(), signal = s))
    }

    /** The cancel's 1 went out (or may have) and no 0 has been taken since. */
    val cameraCancelPending: Boolean get() = cancelPending

    /** An older Driftwood ended in the middle of the cancel pulse (icc/SideCamera.kt's saved record): its 0 is still owed. */
    fun cameraCancelOwed(): Unit = synchronized(lock) { cancelPending = true }

    /** The cancel's 0, no tap needed; refused unless one is owed ([cameraCancelPending]). */
    fun cameraCancelOff(reason: String): VhalBridge.Result = camera(Target.CAM_CANCEL.short, 0, null, reason)

    /**
     * Closes the camera view without a tap (Fisker does above 16 km/h): the cancel's 0 first when one is still owed, then
     * the view request 0, whose answer is returned. [keepsOffReverse]: not in reverse ("refused: [LIVE_REVERSE]"), by what
     * is read here and once more right before it goes out.
     */
    fun cameraAutoClose(reason: String, keepsOffReverse: Boolean = false): VhalBridge.Result = synchronized(lock) {
        if (cancelPending) camera(Target.CAM_CANCEL.short, 0, null, reason, keepsOffReverse).let { if (it.text().endsWith(LIVE_REVERSE)) return it }
        camera(Target.VIEW_REQ.short, 0, null, reason, keepsOffReverse)
    }

    /**
     * Ends whatever picture the car's camera system shows, also one the car opened by itself, for which the view request alone
     * does nothing as it already stands at 0: the cancel's 1, [CANCEL_MS] later its 0, then the view request 0. At any speed, but
     * the 1 only with a gear that is known and isn't reverse ([dismissReason]); once it may be out, its 0 follows whatever the gear
     * is by then, and at once when the 1 went unanswered. It opens nothing. The caller has seen that a view is sent. "refused: …" when the
     * 1 wasn't sent; the view request's 0 is then sent all the same, unless it's reverse. [only]: nothing at all goes out if the car
     * shows another view than this one by now.
     */
    fun cameraDismiss(reason: String, only: Int? = null): VhalBridge.Result = synchronized(lock) {
        val r = if (only == null) read() else readCamera().let { (now, sent) -> if (sent != only) return VhalBridge.Result.Err("refused: the car shows another view"); now }
        if (inReverse(r)) return VhalBridge.Result.Err("refused: $LIVE_REVERSE")
        if (cancelPending) camera(Target.CAM_CANCEL.short, 0, null, reason).let { if (!it.isOk) return it }
        val one = put(Target.CAM_CANCEL, 1, null, reason, r, keepsOffReverse = true, dismiss = true)
        val out = one is Outcome.Done || (one is Outcome.Failed && VhalBridge.unanswered(one.why))
        if (out) {
            cancelPending = true
            if (one is Outcome.Done) sleep(CANCEL_MS)
            camera(Target.CAM_CANCEL.short, 0, null, reason)
        }
        val end = camera(Target.VIEW_REQ.short, 0, null, reason, keepsOffReverse = true)
        // (reverse selected during the pulse: the rear camera's turn, and nothing is left to do)
        if (one !is Outcome.Done || end.text().endsWith(LIVE_REVERSE)) result(one) else end
    }

    /** Pure: why the cancel's 1 doesn't go out, or null. */
    fun dismissReason(r: Readings): String? = when {
        inReverse(r) -> LIVE_REVERSE
        knownGear(r) == null -> "Driftwood can't read the gear"
        // (as for every release: it only ends something)
        else -> if (r.flashFlag == null || driven(r)) null else flashReason(r)
    }

    /** How long the cancel stands at 1. */
    const val CANCEL_MS = 300L

    /** The camera's guide-line overlay (write-only: [overlay] keeps the last value sent). Park, a tap. */
    fun setOverlay(on: Boolean, token: Token?): Outcome = synchronized(lock) {
        val v = if (on) 1 else 0
        val o = put(Target.OVERLAY, v, token, "overlay ${if (on) "on" else "off"} (tap: ${token?.source})", read())
        if (o !is Outcome.Refused) use(token)
        if (o is Outcome.Done) overlay = v
        o
    }

    /** A finger down on Driftwood's 360 view: OPERATIONTYPE 3, then the start point (clamped). */
    fun touchDown(x: Int, y: Int, width: Int, height: Int, scene: CameraScene, token: Token?): Outcome = synchronized(lock) {
        sceneReason(scene)?.let { return Outcome.Refused(it) }
        val r = read()
        val steps = listOf(Target.TOUCH_OP to 3, Target.TOUCH_X to coord(x, width), Target.TOUCH_Y to coord(y, height))
        for ((t, v) in steps) {
            val o = put(t, v, token, "360 view touch", r)
            if (o is Outcome.Done) continue
            // never left as a finger that stays down
            if (t != Target.TOUCH_OP || o !is Outcome.Refused) put(Target.TOUCH_OP, 0, null, "360 view touch didn't go through", r)
            return o
        }
        Outcome.Done
    }

    /** A drag on the 360 view: the deltas from the touch-down point, in Fisker's encoding. */
    fun touchMove(dx: Int, dy: Int, scene: CameraScene, token: Token?): Outcome = synchronized(lock) {
        sceneReason(scene)?.let { return Outcome.Refused(it) }
        val r = read()
        for ((t, v) in listOf(Target.DRAG_X to dragValue(dx), Target.DRAG_Y to dragValue(dy))) {
            val o = put(t, v, token, "360 view drag", r); if (o !is Outcome.Done) return o
        }
        Outcome.Done
    }

    /** The finger up (a release: also when the view closed under the finger). */
    fun touchUp(): Outcome = synchronized(lock) { put(Target.TOUCH_OP, 0, null, "360 view touch up", read()) }

    /**
     * The speed unit (0 km/h, 1 mph): DISPVEHSPDUNIT and DISPUNIT to the same value in one action, as Fisker does;
     * read back; if they disagree, each goes back to what it read before (still in Park and still only). Park, still,
     * a tap, one per 2 s; nothing is sent unless both can be read first.
     */
    fun setSpeedUnit(unit: Int, token: Token?): Outcome = synchronized(lock) {
        val both = listOf(Target.SPEED_UNIT, Target.SPEED_UNIT_DISPLAY)
        val before = both.map { t -> readInt(t.propName)?.takeIf { t.allows(it) } ?: return Outcome.Refused("can't read the current speed unit") }
        val r = read()
        val o = put(Target.SPEED_UNIT, unit, token, "speed unit (tap: ${token?.source})", r)
        if (o !is Outcome.Done) return o
        use(token)
        val pair = VhalBridge.sendGated(Target.SPEED_UNIT_DISPLAY.id, unit)
        record(Target.SPEED_UNIT_DISPLAY, unit, "speed unit pair", r, pair.text())
        sleep(READBACK_MS)
        val reads = both.map { readInt(it.propName) }
        if (pair is VhalBridge.Result.Ok && reads.all { it == unit }) return Outcome.Done
        val again = read()
        val why = flashReason(again) ?: parkReason(again) ?: stationaryReason(again)
        for ((t, old) in both.zip(before)) {
            if (why != null) record(t, old, "speed unit revert; refused: $why", again, "not sent")
            else record(t, old, "speed unit revert", again, VhalBridge.sendGated(t.id, old).text())
        }
        Outcome.Failed("the speed unit didn't take (read ${reads.joinToString(" / ")})" + (why?.let { " and wasn't put back: $it" } ?: ""))
    }

    /**
     * The lock and liftgate chimes (ICC_VEHIMOD): reads the current value, keeps its lock-option bits and sets only
     * the two chime bits ([chimes]); reads back. Park, still, a tap, one per 2 s.
     */
    fun setChimes(lockChimeOn: Boolean, liftgateChimeOn: Boolean, token: Token?): Outcome = synchronized(lock) {
        val current = readInt(Target.CHIMES.propName)
        val v = chimes(current, lockChimeOn, liftgateChimeOn) ?: return Outcome.Refused("can't read the current chime settings")
        val o = put(Target.CHIMES, v, token, "chimes from $current (tap: ${token?.source})", read())
        if (o !is Outcome.Done) return o
        use(token)
        sleep(READBACK_MS)
        val back = readInt(Target.CHIMES.propName)
        if (back != v) Outcome.Failed("the chime setting reads $back, not $v") else Outcome.Done
    }

    /**
     * Workshop mode on: only while it isn't [workshopLocked] and reads available, after [agreed] and a [confirm]ed tap;
     * the gear signal in Park, the parking brake on, still. WORKSHOPMODE 1, then waits up to [FEEDBACK_WAIT_MS] for the
     * feedback to read Active (not looking for the first [FEEDBACK_IGNORE_MS], like Fisker) and only then sends the KL15
     * power-off-prevent flag 2. If it never reads Active, Park or the brake is lost or [active] turns false meanwhile
     * (camping mode ended): WORKSHOPMODE 2 at once.
     */
    fun workshopOn(agreed: Boolean, token: Token?, active: () -> Boolean = { true }): Outcome = synchronized(lock) {
        powerOffAsked = false
        workshopLocked()?.let { return Outcome.Refused(it) }
        if (!agreed) return Outcome.Refused("agree to the terms first")
        if (!workshopAvailable(readInt(WORKSHOP_AVAILABLE))) return Outcome.Refused("the car doesn't offer workshop mode now")
        val o = put(Target.WORKSHOP_MODE, 1, token, "workshop mode on (tap: ${token?.source})", read())
        if (o !is Outcome.Refused) workshopAsked = true
        if (o !is Outcome.Done) return o
        use(token)
        workshopRequested = true
        val sentAt = now()
        var fb: Int? = null
        do {
            sleep(FEEDBACK_POLL_MS)
            val r = read()
            val why = if (!active()) "camping mode ended" else parkReason(r, strict = true) ?: brakeReason(r, epbApplied)
            if (why != null) { workshopOff("workshop mode's start stopped: $why"); return Outcome.Failed(why) }
            val waited = now() - sentAt
            if (waited >= FEEDBACK_IGNORE_MS) fb = readInt(WORKSHOP_FEEDBACK)
        } while (fb != FEEDBACK_ACTIVE && waited < FEEDBACK_WAIT_MS)
        if (fb != FEEDBACK_ACTIVE) {
            workshopOff("workshop mode didn't turn on: ${feedbackText(fb)}")
            return Outcome.Failed("workshop mode stayed ${feedbackText(fb)}")
        }
        kl15Reason(2, workshopRequested, fb)?.let { return Outcome.Refused(it) }
        // the KL15 flag goes out with the same tap: put's checks (Park, brake, still, update flag, rate) run again
        // (a fresh token for the same tap: the wait for Active may outlast it)
        val sameTap = Token("${token?.source} (same tap)", now(), confirmed = token?.confirmed == true)
        val r = read()
        if (!active()) { workshopOff("workshop mode's start stopped: camping mode ended"); return Outcome.Failed("camping mode ended") }
        val k = put(Target.KL15_PREVENT, 2, sameTap, "power-off prevent after workshop mode Active", r)
        if (k !is Outcome.Refused) powerOffAsked = true
        k
    }

    /**
     * Workshop mode off: WORKSHOPMODE 2. Any gear, no tap (it only ends workshop mode): for the owner's switch and for
     * the automatic end (leaving Park, a low battery). The caller reads the feedback back ([FEEDBACK_IGNORE_MS] later).
     */
    fun workshopOff(reason: String): Outcome = synchronized(lock) {
        val o = put(Target.WORKSHOP_MODE, 2, null, reason, read())
        workshopRequested = false
        if (o is Outcome.Done) workshopAsked = false
        o
    }

    private fun result(o: Outcome): VhalBridge.Result = when (o) {
        is Outcome.Done -> VhalBridge.Result.Ok(null)
        is Outcome.Refused -> VhalBridge.Result.Err("refused: ${o.why}")
        is Outcome.Failed -> VhalBridge.Result.Err(o.why)
    }

    /** Back to a fresh state (tests). */
    internal fun resetForTest() {
        now = { System.nanoTime() / 1_000_000 }
        wallClock = { System.currentTimeMillis() }
        sleep = { Thread.sleep(it) }
        ownerBuild = { org.oceanlive.nova.OwnerPreview.untriedCommands }
        benchTested = WORKSHOP_BENCH_TESTED
        epbApplied = EPB_APPLIED
        sink = { }
        synchronized(lock) { lastAt.clear(); cancelPending = false; workshopRequested = false; workshopAsked = false; powerOffAsked = false; overlay = null }
        synchronized(log) { log.clear() }
    }
}
