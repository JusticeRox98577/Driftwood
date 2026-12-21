package org.oceanlive.nova.road

import kotlin.math.abs
import kotlin.math.exp

/**
 * Smooth motion between the samples (pure, unit-tested: RoadSmootherTest). Positions arrive about 4 times a second
 * (RoadSnapshot); the screen draws up to 30 times a second. Each axis keeps its own sample time (an axis that read 0
 * between updates keeps its older one). Seen on the car 2026-12-18: positions drop to 0 between updates and lateral readings
 * scatter, so the drawing is deliberately calm:
 *
 * - Only a REAL sample moves an object: an axis whose read time is newer than the last one. A held object (the poller
 *   re-sending the last real position, [RoadObject.held]) or one with nothing new for longer than its reads usually take
 *   is frozen: it stays exactly where it is (no speed, no extrapolation), and fades out once no real sample has come for
 *   [STALE_MS] (or a few of its usual read gaps, at most [STALE_MAX_MS]).
 * - A new object (or another id in the slot) is shown only after [CONFIRM_SAMPLES] real samples that agree
 *   ([RoadTrack.consistent]); it then appears in place and fades in. A candidate waits for its second sample as long
 *   as the slot's reads take ([candidateAfterMs], from [RoadObject.posPeriodMs]), so rarely read objects appear too.
 * - Each object has a constant-velocity Kalman filter ([RoadKalman]; long and lat, each axis updated when its own
 *   sample arrives): the drawn distance and the speeds (relative speed, time to reach, cutting in) come from it.
 * - A sample that implies impossible motion (a jump, [RoadTrack]) or fails the filter's innovation gate
 *   ([RoadKalman.GATE_D2], a Mahalanobis distance) is ignored ([rejectedJumps] counts them; [gatedSamples] those only
 *   the gate caught); the same jumped sample re-sent (the poller re-sends its cached objects) counts once. After [JUMP_ACCEPT_SAMPLES] distinct
 *   jumped samples in a row that agree with each other, the slot holds a new object: the track starts again there
 *   (without blinking: it keeps its opacity).
 * - Identity: a known object id ([RoadDecode.knownId]) that changes in a slot starts a new track; the same id
 *   appearing in another slot continues its track there (moved, [movedTracks]). An id two slots carry in the same
 *   scene ([RoadTrack.duplicateIds]; seen on the car) is not an identity: for [RoadTrack.NON_UNIQUE_ID_MS] it neither
 *   moves a track nor starts a new one, and those slots are tracked by slot and position alone.
 * - Roadside clutter: with our speed known, an object standing on the ground ([RoadTrack.Still]) off the road
 *   ([RoadTrack.roadside]) is not drawn ([RoadTrack.hideAsClutter]); a standing object in a lane still is.
 * - Sideways, an object is drawn at its lane's centre ([RoadTrack.LaneSnap], with hysteresis, in road coordinates:
 *   [RoadTrack.RoadFrame], so it follows the curve and our offset as the lane lines do), eased slowly ([TAU_LAT_MS], at
 *   most [MAX_V_LAT] m/s); along the road it follows the filter's estimate more closely ([TAU_LONG_MS]),
 *   extrapolated at most [EXTRAPOLATE_MS] from its last sample while fresh.
 * - The lead car ([Shown.lead]): the cruise's primary target by id, else the nearest object ahead in our lane
 *   ([RoadTrack.pickLead]). The class is steadied over the object's history ([RoadTrack.ClassVote]).
 *
 * Brake lights cross-fade and stay on at least [BRAKE_HOLD_MS]: calm, never flashing.
 */
class RoadSmoother {
    /** One object as drawn now. [alpha] 0..1 (fades), [brake] 0..1 (the brake lights' glow). */
    /**
     * One object as drawn now. [alpha] 0..1 (fades), [brake] 0..1 (the brake lights' glow). [lane]: the lane it is
     * drawn in (0 ours, + left). [relSpeedKmh]: + pulling away, - closing in (null: not known well enough).
     * [timeToReachS]: seconds until we reach it, only while closing and plausible. [cutIn]: moving from the next lane
     * toward ours. [lead]: the car we follow. [frozen]: no real sample lately (held, gone, or late): it stands still.
     * [speedConfident]: the road view shows [relSpeedKmh] only then.
     */
    data class Shown(
        val slot: Int, val id: Int?, val longM: Float, val latM: Float, val widthM: Float, val lengthM: Float,
        val heightM: Float, val cls: ObjClass, val headingRad: Float, val brake: Float, val alpha: Float,
        val lane: Int? = null, val relSpeedKmh: Float? = null, val timeToReachS: Float? = null,
        val cutIn: Boolean = false, val lead: Boolean = false, val frozen: Boolean = false,
        /** The speed may be shown (RoadTrack.speedShown: enough real samples, steady, not stale). */
        val speedConfident: Boolean = false,
    )

