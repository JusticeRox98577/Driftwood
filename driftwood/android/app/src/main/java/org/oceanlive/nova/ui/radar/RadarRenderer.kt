package org.oceanlive.nova.ui.radar

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import org.oceanlive.nova.road.Lanes
import org.oceanlive.nova.road.LineType
import org.oceanlive.nova.road.RoadSmoother
import org.oceanlive.nova.road.radar.Hull
import org.oceanlive.nova.road.radar.RadarCamera
import org.oceanlive.nova.road.radar.RadarColour
import org.oceanlive.nova.road.radar.RadarModels
import org.oceanlive.nova.road.radar.RadarShape
import org.oceanlive.nova.road.radar.RadarShapes
import org.oceanlive.nova.road.radar.RadarTint
import org.oceanlive.nova.road.radar.RadarTracks

/**
 * The Road view, drawn: a calm, Tesla-style driving visualisation in
 * Driftwood's own drawing. Display only: it draws the scene it is given (lanes, RoadSmoother.Shown), nothing else.
 *
 * One renderer for the full screen (ui/RadarScreen.kt, on Compose's hardware canvas) and the floating mini radar
 * (icc/MiniRadarOverlay.kt, a hardware-accelerated window). Built for a slow head unit: every Paint, Path, shader and
 * buffer is made once; a frame only rewinds paths, refills arrays and moves the canvas. Shader matrices are never set
 * per frame (on Android 8.x Shader.setLocalMatrix drops the native shader, and the next draw makes a new one): the
 * glows are one unit gradient drawn through a scaled canvas, the body shading a few fixed-height gradients made once
 * each (by height bucket), the road's fades made only when the road or the path ahead is rebuilt.
 */
class RadarRenderer {
    private var pal = RadarPalette.night(0xFF4FC3F7.toInt(), 0xFFF5A524.toInt(), 0xFFEF4444.toInt())
    private var cam: RadarCamera? = null
    private var camW = -1f; private var camH = -1f; private var camCompact = false

    // ---- buffers (world points, screen points, hull) ----
    private val wl = FloatArray(MAX_PTS); private val wg = FloatArray(MAX_PTS); private val wu = FloatArray(MAX_PTS)
    private val xy = FloatArray(2 * MAX_PTS)
    private val order = IntArray(MAX_PTS); private val hull = IntArray(MAX_PTS + 1)
    private val side = FloatArray(2 * RIBBON_MAX)
    private val p2 = FloatArray(2)
    private val size3 = FloatArray(3)
    private val bounds = RectF()
    /** Each object's box on screen this frame (index as in the list drawn; for placing the lead car's label). */
    private val boxL = FloatArray(BOX_MAX); private val boxT = FloatArray(BOX_MAX)
    private val boxR = FloatArray(BOX_MAX); private val boxB = FloatArray(BOX_MAX)
    private val boxOn = BooleanArray(BOX_MAX)
    /** The box of the vehicle being drawn (grown by every part drawn). */
    private var curL = 0f; private var curT = 0f; private var curR = 0f; private var curB = 0f
    private val labelBox = RectF()

    // ---- paths and paints ----
    private val path = Path()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val fade = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sky = Paint().apply { style = Paint.Style.FILL }
    private val fog = Paint().apply { style = Paint.Style.FILL }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    /**
     * Light-to-shadow gradients laid over body parts (soft, rounded shading), top to bottom over a fixed height each:
     * one per height bucket ([SHADE_STEP] apart), made the first time a part that tall is drawn and kept. A part is
     * drawn with the canvas moved to its top, so the shader itself never moves.
     */
    private val shadeShaders = arrayOfNulls<Shader>(SHADE_BUCKETS)
    /** Our lane's and the path ahead's fades into the distance: made when the road or the path is rebuilt. */
    private var laneShader: Shader? = null
    private var pathShader: Shader? = null
    /** Unit radial gradients (radius 1 around 0, 0), drawn through a canvas scaled over a footprint: shadows and glows. */
    private var shadowShader = unitGlow(pal.shadow)
    private var haloShader = unitGlow(pal.egoHalo)
    private var brakeShader = unitGlow(RadarColour.withAlpha(pal.red, 0x66))
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val unit = RectF(-1f, -1f, 1f, 1f)
    private var skyKey = 0L

    private fun unitGlow(c: Int) = RadialGradient(0f, 0f, 1f, intArrayOf(c, RadarColour.fade(c, .55f), RadarColour.withAlpha(c, 0)),
        floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP)

    private fun fadeShader(c: Int, yFar: Float, yNear: Float) =
        LinearGradient(0f, yFar, 0f, yNear, intArrayOf(RadarColour.withAlpha(c, 0), c), null, Shader.TileMode.CLAMP)

    /** The shading gradient for a part about [h] px tall (made for the nearest bucket's height: within 6 %). */
    private fun shadeFor(h: Float): Shader {
        val b = (Math.round(Math.log(h.coerceAtLeast(1f).toDouble()) / LN_SHADE_STEP).toInt()).coerceIn(0, SHADE_BUCKETS - 1)
        return shadeShaders[b] ?: LinearGradient(0f, 0f, 0f, Math.pow(SHADE_STEP, b.toDouble()).toFloat(),
            intArrayOf(0x38FFFFFF, 0x00FFFFFF, 0x00000000, 0x3A000000), floatArrayOf(0f, .35f, .55f, 1f), Shader.TileMode.CLAMP)
            .also { shadeShaders[b] = it }
    }

