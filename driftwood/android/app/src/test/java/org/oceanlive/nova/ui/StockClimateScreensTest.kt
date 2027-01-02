package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.Platform
import org.oceanlive.nova.icc.ClimateProgram
import org.oceanlive.nova.icc.ClimatePrograms
import org.oceanlive.nova.icc.DriveSide
import org.oceanlive.nova.icc.StockClimate
import org.oceanlive.nova.icc.StockClimate.Readings
import org.oceanlive.nova.icc.StockClimate.Vent
import org.oceanlive.nova.icc.StockClimate.VentAt

/**
 * Pictures of the Stock look's climate page (ui/StockClimateScreen.kt) in its own card, 1151 x 1086 dp, at the car's own
 * density: every air direction at a cold, a middle and a hot temperature, what isn't known, what the public build leaves
 * out, "More", the other side's steering wheel, small cards, and Home's climate card.
 */
class StockClimateScreensTest {
    private fun car(w: Int, h: Int) = DeviceConfig(screenWidth = w, screenHeight = h, xdpi = 128, ydpi = 128,
        orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT, density = Density.create(128))

    @get:Rule val paparazzi = Paparazzi(deviceConfig = car(960, 910), theme = "android:Theme.Material.NoActionBar")

    private val cached = Platform::class.java.getDeclaredField("cached").apply { isAccessible = true }
    private var was: Any? = null

    @Before fun onTheCar() { was = cached.get(null); cached.set(null, Platform.ICC) }

    @After fun back() {
        cached.set(null, was)
        side(false)
        StockClimate.setForPreview(null)
        Themes.setForPreview(NovaLooks.Ocean, night = false)
    }

    private fun side(rhd: Boolean) { (DriveSide.flow(paparazzi.context) as kotlinx.coroutines.flow.MutableStateFlow<Boolean?>).value = rhd }

    private val has = StockClimate.Offers.ALL
    /** A car that reports neither climate power, nor SYNC, nor anything of the rear seats. */
    private val less = StockClimate.Offers(power = false, sync = false, rearLeft = false, rearRight = false, rearLock = false)

    /** Everything on, air to the face and the feet, cold. */
    private val cool = Readings(power = true, sync = true, ac = true, auto = true, recirc = true, frontDefrost = false, rearDefrost = true, wheel = false,
        airflow = 2, driverC = 17.5, passengerC = 17.5, fan = 3, driverSeat = 1, passengerSeat = 2, rearLeftSeat = 1, rearRightSeat = 2, rearLocked = false,
        vents = Vent.entries.associateWith { VentAt(0, 80, false) })
    /** Air to the windshield and the feet, hot. */
    private val hot = cool.copy(auto = false, recirc = false, wheel = true, airflow = 4, driverC = 32.5, passengerC = 32.5, driverSeat = 3, passengerSeat = 0,
        rearLeftSeat = 0, rearRightSeat = 0, rearLocked = true)

    private fun shot(name: String, night: Boolean = true, content: @Composable () -> Unit) {
        Themes.setForPreview(NovaLooks.Stock, hour = 20f, night = night)
        paparazzi.snapshot(name) {
            CompositionLocalProvider(LocalMotion provides false) {
                NovaTheme { Box(Modifier.fillMaxSize().background(Stock.colours.ground).padding(20.dp)) { content() } }
            }
        }
    }

    /** The page in a card as the frame gives it. */
    @Composable
    private fun Card(r: Readings, w: Dp = 1151.dp, h: Dp = 1086.dp, view: StockClimateView = StockClimateView.PAGE) =
        Box(Modifier.size(w, h).background(Stock.colours.body, RoundedCornerShape(20.dp))) { StockClimateViews(r, view) {} }

    private fun page(name: String, r: Readings, night: Boolean = true, offers: StockClimate.Offers = has, view: StockClimateView = StockClimateView.PAGE) {
        StockClimate.setForPreview(r, offers = offers)
        shot(name, night) { Card(r, view = view) }
    }

    @Test fun page() {
        for (night in listOf(true, false)) {
            val n = if (night) "" else "-day"
            page("stock-climate-cool$n", cool, night)
            page("stock-climate-hot$n", hot, night)
        }
    }