    /** One track's filter state, for the debug panel. */
    data class TrackDebug(
        val slot: Int, val id: Int?, val confirmed: Boolean, val longM: Float, val vLongMps: Float, val longStdM: Float,
        val latRoadM: Float, val vLatMps: Float, val latStdM: Float, val lane: Int?, val cls: ObjClass, val cutIn: Boolean,
        val longUpdates: Int, val latUpdates: Int,
        /** Its ground speed along the road (our speed + its relative speed; null: ours unknown), and hidden as roadside clutter. */
        val groundMps: Float? = null, val clutter: Boolean = false,
    )

    private class Track(o: RoadObject, now: Long, road: RoadTrack.RoadFrame, var confirmed: Boolean) {
        /** When this track started (an off-road object is hidden only so long while undecided, RoadTrack.hideAsClutter). */
        val bornAt = now
        var id = o.id
        val classVote = RoadTrack.ClassVote().apply { add(o.cls, o.lengthM, o.widthM, o.sizeKnown) }
        var cls = classVote.cls
        /** The last accepted real sample per axis, and when it was read. */
        var sampleLong = o.longM; var sampleLat = o.latM
        var longAt = o.longAtMs; var latAt = o.latAtMs
        /**
         * The filter: long (car frame) and lat (the straightened car frame, [RoadTrack.RoadFrame.toStraight]: our offset
         * in the lane jumps by a lane width when we cross a line, so it is subtracted only when the lane is needed).
         */
        val kf = RoadKalman.Filter().apply {
            long.reset(o.longM, o.longAtMs)
            lat.reset(road.toStraight(o.latM, o.longM), o.latAtMs)
        }
        val cutIn = RoadTrack.CutIn()
        /** The recent speed estimates, for whether the speed may be shown (RoadTrack.speedShown). */
        val speedSpread = RoadTrack.SpeedSpread()
        /** Standing still on the ground (with our speed), and whether it is hidden as roadside clutter right now. */
        val still = RoadTrack.Still()
        var hidden = false
        var long = o.longM
        /** The read gap between lateral samples (null: one so far), and how often the poller reads the slot. */
        var latGapMs: Float? = null
        var posPeriod: Long? = o.posPeriodMs
        val lane = RoadTrack.LaneSnap().apply {
            sample(road.toRoad(o.latM, o.longM), road.laneWidthM, o.latAtMs, o.posPeriodMs?.toFloat() ?: 0f)
        }
        /** The eased lateral in road coordinates, and where it is drawn (car coordinates; only moves while not frozen). */
        var lat = lane.centre(road.laneWidthM) ?: road.toRoad(o.latM, o.longM)
        var drawLat = road.fromRoad(lat, o.longM)
        var width = o.widthM; var length = o.lengthM; var height = o.heightM ?: RoadDecode.defaultHeight(o.cls)
        var targetWidth = o.widthM; var targetLength = o.lengthM; var targetHeight = height
        var heading = o.headingRad ?: 0f
        var alpha = 0f
        var present = true
        var held = o.held
        /** When the last real sample was read, and the usual gap between real samples (null: one sample so far). */
        var lastRealAt = maxOf(o.longAtMs, o.latAtMs)
        var gapMs: Float? = null
        var samples = 1
        /** Jumped samples in a row (ignored), the latest of them, and the read times of the latest jumped axes. */
        var jump: RoadTrack.Sample? = null
        var jumpCount = 0
        var jumpLongAt = Long.MIN_VALUE
        var jumpLatAt = Long.MIN_VALUE
        var brakeWanted = o.brake
        var brakeOnSince: Long? = if (o.brake) now else null
        var brake = 0f
    }

    private val tracks = HashMap<Int, Track>()
    private val leadHold = RoadTrack.LeadHold()
    private var accTargetId: Int? = null
    private var lastFrame: Long? = null
    private var road = RoadTrack.RoadFrame()
    /** Our speed (m/s; null: unknown) as of the last [update]. */
    private var egoMps: Float? = null
    /** Ids seen duplicated in one scene, and when last (not used for identity for [RoadTrack.NON_UNIQUE_ID_MS]). */
    private val nonUniqueAt = HashMap<Int, Long>()

