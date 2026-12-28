package org.oceanlive.nova.road

import kotlin.math.abs

/**
 * How the Road view understands the raw driver-assist values: THE ONLY PLACE with encoding assumptions.
 *
 * Each constant marked `// ASSUMPTION (unverified on the car)` is a guess from the signal names and common ADAS
 * conventions; the signs aren't any more (which side an object is on, ahead or behind). The Road view's "Record 3 min" (debug panel: long-press
 * the title) saves raw samples so a drive can confirm or fix them here, in one place. Everything is pure and
 * unit-tested (RoadDecodeTest).
 *
 * Input: the latest fresh values by property name ([raw]: the bridge's value text, e.g. "12.5" or "1").
 */
object RoadDecode {
    // ---- distances ----

    /** FLOAT distances (LONGDIST, LATDIST, sizes, lane widths) are metres. */
    const val DIST_SCALE = 1.0f // ASSUMPTION (unverified on the car)
    /** INT distances (CONSTRUCTIONOBJECTDST, LANEMARKINGDISTANCE) are whole metres. */
    const val INT_DIST_SCALE = 1.0f // ASSUMPTION (unverified on the car)

    /** Whether what the Road view draws was compared with the road as a whole; until then each of its places says so (ui/RoadScreen.kt, [org.oceanlive.nova.ui.RoadText]). */
    const val CONFIRMED = false

    // ---- signs ----
    //
    // Only the objects come with a sign for their side, and it is turned into "metres to the left" right here, once:
    // whatever follows from an object's place (its lane, the lead car, cutting in, the marks, both drawings, the mini
    // radar) follows this. The lane lines come by name (the left one, the right one), so they can't be on the wrong side.

    /** LONGDIST/LATDIST are magnitudes, with the direction in LONGDISTSIGN/LATDISTSIGN. */
    const val SIGNS_NEEDED = true
    /** The sign code for "negative"; [SIGN_POSITIVE_CODE] for "positive". Anything else: unknown (not drawn). */
    const val SIGN_NEGATIVE_CODE = 1
    const val SIGN_POSITIVE_CODE = 0
    /** A positive longitudinal distance is ahead of the car, a negative one behind it. */
    const val LONG_POSITIVE_AHEAD = true
    /**
     * A positive lateral distance is to the RIGHT of the car, a negative one to the left. (Taken the other way round,
     * as it was, a car on our right was drawn on our left, beside lane lines that were on their right sides.) Inside
     * Driftwood lateral is metres to the LEFT ([RoadObject.latM]). A car that has it the other way: [decodeObject]'s swapped.
     */
    const val LAT_POSITIVE_LEFT = false

    // ---- classification ----

    /**
     * CLASSIFICATION codes. A bicycle (5) is drawn as a car-coloured small object. Anything else (0 seen on real cars on
     * 2026-12-18; 9 an emptied slot, [CLASS_EMPTY_CODE]): by its size.
     */
    val CLASS_MAP: Map<Int, ObjClass> = mapOf(1 to ObjClass.CAR, 2 to ObjClass.TRUCK, 3 to ObjClass.MOTO, 4 to ObjClass.PED,
        5 to ObjClass.MOTO) // ASSUMPTION (unverified on the car)
    /**
     * A length in this range (from the smoother's length history, [sizeClass]) is a car when the class code isn't
     * known. Seen on the car 2026-12-18: LENGTH ~4.4 m for a car; WIDTH reads 1.0 (scale unknown, so not used for cars).
     */
    val CAR_LENGTH_RANGE_M = 3.0f..6.5f // ASSUMPTION (unverified on the car)
    /** Longer than this: a truck (when the class code isn't known). */
    const val TRUCK_MIN_LENGTH_M = 6.5f // ASSUMPTION (unverified on the car)
    /** Shorter and narrower than these: a motorbike, bicycle or person (when the class code isn't known). */
    const val SMALL_MAX_LENGTH_M = 2.6f // ASSUMPTION (unverified on the car)
    const val SMALL_MAX_WIDTH_M = 1.2f // ASSUMPTION (unverified on the car)

    // ---- confidence ----