    /** Every air direction and the front defrost, six on a picture, at a cold, a middle and a hot temperature, and with two sides. */
    @Test fun glow() {
        paparazzi.unsafeUpdateConfig(car(1080, 1610))
        val temps = listOf("cold" to (17.5 to 17.5), "middle" to (22.5 to 22.5), "hot" to (32.5 to 32.5), "two-sides" to (18.0 to 31.0))
        for ((name, t) in temps) for (night in if (name == "two-sides") listOf(true, false) else listOf(true)) {
            StockClimate.setForPreview(cool, offers = has)
            shot("stock-glow-$name${if (night) "" else "-day"}", night) {
                Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    for (row in listOf(1, 2, 3, 4, 5, 0).chunked(2)) Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        for (m in row) Card(cool.copy(airflow = m, frontDefrost = m == 0, driverC = t.first, passengerC = t.second), 645.dp, 609.dp)
                    }
                }
            }
        }
    }

    @Test fun states() {
        page("stock-climate-off", cool.copy(power = false, ac = false, auto = false, sync = false, recirc = false, fan = 0, wheel = false))
        page("stock-climate-unknown", Readings())
        // a car with a climate for the front seats alone, one that reports less still, and one that doesn't say what its vents do
        page("stock-climate-front", cool, offers = StockClimate.Offers.FIRST)
        page("stock-climate-less", cool, offers = less)
        page("stock-climate-vents", cool.copy(airflow = 1, sync = false, driverC = 20.0, passengerC = 28.0, vents = mapOf(
            Vent.LEFT to VentAt(-95, -95, false), Vent.MID_LEFT to VentAt(null, 0, true), Vent.MID_RIGHT to VentAt(95, 95, false))))
        side(true)
        page("stock-climate-rhd", cool.copy(airflow = 4, sync = false, driverC = 18.0, passengerC = 31.0, driverSeat = 3, passengerSeat = 0))
    }

    @Test fun more() {
        for (night in listOf(true, false)) page("stock-climate-more${if (night) "" else "-day"}", cool, night, view = StockClimateView.MORE)
        page("stock-climate-more-unknown", Readings(), offers = less, view = StockClimateView.MORE)
        page("stock-climate-drivers", cool, view = StockClimateView.DRIVERS)
    }

    /** The two programs of ten minutes: one that runs, one that waits for the climate to be on again; and the same keys in another look. */
    @Test fun programs() {
        val at = ClimatePrograms.clock
        try {
            ClimatePrograms.clock = { 200_000 }
            ClimatePrograms.setForPreview(ClimateProgram.State(ClimateProgram.Kind.WARM, since = 60_000))
            for (night in listOf(true, false)) page("stock-climate-more-warm${if (night) "" else "-day"}", cool, night, view = StockClimateView.MORE)
            fun others(name: String) {
                paparazzi.unsafeUpdateConfig(car(1080, 900))
                for (look in listOf(NovaLooks.Driftwood, NovaLooks.Ocean)) {
                    Themes.setForPreview(look, hour = 20f, night = true)
                    paparazzi.snapshot("climate-panel-$name-${look.name.lowercase()}") {
                        CompositionLocalProvider(LocalMotion provides false, androidx.compose.ui.platform.LocalInspectionMode provides true) {
                            NovaTheme { Box(Modifier.fillMaxSize().background(NovaColors.Deep).padding(24.dp)) { ClimateFullPanel(Readings(), fahrenheit = true) } }
                        }
                    }
                }
                paparazzi.unsafeUpdateConfig(car(960, 910))
            }
            others("warm")
            ClimatePrograms.setForPreview(ClimateProgram.State(ClimateProgram.Kind.CLEAR, since = 0, due = true))
            page("stock-climate-more-waits", cool, view = StockClimateView.MORE)
            ClimatePrograms.setForPreview(ClimateProgram.State())
            others("idle")
        } finally { ClimatePrograms.clock = at; ClimatePrograms.setForPreview(ClimateProgram.State()) }
    }

    /** Driftwood's own climate page: the key that saves this climate for the driver stands at their end of the first line. */
    @Test fun saveKeyInTheOtherLooks() {
        paparazzi.unsafeUpdateConfig(car(1080, 900)); Themes.setForPreview(NovaLooks.Driftwood, hour = 20f, night = true)
        for (right in listOf(false, true)) { side(right)
            paparazzi.snapshot("climate-save-key${if (right) "-rhd" else ""}") {
                CompositionLocalProvider(LocalMotion provides false, androidx.compose.ui.platform.LocalInspectionMode provides true) { NovaTheme { Box(Modifier.fillMaxSize().background(NovaColors.Deep).padding(24.dp)) { ClimateTitle() } } }
            }
        }
    }

    @Test fun smallCards() {
        paparazzi.unsafeUpdateConfig(car(800, 480))
        StockClimate.setForPreview(cool, offers = has)
        shot("stock-climate-small") { Card(cool, 760.dp, 400.dp) }
        shot("stock-climate-small-more") { Card(cool, 760.dp, 400.dp, StockClimateView.MORE) }
    }

    /** What is new is told once by name, wherever that is first, and kept: Home and the strip name their two, the page the others too. */
    @Test fun whatIsNewIsToldOnce() {
        val c = KeptSettings(paparazzi.context); val first = StockClimateNews.keys(has)
        org.junit.Assert.assertNull(StockClimateNews.take(c, first))
        org.junit.Assert.assertEquals("New, not tried in every car yet: Rear and the rear seats", StockClimateNews.take(c, has))
        org.junit.Assert.assertNull(StockClimateNews.take(c, has)); org.junit.Assert.assertNull(StockClimateNews.take(c, less))
    }

    @Test fun home() {
        paparazzi.unsafeUpdateConfig(car(1240, 610))
        for (night in listOf(true, false)) {
            StockClimate.setForPreview(cool.copy(sync = false, driverC = 21.0, passengerC = 28.0), offers = has)
            shot("stock-home-climate${if (night) "" else "-day"}", night) {
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    StockHomeClimateCard(Modifier.size(485.dp, 717.dp)) {}
                    StockHomeClimateCard(Modifier.size(485.dp, 560.dp)) {}
                    StockHomeClimateCard(Modifier.size(300.dp, 330.dp)) {}
                }
            }
        }
        StockClimate.setForPreview(cool, offers = has)
        shot("stock-home-climate-sync") { StockHomeClimateCard(Modifier.size(485.dp, 717.dp)) {} }
        // without the vehicle-data bridge: what is missing, and the way to the page that says what it needs
        shot("stock-home-climate-no-bridge") {
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                StockHomeClimateCard(Modifier.size(485.dp, 717.dp), bridge = false) {}
                StockHomeClimateCard(Modifier.size(300.dp, 330.dp), bridge = false) {}
            }
        }
        StockClimate.setForPreview(Readings(), offers = less)
        shot("stock-home-climate-less-unknown") { StockHomeClimateCard(Modifier.size(485.dp, 717.dp)) {} }
    }
}
