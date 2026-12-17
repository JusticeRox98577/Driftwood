package org.oceanlive.nova

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.PowerState
import org.oceanlive.nova.link.Status
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.link.Why
import java.io.File
import kotlin.math.sin

/**
 * Demo mode: sample car data on the screens, for trying the app on a box with no Nova hardware (an
 * Android head unit, a tablet, the emulator). Labelled "Demo car" on screen. On by default when there is
 * no Nova supervisor UART; switched in Settings.
 *
 * Demo data only ever goes to the screens (Hub). The link service keeps its real state for everything
 * that acts (updates, flashing, power), and its car data is ignored while demo mode is on.
 */
object Demo {
    private val _on = MutableStateFlow(false)
    val on: StateFlow<Boolean> = _on.asStateFlow()

    @Volatile private var thread: Thread? = null

    /** Whether this box has the Nova supervisor's UART (i.e. it is a Nova). */
    fun hardwarePresent(context: Context): Boolean = File(Prefs(context).uart).exists()

    /** Reads the setting and starts or stops the sample data. Call once at start. */
    fun init(context: Context) {
        val p = Prefs(context)
        set(context, p.demo ?: !hardwarePresent(context), remember = false)
    }

    fun set(context: Context, enabled: Boolean, remember: Boolean = true) {
        if (remember) Prefs(context).demo = enabled
        if (_on.value == enabled && (thread != null) == enabled) return
        _on.value = enabled
        if (enabled) start() else stop()
    }

    /** For the screenshot tests: demo on or off without Settings or the sample thread. */
    internal fun setForPreview(enabled: Boolean) { _on.value = enabled }

    private fun start() {
        if (thread != null) return
        thread = Thread({
            val t0 = System.currentTimeMillis()
            while (_on.value) {
                val t = (System.currentTimeMillis() - t0) / 1000.0
                Hub.setState(sampleState(t))
                Hub.setSignals(sampleSignals(t))
                try { Thread.sleep(1000) } catch (_: InterruptedException) { break }
            }
        }, "nova-demo").apply { isDaemon = true; start() }
    }

    private fun stop() {
        thread?.interrupt()
        thread = null
        Hub.setState(NovaState())
        Hub.setSignals(emptyMap())
    }

    /** A parked Ocean, awake, with a healthy 12 V battery that wobbles a little. */
    fun sampleState(t: Double) = NovaState(
        linkUp = true, supervisorVersion = 1,
        status = Status(PowerState.RUN, true, Why.NONE, (12620 + 40 * sin(t / 7)).toInt(), 0x0F),
        vehicle = Vehicle(Gear.P, 0, true),
    )

    /** 78 % and about 214 mi, tires at 41/41 front and 36 (low)/40 rear, locked, 21 °C pack. */
    fun sampleSignals(t: Double) = mapOf(
        CarKeys.SOC to 78.0,
        CarKeys.RANGE_KM to 344.0,
        CarKeys.HV_TEMP to 21.0 + .5 * sin(t / 30),
        CarKeys.TIRE_FL to 283.0, CarKeys.TIRE_FR to 283.0,
        CarKeys.TIRE_RL to 248.0, CarKeys.TIRE_RR to 276.0,
        CarKeys.LOCKED to 1.0,
        CarKeys.OUTSIDE_C to 12.0,
    )
}