    /** CONF is a percentage 0..[CONF_SCALE_MAX]. */
    const val CONF_SCALE_MAX = 100 // ASSUMPTION (unverified on the car)
    /** A raw CONF of at most this is taken as a level on 0..[CONF_SMALL_SCALE_MAX] (some ECUs send 0..3 or 0..7). */
    const val CONF_SMALL_SCALE_MAX = 7 // ASSUMPTION (unverified on the car)
    /** CONF 0 means "not given" (no veto), not "no confidence". */
    const val CONF_ZERO_MEANS_UNKNOWN = true // ASSUMPTION (unverified on the car)
    // CONF is display only, never a veto: its scale is unverified (seen on the car 2026-12-18: CONF 1 on real moving
    // objects), and Fisker's own view (decomp fh20 ADASServiceImpl) never reads it either.

    // ---- brake light ----

    /** VVP_ICC_OBJnBRKLGHT codes that mean "brake light on" (0 off, 2/3 invalid). */
    val BRAKE_ON_CODES: Set<Int> = setOf(1) // ASSUMPTION (unverified on the car)

    // ---- heading ----

    /** VVP_ICC_OBJnHDNG is in radians, relative to our heading. */
    const val HEADING_IN_RADIANS = true // ASSUMPTION (unverified on the car)
    /** Larger headings aren't drawn (kept straight): calm, and odd values don't spin boxes around. */
    const val MAX_HEADING_RAD = 0.6f

    // ---- lanes ----

    /** LEFT/RIGHTLANETYPE codes. Anything else: UNKNOWN (a faint dashed line). */
    val LANE_TYPE_MAP: Map<Int, LineType> = mapOf(0 to LineType.NONE, 1 to LineType.SOLID, 2 to LineType.DASHED,
        3 to LineType.DOUBLE /* solid-solid */, 4 to LineType.DASHED /* solid-dashed */, 5 to LineType.DASHED,
    ) // ASSUMPTION (unverified on the car)
    /** A plausible lane width (REALLANEWIDTH). */
    val LANE_WIDTH_RANGE = 2.4f..5.0f
    const val DEFAULT_LANE_WIDTH_M = 3.6f
    /**
     * LEFT/RIGHTLANEWIDTH are the distances from the car's centre to the left and right line (half-widths, plausible
     * 0.8..4.0). When both look like full lane widths (> 2.4 m each), the lines are drawn at +-width/2 instead.
     */
    const val LANE_WIDTHS_ARE_HALF_WIDTHS = true // ASSUMPTION (unverified on the car)
    val HALF_WIDTH_RANGE = 0.8f..4.0f

    // ---- curvature ----

    /**
     * LANECRVT is the radius of our lane in metres, 0 straight; from this one on it is straight too, and the largest
     * value means no lane seen. (Taken for a curvature, as it was, a gentle bend of 900 m was drawn as one of 110 m, and
     * the cars ahead on it lanes away from where they are.)
     */
    const val CRVT_STRAIGHT_M = 3_150 // ASSUMPTION (unverified on the car: it has only ever read straight)
    /** A radius sent as an unsigned 16-bit value (two's complement: above 32767 is negative) is read as well. */
    const val CRVT_SIGNED16 = true // ASSUMPTION (unverified on the car)
    /** A positive radius bends to the left. */
    const val CRVT_POSITIVE_LEFT = true // ASSUMPTION (unverified on the car)
    /** More than this (a 100 m radius) isn't believed: drawn straight. */
    const val MAX_CURVATURE = 0.01f

    // ---- cruise gap ----

    /** TIGAPSET_ACC: 1..4 the gap setting, 0 off or invalid. */
    val GAP_LEVELS = 1..4 // ASSUMPTION (unverified on the car)
    /** Seconds of time gap per level. */
    val GAP_SECONDS: Map<Int, Float> = mapOf(1 to 1.0f, 2 to 1.4f, 3 to 1.8f, 4 to 2.2f) // ASSUMPTION (unverified on the car)
    val GAP_BAND_RANGE_M = 8f..80f

    // ---- adaptive cruise: targets and state (display only) ----

