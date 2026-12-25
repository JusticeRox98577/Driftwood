package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Platform
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.icc.ChargeStartStop
import org.oceanlive.nova.icc.OffPeak
import org.oceanlive.nova.icc.OffPeakRunner
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.media.CarSound
import org.oceanlive.nova.media.Media
import org.oceanlive.nova.media.NowPlaying
import org.oceanlive.nova.media.SoundRules

/** Pictures of the two pages only the owner's own car has so far: the car's sound, and charging in the cheap hours. */
class CarExtrasScreensTest {
    private fun screen(w: Int, h: Int, dpi: Int = 128) = DeviceConfig(screenWidth = w, screenHeight = h, xdpi = dpi, ydpi = dpi,
        orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT, density = Density.create(dpi))

    @get:Rule val paparazzi = Paparazzi(deviceConfig = screen(1080, 1804), theme = "android:Theme.Material.NoActionBar", useDeviceResolution = true)

    private val cached = Platform::class.java.getDeclaredField("cached").apply { isAccessible = true }
    private var was: Any? = null
    private val context by lazy { KeptSettings(paparazzi.context) }
    private val own = SoundRules.Tones(sub = 3, bass = 6, mid = -1, treble = 2, high = 5)
    private val sound = CarSound.State(SoundRules.Settings(own, SoundRules.Area.DRIVER.place, mine = own), here = true, surround = true, five = true)
    private val night = OffPeak.State(OffPeak.Settings(on = true))
    private val waits = ChargeStartStop.State(-1.1, 2, 1, null)

    @Before fun onTheCar() {
        was = cached.get(null); cached.set(null, Platform.ICC)
        Motion.setForPreview(false)
        (Tour.flow(paparazzi.context) as MutableStateFlow<Boolean?>).value = false
        coastPlaySeen = "com.coastplay"
        gear(Gear.P)
        Hub.setSignals(mapOf(CarKeys.SOC to 58.0, CarKeys.RANGE_KM to 256.0, CarKeys.CHARGING to 0.0))
        Media.setForPreview(NowPlaying("Midnight Coastline", "Harbor Lights", "Spotify", "com.spotify.music", true, 84_000, 0, 1f, 221_000, null))
        CarSound.setForPreview(sound)
        OffPeakRunner.setForPreview(night)
    }

    @After fun back() {
        cached.set(null, was); coastPlaySeen = null; OpenTab.flow.value = null
        CarSound.forgetForTest(); OffPeakRunner.forgetForTest()
        Media.setForPreview(null, allowed = false); Hub.setState(NovaState()); Hub.setSignals(emptyMap()); Themes.setForPreview(NovaLooks.Ocean, night = false)
    }