    /** The colours (Settings, Theme: dark at night, light by day; the look's accent). Cheap when unchanged. */
    fun setPalette(p: RadarPalette) {
        if (p == pal) return
        pal = p; skyKey = 0L
        shadowShader = unitGlow(p.shadow); haloShader = unitGlow(p.egoHalo); brakeShader = unitGlow(RadarColour.withAlpha(p.red, 0x66))
    }

    val palette: RadarPalette get() = pal

    /** The camera for the last frame drawn (tests, labels placed by the caller). */
    val camera: RadarCamera? get() = cam

    /** The sky and the road from [lanes] on [canvas] ([w] x [h] px): what stays while the others move, for a layer of its own. */
    fun drawGround(canvas: Canvas, w: Float, h: Float, lanes: Lanes, compact: Boolean) {
        if (w < 2f || h < 2f) return
        val cam = camera(w, h, compact)
        background(canvas, cam, w, h)
        road(canvas, cam, lanes)
    }

    /**
     * One frame on [canvas] ([w] x [h] px): the road from [lanes], the objects in [shown] (far to near, as RoadSmoother
     * gives them) with their tints and shapes from [tracks] (already updated for this frame), our car, and the lead
     * car's small [leadLabel] (null: none). [compact]: the mini radar / card (shorter range, smaller text).
     * [density]: px per dp, for line and text sizes.
     */
    fun draw(canvas: Canvas, w: Float, h: Float, lanes: Lanes, shown: List<RoadSmoother.Shown>, tracks: RadarTracks?,
             compact: Boolean, density: Float, leadLabel: String? = null) {
        drawGround(canvas, w, h, lanes, compact)
        drawOthers(canvas, w, h, lanes, shown, tracks, compact, density, leadLabel)
    }

    /** [draw] without the ground: the path ahead, the haze, the others, our car and the label. */
    fun drawOthers(canvas: Canvas, w: Float, h: Float, lanes: Lanes, shown: List<RoadSmoother.Shown>, tracks: RadarTracks?,
                   compact: Boolean, density: Float, leadLabel: String? = null) {
        if (w < 2f || h < 2f) return
        val cam = camera(w, h, compact)
        shades(cam, w, h)
        pathAhead(canvas, cam, lanes, shown)
        // the haze over the road's far end, which melts into the sky. Under the vehicles: they fade by themselves
        // (rangeFade), and over them it cut a lorry in two, its roof above the haze and its body in it
        val fogTop = (cam.y(0f, cam.maxLongM) - h * .03f).coerceAtLeast(0f)
        canvas.drawRect(0f, fogTop, w, cam.y(0f, cam.maxLongM * FOG_FROM).coerceAtLeast(fogTop + 1f), fog)
        // the other road users, far to near (RoadSmoother.frame sorts them so)
        val c = lanes.curvature1pm.takeIf { it.isFinite() } ?: 0f
        var egoDrawn = false
        for (i in shown.indices) {
            val o = shown[i]
            // our car in its place in the far-to-near order: a car beside and behind us is drawn over it
            if (!egoDrawn && o.longM < 0f) { ego(canvas, cam); egoDrawn = true }
            if (i < BOX_MAX) boxOn[i] = false
            val a = o.alpha.coerceIn(0f, 1f) * cam.rangeFade(o.longM)
            if (a <= 0.02f) continue
            val shape = tracks?.shapeOf(i) ?: RadarShapes.pick(o.cls, o.lengthM, o.widthM, o.heightM, null)
            val tint = tracks?.tintOf(i) ?: 0f
            RadarShapes.drawnSize(shape, o.lengthM, o.widthM, o.heightM, size3)
            val body = RadarTint.colour(tint, pal.body, pal.amber, pal.red)
            curL = Float.MAX_VALUE; curT = Float.MAX_VALUE; curR = -Float.MAX_VALUE; curB = -Float.MAX_VALUE
            vehicle(canvas, cam, RadarModels.of(shape), shape, size3[0], size3[1], size3[2], o.latM, o.longM,
                RadarCamera.roadYaw(c, o.longM), body, pal.glass, a, o.brake, ego = false)
            if (i < BOX_MAX && curR > curL) { boxOn[i] = true; boxL[i] = curL; boxT[i] = curT; boxR[i] = curR; boxB[i] = curB }
        }
        if (!egoDrawn) ego(canvas, cam)
        // the lead car's label over its roof
        if (leadLabel != null) {
            var li = -1
            for (i in shown.indices) if (shown[i].lead) { li = i; break }
            if (li >= 0) label(canvas, cam, shown, li, leadLabel, compact, density)
        }
    }

    /** Our car: a crossover like the Ocean, pearl by night, white by day, its full-width light bar at the back. */
    private fun ego(canvas: Canvas, cam: RadarCamera) =
        vehicle(canvas, cam, RadarModels.SUV, RadarShape.SUV, EGO_LENGTH_M, EGO_WIDTH_M, EGO_HEIGHT_M, 0f, 0f, 0f,
            pal.ego, pal.egoGlass, 1f, 0f, ego = true)