    /**
     * OBJn_ID / ACCPRIMTGTID / ACCSCNDTGTID 0 means "no id" (no target): never used to match objects to each other or
     * to the cruise's target.
     */
    const val ID_ZERO_MEANS_NONE = true // ASSUMPTION (unverified on the car)
    /** STS_ACC_ICC codes that mean the adaptive cruise is off; anything else read: on (standby or active). */
    val ACC_OFF_CODES: Set<Int> = setOf(0) // ASSUMPTION (unverified on the car)
    /** ACCPRIMTGTID holds the same id as an object slot's OBJn_ID (so the lead car is found by id). */
    const val ACC_TARGET_IS_OBJECT_ID = true // ASSUMPTION (unverified on the car)

    // ---- road works ----

    /** CONSTRUCTIONOBJECTTYPE codes; 0 none. */
    val CONSTRUCTION_TYPES: Map<Int, String> = mapOf(1 to "cones", 2 to "barrier") // ASSUMPTION (unverified on the car)

    // ---- object count ----

    /** Driver assist fills slots 1..OBJNR first, so those slots are polled closely. */
    // Seen on the car 2026-12-18: OBJNR read 0 while slots 1 and 2 held moving objects, so OBJNR is not trusted.
    const val A_OBJNR_FILLS_FIRST_SLOTS = false
    val OBJNR_RANGE = 0..RoadProps.SLOT_COUNT

    // ---- validity (plausibility gates, not encodings) ----

    /** Behind is allowed (cars in the next lanes beside and just behind us). */
    val LONG_RANGE_M = -30f..200f
    const val MAX_ABS_LAT_M = 20f
    val WIDTH_RANGE_M = 0.4f..3.2f
    val LENGTH_RANGE_M = 0.4f..20f
    val HEIGHT_RANGE_M = 0.5f..5f
    /** Nothing can be where our own car is: an object overlapping this footprint is a stale or mixed-up reading. */
    const val EGO_HALF_LENGTH_M = 2.5f
    const val EGO_HALF_WIDTH_M = 1.1f
    /** A 0 on an axis whose last value was at least this far from 0 is a dropout between updates ([zeroIsDropout]). */
    const val SIGN_HOT_LONG_M = 10f
    const val SIGN_HOT_LAT_M = 1.0f

    /** No valid object for this long (with the bridge up): "Driver assist isn't reporting any vehicles". */
    const val EMPTY_AFTER_MS = 3_000L
    /** Reads count as failing after this many errors in a row and this long without any good read. */
    const val FAIL_AFTER_ERRORS = 5
    const val FAIL_AFTER_MS = 3_000L

    /** Sizes drawn while the car hasn't sent them (or sent nonsense we don't veto on). */
    fun defaultWidth(c: ObjClass): Float = when (c) { ObjClass.TRUCK -> 2.5f; ObjClass.MOTO -> 0.8f; ObjClass.PED -> 0.6f; else -> 1.85f }
    fun defaultLength(c: ObjClass): Float = when (c) { ObjClass.TRUCK -> 10f; ObjClass.MOTO -> 2.0f; ObjClass.PED -> 0.6f; else -> 4.6f }
    fun defaultHeight(c: ObjClass): Float = when (c) { ObjClass.TRUCK -> 3.2f; ObjClass.MOTO -> 1.4f; ObjClass.PED -> 1.7f; else -> 1.5f }

    // ---- parsing ----

    fun float(s: String?): Float? = s?.trim()?.toFloatOrNull()?.takeIf { it.isFinite() }
    fun int(s: String?): Int? = s?.trim()?.let { t -> t.toIntOrNull() ?: t.toFloatOrNull()?.takeIf { it.isFinite() }?.toInt() }

    /**
     * A distance from its magnitude [mag] and its sign code (null: not read). A negative magnitude is trusted as it is
     * (the sign code is then ignored). Unknown sign code: null (not drawn).
     */
    fun signed(mag: Float, signCode: Int?): Float? {
        if (!SIGNS_NEEDED || mag < 0f) return mag
        return when (signCode) {
            SIGN_POSITIVE_CODE -> mag
            SIGN_NEGATIVE_CODE -> -mag
            else -> if (mag == 0f) 0f else null
        }
    }

