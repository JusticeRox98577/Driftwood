package org.oceanlive.nova.message

import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.viewinterop.AndroidView
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Platform
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.icc.CampingCarLogic
import org.oceanlive.nova.icc.CampingModeLogic
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.media.Media
import org.oceanlive.nova.media.NowPlaying
import org.oceanlive.nova.ui.DockTabs
import org.oceanlive.nova.ui.KeptSettings
import org.oceanlive.nova.ui.LocalMotion
import org.oceanlive.nova.ui.Motion
import org.oceanlive.nova.ui.NovaApp
import org.oceanlive.nova.ui.NovaLook
import org.oceanlive.nova.ui.NovaLooks
import org.oceanlive.nova.ui.NovaTheme
import org.oceanlive.nova.ui.Tab
import org.oceanlive.nova.ui.Themes
import org.oceanlive.nova.ui.Tour

/** Pictures of the message pill over Driftwood's own pages; every length fits every screen. */
class MessagePillScreensTest {
    private fun screen(w: Int, h: Int, dpi: Int = 128) = DeviceConfig(screenWidth = w, screenHeight = h, xdpi = dpi, ydpi = dpi,
        orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT, density = Density.create(dpi))

    @get:Rule val paparazzi = Paparazzi(deviceConfig = screen(1080, 1920), theme = "android:Theme.Material.NoActionBar", useDeviceResolution = true)

    private val cached = Platform::class.java.getDeclaredField("cached").apply { isAccessible = true }
    private var was: Any? = null
    private val context by lazy { KeptSettings(paparazzi.context) }

    private val short = Message("Workshop Mode is off", MessageIcon.DONE)
    private val long = Message(CampingCarLogic.POWER_OFF_NOTE, MessageIcon.CAMPING)
    private val warning = Message("Dog mode ended: Driftwood lost the car's gear reading (the car may be locked or asleep)", MessageIcon.WARNING)
    private val longest = Message("Camping mode ended: ${CampingModeLogic.ENDED_NO_12V}. ${CampingModeLogic.CLIMATE_LEFT_ON}", MessageIcon.CAMPING)

    @Before fun onTheCar() {
        was = cached.get(null); cached.set(null, Platform.ICC)
        Motion.setForPreview(false)
        (Tour.flow(paparazzi.context) as MutableStateFlow<Boolean?>).value = false
        Hub.setState(NovaState(linkUp = true, vehicle = Vehicle(Gear.P, 0, true)))
        Hub.setSignals(mapOf(CarKeys.SOC to 78.0, CarKeys.RANGE_KM to 344.0, CarKeys.OUTSIDE_C to 5.0))
        Media.setForPreview(NowPlaying("Midnight Coastline", "Harbor Lights", "Spotify", "com.spotify.music", true, 84_000, 0, 1f, 221_000, null))
    }

    @After fun back() {
        cached.set(null, was)
        Themes.setForPreview(NovaLooks.Ocean, night = false)
        Hub.setState(NovaState()); Hub.setSignals(emptyMap()); Media.setForPreview(null, allowed = false)
    }

    private fun pill(m: Message, w: Int) = MessagePill(paparazzi.context).apply { say(m, Themes.current); fit(w) }

    private fun shot(name: String, m: Message, look: NovaLook, night: Boolean, w: Int = 1080, h: Int = 1920, percent: Int = CoastPlayHeight.DEFAULT, tab: Tab = Tab.HOME) {
        Themes.setForPreview(look, hour = 12f, night = night)
        over(name, pill(m, w), w, tab) { MessageRules.top(percent, h, it) }
    }

    /** [view], already measured, over the page [tab], [top] px down. */
    private fun over(name: String, view: View, w: Int, tab: Tab, top: (Int) -> Int) = paparazzi.snapshot(name) {
        CompositionLocalProvider(LocalMotion provides false, LocalInspectionMode provides true, LocalContext provides context) { NovaTheme {
            Box(Modifier.fillMaxSize()) {
                NovaApp(start = tab, hardware = false)
                val px = LocalDensity.current
                AndroidView({ view }, with(px) { Modifier.offset { IntOffset((w - view.measuredWidth) / 2, top(view.measuredHeight)) }.size(view.measuredWidth.toDp(), view.measuredHeight.toDp()) })
            }
        } }
    }