    private fun camera(w: Float, h: Float, compact: Boolean): RadarCamera {
        val c = cam
        if (c != null && w == camW && h == camH && compact == camCompact) return c
        camW = w; camH = h; camCompact = compact; skyKey = 0L
        return RadarCamera.forView(w, h, compact).also { cam = it }
    }

    // ---- the background and the road ----

    private fun background(canvas: Canvas, cam: RadarCamera, w: Float, h: Float) {
        shades(cam, w, h)
        canvas.drawRect(0f, 0f, w, h, sky)
    }

    /** The sky's and the haze's shades for this size and these colours. */
    private fun shades(cam: RadarCamera, w: Float, h: Float) {
        val key = (w.toLong() shl 40) xor (h.toLong() shl 20) xor pal.hashCode().toLong()
        if (key != skyKey) {
            skyKey = key
            // made only when the size or the colours change: a calm vertical wash, a touch lighter toward the horizon
            // the sky's lightest band where the road ends (the haze below matches it there)
            val farY = cam.y(0f, cam.maxLongM)
            sky.shader = LinearGradient(0f, 0f, 0f, h, intArrayOf(pal.bgTop, pal.bgHorizon, pal.bgBottom),
                floatArrayOf(0f, (farY / h).coerceIn(.01f, .98f), 1f), Shader.TileMode.CLAMP)
            val fogTop = (farY - h * .03f).coerceAtLeast(0f)
            val fogBottom = cam.y(0f, cam.maxLongM * FOG_FROM).coerceAtLeast(fogTop + 1f)
            fog.shader = LinearGradient(0f, fogTop, 0f, fogBottom,
                intArrayOf(RadarColour.withAlpha(pal.bgHorizon, 255), RadarColour.withAlpha(pal.bgHorizon, 0)), null, Shader.TileMode.CLAMP)
        }
    }

    // The road changes only when the lanes (about once a second), the size or the colours do: its paths are built then
    // and kept (the hardware renderer keeps their tessellation too); a frame only draws them. The path ahead is kept the
    // same way and rebuilt when the lead car's distance moves by [PATH_STEP_M].
    private val layerPath = Array(LAYER_MAX) { Path() }
    private val layerColour = IntArray(LAYER_MAX)
    private val layerFade = BooleanArray(LAYER_MAX)
    private var layers = 0
    private var roadLanes: Lanes? = null
    private var roadCam: RadarCamera? = null
    private var roadPal: RadarPalette? = null
    private val pathBand = Path()
    private var pathOk = false
    private var pathKey = Int.MIN_VALUE
    private var pathCam: RadarCamera? = null
    private var pathLanes: Lanes? = null
    private var pathPal: RadarPalette? = null

    private fun road(canvas: Canvas, cam: RadarCamera, lanes: Lanes) {
        if (lanes != roadLanes || cam !== roadCam || pal !== roadPal) {
            roadLanes = lanes; roadCam = cam; roadPal = pal
            buildRoad(cam, lanes)
        }
        for (i in 0 until layers) {
            if (layerFade[i]) fadeFill(canvas, layerPath[i], laneShader, 1f)
            else { fill.color = layerColour[i]; canvas.drawPath(layerPath[i], fill) }
        }
    }

    /** The path ahead: a soft band down the lane's middle up to the lead car (or a calm distance). */
    private fun pathAhead(canvas: Canvas, cam: RadarCamera, lanes: Lanes, shown: List<RoadSmoother.Shown>) {
        var lead: RoadSmoother.Shown? = null
        for (i in shown.indices) if (shown[i].lead && shown[i].longM > 6f) { lead = shown[i]; break }
        val end = (lead?.let { it.longM - it.lengthM / 2f - 1.5f } ?: PATH_M).coerceIn(6f, PATH_M)
        val key = Math.round(end / PATH_STEP_M)
        val g = geometry(lanes)
        if (key != pathKey || cam !== pathCam || lanes != pathLanes || pal !== pathPal) {
            pathPal = pal
            pathKey = key; pathCam = cam; pathLanes = lanes
            val centre = (g[1] - g[2]) / 2f
            pathOk = ribbon(pathBand, cam, centre + PATH_HALF_M, centre - PATH_HALF_M, g[3], PATH_FROM_M, key * PATH_STEP_M)
            pathShader = if (pathOk) fade(cam, pal.path, PATH_FROM_M, key * PATH_STEP_M) else null
        }
        if (pathOk) fadeFill(canvas, pathBand, pathShader, if (lanes.valid) 1f else .5f)
    }

    private val geo = FloatArray(4)

    /** Lane width, left and right line offsets, curvature (sane values when the camera reports none). */
    private fun geometry(lanes: Lanes): FloatArray {
        val laneW = lanes.laneWidthM.takeIf { it.isFinite() && it in 2.4f..5f } ?: 3.6f
        geo[0] = laneW
        geo[1] = if (lanes.valid) lanes.leftOffsetM else laneW / 2f
        geo[2] = if (lanes.valid) lanes.rightOffsetM else laneW / 2f
        geo[3] = lanes.curvature1pm.takeIf { it.isFinite() } ?: 0f
        return geo
    }