    private fun gear(g: Gear) = Hub.setState(NovaState(linkUp = true, vehicle = Vehicle(g, 0, true)))
    private fun wheel(right: Boolean) { (org.oceanlive.nova.icc.DriveSide.flow(context) as MutableStateFlow<Boolean?>).value = right }
    private fun shot(name: String, look: NovaLook = NovaLooks.Stock, night: Boolean = true, content: @Composable () -> Unit) {
        Themes.setForPreview(look, hour = 20f, night = night); OpenTab.flow.value = null
        paparazzi.snapshot("extras-$name${if (night) "" else "-day"}") {
            CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides true, LocalContext provides context, LocalChargingPreview provides waits) { NovaTheme { content() } }
        }
    }
    private fun page(tab: Tab, part: String?): @Composable () -> Unit = { CompositionLocalProvider(LocalStockFrame provides StockFrameState().apply { this.part = part }) { NovaApp(start = tab, hardware = false) } }

    @Test fun sound() {
        shot("sound", content = page(Tab.MEDIA, "sound")); shot("sound", night = false, content = page(Tab.MEDIA, "sound"))
        shot("media-more", content = page(Tab.MEDIA, "more"))
        // three sliders, and never touched; then five on the first day: the outer two aren't set yet
        CarSound.setForPreview(CarSound.State(here = true, failed = true)); shot("sound-new", content = page(Tab.MEDIA, "sound"))
        CarSound.setForPreview(CarSound.State(SoundRules.Settings(SoundRules.Tones(bass = 4), mine = SoundRules.Tones(bass = 4)), here = true, five = true)); shot("sound-first", content = page(Tab.MEDIA, "sound"))
        val night = SoundRules.Preset.NIGHT.tones
        CarSound.setForPreview(sound.copy(settings = SoundRules.Settings(night, SoundRules.Place(4, -6), mine = own), surround = false)); gear(Gear.D); shot("sound-driving", content = page(Tab.MEDIA, "sound")); gear(Gear.P)
        CarSound.setForPreview(sound.copy(flat = true)); shot("sound-held", content = page(Tab.MEDIA, "sound"))
        CarSound.setForPreview(sound)
        wheel(right = true); shot("sound-right", content = page(Tab.MEDIA, "sound")); wheel(right = false)
        paparazzi.unsafeUpdateConfig(screen(1920, 964)); shot("sound-turned", content = page(Tab.MEDIA, "sound")); shot("sound-turned", night = false, content = page(Tab.MEDIA, "sound"))
        paparazzi.unsafeUpdateConfig(screen(800, 480, 160)); shot("sound-small", content = page(Tab.MEDIA, "sound"))
    }

    /** The other looks, by day and night, upright and turned. */
    @Test fun soundInEveryLook() {
        val alone: @Composable () -> Unit = { Box(Modifier.fillMaxSize()) { Backdrop(); Column(Modifier.padding(24.dp)) { Column(Modifier.glass().padding(24.dp)) { SoundSettings() } } } }
        for (look in NovaLooks.all.filter { !it.stock }) shot("sound-${look.name}", look, content = alone)
        for (look in NovaLooks.all.filter { !it.stock && it.nightPalette != null }) shot("sound-${look.name}", look, night = false, content = alone)
        paparazzi.unsafeUpdateConfig(screen(1920, 964)); shot("sound-turned-Ocean", NovaLooks.Ocean, content = alone)
    }

    /** A screen that isn't in front: nothing polls ([WhileShown]). In a test without Android's main thread that would end every finger too. */
    private val nobody = object : LifecycleOwner {
        override val lifecycle = object : Lifecycle() { override val currentState = State.DESTROYED; override fun addObserver(observer: LifecycleObserver) {}; override fun removeObserver(observer: LifecycleObserver) {} }
    }

    /** A tap beside a knob and a drag on one do the same on the pages they stand on: nothing round them takes the finger first. */
    @Test fun aFingerOnEachPage() {
        org.junit.Assume.assumeTrue(org.oceanlive.nova.OwnerPreview.untriedCommands); val finger = Fingers(paparazzi)
        // the one list with the sound alone in it: other sections want Android's main thread
        val list: @Composable () -> Unit = { CompositionLocalProvider(LocalStockSettings provides StockSettingsState(StockName.AUDIO, list = true).apply { whole = "Sound" }, LocalPlatform provides Platform.ICC) { StockSettingsFrame { Group("Sound") { SoundSettings() } } } }
        for ((name, look, page) in listOf(Triple("media", NovaLooks.Stock, page(Tab.MEDIA, "sound")), Triple("list", NovaLooks.Stock, list))) {
            Themes.setForPreview(look, hour = 20f, night = true); OpenTab.flow.value = null
            // Fisker's launcher is there: nothing goes out, and what the page had to say was said by then
            val state = sound.copy(settings = SoundRules.Settings(SoundRules.Tones(0, 0, 0, 0, 0))); CarSound.setForPreview(state)
            val bass = mutableListOf<Int?>(); fun now() = CarSound.flow.value.settings.tones.bass
            val gate = java.util.concurrent.CountDownLatch(1); CarSound.launcher = { gate.await(); org.oceanlive.nova.icc.FiskerLauncher.State.INSTALLED }
            finger.frames("sound-finger-$name", { }, { }, {
                // 128 dots to the inch: the slider's middle is 50 + 150 dp down, and a level 11 dp
                val b = finger.part("Bass"); fun at(dp: Float) = androidx.compose.ui.geometry.Offset(b.center.x, b.top + dp * .8f)
                finger.touch(android.view.MotionEvent.ACTION_DOWN, at(280f)); finger.touch(android.view.MotionEvent.ACTION_UP, at(280f)); bass += now()
                CarSound.setForPreview(state)
                finger.touch(android.view.MotionEvent.ACTION_DOWN, at(200f)); finger.touch(android.view.MotionEvent.ACTION_MOVE, at(150f)); bass += now(); finger.touch(android.view.MotionEvent.ACTION_UP, at(150f)); bass += now()
            }) { CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides true, LocalContext provides context, LocalChargingPreview provides waits, LocalLifecycleOwner provides nobody) { NovaTheme { page() } } }
            gate.countDown(); CarSound.settleForTest()
            org.junit.Assert.assertEquals(name, listOf<Int?>(-6, 3, 3), bass)
        }
    }

    @Test fun cheapHours() {
        shot("cheap", content = page(Tab.BATTERY, "cheap")); shot("cheap", night = false, content = page(Tab.BATTERY, "cheap"))
        shot("battery", content = page(Tab.BATTERY, null))
        OffPeakRunner.setForPreview(night.copy(open = true)); shot("cheap-open", content = page(Tab.BATTERY, "cheap"))
        OffPeakRunner.setForPreview(OffPeak.State()); gear(Gear.D); shot("cheap-driving", content = page(Tab.BATTERY, "cheap")); gear(Gear.P)
        paparazzi.unsafeUpdateConfig(screen(800, 480, 160)); shot("cheap-small", content = page(Tab.BATTERY, "cheap"))
        paparazzi.unsafeUpdateConfig(screen(1920, 964)); shot("cheap-turned", content = page(Tab.BATTERY, "cheap")); shot("battery-turned", content = page(Tab.BATTERY, null))
    }

    /** The other looks have both in Settings; in the one list they stand there small. */
    @Test fun inSettings() {
        for (look in listOf(NovaLooks.Driftwood, NovaLooks.Ocean)) shot("settings-${look.name}", look, night = look != NovaLooks.Driftwood) {
            Box(Modifier.fillMaxSize()) { Backdrop(); Column(Modifier.padding(24.dp)) { Column(Modifier.glass().padding(24.dp)) { SoundSettings() }; Column(Modifier.padding(top = 24.dp).glass().padding(24.dp)) { OffPeakControls(waits) } } }
        }
        // the whole of the sound in the one list, on a screen as long as it takes
        paparazzi.unsafeUpdateConfig(screen(1500, 1480)); shot("list-whole") { CompositionLocalProvider(LocalStockSettings provides StockSettingsState(StockName.AUDIO, list = true).apply { whole = "Sound" }) { NovaApp(start = Tab.SETTINGS, hardware = false) } }
        paparazzi.unsafeUpdateConfig(screen(1080, 1804))
        shot("list") { CompositionLocalProvider(LocalStockSettings provides StockSettingsState(StockName.AUDIO, list = true)) { NovaApp(start = Tab.SETTINGS, hardware = false) } }
    }
}
