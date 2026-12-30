package org.oceanlive.nova.ui

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.viewinterop.AndroidView
import org.oceanlive.nova.icc.ClimateOverlay
import org.oceanlive.nova.icc.HeadUnit

/** Lab AVD only. Keep Android's display coordinates and the center screen's task intact. */
@Composable
internal fun LabCockpit(center: @Composable () -> Unit) {
    if (!HeadUnit.simulator()) { center(); return }
    // 0: the center screen alone, 1: with the driver display and the climate strip, 2: with the climate strip only, which
    // leaves the center screen about as tall as in the car
    val layout = labSetting("ocean_lab_stack", 1)
    val driver = layout == 1
    val strip = driver || layout == 2
    val ocean = labSetting("ocean_lab_face", 0) == 0
    val options = labSetting("ocean_lab_indicators", 0)
    Column(Modifier.fillMaxSize()) {
        if (driver) {
            Box(Modifier.fillMaxWidth().aspectRatio(1920f / 360f).background(Color.Black)) {
                ClusterApp(preview = true, lab = true, oceanOptions = options.takeIf { ocean })
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f).clipToBounds()) {
            // At the AVD's 128 dpi, the shorter Stock frame drops the car. Fit
            // the center content at 120 dpi without resizing the Android display.
            val native = LocalDensity.current
            val density = remember(driver, native) {
                if (driver) Density(native.density * 120f / 128f, native.fontScale) else native
            }
            CompositionLocalProvider(LocalDensity provides density) { center() }
        }
        if (strip) {
            AndroidView(factory = { ClimateOverlay.labStrip(it) },
                modifier = Modifier.fillMaxWidth().height(with(LocalDensity.current) { ClimateOverlay.VISIBLE.toDp() })
                    .clipToBounds().background(Color.Black))
        }
    }
}

@Composable
private fun labSetting(key: String, fallback: Int): Int {
    val resolver = LocalContext.current.contentResolver
    fun read() = Settings.Global.getInt(resolver, key, fallback)
    var value by remember(key) { mutableIntStateOf(read()) }
    DisposableEffect(resolver, key) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { value = read() }
        }
        resolver.registerContentObserver(Settings.Global.getUriFor(key), false, observer)
        value = read()
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return value
}