    /** Pure: a lateral distance as the car signs it ([latM]) in metres to the left. [swapped]: a car that signs it the other way. */
    fun toLeft(latM: Float, swapped: Boolean = false): Float =
        if (latM == 0f || LAT_POSITIVE_LEFT != swapped) latM else -latM

    /** CONF as a percentage, or null when not given. */
    fun confPct(raw: Int?): Int? {
        raw ?: return null
        if (raw < 0) return null
        if (raw == 0 && CONF_ZERO_MEANS_UNKNOWN) return null
        return if (raw <= CONF_SMALL_SCALE_MAX) raw * 100 / CONF_SMALL_SCALE_MAX else (raw * 100 / CONF_SCALE_MAX).coerceAtMost(100)
    }

    /**
     * The class from a length history (the smoother's average of real lengths, [lengthM]) and width: a truck, a small
     * one (motorbike, bicycle, person), a car ([CAR_LENGTH_RANGE_M]), else UNKNOWN. Null length: UNKNOWN.
     */
    fun sizeClass(lengthM: Float?, widthM: Float?): ObjClass {
        lengthM ?: return ObjClass.UNKNOWN
        if (lengthM > TRUCK_MIN_LENGTH_M) return ObjClass.TRUCK
        if (lengthM < SMALL_MAX_LENGTH_M && (widthM == null || widthM < SMALL_MAX_WIDTH_M)) return ObjClass.MOTO
        if (lengthM in CAR_LENGTH_RANGE_M) return ObjClass.CAR
        return ObjClass.UNKNOWN
    }

    /** Whether [id] is an object id to match by (not missing, and not 0 when 0 means none). */
    fun knownId(id: Int?): Boolean = id != null && !(ID_ZERO_MEANS_NONE && id == 0)

    /** The cruise's target id from [prop] (ACCPRIMTGTID / ACCSCNDTGTID), or null: not read, or none. */
    fun accTargetId(raw: Map<String, String>, prop: org.oceanlive.nova.icc.VhalProps.Prop): Int? =
        int(raw[prop.name])?.takeIf { knownId(it) }

    /** The cruise's state from STS_ACC_ICC (UNKNOWN: not read). */
    fun accState(raw: Map<String, String>): AccState {
        val v = int(raw[RoadProps.Scene.ACC_STATE.name]) ?: return AccState.UNKNOWN
        return if (v in ACC_OFF_CODES) AccState.OFF else AccState.ON
    }

    /** The class from its code, or from the size when the code isn't known. */
    fun objClass(code: Int?, lengthM: Float?, widthM: Float?): ObjClass {
        code?.let { CLASS_MAP[it] }?.let { return it }
        if (lengthM != null && lengthM > TRUCK_MIN_LENGTH_M) return ObjClass.TRUCK
        if (lengthM != null && widthM != null && lengthM < SMALL_MAX_LENGTH_M && widthM < SMALL_MAX_WIDTH_M) return ObjClass.MOTO
        return ObjClass.UNKNOWN
    }

    /**
     * A decoded slot: the object, or why it isn't drawn ([reason], for the debug panel and the Detection details).
     * [note]: something worth knowing about a drawn object (an axis held over a 0 between updates, a size ignored).
     */
    data class Decoded(val obj: RoadObject?, val reason: String?, val note: String? = null) {
        /** A rejection that says the slot has something, but not something we draw (not just "not read yet"). */
        val hardReject: Boolean get() = obj == null && reason != null && !reason.startsWith("no ") &&
            reason != POSITION_BETWEEN_UPDATES && !reason.startsWith(EMPTY_PREFIX)
    }

    /** Reasons that mean "nothing in this slot" (not a rejection of something there). */
    const val EMPTY_PREFIX = "empty"
    const val EMPTY_ALL_ZERO = "empty (all zero)"
    const val EMPTY_MARKER = "empty (class 9, size 0)"

    /** CLASSIFICATION code an emptied slot reads (seen on the car 2026-12-18, with size 0 and CONF 0). */
    const val CLASS_EMPTY_CODE = 9 // ASSUMPTION (seen once on the car)