    private fun buildRoad(cam: RadarCamera, lanes: Lanes) {
        layers = 0
        val g = geometry(lanes)
        val laneW = g[0]; val left = g[1]; val right = g[2]; val c = g[3]
        val far = cam.maxLongM
        // the road surface: our lane and one either side, edges soft (a wider, fainter band under it)
        addFill(RadarColour.fade(pal.road, .55f)) { ribbon(it, cam, left + laneW + 1.2f, -(right + laneW + 1.2f), c, cam.minLongM, far) }
        addFill(pal.road) { ribbon(it, cam, left + laneW, -(right + laneW), c, cam.minLongM, far) }
        // our lane, faintly lit in the accent and fading ahead
        laneShader = null
        if (lanes.valid && layers < LAYER_MAX && ribbon(layerPath[layers], cam, left, -right, c, cam.minLongM, far * .8f)) {
            laneShader = fade(cam, pal.laneGlow, cam.minLongM, far * .8f)
            layerFade[layers] = true; layers++
        }
        if (!lanes.valid) return
        // lane lines: a soft glow, then the line; the next lanes' outer lines faint
        laneLine(cam, c, left, lanes.leftType, 1f)
        laneLine(cam, c, -right, lanes.rightType, 1f)
        laneLine(cam, c, left + laneW, LineType.DASHED, .35f)
        laneLine(cam, c, -(right + laneW), LineType.DASHED, .35f)
    }

    private inline fun addFill(colour: Int, build: (Path) -> Boolean) {
        if (layers >= LAYER_MAX) return
        if (build(layerPath[layers])) { layerFade[layers] = false; layerColour[layers] = colour; layers++ }
    }

    /** A fade of colour [c] from full at [nearLong] to clear at [farLong] on screen (null: not in view). Rebuilds only. */
    private fun fade(cam: RadarCamera, c: Int, nearLong: Float, farLong: Float): Shader? {
        val yNear = cam.y(0f, nearLong.coerceAtLeast(cam.minLongM + .5f))
        val yFar = cam.y(0f, farLong)
        if (!yNear.isFinite() || !yFar.isFinite() || yNear - yFar < 1f) return null
        return fadeShader(c, yFar, yNear)
    }

    /** Fills [p] with [shader] (a [fade]) at [strength] 0..1. */
    private fun fadeFill(canvas: Canvas, p: Path, shader: Shader?, strength: Float) {
        if (shader == null) return
        fade.shader = shader
        fade.alpha = Math.round(255 * strength.coerceIn(0f, 1f))
        canvas.drawPath(p, fade)
    }

    /**
     * [p] := the road band between [leftM] (to the left of our centre line) and [rightM] (signed: negative is right),
     * bending with [c], from [fromLong] to [toLong]. False when too little of it is in view.
     */
    private fun ribbon(p: Path, cam: RadarCamera, leftM: Float, rightM: Float, c: Float, fromLong: Float, toLong: Float): Boolean {
        p.rewind()
        var n = 0
        var l = fromLong
        var first = true
        while (l <= toLong + .01f && n < RIBBON_MAX) {
            val b = RadarCamera.bend(c, l)
            if (cam.project(leftM + b, l, 0f, p2) && cam.project(rightM + b, l, 0f, side, 2 * n)) {
                if (first) { p.moveTo(p2[0], p2[1]); first = false } else p.lineTo(p2[0], p2[1])
                n++
            }
            l += step(l)
        }
        if (n < 2) return false
        for (k in n - 1 downTo 0) p.lineTo(side[2 * k], side[2 * k + 1])
        p.close()
        return true
    }

    private fun step(l: Float): Float = when {
        l < 20f -> 2f
        l < 50f -> 4f
        else -> 8f
    }

    /** One lane line [offsetM] to the left: a glow and the line, both as road-level ribbons (they narrow with distance). */
    private fun laneLine(cam: RadarCamera, c: Float, offsetM: Float, type: LineType, strength: Float) {
        if (type == LineType.NONE) return
        val s = if (type == LineType.UNKNOWN) strength * .45f else strength
        val dashed = type == LineType.DASHED || type == LineType.UNKNOWN
        val offsets = if (type == LineType.DOUBLE) DOUBLE_OFFSETS else SINGLE_OFFSET
        for (d in offsets) {
            val off = offsetM + d
            // the glow (solid lines and dashes alike: a soft continuous sheen under the dashes)
            addFill(RadarColour.fade(pal.lineGlow, s)) { ribbon(it, cam, off + GLOW_HALF_M, off - GLOW_HALF_M, c, cam.minLongM, cam.maxLongM) }
            if (!dashed) addFill(RadarColour.fade(pal.line, s)) { ribbon(it, cam, off + LINE_HALF_M, off - LINE_HALF_M, c, cam.minLongM, cam.maxLongM) }
            else addFill(RadarColour.fade(pal.line, s)) { p ->
                // dashes fixed to the road (3 m on, 9 m off), each a little quad: they shrink with distance as paint does
                p.rewind()
                var l = Math.floor((cam.minLongM / DASH_PERIOD_M).toDouble()).toFloat() * DASH_PERIOD_M
                while (l < cam.maxLongM) {
                    val a = l.coerceAtLeast(cam.minLongM); val b = (l + DASH_ON_M).coerceAtMost(cam.maxLongM)
                    if (b > a) dashQuad(p, cam, c, off, a, b)
                    l += DASH_PERIOD_M
                }
                true
            }
        }
    }

