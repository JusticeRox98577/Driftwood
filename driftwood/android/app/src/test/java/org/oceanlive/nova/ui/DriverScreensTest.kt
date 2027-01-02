package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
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
import org.oceanlive.nova.icc.CarProfileModel
import org.oceanlive.nova.icc.SteeringAdjust
import org.oceanlive.nova.icc.SteeringAdjustRunner
import org.oceanlive.nova.icc.wheelTarget
import org.oceanlive.nova.icc.CarProfiles
import org.oceanlive.nova.icc.StockClimate
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.Vehicle
import org.junit.Assert.assertFalse
import org.oceanlive.nova.media.BtDevices
import org.oceanlive.nova.profile.Profile
import org.oceanlive.nova.profile.Profiles
import org.oceanlive.nova.profile.WhoDrives

/** Pictures of what each driver has of their own: "My climate", the phone or key the car knows them by, and the line that says who got in. */
class DriverScreensTest {
    private fun screen(w: Int, h: Int, dpi: Int = 128) = DeviceConfig(screenWidth = w, screenHeight = h, xdpi = dpi, ydpi = dpi,
        orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT, density = Density.create(dpi))

    @get:Rule val paparazzi = Paparazzi(deviceConfig = screen(1080, 1804), theme = "android:Theme.Material.NoActionBar", useDeviceResolution = true)

    private val cached = Platform::class.java.getDeclaredField("cached").apply { isAccessible = true }
    private var was: Any? = null
    private val context by lazy { KeptSettings(paparazzi.context) }

    @Suppress("UNCHECKED_CAST")
    private fun <T> flow(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner) as MutableStateFlow<T>

    private val jane = Profile("jane0001", "Jane", 0, phone = "AA:01", phoneName = "Jane's iPhone", climate = "c1")
    private val rod = Profile("rod00001", "Rod", 1)
    private val climate = CarProfileModel.Profile("c1", "Jane", fobSlot = 1, climate = CarProfileModel.Climate(acStatus = 1, autoStatus = 0, fanLevel = 3, driverC = 21.0, passengerC = 22.0, airflow = 2,
        vents = StockClimate.Vent.entries.associateWith { CarProfileModel.Vent(4, 6) }))
    private val phones = listOf(BtDevices.Device("AA:01", "Jane's iPhone", true, true), BtDevices.Device("BB:02", "Pixel 9", false, true))

    @Before fun onTheCar() {
        was = cached.get(null); cached.set(null, Platform.ICC)
        Motion.setForPreview(false)
        (Tour.flow(paparazzi.context) as MutableStateFlow<Boolean?>).value = false
        OpenTab.flow.value = null
        gear(Gear.P)
        state(listOf(jane, rod)); flow<List<CarProfileModel.Profile>>(CarProfiles, "_profiles").value = listOf(climate)
    }

    @After fun back() {
        cached.set(null, was)
        flow<Profiles.State>(Profiles, "_state").value = Profiles.State(); flow<List<CarProfileModel.Profile>>(CarProfiles, "_profiles").value = emptyList()
        OpenTab.flow.value = null; StockClimate.setForPreview(null)
        Themes.setForPreview(NovaLooks.Ocean, night = false); Hub.setState(NovaState())
    }

    private fun state(p: List<Profile>) { flow<Profiles.State>(Profiles, "_state").value = Profiles.State(p, p.first().id, p.first().id, loaded = true) }
    private fun gear(g: Gear) = Hub.setState(NovaState(linkUp = true, vehicle = Vehicle(g, 0, true)))