    /** Samples ignored as impossible jumps so far (debug, tests), and those of them only the filter's gate caught. */
    var rejectedJumps = 0; private set
    var gatedSamples = 0; private set
    /** Tracks moved to another slot (their id came back there) so far. */
    var movedTracks = 0; private set
    /** Times our offset in the lane jumped by about a lane width (we crossed a line) so far. */
    var laneJumps = 0; private set
    /** The lead car's slot in the last frame (null: none), for the debug panel. */
    var leadSlot: Int? = null; private set
    /**
     * Since when every confirmed object is hidden as roadside clutter (at least one, none drawn); null otherwise. The
     * screen then says what it says with nothing reported ([RoadDecode.shownStatus]).
     */
    var onlyClutterSince: Long? = null; private set

    /** [update] on a straight road, centred in our lane, with lanes [laneWidthM] wide. */
    fun update(objects: List<RoadObject>, nowMs: Long, laneWidthM: Float = RoadDecode.DEFAULT_LANE_WIDTH_M) =
        update(objects, nowMs, RoadTrack.RoadFrame(laneWidthM))

    /**
     * The latest objects (a scene's), at [nowMs], with the road to snap to ([RoadTrack.roadFrame] of the scene's lanes).
     * Slots not in [objects] fade out.
     */
    fun update(objects: List<RoadObject>, nowMs: Long, frame: RoadTrack.RoadFrame, accTargetId: Int? = null,
               egoSpeedMps: Float? = null) {
        reframe(road, frame)
        road = frame
        this.accTargetId = accTargetId
        egoMps = egoSpeedMps?.takeIf { it.isFinite() }
        // an id two slots carry at once (both live: not held, with a recent real sample; and apart): not an identity
        // for a while. "Recent", not "newer than its track": a held slot re-sends its last sample, so one update
        // brings a new sample for one slot at most, while the other slot's is a little older but just as live.
        for (id in RoadTrack.duplicateIds(objects) { o -> live(o, nowMs) }) nonUniqueAt[id] = nowMs
        if (nonUniqueAt.isNotEmpty()) nonUniqueAt.values.removeAll { nowMs - it >= RoadTrack.NON_UNIQUE_ID_MS }
        val laneW = frame.laneWidthM
        moveByIdentity(objects)
        val seen = HashSet<Int>()
        for (o in objects) {
            seen += o.slot
            val t = tracks[o.slot]
            if (t == null || (identity(o.id) && identity(t.id) && o.id != t.id)) {
                // a new object: a candidate until a second real sample agrees (a held one is never a new object, nor
                // a sample already too old to be confirmed)
                if (!o.held && nowMs - maxOf(o.longAtMs, o.latAtMs) <= candidateAfterMs(o.posPeriodMs))
                    tracks[o.slot] = Track(o, nowMs, frame, confirmed = false)
                continue
            }
            t.present = true
            if (o.posPeriodMs != null) t.posPeriod = o.posPeriodMs
            t.held = o.held
            t.cls = t.classVote.cls
            t.targetWidth = o.widthM; t.targetLength = o.lengthM; t.targetHeight = o.heightM ?: RoadDecode.defaultHeight(o.cls)
            t.heading = o.headingRad ?: 0f
            if (o.brake && !t.brakeWanted) t.brakeOnSince = nowMs
            t.brakeWanted = o.brake
            if (o.held) continue
            // new: read after the last accepted sample AND after the last rejected one (a jumped sample re-sent with
            // the next scene is no new evidence)
            val newLong = o.longAtMs > maxOf(t.longAt, t.jumpLongAt)
            val newLat = o.latAtMs > maxOf(t.latAt, t.jumpLatAt)
            if (!newLong && !newLat) continue                       // the same sample again: nothing moves
            val s = RoadTrack.Sample(if (newLong) o.longM else null, o.longAtMs, if (newLat) o.latM else null, o.latAtMs)
            val last = RoadTrack.Sample(t.sampleLong, t.longAt, t.sampleLat, t.latAt)
            val plausible = RoadTrack.consistent(last, s)
            // the filter's innovation gate, per new axis (lat in the road's frame, at the sample's distance). Not for a
            // candidate: its speed is still unknown (0 +- V0), and an oncoming car closing at 60 m/s would fail the
            // gate on its second sample every time and so never be confirmed; plausible motion is enough there.
            val gateOk = plausible && !t.confirmed || plausible && (!newLong || t.kf.long.accepts(o.longM, o.longAtMs)) &&
                (!newLat || t.kf.lat.accepts(frame.toStraight(o.latM, if (newLong) o.longM else t.sampleLong), o.latAtMs))
            if (!gateOk) {
                if (!t.confirmed) { tracks[o.slot] = Track(o, nowMs, frame, confirmed = false); continue }
                rejectedJumps++
                if (plausible) gatedSamples++
                if (newLong) t.jumpLongAt = o.longAtMs
                if (newLat) t.jumpLatAt = o.latAtMs
                val prev = t.jump
                t.jumpCount = if (prev != null && RoadTrack.consistent(prev, s)) t.jumpCount + 1 else 1
                t.jump = s
                if (t.jumpCount >= JUMP_ACCEPT_SAMPLES) {
                    // the slot holds another object now: start again where it is (already seen twice: shown at once,
                    // keeping its opacity so a real object doesn't blink out and back)
                    tracks[o.slot] = Track(o, nowMs, frame, confirmed = true).also {
                        it.alpha = t.alpha; it.brake = t.brake; it.posPeriod = it.posPeriod ?: t.posPeriod
                    }
                }
                continue
            }
            t.jump = null; t.jumpCount = 0
            if (newLong) {
                t.kf.long.update(o.longM, o.longAtMs)
                t.sampleLong = o.longM; t.longAt = o.longAtMs
                val kl = t.kf.long
                t.still.update(egoMps, kl.v, kl.vStd, kl.updates)
            }
            if (newLat) {
                val g = (o.latAtMs - t.latAt).toFloat()
                if (g > 0f) t.latGapMs = t.latGapMs?.let { it + (g - it) * GAP_EMA } ?: g
                t.sampleLat = o.latM; t.latAt = o.latAtMs
                val gap = maxOf(t.latGapMs ?: 0f, t.posPeriod?.toFloat() ?: 0f)
                val straight = frame.toStraight(o.latM, t.sampleLong)
                t.kf.lat.update(straight, o.latAtMs)
                t.lane.sample(straight - frame.laneCentreM, laneW, o.latAtMs, gap)
                val ka = t.kf.lat
                t.cutIn.update(t.lane.lane, t.kf.long.x, ka.x - frame.laneCentreM, ka.v, ka.p00, ka.p01, ka.p11, ka.updates, laneW)
            }
            t.classVote.add(o.cls, o.lengthM, o.widthM, o.sizeKnown)
            t.cls = t.classVote.cls
            val at = maxOf(t.longAt, t.latAt)
            val gap = (at - t.lastRealAt).toFloat()
            if (gap > 0f) t.gapMs = t.gapMs?.let { it + (gap - it) * GAP_EMA } ?: gap
            t.lastRealAt = at
            t.samples++
            // a duplicated id says nothing about which object this is: the track keeps the one it had
            if (o.id == null || identity(o.id)) t.id = o.id ?: t.id
            if (!t.confirmed && t.samples >= CONFIRM_SAMPLES) {
                // shown from now on: in place at its latest sample, fading in
                t.confirmed = true
                t.long = t.sampleLong
                t.lat = t.lane.centre(laneW) ?: frame.toRoad(t.sampleLat, t.sampleLong)
                t.drawLat = frame.fromRoad(t.lat, t.long)
            }
        }
        for ((slot, t) in tracks) if (slot !in seen) t.present = false
        if (egoMps == null) for (t in tracks.values) t.still.reset()
        refreshHidden(nowMs)
    }

