package org.oceanlive.nova.ui

import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Touch on a chart that shows something else than when it was first touched. */
class ChartTouchTest {
    @get:Rule val screen = Paparazzi(deviceConfig = DeviceConfig(screenWidth = 953, screenHeight = 600,
        xdpi = 128, ydpi = 128, density = Density.create(128)), theme = "android:Theme.Material.NoActionBar", useDeviceResolution = true)

    private fun root(v: View): RootForTest? = v as? RootForTest
        ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { root(g.getChildAt(it)) } }

    @Test fun aChartStillAnswersAfterItsContentsChange() {
        val bins = (0..6).map { ChargeBin(LocalDate.of(2026,12,1).plusDays(it.toLong()), 10.0+it, 0.0, 0.0, 10.0+it) }
        val metric = mutableStateOf("Energy")
        val seen = mutableMapOf<String, String>()
        // Its own frames: Compose's shared clock stops with the first Paparazzi test of a JVM.
        val clock = BroadcastFrameClock()
        val scope = CoroutineScope(Dispatchers.Unconfined + clock)
        val recomposer = Recomposer(scope.coroutineContext)
        scope.launch(start = CoroutineStart.UNDISPATCHED) { recomposer.runRecomposeAndApplyChanges() }
        val chart = ComposeView(screen.context).apply {
            setParentCompositionContext(recomposer)
            setContent { NovaTheme { Column(Modifier.fillMaxSize()) { ChargingBars(bins, false, metric.value, false) } } }
        }
        fun reading(): String {
            val out = mutableListOf<String>()
            fun walk(n: SemanticsNode) { n.config.getOrNull(SemanticsProperties.Text)?.forEach { out += it.text }; n.children.forEach(::walk) }
            walk(root(chart)!!.semanticsOwner.unmergedRootSemanticsNode)
            return out.take(2).joinToString(" ")
        }
        fun touch(action: Int, at: Long) =
            (root(chart) as View).dispatchTouchEvent(MotionEvent.obtain(1000L, at, action, 200f, 120f, 0))
        var frame = 0
        val host = object : FrameLayout(screen.context) {
            override fun dispatchDraw(canvas: android.graphics.Canvas) {
                super.dispatchDraw(canvas)
                Snapshot.sendApplyNotifications()
                clock.sendFrame(frame * 33_000_000L)
                when (frame++) {
                    5 -> seen["start"] = reading()
                    6 -> touch(MotionEvent.ACTION_DOWN, 1000L)
                    8 -> touch(MotionEvent.ACTION_UP, 1040L)
                    14 -> seen["touched"] = reading()
                    15 -> metric.value = "Cost"
                    22 -> seen["changed"] = reading()
                    23 -> touch(MotionEvent.ACTION_DOWN, 5000L)
                    25 -> touch(MotionEvent.ACTION_UP, 5040L)
                    32 -> seen["touched again"] = reading()
                }
                invalidate()
                chart.invalidate()
            }
        }
        host.addView(chart, FrameLayout.LayoutParams(-1, -1))
        try { screen.gif(host, "chartTouch", 0L, 1500L, 30) } finally { recomposer.cancel(); scope.cancel() }
        val currency = EnergyMoney(null)
        assertEquals(mapOf("start" to "Dec 7 16.0 kWh", "touched" to "Dec 2 11.0 kWh",
            "changed" to "Dec 7 ${currency.money(16.0)}", "touched again" to "Dec 2 ${currency.money(11.0)}"), seen)
    }
}