    /**
     * Pure: whether slot [s] still holds an object even if its position reads 0 right now: a size, a known id or a
     * detection level is still set. Seen on the car 2026-12-18: an object's LONGDIST/LATDIST drop to 0 between updates
     * while its LENGTH (4.4) and CONF (1) stay set; an emptied slot reads size 0, CONF 0 (and class 9).
     */
    fun slotOccupied(s: RoadProps.SlotProps, raw: Map<String, String>): Boolean {
        val l = float(raw[s.length.name]) ?: 0f
        val w = float(raw[s.width.name]) ?: 0f
        val c = int(raw[s.conf.name]) ?: 0
        if (l > 0f || w > 0f) return true
        if (int(raw[s.classification.name]) == CLASS_EMPTY_CODE) return false
        return knownId(int(raw[s.id.name])) || c in 1..CONF_SMALL_SCALE_MAX
    }

    /** Why an occupied slot whose position reads 0 isn't drawn from that reading (the poller holds the last one). */
    const val POSITION_BETWEEN_UPDATES = "position between updates (reads 0)"
    /** A magnitude of exactly 0 is believed only when the slot's last position on that axis was this close to 0. */
    const val ZERO_REAL_LONG_M = SIGN_HOT_LONG_M
    const val ZERO_REAL_LAT_M = SIGN_HOT_LAT_M

    /**
     * Pure: whether a magnitude [mag] of 0 in an occupied slot is the position dropping out between updates rather than
     * a real 0: it is, when the last drawn value on that axis ([prevM], signed) was at least [realWithinM] from 0 (a real
     * position passes near 0 first). With no last value (null) a 0 is taken as read.
     */
    fun zeroIsDropout(mag: Float, prevM: Float?, realWithinM: Float): Boolean =
        mag == 0f && prevM != null && abs(prevM) >= realWithinM

    /** One axis reading 0 between updates keeps its last value at most this long after that value was read. */
    const val AXIS_HOLD_MAX_MS = 2_000L

    /** The slot's last drawn position per axis and when each was read (to tell a 0 between updates from a real 0). */
    data class Last(val longM: Float, val longAtMs: Long, val latM: Float, val latAtMs: Long)