    /** Whether [o] is a live object in this scene: not held, and its latest real sample recent for its slot's reads. */
    private fun live(o: RoadObject, nowMs: Long): Boolean =
        !o.held && nowMs - maxOf(o.longAtMs, o.latAtMs) <= candidateAfterMs(o.posPeriodMs)

    /** Whether [id] identifies one object: known, and not seen on two slots at once lately. */
    private fun identity(id: Int?): Boolean = RoadDecode.knownId(id) && id !in nonUniqueAt

    /** Each track's [Track.hidden] as roadside clutter, and [onlyClutterSince]. */
    private fun refreshHidden(nowMs: Long) {
        var anyShown = false
        var anyHidden = false
        for (t in tracks.values) {
            t.hidden = RoadTrack.hideAsClutter(egoMps, RoadTrack.roadside(latRoad(t), road), t.still, nowMs - t.bornAt)
            if (!t.confirmed || !t.present) continue
            if (t.hidden) anyHidden = true else anyShown = true
        }
        onlyClutterSince = if (anyHidden && !anyShown) onlyClutterSince ?: nowMs else null
    }

    /** The track's filtered lateral in road coordinates (its latest sample before the filter has one). */
    private fun latRoad(t: Track): Float =
        if (t.kf.lat.ready) t.kf.lat.x - road.laneCentreM else road.toRoad(t.sampleLat, t.sampleLong)

