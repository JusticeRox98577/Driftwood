package org.oceanlive.nova.ui

import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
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
import org.oceanlive.nova.icc.BackgroundClose
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.Vehicle

/** Pictures of Apps in the driver's own order, of "Arrange", and of the menu on an app one holds, in the Stock look and two others. */
class AppsScreensTest {
    private fun screen(w: Int, h: Int, dpi: Int = 128) = DeviceConfig(screenWidth = w, screenHeight = h, xdpi = dpi, ydpi = dpi,
        orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT, density = Density.create(dpi))

    @get:Rule val paparazzi = Paparazzi(deviceConfig = screen(1080, 1804), theme = "android:Theme.Material.NoActionBar", useDeviceResolution = true)

    private val cached = Platform::class.java.getDeclaredField("cached").apply { isAccessible = true }
    private var was: Any? = null
    private val context by lazy { KeptSettings(paparazzi.context) }
    private val names = listOf("Apple Music", "AutoKit", "Browser", "Calendar", "Camera", "CoastPlay", "Files", "Google Maps", "NewPipe", "Notes", "Podcasts", "Settings", "Spotify", "Waze", "Weather")
    private val apps = names.map { n ->
        AppsList.Entry(ResolveInfo().apply { activityInfo = ActivityInfo().apply {
            packageName = when (n) { "AutoKit" -> "cn.manstep.phonemirrorBox"; "CoastPlay" -> "com.coastplay"; "Settings" -> "com.android.settings"; else -> "app.${n.lowercase().replace(" ", "")}" }; name = "Main" } }, n)
    }
    private val mine = AppOrder.Arranged(listOf("app.waze", "app.spotify", "com.coastplay"), setOf("app.camera", "app.notes"))

    @Before fun onTheCar() {
        was = cached.get(null); cached.set(null, Platform.ICC)
        Motion.setForPreview(false)
        (Tour.flow(paparazzi.context) as MutableStateFlow<Boolean?>).value = false
        OpenTab.flow.value = null
        gear(Gear.P)
        AppsArranged.save(context, mine)
    }

    @After fun back() {
        cached.set(null, was)
        AppsArranged.save(context, AppOrder.Arranged()); AppsList.setForPreview(null); OpenTab.flow.value = null
        Themes.setForPreview(NovaLooks.Ocean, night = false); Hub.setState(NovaState())
    }

    private fun gear(g: Gear) = Hub.setState(NovaState(linkUp = true, vehicle = Vehicle(g, 0, true)))