    /**
     * Slot [s] from [raw]: the values of ONE snapshot (RoadSnapshot: all of a slot's core fields on one connection),
     * read at [atMs]. [last]: the slot's last drawn position (null: none).
     *
     * Only what can't be drawn is dropped, and nothing takes the slot out of the next snapshots:
     * - not read yet, an empty slot (all zero, or class 9 with size 0), both distances 0 in an occupied slot (between
     *   updates: the poller holds the last real position for a moment);
     * - one axis 0 where the last value on it was far from 0: that axis is between updates, so its last value is kept
     *   (with its old read time, so the smoother sees nothing new on it); a 0 otherwise is real: a car straight ahead
     *   (lateral 0) or level with us in the next lane (distance 0) is drawn;
     * - an unknown sign code, a position out of range, or one on our own car.
     * Confidence is display only (Fisker's own view never reads it), and an implausible size is ignored (the class's
     * default size is drawn), never a reason to drop an object.
     * [swapped]: this car has left and right the other way round (the switch in the Road view's settings,
     * [LAT_POSITIVE_LEFT]); only the side changes.
     */
    fun decodeObject(s: RoadProps.SlotProps, raw: Map<String, String>, atMs: Long, last: Last? = null, swapped: Boolean = false): Decoded {
        val longMag = float(raw[s.longDist.name])?.times(DIST_SCALE) ?: return Decoded(null, "no distance")
        val latMag = float(raw[s.latDist.name])?.times(DIST_SCALE) ?: return Decoded(null, "no lateral distance")
        val occupied = slotOccupied(s, raw)
        val l = float(raw[s.length.name])?.times(DIST_SCALE)
        val w = float(raw[s.width.name])?.times(DIST_SCALE)
        val code = int(raw[s.classification.name])
        if (code == CLASS_EMPTY_CODE && (l ?: 0f) == 0f && (w ?: 0f) == 0f) return Decoded(null, EMPTY_MARKER)
        if (longMag == 0f && latMag == 0f) return Decoded(null, if (occupied) POSITION_BETWEEN_UPDATES else EMPTY_ALL_ZERO)
        val notes = ArrayList<String>(2)
        // one axis reading 0 between updates (it was far from 0): kept at its last value, not moved to 0
        val holdLong = occupied && zeroIsDropout(longMag, last?.longM, ZERO_REAL_LONG_M)
        val holdLat = occupied && zeroIsDropout(latMag, last?.latM, ZERO_REAL_LAT_M)
        // ... but only for a moment: an axis held longer than AXIS_HOLD_MAX_MS is no longer "between updates"; the
        // object is not drawn from a stale axis (the poller holds the whole object briefly, then lets it go)
        if (holdLong && atMs - last!!.longAtMs > AXIS_HOLD_MAX_MS || holdLat && atMs - last!!.latAtMs > AXIS_HOLD_MAX_MS)
            return Decoded(null, POSITION_BETWEEN_UPDATES)
        val longM: Float
        val longAt: Long
        if (holdLong) { longM = last!!.longM; longAt = last.longAtMs; notes += "distance 0 between updates: kept" } else {
            val v = signed(longMag, int(raw[s.longSign.name])) ?: return Decoded(null,
                if (raw[s.longSign.name] == null) "no sign (long)" else "unknown sign code (long: ${raw[s.longSign.name]})")
            longM = if (LONG_POSITIVE_AHEAD) v else -v; longAt = atMs
        }
        val latM: Float
        val latAt: Long
        if (holdLat) { latM = last!!.latM; latAt = last.latAtMs; notes += "lateral 0 between updates: kept" } else {
            val v = signed(latMag, int(raw[s.latSign.name])) ?: return Decoded(null,
                if (raw[s.latSign.name] == null) "no sign (lat)" else "unknown sign code (lat: ${raw[s.latSign.name]})")
            latM = toLeft(v, swapped); latAt = atMs
        }
        if (longM !in LONG_RANGE_M) return Decoded(null, "distance out of range (${fmt(longM)} m)")
        if (abs(latM) >= MAX_ABS_LAT_M) return Decoded(null, "lateral out of range (${fmt(latM)} m)")
        if (abs(longM) < EGO_HALF_LENGTH_M && abs(latM) < EGO_HALF_WIDTH_M) return Decoded(null, "overlaps our car")
        val h = float(raw[s.height.name])?.times(DIST_SCALE)
        // a size of 0 is "not given" (the catalog's default); an implausible one is ignored (default drawn), never a veto
        val wOk = w?.takeIf { it != 0f }?.let { if (it in WIDTH_RANGE_M) it else { notes += "width ${fmt(it)} m ignored"; null } }
        val lOk = l?.takeIf { it != 0f }?.let { if (it in LENGTH_RANGE_M) it else { notes += "length ${fmt(it)} m ignored"; null } }
        val hOk = h?.takeIf { it != 0f }?.let { if (it in HEIGHT_RANGE_M) it else null }
        val cls = objClass(code, lOk, wOk)
        val hdg = float(raw[s.heading.name])?.let { if (HEADING_IN_RADIANS) it else Math.toRadians(it.toDouble()).toFloat() }
            ?.let { if (abs(it) < MAX_HEADING_RAD) it else 0f }
        return Decoded(RoadObject(
            slot = s.n, id = int(raw[s.id.name]), longM = longM, latM = latM,
            widthM = wOk ?: defaultWidth(cls), lengthM = lOk ?: defaultLength(cls), heightM = hOk,
            cls = cls, brake = int(raw[s.brakeLight.name]) in BRAKE_ON_CODES, headingRad = hdg,
            conf = confPct(int(raw[s.conf.name])),
            lastSeenMs = maxOf(longAt, latAt), longAtMs = longAt, latAtMs = latAt, sizeKnown = lOk != null,
        ), null, notes.takeIf { it.isNotEmpty() }?.joinToString("; "))
    }

    /** LANECRVT (a radius in metres) as 1/m, + = bending left; 0 when straight, not given or not believable. */
    fun curvature(raw: Int?): Float {
        raw ?: return 0f
        val r = if (CRVT_SIGNED16 && raw in 32768..65535) raw - 65536 else raw
        if (r == 0 || r <= -CRVT_STRAIGHT_M || r >= CRVT_STRAIGHT_M) return 0f
        val c = 1f / r * (if (CRVT_POSITIVE_LEFT) 1f else -1f)
        return if (abs(c) <= MAX_CURVATURE) c else 0f
    }