    private fun dashQuad(p: Path, cam: RadarCamera, c: Float, off: Float, a: Float, b: Float) {
        val ba = RadarCamera.bend(c, a); val bb = RadarCamera.bend(c, b)
        if (!cam.project(off + LINE_HALF_M + ba, a, 0f, xy, 0)) return
        if (!cam.project(off - LINE_HALF_M + ba, a, 0f, xy, 2)) return
        if (!cam.project(off - LINE_HALF_M + bb, b, 0f, xy, 4)) return
        if (!cam.project(off + LINE_HALF_M + bb, b, 0f, xy, 6)) return
        p.moveTo(xy[0], xy[1]); p.lineTo(xy[2], xy[3]); p.lineTo(xy[4], xy[5]); p.lineTo(xy[6], xy[7]); p.close()
    }

    // ---- vehicles ----

    /**
     * One road user (or our car, [ego]): a soft contact shadow, the wheels peeking out, then the body lofted through
     * its rings bottom to top, each part shaded softly, and its rear lights ([brake] 0..1 lights them up).
     */
    private fun vehicle(canvas: Canvas, cam: RadarCamera, m: RadarModels.Model, shape: RadarShape, len: Float, wid: Float,
                        hgt: Float, lat: Float, long: Float, yaw: Float, body: Int, glass: Int, alpha: Float, brake: Float,
                        ego: Boolean) {
        // contact shadow: two soft layers, wider and fainter, then tighter and darker
        val small = shape == RadarShape.PED || shape == RadarShape.BIKE || shape == RadarShape.MOTO
        val sw = if (small) maxOf(wid, .7f) else wid
        if (ego) softGlow(canvas, cam, haloShader, SHADOW_HALO, len, sw, hgt, lat, long, yaw, alpha)
        softGlow(canvas, cam, shadowShader, SHADOW_WIDE, len, sw, hgt, lat, long, yaw, alpha)
        softGlow(canvas, cam, shadowShader, SHADOW_TIGHT, len, sw, hgt, lat, long, yaw, alpha * .7f)
        // wheels
        if (m.wheelRadiusM > 0f) {
            fill.color = RadarColour.fade(pal.wheel, alpha)
            val r = m.wheelRadiusM.coerceAtMost(hgt * .3f)
            for (at in m.wheelAt) {
                val along = at * len / 2f
                if (m.inlineWheels) wheel(canvas, cam, r, along, 0f, m.tyreM, lat, long, yaw)
                else {
                    // flush with the body's side: they peek out under the sills
                    wheel(canvas, cam, r, along, wid / 2f - .14f, .28f, lat, long, yaw)
                    wheel(canvas, cam, r, along, -(wid / 2f - .14f), .28f, lat, long, yaw)
                }
            }
        }
        // the body, bottom to top
        for (p in m.parts) {
            val col = when (p.role) {
                RadarModels.Role.BODY_LOW -> RadarColour.shade(body, -.22f)
                RadarModels.Role.BODY_UP -> body
                RadarModels.Role.DECK -> RadarColour.shade(body, .10f)
                RadarModels.Role.GLASS -> glass
                RadarModels.Role.ROOF -> if (ego) RadarColour.shade(body, -.04f) else RadarColour.shade(body, .14f)
                RadarModels.Role.BOX_TOP -> RadarColour.shade(body, -.06f)
                RadarModels.Role.TRIM -> RadarColour.shade(body, -.55f)
                RadarModels.Role.SHINE -> RadarColour.withAlpha(0xFFFFFF, if (ego) 0x40 else 0x24)
                RadarModels.Role.RIDER -> RadarColour.shade(body, -.38f)
                RadarModels.Role.BOX -> RadarColour.shade(body, -.04f)
            }
            fill.color = RadarColour.fade(col, alpha)
            val drawn = if (p.b < 0) cap(canvas, cam, m.rings[p.a], len, wid, hgt, lat, long, yaw)
                else section(canvas, cam, m.rings[p.a], m.rings[p.b], len, wid, hgt, lat, long, yaw)
            // soft shading on the sides and glass: light from above, shadow low
            if (drawn && (p.role == RadarModels.Role.BODY_UP || p.role == RadarModels.Role.BODY_LOW || p.role == RadarModels.Role.GLASS ||
                    p.role == RadarModels.Role.BOX || p.role == RadarModels.Role.RIDER || p.role == RadarModels.Role.TRIM ||
                    (ego && p.role == RadarModels.Role.ROOF))) {
                path.computeBounds(bounds, false)
                if (bounds.height() > 1f) {
                    // the canvas moves to the part's top (the shader stays put: no new native shader per frame)
                    shade.shader = shadeFor(bounds.height())
                    shade.alpha = Math.round(255 * alpha * (if (p.role == RadarModels.Role.ROOF) .7f else 1f))
                    val top = bounds.top
                    path.offset(0f, -top)
                    canvas.save()
                    canvas.translate(0f, top)
                    canvas.drawPath(path, shade)
                    canvas.restore()
                }
            }
        }
        // a head (helmet) for riders and walkers
        if (m.headRadiusM > 0f) {
            val hx = m.headAt * len / 2f
            val cx = lat + hx * kotlin.math.sin(yaw)
            val cy = long + hx * kotlin.math.cos(yaw)
            if (cam.project(cx, cy, m.headUp * hgt, p2)) {
                val r = (m.headRadiusM * cam.scaleAt(cy, m.headUp * hgt)).coerceAtLeast(1.2f)
                fill.color = RadarColour.fade(RadarColour.shade(body, -.30f), alpha)
                canvas.drawCircle(p2[0], p2[1], r, fill)
                fill.color = RadarColour.fade(0x55FFFFFF, alpha)
                canvas.drawCircle(p2[0] - r * .3f, p2[1] - r * .35f, r * .4f, fill)
            }
        }
        // rear lights: our car's full-width bar; others' two lamps, bright with the brakes on
        if (shape == RadarShape.PED || shape == RadarShape.BIKE) return
        val rearRing = m.rings[m.rearRing]
        val rear = rearRing[2] * len / 2f + .02f
        val lampUp = hgt * if (m.lampUp >= 0f) m.lampUp else m.rings[minOf(2, m.rings.size - 1)][0] * .92f
        if (ego) {
            lamp(canvas, cam, lat, long, yaw, wid / 2f - .12f, -(wid / 2f - .12f), rear, lampUp, .05f, RadarColour.fade(pal.egoBar, alpha))
        } else if (shape == RadarShape.MOTO) {
            lamp(canvas, cam, lat, long, yaw, .06f, -.06f, rear, lampUp, .06f, lampColour(brake, alpha))
        } else {
            val half = wid / 2f
            lamp(canvas, cam, lat, long, yaw, half - .08f, half - .42f, rear, lampUp, .06f, lampColour(brake, alpha))
            lamp(canvas, cam, lat, long, yaw, -(half - .42f), -(half - .08f), rear, lampUp, .06f, lampColour(brake, alpha))
            if (brake > .05f) {
                // a soft, steady glow on the road behind the car when it brakes (never flashing: RoadSmoother eases [brake])
                softGlow(canvas, cam, brakeShader, BRAKE_GLOW, len, wid, hgt, lat, long, yaw, brake * alpha)
            }
        }
    }

