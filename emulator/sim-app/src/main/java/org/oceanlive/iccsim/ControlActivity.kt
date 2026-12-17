package org.oceanlive.iccsim

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import org.oceanlive.iccsim.core.CarSim
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The simulator's control panel: gear, speed, battery, charging, outside temperature, windows and locks, the climate
 * state the bridge's clients have set, and a log of the commands received. A plain developer panel; it is not meant
 * to look like any screen in the car.
 */
class ControlActivity : Activity() {
    private lateinit var car: SimHub.Car
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var climate: TextView
    private lateinit var logView: TextView
    private val gearButtons = HashMap<CarSim.Gear, Button>()
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), 1)
        car = SimHub.get(this)
        SimService.start(this)
        setContentView(build())
    }

    override fun onResume() { super.onResume(); ui.post(refresh) }
    override fun onPause() { ui.removeCallbacks(refresh); super.onPause() }

    private val refresh = object : Runnable {
        override fun run() {
            update()
            ui.postDelayed(this, 500)
        }
    }

    // ---- layout ----

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun text(s: String, size: Float = 15f, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(Color.rgb(230, 230, 230))
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(6), 0, dp(2))
    }

    private fun section(title: String, parent: LinearLayout) = parent.addView(text(title, 18f, bold = true).apply {
        setTextColor(Color.rgb(120, 200, 255)); setPadding(0, dp(16), 0, dp(4))
    })

    private fun slider(parent: LinearLayout, label: String, min: Int, max: Int, start: Int, unit: String, onChange: (Int) -> Unit) {
        val t = text("$label: $start$unit")
        val bar = SeekBar(this).apply {
            this.max = max - min
            progress = (start - min).coerceIn(0, max - min)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    t.text = "$label: ${p + min}$unit"
                    if (fromUser) onChange(p + min)
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {}
            })
        }
        parent.addView(t); parent.addView(bar)
    }

    private fun toggle(parent: LinearLayout, label: String, start: Boolean, onChange: (Boolean) -> Unit) {
        parent.addView(Switch(this).apply {
            text = label; isChecked = start; textSize = 15f; setTextColor(Color.rgb(230, 230, 230))
            setPadding(0, dp(8), 0, dp(8))
            setOnCheckedChangeListener { _, on -> onChange(on) }
        })
    }

    private fun build(): View {
        val sim = car.sim
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(32))
        }
        col.addView(text("ICC simulator", 24f, bold = true))
        status = text("", 13f).apply { typeface = Typeface.MONOSPACE }
        col.addView(status)

        section("Drive", col)
        val gears = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (g in CarSim.Gear.entries) {
            val b = Button(this).apply {
                text = g.name; textSize = 20f
                setOnClickListener { sim.setGear(g); update() }
            }
            gearButtons[g] = b
            gears.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        col.addView(gears)
        slider(col, "Speed (moves only in D or R)", 0, 160, sim.targetSpeedKmh.toInt(), " km/h") { sim.setSpeed(it.toDouble()) }

        section("Battery", col)
        slider(col, "Battery", 0, 100, sim.soc.toInt(), " %") { sim.setSoc(it.toDouble()) }
        toggle(col, "Plugged in", sim.plugged) { sim.setPlugged(it) }
        toggle(col, "Charging (in P, up to the charge limit)", sim.charging) { sim.setCharging(it) }

        section("Outside", col)
        slider(col, "Outside temperature (drifts there)", -30, 45, sim.outsideTargetC.toInt(), " °C") { sim.setOutsideTarget(it.toDouble()) }

        section("Windows (% open)", col)
        val names = mapOf(
            CarSim.Window.FL to "Front left", CarSim.Window.FR to "Front right", CarSim.Window.RL to "Rear left",
            CarSim.Window.RR to "Rear right", CarSim.Window.QL to "Left quarter", CarSim.Window.QR to "Right quarter",
            CarSim.Window.TAILGATE to "Tailgate glass")
        for ((w, n) in names) slider(col, n, 0, 100, sim.windowOpenPct(w).toInt(), " %") { sim.setWindow(w, it.toDouble()) }

        section("Locks and body requests", col)
        toggle(col, "Locked", sim.locked) { sim.setLocked(it) }
        toggle(col, "Body requests act (windows, locks, California mode). Off = like the real car: accepted, nothing moves",
            sim.bodyRequestsAct) { sim.bodyRequestsAct = it }

        section("Climate (set through the bridge)", col)
        climate = text("", 14f).apply { typeface = Typeface.MONOSPACE }
        col.addView(climate)

        section("Commands received", col)
        col.addView(Button(this).apply { text = "Clear log"; setOnClickListener { car.log.clear(); update() } })
        logView = text("", 12f).apply { typeface = Typeface.MONOSPACE; gravity = Gravity.START }
        col.addView(logView)

        return ScrollView(this).apply {
            setBackgroundColor(Color.rgb(24, 26, 30))
            addView(col)
        }
    }

    // ---- refresh ----

    private fun role(r: String): String {
        val name = car.catalog.roles[r] ?: return "-"
        return car.store.get(name)?.text() ?: "-"
    }

    private fun update() {
        val server = SimService.server
        val bridge = when {
            server == null -> "starting"
            server.running -> "listening on 127.0.0.1:${BridgeServer.PORT}"
            else -> server.error ?: "stopped"
        }
        status.text = "bridge: $bridge\ncatalog: ${car.catalog.props.size} properties (${car.source})\n" +
            "commands: ${car.log.total}\n${car.sim.summary()}"
        for ((g, b) in gearButtons) b.alpha = if (g == car.sim.gear) 1f else 0.45f
        climate.text = listOf(
            "climate on" to "climate.on", "A/C" to "climate.ac", "AUTO" to "climate.auto", "recirculate" to "climate.recirc",
            "front defrost" to "climate.frontDefrost", "rear defrost" to "climate.rearDefrost", "wheel heat" to "climate.wheelHeat",
            "driver seat heat" to "climate.driverSeatHeat", "passenger seat heat" to "climate.passengerSeatHeat",
            "fan" to "climate.fan", "driver temp" to "climate.driverTempC", "passenger temp" to "climate.passengerTempC",
            "mute" to "audio.mute",
        ).joinToString("\n") { (label, r) -> "%-20s %s".format(label, role(r)) }
        logView.text = car.log.snapshot().asReversed().take(120).joinToString("\n") {
            "${timeFmt.format(Date(it.atMs))}  ${it.command}  ->  ${it.reply}"
        }
    }
}