    fun lineType(raw: Int?): LineType? = raw?.let { LANE_TYPE_MAP[it] ?: LineType.UNKNOWN }

    fun decodeLanes(raw: Map<String, String>): Lanes {
        val sc = RoadProps.Scene
        val lt = lineType(int(raw[sc.LEFT_LANE_TYPE.name]))
        val rt = lineType(int(raw[sc.RIGHT_LANE_TYPE.name]))
        val lw = float(raw[sc.LEFT_LANE_WIDTH.name])?.times(DIST_SCALE)
        val rw = float(raw[sc.RIGHT_LANE_WIDTH.name])?.times(DIST_SCALE)
        val real = float(raw[sc.REAL_LANE_WIDTH.name])?.times(DIST_SCALE)?.takeIf { it in LANE_WIDTH_RANGE }
        val halves = lw != null && rw != null && lw in HALF_WIDTH_RANGE && rw in HALF_WIDTH_RANGE
        val looksFull = halves && lw!! > LANE_WIDTH_RANGE.start && rw!! > LANE_WIDTH_RANGE.start
        val width = real ?: when {
            halves && !looksFull && LANE_WIDTHS_ARE_HALF_WIDTHS && (lw!! + rw!!) in LANE_WIDTH_RANGE -> lw + rw
            looksFull -> ((lw!! + rw!!) / 2f).takeIf { it in LANE_WIDTH_RANGE }
            else -> null
        } ?: DEFAULT_LANE_WIDTH_M
        val (lo, ro) = if (halves && !looksFull && LANE_WIDTHS_ARE_HALF_WIDTHS) lw!! to rw!! else width / 2f to width / 2f
        val lines = listOf(lt, rt).any { it != null && it != LineType.NONE }
        return Lanes(lt ?: LineType.NONE, rt ?: LineType.NONE, lo, ro, width,
            curvature(int(raw[sc.LANE_CURVATURE.name])), valid = lines || real != null || halves)
    }

    /** The cruise gap band, when the gap is set and our speed is known (km/h). */
    fun decodeGap(raw: Map<String, String>, speedKmh: Double?): AccGap? {
        val level = int(raw[RoadProps.Scene.ACC_GAP.name])?.takeIf { it in GAP_LEVELS } ?: return null
        val sec = GAP_SECONDS[level] ?: return null
        if (speedKmh == null || speedKmh <= 0.5) return null
        val len = (sec * speedKmh / 3.6).toFloat().coerceIn(GAP_BAND_RANGE_M.start, GAP_BAND_RANGE_M.endInclusive)
        return AccGap(level, len)
    }

    fun decodeConstruction(raw: Map<String, String>): Construction? {
        val type = int(raw[RoadProps.Scene.CONSTRUCTION_TYPE.name]) ?: return null
        val name = CONSTRUCTION_TYPES[type] ?: return null
        val d = int(raw[RoadProps.Scene.CONSTRUCTION_DIST.name])?.let { it * INT_DIST_SCALE }?.takeIf { it > 0f && it in LONG_RANGE_M }
        return Construction(name, d)
    }

    /** OBJNR (how many objects), or null when not given or out of range. */
    fun objectCount(raw: Map<String, String>): Int? = int(raw[RoadProps.Scene.OBJNR.name])?.takeIf { it in OBJNR_RANGE }

    /**
     * What the screen says. [bridgeUp] false: NO_BRIDGE; [paused]: PAUSED; the reads keep failing ([readsFailing]):
     * READS_FAILING; nothing read yet ([anyRead] false): WAITING; objects now: OK; none valid for [EMPTY_AFTER_MS]
     * (since [lastValidAt], or since [startedAt]): NO_OBJECTS.
     */
    fun sceneStatus(bridgeUp: Boolean, paused: Boolean, anyRead: Boolean, objectsNow: Int, lastValidAt: Long?,
                    startedAt: Long, now: Long, readsFailing: Boolean = false): Status = when {
        paused -> Status.PAUSED
        !bridgeUp -> Status.NO_BRIDGE
        readsFailing -> Status.READS_FAILING
        !anyRead -> Status.WAITING
        objectsNow > 0 -> Status.OK
        now - (lastValidAt ?: startedAt) >= EMPTY_AFTER_MS -> Status.NO_OBJECTS
        lastValidAt == null -> Status.WAITING
        else -> Status.OK
    }

