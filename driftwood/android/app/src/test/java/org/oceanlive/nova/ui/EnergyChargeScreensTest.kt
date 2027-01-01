package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalInspectionMode
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import org.junit.*
import org.oceanlive.nova.car.*
import org.oceanlive.nova.cluster.Units
import java.time.*

class EnergyChargeScreensTest {
    @get:Rule val screen=Paparazzi(deviceConfig=DeviceConfig(screenWidth=953,screenHeight=2900,
        xdpi=128,ydpi=128,density=Density.create(128)),theme="android:Theme.Material.NoActionBar",useDeviceResolution=true)
    @After fun clearTheme() { Themes.setForPreview(NovaLooks.Ocean,night=false) }
    @Test fun calendarBins() {
        val today=LocalDate.of(2026,12,28)
        val zone=ZoneId.of("America/Los_Angeles")
        val rows=(0..400).map {
            val stamp=today.minusDays(it.toLong()).atStartOfDay(zone).toInstant().toEpochMilli()
            ChargeSession(stamp,stamp+3600000,10.0,peakKw=if(it%2==0)30.0 else 10.0,takenKwh=12.0,cost=3.5)
        }
        for(days in listOf(7,30,365,401)) {
            val (first,selected)=chargeDays(rows,if(days==401)"All recorded" else "$days days",today,zone)
            val bins=chargingBins(first,today,zone,selected,days>31,"Energy")
            Assert.assertEquals(days*12.0,bins.sumOf { it.value!! },.01)
            val mixed = selected.drop(1) + selected.first().copy(takenKwh=null)
            Assert.assertEquals(days*10.0,chargingBins(first,today,zone,mixed,days>31,"Energy").sumOf { it.value!! },.01)
            Assert.assertEquals(days*3.5,chargingBins(first,today,zone,selected,days>31,"Cost").sumOf { it.value!! },.01)
            Assert.assertTrue(chargingBins(first,today,zone,selected,days>31,"Efficiency").all { it.value!! in 83.3..83.4 })
        }
    }
    @Test fun previews() {
        val today=LocalDate.now()
        val zone=ZoneId.systemDefault()
        val now=today.atTime(20,30).atZone(zone).toInstant().toEpochMilli()
        val rates=ChargeRates(.29,.12,.34,.49,1380,360,ChargeSource.Home)
        fun sample(i:Int, fast:Boolean): ChargeSession {
            val to=if (i==0)71 else 80
            val from=32+i%12
            val kwh=1.04*(to-from)
            val supplied=kwh/(.89+.01*(i%6))
            val end=now-i*86400000L - if(i>0 && i%3==1 && i%2==1) 15*3600000L else 0L
            val power=(from..to).associate { it.toString() to if(fast) 151.0-(it-48).coerceAtLeast(0)*2.7+i%5 else 7.6+.25*kotlin.math.sin(it*.37+i) }
            val c=ChargeSession(end-(kwh/(if(fast)122.0 else 7.6)*3600000).toLong(),end,kwh,
                socStart=from.toDouble(),socEnd=to.toDouble(),peakKw=power.values.max(),takenKwh=supplied,
                detail=ChargeDetail(mapOf("Climate" to .35,"Conditioning" to 1.2,"Accessories" to .5,"Conversion" to .4,"Vehicle" to kwh),
                    21.0,28.0,power,location=if(fast)"Rest area" else "Home"))
            return rates.priced(c)
        }
        val sessions=(1..400 step 3).map {
            val session = sample(it,it%4==0)
            // One inferred overnight charge with neither a measured curve nor a known tariff.
            if (it == 4) session.copy(estimated=true,unseen=true,peakKw=0.0,takenKwh=null,
                cost=null,detail=ChargeDetail()) else session
        }
        val scenes = mutableListOf("Unplugged","AC","DC","Scheduled","Paused","Complete","Interrupted","Fault","Missing","Efficiency","Insights","Sessions","Rates","Session")
        for(period in listOf("7days","30days","365days","Allrecorded")) for(m in listOf("","Cost","Efficiency")) scenes.add(period+m)
        for (period in listOf("7days","365days","Allrecorded")) for(detail in listOf("Efficiency","Insights","Sessions","Session")) scenes.add(detail+period)
        for (look in listOf(NovaLooks.Stock,NovaLooks.Ocean)) {
            Themes.setForPreview(look,hour=20f,night=true)
            for(name in scenes) {
                val missing=name=="Missing"
                val dc=name=="DC"
                val plugged=name !in listOf("Unplugged","Missing")
                val active=if(name in listOf("AC","DC","Paused","Interrupted")) sample(0,dc) else null
                val charging=name=="AC" || dc
                val data=if(missing)EnergyData() else EnergyData(soc=if(name=="Complete")80.0 else 71.0,remaining=75.3,range=381.0,
                    volts=389.0,amps=if(dc)228.0 else 19.6,limit=80.0,plugged=plugged,
                    chargingKw=if(charging)active!!.detail.powerBySoc["71"] else null,minutes=if(charging)if(dc)8.0 else 82.0 else null,
                    added=active?.addedKwh,addedKm=if(active!=null)193.0 else null)
                val state=when(name) {
                    "Scheduled" -> "Scheduled · Starts at 11:00 PM"
                    "Complete" -> "Target reached"
                    "Paused" -> "Paused"
                    "Interrupted" -> "Power interrupted"
                    "Fault" -> "Charging error"
                    else -> null
                }
                val view=if(name.startsWith("Session")) ChargeView.Sessions else ChargeView.entries.find { name.startsWith(it.name) } ?: ChargeView.Main
                val period=listOf("7 days","30 days","365 days","All recorded").firstOrNull { name.contains(it.replace(" ","")) } ?: "30 days"
                val metric=when { name.endsWith("Cost")->"Cost";name.endsWith("Efficiency")->"Efficiency";else->"Energy" }
                if (look.stock) {
                    val (first, rows) = chargeDays(sessions,period,today,zone)
                    val monthly = period.contains("365") || period.startsWith("All")
                    val bins = chargingBins(first,today,zone,rows,monthly,metric)
                    val entries = org.json.JSONArray()
                    bins.forEachIndexed { i,b ->
                        val date=b.date.format(java.time.format.DateTimeFormatter.ofPattern(if(monthly)"MMM yyyy" else "MMM d"))
                        val value=b.value?.let { when(metric) {
                            "Cost" -> EnergyMoney(null).money(it)
                            "Efficiency" -> "%.1f%%".format(it)
                            else -> "%.1f kWh".format(it)
                        }} ?: "No reading"
                        entries.put(org.json.JSONArray().put((i+.5)/bins.size).put("$date  ·  $value"))
                    }
                    val power=org.json.JSONArray()
                    val curve=(if (name.startsWith("Session") && !name.startsWith("Sessions")) rows.first() else active)?.detail?.powerBySoc.orEmpty()
                    curve.entries.forEachIndexed { i,e ->
                        power.put(org.json.JSONArray().put(i.toDouble()/(curve.size-1)).put(e.key + "%  ·  " + "%.1f kW".format(e.value)))
                    }
                    println("CHARGE_PLOT $name "+org.json.JSONObject().put("bars",entries).put("power",power))
                }
                screen.snapshot((if(look.stock)"stock" else "ocean")+"Charging"+name) {
                    CompositionLocalProvider(LocalInspectionMode provides true) {
                        NovaTheme {
                            Column(Modifier.fillMaxSize().background(if(Stock.on)Stock.colours.ground else Color(0xff102634))) {
                                EnergyContent("Charging",{}, {},Units.MI,data,emptyList(),null,null,null,null,false,emptyList(),
                                    if(missing) emptyList() else sessions,true,initialHistory=period,
                                    chargingExample=ChargingExample(active,rates,view,metric,name.startsWith("Session") && !name.startsWith("Sessions"),state))
                            }
                        }
                    }
                }
            }
        }
    }
}