    private fun lampColour(brake: Float, alpha: Float): Int =
        RadarColour.fade(RadarColour.lerp(pal.tailDim, pal.red, brake.coerceIn(0f, 1f)), alpha)

    /** A thin lamp across the rear from [fromLat] to [toLat] (relative), [thickM] tall, at [upM]. */
    private fun lamp(canvas: Canvas, cam: RadarCamera, lat: Float, long: Float, yaw: Float, fromLat: Float, toLat: Float,
                     rearM: Float, upM: Float, thickM: Float, colour: Int) {
        val c = kotlin.math.cos(yaw); val s = kotlin.math.sin(yaw)
        fun put(px: Float, z: Float, at: Int): Boolean = cam.project(lat + px * c + rearM * s, long - px * s + rearM * c, z, xy, at)
        if (!put(fromLat, upM + thickM, 0) || !put(toLat, upM + thickM, 2) || !put(toLat, upM - thickM, 4) || !put(fromLat, upM - thickM, 6)) return
        path.rewind()
        path.moveTo(xy[0], xy[1]); path.lineTo(xy[2], xy[3]); path.lineTo(xy[4], xy[5]); path.lineTo(xy[6], xy[7]); path.close()
        fill.color = colour
        canvas.drawPath(path, fill)
    }

    /** A soft glow (shadow, halo) over [ring]'s footprint: the unit radial [shader] stretched over its bounds. */
    private fun softGlow(canvas: Canvas, cam: RadarCamera, shader: Shader, ring: FloatArray, len: Float, wid: Float, hgt: Float,
                         lat: Float, long: Float, yaw: Float, alpha: Float) {
        if (alpha <= .01f || !cap(canvas, cam, ring, len, wid, hgt, lat, long, yaw, draw = false)) return
        path.computeBounds(bounds, false)
        if (bounds.width() < 1f || bounds.height() < 1f) return
        glow.shader = shader
        glow.alpha = Math.round(255 * alpha.coerceIn(0f, 1f))
        // the unit glow through a canvas moved and scaled over the footprint (the shader itself never moves)
        canvas.save()
        canvas.translate(bounds.centerX(), bounds.centerY())
        canvas.scale(bounds.width() / 2f, bounds.height() / 2f)
        canvas.drawOval(unit, glow)
        canvas.restore()
    }