    /**
     * Our offset in the lane changed from [old] to [new] (a new lane reading): the lateral filters don't see it (they run
     * in the straightened car frame), the eased drawn lateral is moved so nothing jumps on screen, and when the change is
     * about a whole lane width (we crossed a line: the reference lane is another one now) every track's lane moves with
     * it and its cutting-in state starts over (what was "the next lane" no longer is).
     */
    private fun reframe(old: RoadTrack.RoadFrame, new: RoadTrack.RoadFrame) {
        val delta = new.laneCentreM - old.laneCentreM
        if (delta == 0f || !delta.isFinite() || tracks.isEmpty()) return
        val w = new.laneWidthM
        val k = if (abs(delta) >= LANE_JUMP_FRACTION * w) kotlin.math.round(delta / w).toInt() else 0
        for (t in tracks.values) {
            t.lat -= delta
            if (k != 0) { t.lane.shift(k); t.cutIn.reset() }
        }
        if (k != 0) laneJumps++
    }

    /**
     * Identity: an object whose known id ([RoadDecode.knownId]) belongs to a track in another slot is that object,
     * moved: its track moves to the new slot (keeping its filter, lane and opacity; replacing a candidate there).
     *
     * Each slot's id is read only every few seconds and the poller re-sends the last one, so the old slot often still
     * reports the id after the car has moved. That occurrence is taken as stale when it says nothing new about the
     * track (held, no sample newer than the track's, or a sample the track can't have moved to) while the new slot's
     * does fit the track; otherwise it is ambiguous and nothing moves. Allocates only when something moves (rare).
     */
    private fun moveByIdentity(objects: List<RoadObject>) {
        var moves: ArrayList<Pair<Int, Int>>? = null
        for (o in objects) {
            val id = o.id
            if (!identity(id)) continue
            val here = tracks[o.slot]
            if (here != null && here.id == id && here.confirmed) continue
            var from = -1
            for ((slot, t) in tracks) if (slot != o.slot && t.id == id && t.confirmed) { from = slot; break }
            if (from < 0) continue
            val t = tracks.getValue(from)
            var old: RoadObject? = null
            for (x in objects) if (x.slot == from) { old = x; break }
            if (old != null && old.id == id && !(staleFor(t, old) && fits(t, o))) continue
            if (here != null && here.id == id && !fits(t, o)) continue
            if (moves?.any { it.first == from || it.second == o.slot } == true) continue
            (moves ?: ArrayList<Pair<Int, Int>>().also { moves = it }) += from to o.slot
        }
        val m = moves ?: return
        val moving = m.map { (from, to) -> to to tracks.remove(from)!! }
        for ((to, t) in moving) { tracks[to] = t; movedTracks++ }
    }

    /** [o] (in the track's own slot) says nothing new about [t]: held, nothing newer, or a jump from it. */
    private fun staleFor(t: Track, o: RoadObject): Boolean {
        if (o.held) return true
        val newLong = o.longAtMs > t.longAt
        val newLat = o.latAtMs > t.latAt
        if (!newLong && !newLat) return true
        return !RoadTrack.consistent(RoadTrack.Sample(t.sampleLong, t.longAt, t.sampleLat, t.latAt),
            RoadTrack.Sample(if (newLong) o.longM else null, o.longAtMs, if (newLat) o.latM else null, o.latAtMs))
    }

    /** [o] (in another slot) is a real sample [t] can have moved to. */
    private fun fits(t: Track, o: RoadObject): Boolean =
        !o.held && RoadTrack.consistent(RoadTrack.Sample(t.sampleLong, t.longAt, t.sampleLat, t.latAt),
            RoadTrack.Sample(o.longM, o.longAtMs, o.latM, o.latAtMs))