    private var on = apps
    private fun shot(name: String, look: NovaLook = NovaLooks.Stock, night: Boolean = true, content: @Composable () -> Unit) {
        AppsList.setForPreview(on)                 // a page before this one looked for the apps itself, and found none here
        Themes.setForPreview(look, hour = 20f, night = night)
        paparazzi.snapshot("apps-$name${if (night) "" else "-day"}") {
            CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides true, LocalContext provides context) { NovaTheme { content() } }
        }
    }

    private fun page(part: String? = null): @Composable () -> Unit = {
        OpenTab.flow.value = null
        CompositionLocalProvider(LocalStockFrame provides StockFrameState().apply { this.part = part }) { NovaApp(start = Tab.APPS, hardware = false) }
    }

    @Test fun inTheDriversOrder() {
        shot("order", content = page()); shot("order", night = false, content = page())
        gear(Gear.D); shot("order-driving", content = page()); gear(Gear.P)
        paparazzi.unsafeUpdateConfig(screen(1920, 964)); shot("order-turned", content = page())
        paparazzi.unsafeUpdateConfig(screen(800, 480, 160)); shot("order-small", content = page())
        paparazzi.unsafeUpdateConfig(screen(1080, 1804)); AppsArranged.save(context, AppOrder.Arranged(hidden = apps.map { it.info.activityInfo.packageName }.toSet()))
        on = apps.filter { !AppOrder.stays(it.info.activityInfo.packageName) }; shot("all-hidden", content = page())
    }

    /** The apps a car comes with, by the names and packages they have there: those without a good icon have a picture of ours (ui/AppPictures.kt), the others keep their own. */
    @Test fun theCarsOwnApps() {
        val car = listOf(
            "AnalyticsConsent" to "com.harman.analyticsconsent", "AWS Polly TTS Engine" to "com.aws.pollyttsengine", "Calendar" to "com.android.calendar",
            "Car Settings" to "com.android.car.settings", "CarBleTrustAgent" to "com.android.car.trust", "CoastPlay" to "com.coastplay",
            "com.android.car.overview.StreamOverviewActivity" to "com.android.car.overview", "Contacts" to "com.android.contacts", "Engineering Menu" to "com.android.car.engineering.menu",
            "EngineerMode" to "com.harman.fisker.hmi.engineermode", "eSpeak" to "com.reecedunn.espeak", "Files" to "com.android.documentsui",
            "Fisker" to "com.tomtom.ivi.fisker.product.fiskerapp", "FiskerAppInstaller" to "com.fisker.fiskerotainstaller", "Gallery" to "com.android.gallery3d",
            "Launcher" to "com.android.launcher", "LensPickerTrampolineActivity" to "com.android.support.car.lenspicker", "More Apps" to "com.harman.apps",
            "Pulse Companion" to "com.retechimagine.companion", "Radio" to "com.android.car.radio", "sampleplayer" to "com.harman.sampleplayer",
            "Settings" to "com.android.settings", "TunerService" to "com.harman.myapplication")
        org.junit.Assert.assertEquals(11, AppPictures.ALL.size); org.junit.Assert.assertTrue(car.map { it.second }.containsAll(AppPictures.ALL.keys))
        for (pkg in listOf("com.coastplay", "com.android.settings", "com.android.gallery3d", "com.spotify.music", "app.waze")) org.junit.Assert.assertNull(pkg, AppPictures.of(pkg))
        AppsArranged.save(context, AppOrder.Arranged())
        on = car.map { (n, pkg) -> AppsList.Entry(ResolveInfo().apply { activityInfo = ActivityInfo().apply { packageName = pkg; name = "$pkg.Main" } }, n, off = pkg == org.oceanlive.nova.icc.PulseCompanionOff.PKG) }
        AppsList.showAllForPreview = true
        try {
            shot("car", content = page()); shot("car", night = false, content = page())
            shot("car-Driftwood", NovaLooks.Driftwood, night = false, content = page()); shot("car-Ocean", NovaLooks.Ocean, content = page())
        } finally { AppsList.showAllForPreview = false }
    }

    /** "Running" leaves out what is turned off and what the driver hid; "All" has both, and what is turned off can't be hidden from it. */
    @Test fun runningOrAll() {
        val off = AppsList.Entry(ResolveInfo().apply { activityInfo = ActivityInfo().apply { packageName = org.oceanlive.nova.icc.PulseCompanionOff.PKG; name = "Main" } }, "Pulse Companion", off = true)
        on = (apps + off).sortedBy { it.label.lowercase() }; AppsList.setForPreview(on)
        fun names(all: Boolean, query: String = "") = AppsList.shown(query, mine, all).map { it.label }
        org.junit.Assert.assertEquals(listOf("Waze", "Spotify", "CoastPlay"), names(false).take(3))
        org.junit.Assert.assertEquals(setOf("Camera", "Notes", "Pulse Companion"), names(true).toSet() - names(false).toSet())
        org.junit.Assert.assertEquals(on.size, names(true).size)
        org.junit.Assert.assertEquals(emptyList<String>(), names(false, "pulse")); org.junit.Assert.assertEquals(listOf("Pulse Companion"), names(true, "pulse"))
        val said = mutableListOf<String>()
        AppsList.tellOff(off, { said += it.name }) { said += it }
        AppsList.tellOff(AppsList.Entry(apps[3].info, "Calendar", off = true), { said += it.name }) { said += it }
        org.junit.Assert.assertEquals(listOf("SETTINGS", "Calendar is turned off"), said)
        AppsList.showAllForPreview = true
        try {
            shot("all", content = page()); shot("all", night = false, content = page())
            shot("all-Driftwood", NovaLooks.Driftwood, night = false, content = page())
        } finally { AppsList.showAllForPreview = false }
    }

    @Test fun arrange() {
        shot("arrange", content = page("arrange")); shot("arrange", night = false, content = page("arrange"))
        paparazzi.unsafeUpdateConfig(screen(800, 480, 160)); shot("arrange-small", content = page("arrange"))
        paparazzi.unsafeUpdateConfig(screen(1080, 1804))
        for (look in listOf(NovaLooks.Driftwood, NovaLooks.Ocean)) shot("arrange-${look.name}", look, night = look != NovaLooks.Driftwood) { Box(Modifier.fillMaxSize()) { Backdrop(); Box(Modifier.padding(24.dp)) { ArrangeApps {} } } }
    }

    /** The grid of the other looks, with the way to arrange it. */
    @Test fun otherLooks() {
        for (look in listOf(NovaLooks.Driftwood, NovaLooks.Ocean)) shot("order-${look.name}", look, night = look != NovaLooks.Driftwood, content = page())
        paparazzi.unsafeUpdateConfig(screen(1920, 964)); shot("order-turned-Ocean", NovaLooks.Ocean, content = page())
        paparazzi.unsafeUpdateConfig(screen(800, 480, 160)); shot("order-small-Ocean", NovaLooks.Ocean, content = page())
    }

    @Test fun theMenu() {
        val music = HeldApp(apps[0], Rect(500f, 420f, 700f, 640f))
        @Composable fun over(stays: String?, held: HeldApp = music) = Box(Modifier.fillMaxSize()) { page()(); AppMenu(held, icc = true, stays = stays) {} }
        shot("menu") { over(null) }; shot("menu", night = false) { over(null) }
        // an app the car needs, at the edge of the screen
        shot("menu-stays") { over(BackgroundClose.NEEDED, HeldApp(apps[11], Rect(900f, 1650f, 1080f, 1800f))) }
        for (look in listOf(NovaLooks.Driftwood, NovaLooks.Ocean)) shot("menu-${look.name}", look, night = look != NovaLooks.Driftwood) { over(null) }
    }
}
