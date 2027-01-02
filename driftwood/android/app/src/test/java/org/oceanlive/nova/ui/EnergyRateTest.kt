package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import org.junit.*
import org.oceanlive.nova.car.ChargeRates
import org.oceanlive.nova.car.ChargeSource

class EnergyRateTest {
    @get:Rule val screen = Paparazzi(deviceConfig = DeviceConfig(screenWidth=953,screenHeight=1400,
        xdpi=128,ydpi=128,density=Density.create(128)),theme="android:Theme.Material.NoActionBar",useDeviceResolution=true)
    @After fun clearTheme() { Themes.setForPreview(NovaLooks.Ocean,night=false) }

    @Test fun priceInput() {
        fun type(keys: String) = keys.fold("",::priceKey)
        Assert.assertEquals("0.125", type(".12.6⌫5"))
        Assert.assertEquals("0", type("⌫0"))
        Assert.assertEquals("12345678", type("123456789"))
        Assert.assertNull(TripText.parsePrice(type("1⌫")))
    }

    @Test fun ratesAndPanelKeypad() {
        Themes.setForPreview(NovaLooks.Stock,hour=20f,night=true)
        for (dialog in listOf(false,true)) screen.snapshot(if(dialog)"ratePad" else "rateCards") {
            CompositionLocalProvider(LocalInspectionMode provides true) {
                NovaTheme {
                    Box(Modifier.fillMaxSize().background(Stock.colours.ground)) {
                        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            RateSettings(ChargeRates(.29,.12,null,.49,1380,360,ChargeSource.Home)) {}
                        }
                        if (dialog) Box(Modifier.fillMaxWidth().height(660.dp)) {
                            EnergyKeypad("Home off-peak per kWh",.12,{},{})
                        }
                    }
                }
            }
        }
    }
}