    /** Advances to [nowMs] and returns what to draw, far to near. */
    fun frame(nowMs: Long): List<Shown> {
        val dtMs = (lastFrame?.let { nowMs - it } ?: 0L).coerceIn(0L, MAX_FRAME_STEP_MS)
        lastFrame = nowMs
        val kLong = 1f - exp(-dtMs / TAU_LONG_MS)
        val kLat = 1f - exp(-dtMs / TAU_LAT_MS)
        val kSize = 1f - exp(-dtMs / TAU_SIZE_MS)
        val laneW = road.laneWidthM
        val out = ArrayList<Shown>()
        val gone = ArrayList<Int>()
        for ((slot, t) in tracks) {
            val sinceReal = nowMs - t.lastRealAt
            if (!t.confirmed) {
                // a candidate nobody confirmed: forgotten once it would have faded
                // (waiting as long as the slot's reads take: a far, rarely read object must get its second sample)
                if (!t.present || sinceReal > candidateAfterMs(t.posPeriod)) gone += slot
                continue
            }
            if (t.hidden) {
                // roadside clutter: not drawn (and faded in afresh should it turn out to be a road user after all);
                // forgotten as any other once nothing real comes
                t.alpha = 0f
                if (!t.present || sinceReal > staleAfter(t)) gone += slot
                continue
            }
            val frozen = frozen(t, nowMs)
            if (!frozen) {
                t.lane.tick(nowMs)
                val wantLong = t.kf.long.at(nowMs, EXTRAPOLATE_MS)
                t.long += (wantLong - t.long) * kLong
                val wantLat = t.lane.centre(laneW) ?: road.toRoad(t.sampleLat, t.sampleLong)
                val maxStep = MAX_V_LAT * dtMs / 1000f
                t.lat += ((wantLat - t.lat) * kLat).coerceIn(-maxStep, maxStep)
                t.drawLat = road.fromRoad(t.lat, t.long)
            }
            t.width += (t.targetWidth - t.width) * kSize
            t.length += (t.targetLength - t.length) * kSize
            t.height += (t.targetHeight - t.height) * kSize
            val stale = !t.present || sinceReal > staleAfter(t)
            t.alpha = if (stale) (t.alpha - dtMs / FADE_OUT_MS).coerceAtLeast(0f) else (t.alpha + dtMs / FADE_IN_MS).coerceAtMost(1f)
            val hold = t.brakeOnSince?.let { nowMs - it < BRAKE_HOLD_MS } ?: false
            val brakeTarget = if (t.brakeWanted || hold) 1f else 0f
            val step = dtMs / BRAKE_FADE_MS
            t.brake = if (brakeTarget >= t.brake) (t.brake + step).coerceAtMost(brakeTarget) else (t.brake - step).coerceAtLeast(brakeTarget)
            if (stale && t.alpha <= 0f) { gone += slot; continue }
            val lane = t.lane.lane
            t.cutIn.check(t.long)
            // speeds only while fresh: a frozen object says nothing about now
            val kl = t.kf.long
            val rel = if (frozen) null else RoadTrack.relSpeedKmh(kl.v, kl.vStd, kl.updates)
            t.speedSpread.note(kl.updates, kl.v)
            val speedOk = rel != null && RoadTrack.speedShown(kl.updates, kl.vStd, t.speedSpread.spreadMps(), nowMs - kl.atMs)
            val ttr = if (frozen) null else RoadTrack.timeToReach(kl.at(nowMs, EXTRAPOLATE_MS), kl.v, kl.vStd, kl.updates)
            val cls = RoadTrack.drawnClass(t.cls, t.classVote.codeSeen, egoMps != null && t.still.on,
                RoadTrack.roadside(latRoad(t), road))
            out += Shown(slot, t.id, t.long, t.drawLat, t.width, t.length, t.height, cls, t.heading, t.brake, t.alpha,
                lane, rel, ttr, t.cutIn.on && !frozen, frozen = frozen, speedConfident = speedOk)
        }
        gone.forEach { tracks.remove(it) }
        refreshHidden(nowMs)
        out.sortWith(FAR_TO_NEAR)
        val lead = leadHold.update(out, accTargetId, nowMs)
        leadSlot = lead?.let { out[it].slot }
        if (lead != null) out[lead] = out[lead].copy(lead = true)
        return out
    }