    private fun shot(name: String, look: NovaLook = NovaLooks.Stock, night: Boolean = true, content: @Composable () -> Unit) {
        Themes.setForPreview(look, hour = 20f, night = night)
        paparazzi.snapshot("driver-$name${if (night) "" else "-day"}") {
            CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides true, LocalContext provides context) { NovaTheme { content() } }
        }
    }

    private fun settings(more: Boolean, down: Int = 0): @Composable () -> Unit = {
        OpenTab.flow.value = null
        CompositionLocalProvider(LocalStockSettings provides StockSettingsState(StockName.PROFILE, StockSettingsState.ALL, down, more)) { NovaApp(start = Tab.SETTINGS, hardware = false) }
    }

    @Test fun bothHostsUseTheSameStopGuestAndCameraLayouts() {
        for (wide in listOf(false, true)) {
            if (wide) paparazzi.unsafeUpdateConfig(screen(1920, 1080))
            for (look in listOf(NovaLooks.Stock, NovaLooks.Driftwood)) {
                val id = "recall-${look.name}-$wide"
                shot("$id-guest", look) { GuestSetup(Tab.entries, {}, {}) }
                shot("$id-controls", look) {
                    Card {
                        Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
                            WheelButtons(SteeringAdjust.Move.DOWN, true) {}
                            WheelProfileActions("Jane", true, true, true, {}, {}) {}
                            WheelButtons(null, false) {}
                            WheelProfileActions(null, false, null, false, {}, {}) {}
                        }
                    }
                }
                shot("$id-stop", look) {
                    Box(Modifier.fillMaxSize().background(NovaColors.Deep)) {
                        WheelMoving(Modifier) {}
                    }
                }
                shot("$id-camera", look) {
                    Box(Modifier.fillMaxSize().background(NovaColors.Deep)) {
                        Backdrop()
                        LiveCameraScreen(org.oceanlive.nova.icc.LiveCamera.State(org.oceanlive.nova.icc.LiveCamera.View.LEFT,
                            org.oceanlive.nova.icc.LiveCamera.Phase.CLOSING, signal = true), false, onView = {}, onClose = {}, driving = true)
                    }
                }
            }
        }
    }

    @Test fun aChargeBegins() {
        for (look in listOf(NovaLooks.Stock, NovaLooks.Driftwood)) {
            shot("charge-ask-home-${look.name}", look) { ChargeAskCard(org.oceanlive.nova.car.ChargeSource.Home, true, .312, true, at = {}, type = {}, close = {}) {} }
            shot("charge-ask-public-${look.name}", look) { ChargeAskCard(org.oceanlive.nova.car.ChargeSource.Public, false, null, false, at = {}, type = {}, close = {}) {} }
        }
        paparazzi.unsafeUpdateConfig(screen(1920, 1080))
        shot("charge-ask-fast-wide") { ChargeAskCard(org.oceanlive.nova.car.ChargeSource.Fast, false, .59, true, at = {}, type = {}, close = {}) {} }
    }

    @Test fun settingsProfile() {
        shot("first", content = settings(false)); shot("first", night = false, content = settings(false))
        shot("more", content = settings(true, 420)); shot("more", night = false, content = settings(true, 420))
        gear(Gear.D); shot("more-driving", content = settings(true, 420)); gear(Gear.P)
        // nothing chosen, nothing saved yet
        state(listOf(jane.copy(phone = null, phoneName = null, climate = null))); shot("first-none", content = settings(false)); shot("more-none", content = settings(true))
        paparazzi.unsafeUpdateConfig(screen(800, 480, 160)); state(listOf(jane, rod)); shot("more-small", content = settings(true, 520))
    }

    @Composable private fun Card(content: @Composable () -> Unit) = Box(Modifier.fillMaxSize()) { Backdrop(); Column(Modifier.padding(40.dp), verticalArrangement = Arrangement.spacedBy(40.dp)) { content() } }

    @Test fun choosingAndTheLine() {
        for ((name, look, night) in listOf(Triple("", NovaLooks.Stock, true), Triple("", NovaLooks.Stock, false), Triple("-Driftwood", NovaLooks.Driftwood, false), Triple("-Ocean", NovaLooks.Ocean, true)))
            shot("choice$name", look, night) {
                Card {
                    KnownLine(jane, WhoDrives.By.PHONE) {}
                    KnownLine(rod.copy(name = "A driver with quite a long name indeed"), WhoDrives.By.KEY) {}
                    Box(Modifier.width(620.dp)) { KnownChoice(jane, phones, 1, 2, {}, {}, {}) {} }
                    Box(Modifier.width(620.dp)) { KnownChoice(rod, emptyList(), null, null, {}, {}, {}) {} }
                    Box(Modifier.width(620.dp)) { KnownChoice(jane, phones.drop(1), null, 1, {}, {}, {}) {} }
                }
            }
    }

    /** A new phone is paired right there, and what plays goes on. */
    @Test fun pairingAPhone() {
        val near = listOf(BtDevices.Device("00:00:00:00:00:09", "Jane's new phone", audio = false, paired = false))
        for (look in listOf(NovaLooks.Stock, NovaLooks.Driftwood)) shot("pairing-${look.name}", look, night = look.stock) {
            Card { Box(Modifier.width(620.dp)) { KnownChoice(rod, emptyList(), null, null, {}, {}, {}, Pairing("Make the car visible, then pick your phone in the list and confirm the code on both screens.", near) {}) {} } }
        }
        assertFalse("the music's source stays", "BluetoothAudio" in java.io.File("src/main/java/org/oceanlive/nova/ui/DriverKnown.kt").readText())
    }

    /** A driver's climate as it was just read, before it is saved; and one that is changed later, whose air isn't kept. */
    @Test fun theEditor() {
        val got = CarProfiles.Captured(climate.climate, CarProfileModel.Seat(9, 100, 78), 2, 3)
        for (look in listOf(NovaLooks.Stock, NovaLooks.Ocean)) shot("editor-${look.name}", look) {
            CompositionLocalProvider(LocalDialogsAllowed provides false) { ProfileEditor(ProfileDraft.fromCapture(got, "Driver 2"), {}, { _, _ -> }) }
        }
        shot("editor-kept") { CompositionLocalProvider(LocalDialogsAllowed provides false) { ProfileEditor(ProfileDraft.from(climate.copy(climate = climate.climate.copy(autoStatus = 1, airflow = null))), {}, { _, _ -> }) } }
    }

    /** Settings, Profiles in the other looks. */
    @Test fun otherLooks() {
        for (look in listOf(NovaLooks.Driftwood, NovaLooks.Ocean)) shot("settings-${look.name}", look, night = look != NovaLooks.Driftwood) { Card { ProfileSettings() } }
    }
}
