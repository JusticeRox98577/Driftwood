package org.oceanlive.nova.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameMillis
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.oceanlive.nova.road.RoadData
import org.oceanlive.nova.road.RoadObject
import org.oceanlive.nova.road.RoadScene
import org.oceanlive.nova.road.RoadSmoother
import org.oceanlive.nova.road.RoadTrack
import org.oceanlive.nova.road.radar.RadarShape
import org.oceanlive.nova.road.radar.RadarTracks
import kotlin.math.abs

/**
 * What the Road view shows, and whether it is worth drawing again (pure, unit-tested: RoadFramesTest), for the page, the
 * card on Home and the floating mini radar. [step] moves everything on in time, as often as the screen likes; it says
 * yes only when something would look different from what was drawn last: moved by half a pixel, another shade, other
 * words. In a queue at the lights, or behind a car at its own speed, nothing does, and the head unit rests; before, the
 * whole road was drawn 30 times a second as long as there was a car on it.
 *
 * [tracks]: the drawing's shapes and tints, which take part in it.
 */
internal class RoadFrames(val smoother: RoadSmoother, private val tracks: RadarTracks? = null) {
    /** The road users as last drawn, far to near, and the lead car's words (null: none). */
    var shown: List<RoadSmoother.Shown> = emptyList(); private set
    var label: String? = null; private set
    /** The drawing's focal length in pixels (a metre one metre away): how much a small move shows. */
    var focalPx = FOCAL_PX

    private val leadSpeed = RoadText.LeadSpeed()
    private val words = LeadLabelCache()
    private val tints = FloatArray(RadarTracks.CAPACITY)
    private val shapes = arrayOfNulls<RadarShape>(RadarTracks.CAPACITY)
    private var fed: List<RoadObject>? = null
    private var egoMps: Float? = null

    /** The latest [scene]; false when it has nothing new about the others. */
    fun feed(scene: RoadScene, nowMs: Long): Boolean {
        egoMps = scene.egoSpeedMps
        if (scene.objects == fed) return false
        fed = scene.objects
        smoother.update(scene.objects, nowMs, RoadTrack.roadFrame(scene.lanes), scene.accPrimaryId, scene.egoSpeedMps)
        return true
    }

    /** Whether anything can still move or fade without new samples. */
    val busy: Boolean get() = smoother.busy() || shown.isNotEmpty()

    private var alike = 0

    /**
     * How long until the next [step], the last one having [moved] something or not: the next picture while things move,
     * also between two moves too small to see (a car far off comes on in steps nobody notices); a look now and then once
     * all has stood still for a while; null with nothing on the road, until a new sample.
     */
    fun nextLookMs(moved: Boolean): Long? {
        alike = if (moved) 0 else (alike + 1).coerceAtMost(CALM_AFTER)
        return if (!busy) null else if (alike < CALM_AFTER) NEXT_MS else STILL_MS
    }

    /** Everything as it is at [nowMs]. True: it looks different now ([shown], [label] and the tracks are the new ones). */
    fun step(nowMs: Long): Boolean {
        val next = smoother.frame(nowMs)
        val text = look(next, nowMs)
        if (text == label && !differs(next)) return false
        take(next, text)
        return true
    }

    /** A fixed picture (previews, screenshots). */
    fun hold(fixed: List<RoadSmoother.Shown>, egoSpeedMps: Float?) {
        egoMps = egoSpeedMps
        take(fixed, look(fixed, 0L))
    }

    /** The tracks brought to [next], and the lead car's words there. */
    private fun look(next: List<RoadSmoother.Shown>, nowMs: Long): String? {
        tracks?.update(next, egoMps, nowMs)
        var lead: RoadSmoother.Shown? = null
        for (i in next.indices) if (next[i].lead) { lead = next[i]; break }
        // the speed part steadied (hysteresis, steps, at most one change a second), and only while the estimate is
        // confident (RoadTrack.speedShown): stale or unsteady, it goes at once
        val held = leadSpeed.update(lead?.slot, lead?.relSpeedKmh, nowMs, confident = lead?.speedConfident == true)
        return lead?.let { words.text(it.longM, held) }
    }