    /** Each track's filter state (debug panel; called about once a second). */
    fun debugTracks(): List<TrackDebug> = tracks.entries.sortedBy { it.key }.map { (slot, t) ->
        val kl = t.kf.long; val ka = t.kf.lat
        TrackDebug(slot, t.id, t.confirmed, kl.x, kl.v, kl.xStd, ka.x - road.laneCentreM, ka.v, ka.xStd, t.lane.lane, t.cls, t.cutIn.on,
            kl.updates, ka.updates, RoadTrack.groundSpeedMps(egoMps, kl.v), t.hidden)
    }

    /** Held by the poller, gone from the scene, or nothing new for longer than its reads usually take: stays still. */
    private fun frozen(t: Track, nowMs: Long): Boolean =
        t.held || !t.present || nowMs - t.lastRealAt > freezeAfter(t)

    private fun freezeAfter(t: Track): Long =
        ((t.gapMs ?: DEFAULT_GAP_MS) * FREEZE_GAPS).toLong().coerceIn(FREEZE_MIN_MS, FREEZE_MAX_MS)

    private fun staleAfter(t: Track): Long =
        ((t.gapMs ?: 0f) * STALE_GAPS).toLong().coerceIn(STALE_MS, STALE_MAX_MS)

    /**
     * How long a candidate (one real sample) waits for its second: [CANDIDATE_GAPS] of the slot's position read period
     * [posPeriodMs] (at least [STALE_MS], at most [CANDIDATE_MAX_MS]; unknown period: [STALE_MAX_MS]).
     */
    fun candidateAfterMs(posPeriodMs: Long?): Long =
        posPeriodMs?.let { (it * CANDIDATE_GAPS).toLong().coerceIn(STALE_MS, CANDIDATE_MAX_MS) } ?: STALE_MAX_MS

    /**
     * Whether anything is still moving or fading (the screen keeps drawing frames while it is). Hidden roadside clutter
     * alone isn't: nothing of it is drawn, and new data redraws anyway (spares the head unit's CPU).
     */
    fun busy(): Boolean = tracks.values.any { !(it.confirmed && it.hidden) }

    fun clear() {
        tracks.clear(); lastFrame = null; leadSlot = null; leadHold.clear(); nonUniqueAt.clear(); onlyClutterSince = null
    }

    companion object {
        const val TAU_LONG_MS = 200f
        /** Sideways is eased more slowly: the lateral readings scatter more and a lane change is slow anyway. */
        const val TAU_LAT_MS = 600f
        const val TAU_SIZE_MS = 500f
        const val EXTRAPOLATE_MS = 300L
        /** The drawn lateral position never moves faster than this (m/s). */
        const val MAX_V_LAT = 2f
        const val FADE_IN_MS = 300f
        const val FADE_OUT_MS = 500f
        /** Real samples that must agree before a new object is shown. */
        const val CONFIRM_SAMPLES = 2
        /** Jumped samples in a row (agreeing with each other) after which the slot is taken to hold a new object. */
        const val JUMP_ACCEPT_SAMPLES = 2
        /** No real sample for this long: the object fades out (longer only for objects read that rarely). */
        const val STALE_MS = 2_000L
        const val STALE_MAX_MS = 4_500L
        const val STALE_GAPS = 1.5f
        /** A candidate waits for its second sample this many of its slot's position read periods (bounded). */
        const val CANDIDATE_GAPS = 2.5f
        const val CANDIDATE_MAX_MS = 15_000L
        /** No real sample for this many usual gaps (within the bounds): the object stays still. */
        const val FREEZE_GAPS = 1.5f
        const val FREEZE_MIN_MS = 400L
        const val FREEZE_MAX_MS = 2_000L
        const val DEFAULT_GAP_MS = 1_000f
        const val GAP_EMA = 0.3f
        const val BRAKE_FADE_MS = 250f
        const val BRAKE_HOLD_MS = 600L
        const val MAX_FRAME_STEP_MS = 200L
        /** Our offset in the lane changing by at least this share of a lane width at once: we crossed a line. */
        const val LANE_JUMP_FRACTION = 0.75f

        private val FAR_TO_NEAR = Comparator<Shown> { a, b -> b.longM.compareTo(a.longM) }

        /** Pure: whether [a] and [b] are close enough to count as the same place (tests). */
        fun near(a: Float, b: Float, eps: Float = 0.01f) = abs(a - b) <= eps
    }
}
