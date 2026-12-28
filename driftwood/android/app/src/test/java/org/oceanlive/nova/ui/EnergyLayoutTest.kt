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
    @get:Rule val screen = Paparazzi(deviceConfig = DeviceConfig(screenWidth = 953, screenHeight = 1750,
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

    @Test fun distanceTicksFollowUnitsAndTripOffsets() {
        check(distanceLabels(0.0, 24 * Units.KM_PER_MI, Units.MI, 4).map { it.substringBefore(' ') }
            .take(4) == listOf("0", "6", "12", "18"))
        check(distanceLabels(2.0, 14.0, Units.KM, 3).take(3) == listOf("2 km", "6 km", "10 km"))
        check(distanceLabels(0.0, .5, Units.MI, 4).distinct().size == 5)
    }

    @Test fun temperatureGuideAndLearningLabels() {
        check(packSpread(EnergyData(cold = 20.0, hot = 25.0)) == 5.0)
        check(packSpread(EnergyData(cold = 22.0, hot = 21.0)) == null)
        check(packSpread(EnergyData()) == null)
        check(temperaturePosition(15.0) == .3f && temperaturePosition(35.0) == .7f)
        check(temperaturePosition(-12.0) == 0f && temperaturePosition(75.0) == 1f)
        check(packBand(Double.NaN) == null)
        check(packBand(14.9) == PackBand.Cool)
        check(packBand(15.0) == PackBand.Normal)
        check(packBand(35.0) == PackBand.Normal)
        check(packBand(35.1) == PackBand.Warm)
        check(Cruise(65, null, CRUISE_MIN_KM / 2, 1).learningLabel() == "Learning · 50%")
        check(Cruise(65, null, CRUISE_MIN_KM, 1).learningLabel() == "Needs a second drive")
        check(Cruise(65, null, CRUISE_MIN_KM, 2).learningLabel() == "Range unavailable")
    }

    @Test fun auxDetails() {
        val now = java.time.LocalDateTime.of(2026,12,28,11,4).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val hour = 3600000L
        val points = (0..4320).map { index ->
            val ago = index * 10
            val minute = ago % 1440
            val v = when {
                minute < 60 || minute in 610..690 || minute in 780..870 || minute in 1200..1230 -> 13.8
                else -> 12.27 + minute % 600 * .0006
            }
            AuxPoint(now - ago * 60000L, v, if (v >= 13) V12Kind.Charging else V12Kind.Resting)
        }.reversed()
        for (look in listOf(NovaLooks.Stock, NovaLooks.Ocean)) {
            Themes.setForPreview(look, hour = 20f, night = true)
            for (origin in listOf("Now", "Battery")) for (days in listOf(1,7,30,0,-1)) {
                val s = when (days) {
                    0 -> V12UiState()
                    -1 -> V12UiState(V12Verdict(V12Health.Weak, 11.9, now-hour, 10.9), 12.0, V12Kind.Loaded, now)
                    else -> V12UiState(V12Verdict(V12Health.Ok, 12.41, now-hour, 11.96), 13.8, V12Kind.Charging, now)
                }
                val history = if (days == 0) AuxSnapshot(emptyList(), null) else
                    AuxSnapshot(points.dropLast(1) + AuxPoint(now, s.lastVolts!!, s.lastKind), AuxPark(now-9*hour, now-hour, 12.65, 12.41))
                screen.snapshot((if (look.stock) "stock" else "ocean") + (if (origin == "Now") "NowAux" else "Aux") + when(days) { 0 -> "Missing"; -1 -> "Weak"; else -> days.toString() }) {
                    CompositionLocalProvider(LocalInspectionMode provides true) {
                        NovaTheme {
                            Column(Modifier.fillMaxSize().background(if (Stock.on) Stock.colours.ground else Color(0xff102634))) {
                                EnergyAuxPage(s, history, now, if (days == 0) null else "The car reads ${s.lastVolts} V",
                                    true, {}, {}, {}, {}, days.coerceAtLeast(1), origin)
                            }
                        }
                    }
                }
            }
        }
    }

    @Test fun batteryOverview() {
        val readings = EnergyData(soc = 71.0, remaining = 75.3, volts = 387.0, temperature = 25.5,
            amps = 75.1, aux = 13.8, health = V12Health.Ok, minimum = 3.902, maximum = 3.920,
            spread = 18.0, cold = 23.0, hot = 28.0, coolant = 25.0)
        val charges = listOf(20.4, 20.5, 20.6).mapIndexed { i, kwh ->
            ChargeSession(i * 86400000L, i * 86400000L + 7200000L, kwh, socStart = 45.0, socEnd = 65.0)
        }
        val parking = (0..2).map { ParkObservation(1798455600000L - it * 86400000L, 6600000L, .108 + it * .02) }
        for (look in listOf(NovaLooks.Stock, NovaLooks.Ocean)) {
            Themes.setForPreview(look, hour = 20f, night = true)
            for (scene in listOf("Overview", "Missing", "Warning", "Pack", "Thermal", "Parked", "ThermalNow", "ThermalAverage")) {
                val missing = scene == "Missing"
                val live = when (scene) {
                    "ThermalAverage" -> readings.copy(temperature = 39.0, cold = null, hot = null)
                    "Missing" -> EnergyData()
                    "Warning" -> readings.copy(soc = 9.0, remaining = 9.4, temperature = 40.0, aux = 11.7, health = V12Health.Critical)
                    else -> readings
                }
                screen.snapshot((if (look.stock) "stock" else "ocean") + "Battery" + scene) {
                    CompositionLocalProvider(LocalInspectionMode provides true) {
                        NovaTheme {
                            Column(Modifier.fillMaxSize().background(if (Stock.on) Stock.colours.ground else Color(0xff102634))) {
                                EnergyContent(if (scene == "ThermalNow") "Now" else "Battery", {}, {}, Units.MI, live, emptyList(), null, null, null,
                                    null, false, emptyList(), if (missing) emptyList() else charges, true,
                                    initialSection = if (scene.startsWith("Thermal")) BatterySection.Thermal else BatterySection.entries.firstOrNull { it.name == scene } ?: BatterySection.Overview,
                                    parking = if (missing) emptyList() else parking)
                            }
                        }
                    }
                }
            }
        }
    }

    @Test fun dashboard() {
        val live = EnergyData(soc = 71.0, range = 381.0, remaining = 75.3, volts = 387.0,
            temperature = 25.5, amps = 75.1, aux = 13.8, health = V12Health.Ok, minimum = 3.902, maximum = 3.920,
            spread = 18.0, cold = 23.0, hot = 28.0, limit = 80.0, plugged = false)
        val draw = (0..30).map { it*2.0 to 8 + 18*kotlin.math.sin(it*.63) }
        val reading = EnergyReading(TripSample(0), .225, (0..10).map { ChargePoint(it*3.86,80-it*.9) }, .4, 110)
        val forecast = Forecast(344.0, listOf(
            Cruise(45, null, 8.0, 1), Cruise(55, null, 19.0, 1),
            Cruise(65, 390.0, 52.0, 2), Cruise(75, 320.0, 52.0, 2)
        ))
        val now = System.currentTimeMillis()
        val days = (0..6).map { now-it*86400000L }
        val trips = days.mapIndexed { i, t -> Trip(t-2400000,t,30+i*2.0,true,9.2,1.6) }
        val charges = days.mapIndexed { i, t -> ChargeSession(t-600000,t,10+i*4.0) }
        val date = LocalDate.now()
        for (look in listOf(NovaLooks.Stock, NovaLooks.Ocean)) {
            Themes.setForPreview(look, hour = 20f, night = true)
            for (page in listOf("Now","Arrival","Stopped","Missing","Range","Outlook","Trips","Battery","Charging","SolarSky")) {
                screen.snapshot((if (look.stock) "stock" else "ocean") + page) {
                    CompositionLocalProvider(LocalInspectionMode provides true) {
                        NovaTheme {
                            Column(Modifier.fillMaxSize().background(if (Stock.on) Stock.colours.ground else Color(0xff102634)),
                                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                if (page == "SolarSky") SolarCards(trips, Units.MI, tile, energyInk, energyQuiet, date,
                                    SolarReport(watts = 186.0, lifetimeKwh = 587.3, days = (0..6).associate { date.minusDays(it.toLong()) to 1.3-it*.1 }))
                                else EnergyContent(if (page in listOf("Stopped", "Missing", "Arrival")) "Now" else if (page == "Outlook") "Range" else page, {}, {}, Units.MI,
                                    if (page == "Missing") EnergyData() else live,
                                    if (page == "Missing") emptyList() else draw,
                                    if (page == "Stopped" || page == "Missing") null else reading, if (page == "Missing") Forecast(null, emptyList(), 12.0) else forecast, null,
                                    if (page == "Arrival") 38.0 else null, false, trips, charges, true,
                                    outlook = if (page == "Outlook") exampleOutlook() else OutlookState(),
                                    effects = drivingEffects(75.3,344.0,4.0,Units.MI,org.oceanlive.nova.route.EnergyParams.PRIOR))
                            }
                        }
                    }
                }
            }
        }
    }
}