    /** Our speed in m/s from the head unit's km/h (null: unknown or not believable). */
    fun egoSpeedMps(kmh: Double?): Float? =
        kmh?.takeIf { it.isFinite() && it >= 0.0 && it < 300.0 }?.let { (it / 3.6).toFloat() }

    /**
     * Pure: the status the screen shows. The poller's [status] counts every object driver assist reports; when all the
     * ones there are hidden as roadside clutter (since [onlyClutterSince], [RoadSmoother.onlyClutterSince]) for
     * [EMPTY_AFTER_MS], nothing is drawn: [Status.ONLY_ROADSIDE]. Never "no vehicles reported" while objects ARE
     * reported (that said driver assist reported nothing when it did).
     */
    fun shownStatus(status: Status, onlyClutterSince: Long?, now: Long): Status =
        if (status == Status.OK && onlyClutterSince != null && now - onlyClutterSince >= EMPTY_AFTER_MS) Status.ONLY_ROADSIDE
        else status

    /**
     * Pure: whether the Road view's reads are failing (the bridge is up but driver assist's values don't come):
     * [errorsInRow] errors since the last good read (at least [FAIL_AFTER_ERRORS]) and nothing good for
     * [FAIL_AFTER_MS] (since [lastOkAt], or since [startedAt] when nothing was ever read).
     */
    fun readsFailing(errorsInRow: Int, lastOkAt: Long?, startedAt: Long, now: Long): Boolean =
        errorsInRow >= FAIL_AFTER_ERRORS && now - (lastOkAt ?: startedAt) >= FAIL_AFTER_MS

    /** Pure: whether "Vehicles show best with adaptive cruise on" goes with [status] ([accState] reads off, nothing shown). */
    fun accHint(status: Status, accState: AccState): Boolean = status == Status.NO_OBJECTS && accState == AccState.OFF

    /** One value in words for the debug panel and the recording's "decoded" column (empty when nothing to add). */
    fun describe(propName: String, raw: String?): String {
        raw ?: return ""
        val sc = RoadProps.Scene
        val n = propName
        return when {
            n == sc.LEFT_LANE_TYPE.name || n == sc.RIGHT_LANE_TYPE.name -> lineType(int(raw))?.name ?: ""
            n == sc.LANE_CURVATURE.name -> int(raw)?.let { "${"%.5f".format(java.util.Locale.ROOT, curvature(it))} 1/m" } ?: ""
            n == sc.ACC_GAP.name -> int(raw)?.let { if (it in GAP_LEVELS) "gap $it" else "off" } ?: ""
            n == sc.ACC_STATE.name -> int(raw)?.let { if (it in ACC_OFF_CODES) "acc off" else "acc on" } ?: ""
            n == sc.ACC_PRIMARY_TARGET.name || n == sc.ACC_SECOND_TARGET.name ->
                int(raw)?.let { if (knownId(it)) "target id $it" else "none" } ?: ""
            n == sc.CONSTRUCTION_TYPE.name -> int(raw)?.let { CONSTRUCTION_TYPES[it] ?: if (it == 0) "none" else "unknown" } ?: ""
            n.endsWith("DISTSIGN") -> when (int(raw)) { SIGN_POSITIVE_CODE -> "+"; SIGN_NEGATIVE_CODE -> "-"; else -> "?" }
            n.endsWith("_CLASSIFICATION") -> int(raw)?.let { if (it == CLASS_EMPTY_CODE) "empty" else objClass(it, null, null).name } ?: ""
            n.endsWith("_CONF") -> confPct(int(raw))?.let { "$it%" } ?: "n/a"
            n.endsWith("BRKLGHT") -> if (int(raw) in BRAKE_ON_CODES) "brake on" else "off"
            else -> ""
        }
    }

    private fun fmt(v: Float) = "%.1f".format(java.util.Locale.ROOT, v)
}
