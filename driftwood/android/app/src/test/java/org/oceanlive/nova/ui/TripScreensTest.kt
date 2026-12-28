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
class TripScreensTest {
    @get:Rule val screen = Paparazzi(deviceConfig = DeviceConfig(screenWidth=953,screenHeight=2400,
        xdpi=128,ydpi=128,density=Density.create(128)),theme="android:Theme.Material.NoActionBar",useDeviceResolution=true)
    @After fun clearTheme() { Themes.setForPreview(NovaLooks.Ocean,night=false) }
    @Test fun periodsAndDetails() {
        val now=System.currentTimeMillis()
        val day=86400000L
        val today=LocalDate.now()
        val measuredTrips=(0..399).filter { it%7!=2 }.map { i ->
            val end=now-i*day
            val km=20.0+(i*17)%34
            Trip(end-1800000,end,km,true,km*(.205+i%5*.019),km*.039,80.0,73.0,12.0+i%16,
                mapOf("Driving" to km*.18, "Climate" to km*.02, "Conditioning" to km*.01, "Accessories" to km*.005))
        }
        // Include an older drive without power telemetry in the coverage examples.
        val mixedTrips = measuredTrips.mapIndexed { index, t ->
            if (index == 3) t.copy(usedKwh=0.0,regenKwh=0.0,counterDeltas=emptyMap()) else t
        }
        val charges=(0..14).map { i ->
            val end=now-(3+i*4)*day
            ChargeSession(end-7200000,end,22.0+i%7,cost=4.0+i%4)
        }
        val live=EnergyData(soc=71.0,remaining=75.3,temperature=25.5,range=381.0,aux=13.8,
            health=V12Health.Ok,limit=80.0,plugged=true,chargingKw=7.2,minutes=82.0,added=13.8)
        val draw=(0..30).map { it*2.0 to 8+18*kotlin.math.sin(it*.63) }
        val periods=listOf("This drive","Since charge","7 days","30 days","365 days","All recorded","Trip A","Trip B")
        val scenarios=mutableListOf("Now","Arrival","Regen","Stopped","Missing","Range","RangeDetails","RangeMetric",
            "RangeLearning","RangeDrive","RangeWaiting","RangeMissing","TripsMissing","TripsMetric","TripsMetricDistance","ChargingMissing","SolarSkyMissing")
        for (period in periods) {
            val name=period.replace(" ","")
            scenarios+="Trips$name"
            if(period!="This drive") scenarios+="Trips${name}Distance"
        }
        for (section in TripSection.entries.drop(1)) {
            for (period in periods) scenarios+="Trips"+section.name+period.replace(" ","")
        }
        for (period in listOf("Today","7days","30days","365days","Allrecorded")) {
            scenarios+="SolarSky$period"
            if(period!="Today") scenarios+="Charging$period"
        }
        scenarios += "SolarSkyInsights"
        for (key in listOf("7days","30days","365days","Allrecorded")) scenarios+="SolarSky"+key+"Range"
        for (look in listOf(NovaLooks.Stock,NovaLooks.Ocean)) {
            Themes.setForPreview(look,hour=20f,night=true)
            for (name in scenarios) {
                val page=listOf("Trips","Range","Charging","SolarSky").firstOrNull { name.startsWith(it) } ?: "Now"
                val trips = if (page == "Trips") mixedTrips else measuredTrips
                val missing=name.endsWith("Missing")
                val units=if(name.contains("Metric")) Units.KM else Units.MI
                val current=name.endsWith("Thisdrive")
                val period=periods.firstOrNull { name.endsWith(it.replace(" ","")) || name.endsWith(it.replace(" ","")+"Distance") }
                val reading=EnergyReading(TripSample(now),if(name=="Regen")-.15 else .214,
                    (0..10).map { ChargePoint(it*3.86,80-it*.9) },null,0,draw.map { it.first*.42 to it.second*.009+.22 })
                val forecast=Forecast(if(name=="RangeLearning") null else 344.0,cruiseTargets.getValue(units).mapIndexed { i,v ->
                    Cruise(v,if(i==1) null else 430.0-i*44,v*.3,if(i==1) 1 else 3)
                },10.0)
                // Export only the synthetic samples behind the screenshot for the interactive comparison.
                if (look.stock && name.startsWith("Trips") && (period != null || name.startsWith("TripsMetric")) &&
                    TripSection.entries.none { name.startsWith("Trips"+it.name) }) {
                    val distances = name.endsWith("Distance")
                    val points = reading.consumption
                    val buckets = tripWindow(trips, today, java.time.ZoneId.systemDefault(), period ?: "7 days",
                        charges.maxOf { it.end }).buckets
                    val positions = if (current) drivePositions(points) else List(buckets.size) { tickFraction(it, buckets.size, true) }
                    val items = org.json.JSONArray()
                    for ((i, x) in positions.withIndex()) {
                        val label = if (current) "%.1f %s".format(units.distance(points[i].first), units.distance)
                            else buckets[i].day.format(java.time.format.DateTimeFormatter.ofPattern(
                                if (period == "365 days" || period == "All recorded" || period?.startsWith("Trip ") == true) "MMM yyyy" else "MMM d"))
                        val value = if (distances) "%.1f %s".format(units.distance(buckets[i].km), units.distance)
                            else (if (current) points[i].second else buckets[i].efficiency)?.let {
                                "%.3f kWh/%s".format(units.whPer(it),units.distance)
                            } ?: "No reading"
                        items.put(org.json.JSONArray().put(x.toDouble()).put("$label  ·  $value"))
                    }
                    println("TRIP_CHART $name $items")
                }
                val outlook=when(name) {
                    "Range","RangeMetric","RangeDetails" -> exampleOutlook(units==Units.KM)
                    "RangeWaiting" -> OutlookState(reason="Waiting for the route distance.")
                    else -> OutlookState()
                }
                val solar=if(missing) SolarReport() else SolarReport(watts=186.0,lifetimeKwh=587.3,yearKwh=204.0,
                    days=(0..419).associate { today.minusDays(it.toLong()) to 1.3-it%9*.1 },
                    hours=listOf(0,0,0,0,0,0,0,12,54,103,155,196,226,248,207,186).mapIndexed { h,v -> h to v.toDouble() }.toMap(),
                    typical=listOf(0,0,0,0,0,0,0,15,51,90,125,153,184,192,188,165,119,77,26,3,0,0,0,0).mapIndexed { h,v -> h to v.toDouble() }.toMap(),
                    peak=780 to 248.0,recordW=276.0)
                val solarPeriod = listOf("Today","7 days","30 days","365 days","All recorded","Insights").firstOrNull {
                    name.startsWith("SolarSky"+it.replace(" ",""))
                } ?: "Today"
                if (look.stock && page == "SolarSky" && !missing && solarPeriod != "Insights") {
                    val items = org.json.JSONArray()
                    if (solarPeriod == "Today") {
                        fun w(v: Double?) = v?.let { "%.0f W".format(it) } ?: "—"
                        for (i in 0..23) items.put(org.json.JSONArray().put(i/24.0)
                            .put("${solarClock(i)}    Today ${w(solar.hours[i])}    Typical ${w(solar.typical[i])}"))
                    } else {
                        val count = solarPeriod.substringBefore(" ").toIntOrNull()
                        val bins = solarBins(solar.days,today,count)
                        val fmt = java.time.format.DateTimeFormatter.ofPattern(if (count == null || count >= 365) "MMM yy" else "MMM d")
                        val recent = trips.filter { it.start >= today.minusDays(29).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() }
                        val factor = units.distance(recent.sumOf { it.distanceKm } / recent.sumOf { it.netKwh })
                        bins.forEachIndexed { i,(date,value) ->
                            val v = value?.let { if (name.endsWith("Range")) "%.2f mi".format(it*factor) else "%.2f kWh".format(it) } ?: "—"
                            items.put(org.json.JSONArray().put((i+.5)/bins.size).put(date.format(fmt)+"   "+v))
                        }
                    }
                    println("SOLAR_PLOT $name $items")
                }
                screen.snapshot((if(look.stock)"stock" else "ocean")+name) {
                    CompositionLocalProvider(LocalInspectionMode provides true) {
                        NovaTheme {
                            Column(Modifier.fillMaxSize().background(if(Stock.on) Stock.colours.ground else Color(0xff102634))) {
                                EnergyContent(page,{}, {},units,if(missing) EnergyData() else live,
                                    if(missing) emptyList() else draw,if(missing||name=="Stopped")null else reading,
                                    if(missing)null else forecast,null,if(name=="Arrival")38.0 else null,false,
                                    if(missing)emptyList() else trips,if (missing) emptyList() else charges,true,outlook=outlook,
                                    effects=if(missing)null else drivingEffects(75.3,344.0,4.0,units,org.oceanlive.nova.route.EnergyParams.PRIOR),
                                    tripSection=TripSection.entries.find { name.startsWith("Trips"+it.name) } ?: TripSection.Summary,
                                    tripPeriod=when(period) { "Trip A"->"a";"Trip B"->"b";else->period },
                                    tripDistance=name.endsWith("Distance"),sampleRate=if(missing)null else .16,
                                    sampleDrive=if(current) LiveRecording(true,now-1800000,25.2,5.4,4.0,71.0,drawn=6.6,recovered=1.2, counterDeltas=mapOf("Driving" to 5.4,"Climate" to .7,"Conditioning" to .2,"Accessories" to .3)) else null,
                                    solar=solar,initialHistory=if (page=="SolarSky") solarPeriod + (if(name.endsWith("Range")) "Range" else "") else period,
                                    showExplanation=name=="RangeDetails")
                            }
                        }
                    }
                }
            }
        }
    }
}