    /** A ring's own surface (a roof, a deck), projected; false when part of it is behind the camera. */
    private fun cap(canvas: Canvas, cam: RadarCamera, ring: FloatArray, len: Float, wid: Float, hgt: Float, lat: Float,
                    long: Float, yaw: Float, draw: Boolean = true): Boolean {
        val n = RadarModels.ring(ring, len, wid, hgt, lat, long, yaw, wl, wg, wu)
        path.rewind()
        for (i in 0 until n) {
            if (!cam.project(wl[i], wg[i], wu[i], p2)) return false
            if (i == 0) path.moveTo(p2[0], p2[1]) else path.lineTo(p2[0], p2[1])
            if (draw) grow(p2[0], p2[1])
        }
        path.close()
        if (draw) canvas.drawPath(path, fill)
        return true
    }

    /** The section between two rings: the convex hull of both, projected. */
    private fun section(canvas: Canvas, cam: RadarCamera, a: FloatArray, b: FloatArray, len: Float, wid: Float, hgt: Float,
                        lat: Float, long: Float, yaw: Float): Boolean {
        var n = RadarModels.ring(a, len, wid, hgt, lat, long, yaw, wl, wg, wu)
        n += RadarModels.ring(b, len, wid, hgt, lat, long, yaw, wl, wg, wu, n)
        return hullFill(canvas, cam, n)
    }

    private fun wheel(canvas: Canvas, cam: RadarCamera, r: Float, along: Float, sideLat: Float, tyre: Float, lat: Float,
                      long: Float, yaw: Float) {
        val n = RadarModels.wheel(r, along, sideLat, tyre, lat, long, yaw, wl, wg, wu)
        hullFill(canvas, cam, n)
    }

    private fun hullFill(canvas: Canvas, cam: RadarCamera, n: Int): Boolean {
        for (i in 0 until n) if (!cam.project(wl[i], wg[i], wu[i], xy, 2 * i)) return false
        val k = Hull.compute(xy, n, order, hull)
        if (k < 3) return false
        path.rewind()
        path.moveTo(xy[2 * hull[0]], xy[2 * hull[0] + 1])
        for (i in 1 until k) path.lineTo(xy[2 * hull[i]], xy[2 * hull[i] + 1])
        path.close()
        for (i in 0 until k) grow(xy[2 * hull[i]], xy[2 * hull[i] + 1])
        canvas.drawPath(path, fill)
        return true
    }

    private fun grow(x: Float, y: Float) {
        if (x < curL) curL = x
        if (x > curR) curR = x
        if (y < curT) curT = y
        if (y > curB) curB = y
    }

    // ---- the lead car's label ----

    /**
     * The lead car's label: over its roof, or beside it (the side with more room) when that would cover a vehicle
     * farther away (a lorry or van in the next lane); kept on screen.
     */
    private fun label(canvas: Canvas, cam: RadarCamera, shown: List<RoadSmoother.Shown>, li: Int, s: String, compact: Boolean,
                      density: Float) {
        val o = shown[li]
        val a = o.alpha.coerceIn(0f, 1f) * cam.rangeFade(o.longM)
        if (a <= .05f) return
        if (!cam.project(o.latM, o.longM - o.lengthM / 2f, o.heightM + .7f, p2)) return
        text.textSize = (if (compact) 11f else 15f) * density
        val tw = text.measureText(s)
        val padX = 9f * density; val ph = text.textSize * 1.55f
        val lw = tw + 2 * padX
        val maxLeft = (camW - lw).coerceAtLeast(0f)
        placeLabel((p2[0] - lw / 2f).coerceIn(0f, maxLeft), (p2[1] - ph).coerceAtLeast(0f), lw, ph)
        if (li < BOX_MAX && boxOn[li] && coversFarther(shown, li)) {
            // beside the lead car, level with its middle: first the side with more room, then the other
            val gap = 8f * density
            val midY = ((boxT[li] + boxB[li]) / 2f - ph / 2f).coerceAtLeast(0f)
            val rightRoom = camW - boxR[li]; val leftRoom = boxL[li]
            val firstRight = rightRoom >= leftRoom
            for (k in 0..1) {
                val right = if (k == 0) firstRight else !firstRight
                val x = if (right) boxR[li] + gap else boxL[li] - gap - lw
                placeLabel(x.coerceIn(0f, maxLeft), midY, lw, ph)
                if (!coversFarther(shown, li)) break
            }
            if (coversFarther(shown, li)) placeLabel((p2[0] - lw / 2f).coerceIn(0f, maxLeft), (p2[1] - ph).coerceAtLeast(0f), lw, ph)
        }
        bounds.set(labelBox)
        fill.color = RadarColour.fade(pal.pill, a)
        canvas.drawRoundRect(bounds, ph / 2f, ph / 2f, fill)
        text.color = RadarColour.fade(pal.text, a)
        canvas.drawText(s, bounds.centerX(), bounds.centerY() - (text.ascent() + text.descent()) / 2f, text)
    }

    private fun placeLabel(left: Float, top: Float, w: Float, h: Float) = labelBox.set(left, top, left + w, top + h)

    /** Whether [labelBox] covers any vehicle drawn farther away than the lead car [li]. */
    private fun coversFarther(shown: List<RoadSmoother.Shown>, li: Int): Boolean {
        val lead = shown[li].longM
        for (i in 0 until minOf(shown.size, BOX_MAX)) {
            if (i == li || !boxOn[i] || shown[i].longM <= lead) continue
            if (labelBox.left < boxR[i] && boxL[i] < labelBox.right && labelBox.top < boxB[i] && boxT[i] < labelBox.bottom) return true
        }
        return false
    }