    private fun take(next: List<RoadSmoother.Shown>, text: String?) {
        shown = next; label = text
        if (tracks != null) for (i in 0 until minOf(next.size, tints.size)) { tints[i] = tracks.tintOf(i); shapes[i] = tracks.shapeOf(i) }
    }

    private fun differs(next: List<RoadSmoother.Shown>): Boolean {
        if (next.size != shown.size) return true
        for (i in next.indices) {
            if (differs(shown[i], next[i], focalPx)) return true
            if (tracks != null && i < tints.size && (tracks.shapeOf(i) != shapes[i] || abs(tracks.tintOf(i) - tints[i]) > TINT_STEP)) return true
        }
        return false
    }

    fun clear() { smoother.clear(); tracks?.clear(); shown = emptyList(); label = null; fed = null }

    companion object {
        const val FOCAL_PX = 1_200f
        /** Less than this many pixels isn't seen. */
        const val SEEN_PX = 0.5f
        const val SHADE_STEP = 1f / 48f
        /** Until the next picture while things move: with the wait for the screen's own beat after it, about 33 ms. */
        const val NEXT_MS = 17L
        /** While nothing moves; a new sample ends the wait. */
        const val STILL_MS = 120L
        /** So many looks in a row without another picture: nothing moves. */
        const val CALM_AFTER = 8
        const val TINT_STEP = 1f / 48f
        /** The camera stands about this far behind us and this high (m), a little closer and higher than either view's. */
        private const val CAM_BACK_M = 10f
        private const val CAM_HEIGHT_M = 9f

        /** Pure: whether one road user drawn as [a] would look different drawn as [b]. */
        fun differs(a: RoadSmoother.Shown, b: RoadSmoother.Shown, focalPx: Float = FOCAL_PX): Boolean {
            if (a.slot != b.slot || a.cls != b.cls || a.lead != b.lead || a.cutIn != b.cutIn || a.lane != b.lane) return true
            if (shade(a.alpha, b.alpha) || shade(a.brake, b.brake)) return true
            val z = (minOf(a.longM, b.longM) + CAM_BACK_M).coerceAtLeast(2f)
            val perM = focalPx / z
            if (abs(a.latM - b.latM) * perM > SEEN_PX) return true
            if (abs(a.longM - b.longM) * perM * CAM_HEIGHT_M / z > SEEN_PX) return true
            return (abs(a.widthM - b.widthM) + abs(a.heightM - b.heightM)) * perM > SEEN_PX ||
                abs(a.lengthM - b.lengthM) * perM * CAM_HEIGHT_M / z > SEEN_PX
        }

        /** A fade goes in steps nobody sees, and always to its very end. */
        private fun shade(a: Float, b: Float): Boolean = a != b && (abs(a - b) > SHADE_STEP || b == 0f || b == 1f)
    }
}

/**
 * Keeps [frames] going while the page is in front, and turns [picture] on by one whenever there is another picture to
 * draw (read it where it is drawn, so nothing is composed again for it). At most ~30 a second while something moves; a
 * look now and then while all stands still; asleep with nothing on the road, until a sample comes.
 */
@Composable
internal fun RoadMotion(frames: RoadFrames, picture: MutableIntState) {
    val wake = remember(frames) { Channel<Unit>(Channel.CONFLATED) }
    WhileShown(frames) {
        launch { RoadData.scene.collect { if (frames.feed(it, RoadData.now())) wake.trySend(Unit) } }
        while (true) {
            withFrameMillis { }                                 // none come while the window isn't drawn
            val moved = frames.step(RoadData.now())
            if (moved) picture.intValue++
            when (val wait = frames.nextLookMs(moved)) {
                null -> wake.receive()
                RoadFrames.NEXT_MS -> delay(wait)
                else -> withTimeoutOrNull(wait) { wake.receive() }
            }
        }
    }
}
