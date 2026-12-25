package org.oceanlive.nova.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.cluster.CameraStatus
import org.oceanlive.nova.cluster.ClusterModel
import org.oceanlive.nova.cluster.ClusterSettings
import org.oceanlive.nova.cluster.DemoReverseCamera
import org.oceanlive.nova.cluster.ReverseCameraSource
import org.oceanlive.nova.cluster.TripStats
import org.oceanlive.nova.cluster.Units
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.PowerState
import org.oceanlive.nova.link.Status
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.link.Why
import org.oceanlive.nova.nav.Maneuver
import org.oceanlive.nova.nav.Turn

/**
 * The driver display's first layout, Gauges, at the car's own 1920 x 360 and at three taller sizes.
 * Record: ./gradlew :app:recordPaparazziDebug
 *
 * Each picture also checks the no-video rule at the composition level: the camera's picture is composed
 * in the reverse pictures and in no other.
 */
class ClusterScreensTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = size(1920, 720, Density.HIGH), theme = "android:Theme.Material.NoActionBar")

    private fun size(w: Int, h: Int, d: Density) = DeviceConfig(
        screenWidth = w, screenHeight = h, xdpi = d.dpiValue, ydpi = d.dpiValue, orientation = ScreenOrientation.LANDSCAPE, density = d,
    )

    /** The demo picture, noting whether the screen asked for it. */
    private class RecordingCamera : ReverseCameraSource {
        private val inner = DemoReverseCamera()
        var composed = false
        override val status: StateFlow<CameraStatus> = inner.status
        @Composable override fun Feed(modifier: Modifier) { composed = true; inner.Feed(modifier) }
    }

    private enum class Res(val w: Int, val h: Int, val d: Density) {
        R1920x360(1920, 360, Density.HIGH), R1920x720(1920, 720, Density.HIGH), R1280x480(1280, 480, Density.MEDIUM), R1440x540(1440, 540, Density.MEDIUM)
    }

    private fun car(gear: Gear, kmh: Double, ignition: Boolean = true, v12: Int = 12_640) = NovaState(
        linkUp = true, supervisorVersion = 1, status = Status(PowerState.RUN, true, Why.NONE, v12, 0x6F),
        vehicle = Vehicle(gear, (kmh * 100).toInt(), ignition),
    )

    /** Every light that must be there read, and off (what isn't read is in ClusterBoardScreensTest). */
    private val battery = org.oceanlive.nova.cluster.Telltales.NEEDED.associateWith { 0.0 } + mapOf(CarKeys.SOC to 78.0, CarKeys.RANGE_KM to 344.0, CarKeys.DRIVE_MODE to 0.0,
        CarKeys.TIRE_FL to 283.0, CarKeys.TIRE_FR to 283.0, CarKeys.TIRE_RL to 276.0, CarKeys.TIRE_RR to 276.0)
    private val trip = TripStats(recentWhPerKm = 176.0, tripWhPerKm = 188.0, tripKm = 42.3)

    private fun shot(res: Res, state: NovaState, signals: Map<String, Double>, nav: Maneuver? = null, expectCamera: Boolean = false,
                     settings: ClusterSettings = ClusterSettings(Units.MI)) {
        paparazzi.unsafeUpdateConfig(size(res.w, res.h, res.d))
        val camera = RecordingCamera()
        val view = ClusterModel.view(state, signals, nav, settings, trip)
        paparazzi.snapshot {
            CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW) {
                NovaTheme { ClusterScreen(view, camera) }
            }
        }
        assertEquals("the camera picture is composed only in reverse", expectCamera, camera.composed)
    }

    private val nav = Maneuver(Turn.RIGHT, "0.3 mi", "Pacific Coast Hwy", "Google Maps")

    private fun drivingNav(r: Res) = shot(r, car(Gear.D, 72.0),
        battery + mapOf(CarKeys.POWER_KW to -21.0, CarKeys.TT_EARTH_MODE to 1.0, CarKeys.TT_CRUISE to 1.0), nav)

    private fun drivingNoNav(r: Res) = shot(r, car(Gear.D, 96.0), battery + mapOf(CarKeys.POWER_KW to 18.0, CarKeys.TT_AUTO_HIGH_BEAM to 1.0))

    private fun reverse(r: Res) = shot(r, car(Gear.R, 3.0), battery + (CarKeys.POWER_KW to -1.2), nav, expectCamera = true)

    /** Lights on, including mandatory ones the (tampered) settings say are off: they still show. */
    private fun warnings(r: Res) = shot(r, car(Gear.D, 56.0, v12 = 11_400),
        battery + mapOf(CarKeys.POWER_KW to -14.0, CarKeys.TT_SEAT_BELT to 1.0, CarKeys.TT_ABS to 1.0, CarKeys.TT_ESC to 1.0,
            CarKeys.TT_HIGH_BEAM to 1.0, CarKeys.TT_REDUCED_POWER to 1.0, CarKeys.TIRE_RL to 190.0, CarKeys.TT_TURN_LEFT to 1.0,
            CarKeys.TT_EARTH_MODE to 1.0, CarKeys.TT_FROST to 1.0),
        settings = ClusterSettings(Units.MI, disabledLights = setOf("belt", "abs", "tpms", "frost")))

    private fun charging(r: Res) = shot(r, car(Gear.P, 0.0, ignition = false),
        battery + mapOf(CarKeys.CHARGING to 1.0, CarKeys.POWER_KW to 48.0, CarKeys.TT_CHARGE_PORT to 1.0, CarKeys.SOC to 64.0, CarKeys.RANGE_KM to 282.0))

    @Test fun drivingNav1920x360() = drivingNav(Res.R1920x360)
    @Test fun reverse1920x360() = reverse(Res.R1920x360)
    @Test fun warnings1920x360() = warnings(Res.R1920x360)
    @Test fun chargingPark1920x360() = charging(Res.R1920x360)
    @Test fun drivingNav1920x720() = drivingNav(Res.R1920x720)
    @Test fun drivingNav1280x480() = drivingNav(Res.R1280x480)
    @Test fun drivingNav1440x540() = drivingNav(Res.R1440x540)
    @Test fun drivingNoNav1920x720() = drivingNoNav(Res.R1920x720)
    @Test fun drivingNoNav1280x480() = drivingNoNav(Res.R1280x480)
    @Test fun drivingNoNav1440x540() = drivingNoNav(Res.R1440x540)
    @Test fun reverse1920x720() = reverse(Res.R1920x720)
    @Test fun reverse1280x480() = reverse(Res.R1280x480)
    @Test fun reverse1440x540() = reverse(Res.R1440x540)
    @Test fun warnings1920x720() = warnings(Res.R1920x720)
    @Test fun warnings1280x480() = warnings(Res.R1280x480)
    @Test fun warnings1440x540() = warnings(Res.R1440x540)
    @Test fun chargingPark1920x720() = charging(Res.R1920x720)
    @Test fun chargingPark1280x480() = charging(Res.R1280x480)
    @Test fun chargingPark1440x540() = charging(Res.R1440x540)

    /** Synthwave on the driver display: the big speed and its unit sit right over the sun, which must stay dark enough. */
    @Test fun drivingSynthwave1920x720() {
        Themes.setForPreview(NovaLooks.Synthwave)
        try { drivingNoNav(Res.R1920x720) } finally { Themes.setForPreview(NovaLooks.Ocean) }
    }

    /** Kilometres, so the other units are seen once too. */
    @Test fun drivingKm1920x720() = shot(Res.R1920x720, car(Gear.D, 96.0), battery + (CarKeys.POWER_KW to -18.0), nav,
        settings = ClusterSettings(Units.KM))
}
