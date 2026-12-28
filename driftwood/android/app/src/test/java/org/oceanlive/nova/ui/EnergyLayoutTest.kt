package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import org.junit.Rule
import org.junit.Test
import org.junit.After
import org.oceanlive.nova.car.*
import org.oceanlive.nova.cluster.Units
import java.time.LocalDate
import org.oceanlive.nova.media.Media
import org.oceanlive.nova.media.NowPlaying

class EnergyLayoutTest {
    @get:Rule val screen = Paparazzi(deviceConfig = DeviceConfig(screenWidth = 953, screenHeight = 1125,
        xdpi = 128, ydpi = 128, density = Density.create(128)), theme = "android:Theme.Material.NoActionBar", useDeviceResolution = true)

    @After fun clearTheme() { Media.setForPreview(null, allowed = false); Themes.setForPreview(NovaLooks.Ocean, night = false) }

    @Test fun wrappedSong() {
        Themes.setForPreview(NovaLooks.Stock, hour = 20f, night = true)
        Media.setForPreview(NowPlaying("A long song title that wraps across two lines on the music screen",
            "Test artist", "Music", "com.example.music", true, 84000, 0, 1f, 221000, null), allowed = true)
        screen.snapshot("wrappedSong") {
            CompositionLocalProvider(LocalInspectionMode provides true) {
                NovaTheme { StockMediaPage(Modifier.fillMaxSize().background(Stock.colours.ground)) }
            }
        }
    }

    @Test fun chartHistoryKeepsGapsAndBoundsMemory() {
        var points = emptyList<Pair<Double, Double>>()
        for (i in 0..60) points = powerWindow(points, i * 2.0, -20.0)
        points = powerWindow(points, 122.0, null)
        points = powerWindow(points, 124.0, 0.0)
        check(points.size <= 35 && points.first().first >= 59)
        check(points.takeLast(3).map { it.second }.let { it[0] == 20.0 && it[1].isNaN() && it[2] == 0.0 })
        check(powerScale(45.0) == 50)
    }

    @Test fun dashboard() {
        val live = EnergyData(soc = 71.0, range = 381.0, remaining = 75.3, capacity = 106.0, volts = 387.0,
            temperature = 25.5, amps = 75.1, aux = 13.8, health = V12Health.Ok, minimum = 3.902, maximum = 3.920,
            spread = 18.0, cold = 23.0, hot = 28.0, limit = 80.0, plugged = false)
        val draw = (0..30).map { it*2.0 to 8 + 18*kotlin.math.sin(it*.63) }
        val reading = EnergyReading(TripSample(0), .225, (0..10).map { ChargePoint(it*3.86,80-it*.9) }, .4, 110)
        val forecast = Forecast(344.0, (0..3).map { Cruise(45+it*10,530-it*70.0,52.0) })
        val now = System.currentTimeMillis()
        val days = (0..6).map { now-it*86400000L }
        val trips = days.mapIndexed { i, t -> Trip(t-2400000,t,30+i*2.0,true,9.2,1.6) }
        val charges = days.mapIndexed { i, t -> ChargeSession(t-600000,t,10+i*4.0) }
        val date = LocalDate.now()
        for (look in listOf(NovaLooks.Stock, NovaLooks.Ocean)) {
            Themes.setForPreview(look, hour = 20f, night = true)
            for (page in listOf("Now","Arrival","Stopped","Missing","Range","Trips","Battery","Charging","SolarSky")) {
                screen.snapshot((if (look.stock) "stock" else "ocean") + page) {
                    CompositionLocalProvider(LocalInspectionMode provides true) {
                        NovaTheme {
                            Column(Modifier.fillMaxSize().background(if (Stock.on) Stock.colours.ground else Color(0xff102634)),
                                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                if (page == "SolarSky") SolarCards(trips, Units.MI, tile, energyInk, energyQuiet, date,
                                    SolarReport(watts = 186.0, lifetimeKwh = 587.3, days = (0..6).associate { date.minusDays(it.toLong()) to 1.3-it*.1 }))
                                else EnergyContent(if (page in listOf("Stopped", "Missing", "Arrival")) "Now" else page, {}, {}, Units.MI,
                                    if (page == "Missing") EnergyData() else live,
                                    if (page == "Missing") emptyList() else draw,
                                    if (page == "Stopped" || page == "Missing") null else reading, if (page == "Missing") Forecast(null, emptyList(), 12.0) else forecast, null,
                                    if (page == "Arrival" || page == "Range") 38.0 else null, false, trips, charges, true)
                            }
                        }
                    }
                }
            }
        }
    }
}