    @Test fun overTheHomePage() {
        for ((look, name) in listOf(NovaLooks.Stock to "ov-oops", NovaLooks.Driftwood to "driftwood")) for (night in listOf(false, true)) {
            val time = if (night) "dark" else "light"
            shot("message-$name-$time-short", short, look, night)
            shot("message-$name-$time-long", long, look, night)
            shot("message-$name-$time-warning", warning, look, night)
        }
        shot("message-ov-oops-dark-middle", warning, NovaLooks.Stock, true, percent = 50)
        shot("message-ov-oops-dark-low", short, NovaLooks.Stock, true, percent = 0)
    }

    @Test fun otherScreensAndLooks() {
        paparazzi.unsafeUpdateConfig(screen(1920, 1080)); shot("message-turned", long, NovaLooks.Stock, true, 1920, 1080)
        shot("message-turned-short", short, NovaLooks.Stock, true, 1920, 1080); shot("message-turned-warning", warning, NovaLooks.Stock, true, 1920, 1080)
        paparazzi.unsafeUpdateConfig(screen(1024, 600, 160)); shot("message-1024x600", long, NovaLooks.Driftwood, false, 1024, 600)
        paparazzi.unsafeUpdateConfig(screen(800, 480, 160)); shot("message-800x480", longest, NovaLooks.Stock, false, 800, 480)
        shot("message-800x480-short", short, NovaLooks.Stock, false, 800, 480); shot("message-800x480-warning", warning, NovaLooks.Stock, false, 800, 480)
        paparazzi.unsafeUpdateConfig(screen(800, 480, 160)); shot("message-800x480-arcade", short, NovaLooks.Arcade, false, 800, 480)
    }

    /** Every icon, beside each other: they are one family. */
    @Test fun theIcons() {
        paparazzi.unsafeUpdateConfig(screen(1080, 1200))
        Themes.setForPreview(NovaLooks.Stock, hour = 12f, night = true)
        paparazzi.snapshot(FrameLayout(paparazzi.context).apply {
            MessageIcon.entries.forEachIndexed { i, icon ->
                val p = pill(Message("${icon.name.lowercase().replaceFirstChar { it.uppercase() }}: Volume 12 of 40", icon), 1080)
                addView(p, FrameLayout.LayoutParams(p.measuredWidth, p.measuredHeight).apply { leftMargin = 40; topMargin = 20 + i * 95 })
            }
        }, "message-icons")
    }

    @Test fun everyLengthFitsEveryScreen() {
        Themes.setForPreview(NovaLooks.Stock, hour = 12f, night = true)
        for ((w, h, dpi) in listOf(Triple(1080, 1920, 128), Triple(1920, 1080, 128), Triple(1024, 600, 160), Triple(800, 480, 160), Triple(1080, 1920, 240))) {
            paparazzi.unsafeUpdateConfig(screen(w, h, dpi))
            for (look in NovaLooks.all) {
                Themes.setForPreview(look)
                for (m in listOf(short, long, warning, longest)) pill(m, w).let { p ->
                    val most = minOf(w - 2 * 24 * dpi / 160, Math.round(w * .85f), 1150 * dpi / 160 + 1)
                    assertTrue("$w x $h: ${p.measuredWidth} px wide", p.measuredWidth <= most)
                    assertTrue("$w x $h: ${p.measuredHeight} px tall", p.measuredHeight < h / 2)
                    assertFalse("$w x $h: \"${m.text}\" is cut", p.cut)
                }
            }
        }
    }

    /** Words that take more than one line make a wide pill, never two half lines; a few words make a small one. */
    @Test fun moreThanOneLineIsWide() {
        assertEquals("the car's upright screen: 85 %", 918f, pill(Message("The car says so. ".repeat(12), MessageIcon.INFO), 1080).measuredWidth.toFloat(), 40f)
        val more = listOf(long, longest) + (90..200 step 5).map { n -> Message("The car says it is so. ".repeat(10).take(n).trim(), MessageIcon.INFO) }
        for (look in NovaLooks.all) {
            Themes.setForPreview(look, hour = 12f, night = true)
            val one = pill(short, 1080)
            assertTrue("${look.title}: ${one.measuredWidth} px for a few words", one.measuredWidth < 1080 / 2)
            var wrapped = 0
            for (m in more) pill(m, 1080).let { p ->
                if (p.measuredHeight == one.measuredHeight) return@let
                wrapped++
                assertTrue("${look.title}: ${p.measuredWidth} px for \"${m.text}\"", p.measuredWidth >= 1080 * 3 / 4)
            }
            assertTrue("${look.title}: some take more than one line", wrapped > 5)
        }
    }
}
