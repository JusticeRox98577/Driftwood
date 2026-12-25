package org.oceanlive.nova.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.icc.OpenWatch
import org.oceanlive.nova.icc.ParkSensors
import org.oceanlive.nova.icc.StockClimate

/*
 * The Stock look's own readings of the car for its screens: the climate page, the airbag mark, the parking sensors, and
 * what is open while a car page is in front.
 * Each is read only while the part that shows it is composed, in front (ON_START to ON_STOP) and the screen is lit.
 */

/** Holds a handle of [subscribe] while the page is in front and the screen is lit; both are told on the main thread. */
internal class WhileSeen(private val subscribe: () -> AutoCloseable) {
    private var handle: AutoCloseable? = null
    var front = false
        set(v) { field = v; follow() }
    var lit = true
        set(v) { field = v; follow() }

    private fun follow() {
        if (front && lit) { if (handle == null) handle = subscribe() }
        else { handle?.close(); handle = null }
    }
}

/**
 * Reads while this is composed, the screen in front and lit. The screen is asked by itself: the floating window
 * (icc/DriveOverlay.kt) has no "stopped" when it goes dark, and nothing is read for a dark screen.
 */
@Composable
private fun WatchCar(preview: Boolean, subscribe: () -> AutoCloseable) {
    if (preview || LocalInspectionMode.current) return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val app = LocalContext.current.applicationContext
    DisposableEffect(lifecycle) {
        val seen = WhileSeen(subscribe)
        seen.lit = (app.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive != false
        val screen = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) { seen.lit = i?.action != Intent.ACTION_SCREEN_OFF }
        }
        val told = runCatching { app.registerReceiver(screen, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) }) }.isSuccess
        // addObserver replays the events up to the current state: already started subscribes right away
        val watch = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> seen.front = true
                Lifecycle.Event.ON_STOP -> seen.front = false
                else -> {}
            }
        }
        lifecycle.addObserver(watch)
        onDispose {
            lifecycle.removeObserver(watch)
            if (told) runCatching { app.unregisterReceiver(screen) }
            seen.front = false
        }
    }
}

/** The stock climate page's readings (icc/StockClimate.kt): the car's own, null where it wasn't read, is old, or isn't to be shown yet ([StockClimate.shown]). */
@Composable
fun rememberStockClimate(): StockClimate.Readings {
    WatchCar(StockClimate.previewing) { StockClimate.subscribe() }
    val r by StockClimate.readings.collectAsState()
    return remember(r) { StockClimate.shown(r, StockClimate.offers) }
}

/**
 * The passenger airbag mark: true ON, false OFF, null: show nothing (not read, old, not offered in this build, or not
 * confirmed yet and the owner's new car controls switched off: StockClimate.showsAirbag).
 */
@Composable
fun rememberAirbag(): Boolean? {
    val switchOn by OwnerPreview.newControlsSwitch.collectAsState()
    if (!StockClimate.showsAirbag(StockClimate.offers.airbag, switchOn || StockClimate.previewing)) return null
    WatchCar(StockClimate.previewing) { StockClimate.subscribeAirbag() }
    val on by StockClimate.airbag.collectAsState()
    return on
}

/** The parking sensors with something near them, each with its zone (1 the nearest); empty: draw nothing. */
@Composable
fun rememberParkSensors(): Map<ParkSensors.Sensor, Int> {
    WatchCar(ParkSensors.previewing) { ParkSensors.subscribe() }
    val z by ParkSensors.zones.collectAsState()
    return z
}

/** Reads what is open every 2 s while a page that shows it large is in front ([rememberOpen] has the readings; every look's Car page). */
@Composable
internal fun WatchOpen() { WatchCar(openPreview != null) { OpenWatch.subscribe() } }
