package org.oceanlive.nova.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import app.cash.paparazzi.Paparazzi
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.road.radar.RadarTracks
import org.oceanlive.nova.ui.radar.RadarPalette
import org.oceanlive.nova.ui.radar.RadarRenderer

/** What one picture of the Road view costs: the road isn't drawn anew for every move of a car, and nearly nothing is made for it. */
class RoadDrawCostTest {
    @get:Rule val paparazzi = Paparazzi()

    /** Counts what is drawn and draws nothing. */
    private class Counter : Canvas() {
        var all = 0
        override fun drawLine(x: Float, y: Float, x2: Float, y2: Float, p: Paint) { all++ }
        override fun drawPath(path: Path, p: Paint) { all++ }
        override fun drawRect(l: Float, t: Float, r: Float, b: Float, p: Paint) { all++ }
        override fun drawOval(r: RectF, p: Paint) { all++ }
        override fun drawOval(l: Float, t: Float, r: Float, b: Float, p: Paint) { all++ }
        override fun drawCircle(x: Float, y: Float, r: Float, p: Paint) { all++ }
        override fun drawRoundRect(l: Float, t: Float, r: Float, b: Float, x: Float, y: Float, p: Paint) { all++ }
        override fun drawRoundRect(r: RectF, x: Float, y: Float, p: Paint) { all++ }
        override fun drawText(s: String, x: Float, y: Float, p: Paint) { all++ }
    }

    private val bean: Any = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)!!
    private val allocated = Class.forName("com.sun.management.ThreadMXBean").getMethod("getThreadAllocatedBytes", Long::class.javaPrimitiveType)
    private fun bytes(): Long = allocated.invoke(bean, Thread.currentThread().id) as Long

    /** Bytes made per picture once everything that is kept has been made. */
    private fun made(f: (Int) -> Unit): Long {
        repeat(300) { f(it) }
        val before = bytes()
        repeat(300) { f(it) }
        return (bytes() - before) / 300
    }

    @Test fun theRoadStaysWhileTheOthersMove() {
        val scene = RoadPreview.demo()
        val shown = List(32) { k -> roadStaticShown(scene).map { it.copy(longM = it.longM + k * .05f) } }
        val palette = RadarPalette.night(0xFF00AACC.toInt(), 0xFFFFAA00.toInt(), 0xFFFF2222.toInt())
        val c = Counter()
        // one for each layer, as RadarCanvas has them
        RadarRenderer().apply { setPalette(palette) }.drawGround(c, 960f, 1500f, scene.lanes, compact = false)
        val road = c.all
        val renderer = RadarRenderer().apply { setPalette(palette) }
        val tracks = RadarTracks()
        val others: (Int) -> Unit = { i ->
            tracks.update(shown[i % 32], 20f, i * 33L)
            renderer.drawOthers(c, 960f, 1500f, scene.lanes, shown[i % 32], tracks, compact = false, density = 1.5f, leadLabel = "24 m")
        }
        others(0); c.all = 0; others(1)
        // four road users, one braking, our own car and a label; the lane lines are in the road's layer
        assertTrue("the road: $road, the others: ${c.all}", road in 8..20 && c.all in 60..130)
        val n = made(others)
        assertTrue("$n bytes a picture", n < 4_000)
    }

    /** The drawing in two layers is the picture it is in one. */
    @Test fun twoLayersMakeTheSamePicture() {
        val palette = RadarPalette.day(0xFF00AACC.toInt(), 0xFFFFAA00.toInt(), 0xFFFF2222.toInt())
        for (s in listOf(RadarPreview.highway(), RadarPreview.city(), RadarPreview.cameraFault())) for ((w, h) in listOf(640 to 900, 600 to 300)) {
            val tracks = RadarTracks().apply { update(s.shown, 20f, 0) }
            fun picture(f: (Canvas) -> Unit) = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { f(Canvas(it)) }
                .let { b -> IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) } }
            fun renderer() = RadarRenderer().apply { setPalette(palette) }
            val one = picture { renderer().draw(it, w.toFloat(), h.toFloat(), s.scene.lanes, s.shown, tracks, h < 400, 1.5f, "24 m") }
            val two = picture {
                renderer().drawGround(it, w.toFloat(), h.toFloat(), s.scene.lanes, h < 400)
                renderer().drawOthers(it, w.toFloat(), h.toFloat(), s.scene.lanes, s.shown, tracks, h < 400, 1.5f, "24 m")
            }
            assertTrue(one.contentEquals(two))
        }
    }
}