    companion object {
        const val EGO_LENGTH_M = 4.77f
        const val EGO_WIDTH_M = 1.98f
        const val EGO_HEIGHT_M = 1.63f
        const val PATH_M = 45f
        const val PATH_FROM_M = 2.6f
        /** The path ahead is rebuilt when its end moves by this much (m). */
        const val PATH_STEP_M = 0.5f
        private const val LAYER_MAX = 24
        /** Objects whose boxes are kept for the label (RoadSmoother shows fewer). */
        private const val BOX_MAX = 32
        const val PATH_HALF_M = .8f
        const val LINE_HALF_M = .075f
        const val GLOW_HALF_M = .32f
        const val DASH_ON_M = 3f
        const val DASH_PERIOD_M = 12f
        /** The haze reaches down to this share of the range ahead. */
        const val FOG_FROM = .5f
        private const val RIBBON_MAX = 96
        private const val MAX_PTS = RadarModels.MAX_POINTS
        private val SINGLE_OFFSET = floatArrayOf(0f)
        private val DOUBLE_OFFSETS = floatArrayOf(-.12f, .12f)
        private val SHADOW_HALO = floatArrayOf(0f, 1.55f, -1.22f, 1.22f, 1f)
        private val SHADOW_WIDE = floatArrayOf(0f, 1.45f, -1.25f, 1.25f, 1f)
        private val SHADOW_TIGHT = floatArrayOf(0f, 1.1f, -1.06f, 1.06f, 1f)
        private val BRAKE_GLOW = floatArrayOf(0f, 1.5f, -1.9f, -0.95f, 1f)
        /** Body shading gradients: heights [SHADE_STEP] apart, 1 px up to ~2900 px. */
        private const val SHADE_STEP = 1.12
        private val LN_SHADE_STEP = Math.log(SHADE_STEP)
        private const val SHADE_BUCKETS = 71
    }
}

/**
 * The owner's Road view's colours (ARGB): a calm dark scene at night and a light one by day, the look's accent for our
 * lane and the path ahead, amber and red for closing fast ([RadarTint]).
 */
data class RadarPalette(
    val light: Boolean,
    val bgTop: Int, val bgHorizon: Int, val bgBottom: Int,
    val road: Int, val line: Int, val lineGlow: Int, val laneGlow: Int, val path: Int,
    val body: Int, val glass: Int, val wheel: Int, val shadow: Int,
    val ego: Int, val egoGlass: Int, val egoHalo: Int, val egoBar: Int, val tailDim: Int,
    val amber: Int, val red: Int, val pill: Int, val text: Int,
) {
    companion object {
        fun night(accent: Int, amber: Int, red: Int) = RadarPalette(
            light = false,
            bgTop = 0xFF0B0D10.toInt(), bgHorizon = 0xFF171A1F.toInt(), bgBottom = 0xFF0E1013.toInt(),
            road = 0xFF1D2026.toInt(), line = 0xE6D5DAE1.toInt(), lineGlow = 0x1FCFE3FF, laneGlow = RadarColour.withAlpha(accent, 0x2A),
            path = RadarColour.withAlpha(accent, 0x55),
            body = 0xFF8D949E.toInt(), glass = 0xFF22272E.toInt(), wheel = 0xFF0A0B0D.toInt(), shadow = 0x99000000.toInt(),
            ego = 0xFFE4E8EC.toInt(), egoGlass = 0xFF2A323B.toInt(), egoHalo = RadarColour.withAlpha(accent, 0x1A),
            egoBar = 0xFFE5484D.toInt(), tailDim = 0xFF6B1F24.toInt(),
            amber = amber, red = red, pill = 0xF0343C47.toInt(), text = 0xFFF2F5F8.toInt(),
        )

        fun day(accent: Int, amber: Int, red: Int) = RadarPalette(
            light = true,
            bgTop = 0xFFE9ECEF.toInt(), bgHorizon = 0xFFF3F5F7.toInt(), bgBottom = 0xFFDDE1E5.toInt(),
            road = 0xFFCDD2D8.toInt(), line = 0xFFFFFFFF.toInt(), lineGlow = 0x1CFFFFFF, laneGlow = RadarColour.withAlpha(accent, 0x30),
            path = RadarColour.withAlpha(accent, 0x60),
            body = 0xFF8A919B.toInt(), glass = 0xFF2C333B.toInt(), wheel = 0xFF16181B.toInt(), shadow = 0x5C000000,
            ego = 0xFFFBFCFD.toInt(), egoGlass = 0xFF35404B.toInt(), egoHalo = RadarColour.withAlpha(accent, 0x24),
            egoBar = 0xFFD8343A.toInt(), tailDim = 0xFF8E2A30.toInt(),
            amber = amber, red = red, pill = 0xE6FFFFFF.toInt(), text = 0xFF1C2228.toInt(),
        )

        fun of(light: Boolean, accent: Int, amber: Int, red: Int) = if (light) day(accent, amber, red) else night(accent, amber, red)
    }
}
