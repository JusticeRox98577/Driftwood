package org.oceanlive.nova.icc

import android.content.Context
import androidx.compose.ui.graphics.toArgb
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Display
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.oceanlive.nova.ui.DockShortcuts
import org.oceanlive.nova.ui.DockShortcutsStore
import org.oceanlive.nova.ui.ShortcutId
import org.oceanlive.nova.ui.ShortcutPlace
import org.oceanlive.nova.ui.StripActions
import org.oceanlive.nova.ui.StripHost
import org.oceanlive.nova.ui.StripStates
import org.oceanlive.nova.ui.Tab
import kotlin.concurrent.thread

/**
 * Nova's own climate strip, drawn over Fisker's on the climate display (display 1, 1280 x 400) with a swap
 * button in the middle:
 *  - Nova mode: Nova's strip covers Fisker's. Its buttons press Fisker's buttons underneath: for each press the
 *    overlay lets touches through for a moment, a tap is written to the strip's touch device (ClimateStrip),
 *    then it takes touches again.
 *  - Fisker mode: only the small swap button stays, in the middle; every other touch goes to Fisker's strip.
 * The Air page shows and steps the set temperatures and the fan through the owner's VHAL bridge (the same steps as
 * the car's rockers, icc/CarButtonsRunner.kt); without the bridge it shows them as not known.
 *
 * Nova mode has three pages (icc/ClimatePages.kt), swiped left or right or switched with the page switch beside the
 * swap button (a tap: easier while driving, it goes round the pages):
 *  1. Climate: Fisker's buttons, pressed underneath, and Recirculation through the VHAL bridge (writeClimate).
 *  2. Heat: seat heat, steering-wheel heat (writeClimate) and A/C (Fisker's A/C toggle, pressed underneath). Their
 *     state is read once when the page shows and after each tap (VhalBridge.read of VhalProps entries only), or taken
 *     from the live readings while Driftwood's own screens poll them; not read, a button is drawn neutral.
 *  3. Air: driver and passenger temperature, cooler and warmer (ClimateControl.setTemp: Park only, WriteRules.checkProp),
 *     and the fan, slower and faster (writeClimate FAN), with the readings (ECC_DRVRTSETSTS, ECC_PASSTSETSTS, ECC_WINDSPDSTS) on the buttons.
 *  4. Shortcuts: Climate AUTO and the owner's shortcuts, the same list and rules as Settings, Dock shortcuts and the
 *     dock's strip (ui/DockStripLogic.kt; their actions are ui/DockStrip.kt StripActions). What taps through Fisker's
 *     screens runs in Park only (an unknown gear is not Park), FiPilot only opens its page, and anything that opens an
 *     activity opens it on the main screen (display 0), never here. Messages show on the strip for a few seconds.
 * The windows here come from a display context (createDisplayContext) for the climate display.
 */
object ClimateOverlay {
    enum class Mode { NOVA, FISKER }

    /** Only the top of the climate display shows (and only it takes touches): about 66 of its 400 rows. */
    const val VISIBLE = ClimatePages.Sizes.STRIP_H

    private val main = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var strip: View? = null
    private var stripLp: WindowManager.LayoutParams? = null
    private var swap: View? = null
    private var appContext: Context? = null
    /** The strip's frame: its page is drawn inside, so a page change or a refresh doesn't touch the window. */
    private var frame: FrameLayout? = null
    /** The page shown in Nova mode (ClimatePages.CLIMATE or SHORTCUTS); the Climate page after a restart. */
    private var page = ClimatePages.CLIMATE
    /** The switches the Shortcuts page shows (Do not disturb, driver display, dashcam), polled while it shows. */
    private var states = StripStates()
    /** What the Shortcuts page was drawn from, to redraw it only when something changed. */
    private var drawnFrom: Any? = null
    private var note: TextView? = null
    /** The climate states the Climate and Heat pages show (null: not read); seat levels are the last sent from here. */
    @Volatile private var recircOn: Boolean? = null
    @Volatile private var wheelOn: Boolean? = null
    /** The Air page's readings (null: not read): set temperatures (°C) and the fan level (0..7). */
    @Volatile private var driverT: Double? = null
    @Volatile private var passengerT: Double? = null
    @Volatile private var fanLevel: Int? = null
    private val seatLevel = HashMap<Boolean, Int>()
    @Volatile private var sending = false
    private val hideNote = Runnable { note?.visibility = View.GONE }
    private val poll = object : Runnable {
        override fun run() {
            val c = appContext ?: return
            if (frame == null || page != ClimatePages.SHORTCUTS) return
            thread(name = "climate-strip-states", isDaemon = true) {
                val st = runCatching { org.oceanlive.nova.ui.readStates(c) }.getOrNull()
                main.post { if (st != null) states = st; refresh() }
            }
            main.postDelayed(this, 2000)
        }
    }

    private fun prefs(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)
    fun enabled(c: Context) = prefs(c).getBoolean("climateStrip", true)
    fun setEnabled(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean("climateStrip", on).apply()
        if (on) start(c) else stop()
    }

    private val shownState = MutableStateFlow(false)
    /**
     * Whether the strip is really up on the climate display now (its window added), not just switched on: no display 1,
     * no overlay permission or a failed addView leave it false. The dock's own strip is off by default only while this
     * is true (ClimatePages.dockStripOn), so the shortcuts are never on no screen at all.
     */
    val shown: StateFlow<Boolean> get() = shownState
    fun mode(c: Context) = runCatching { Mode.valueOf(prefs(c).getString("climateStripMode", "NOVA")!!) }.getOrDefault(Mode.NOVA)

    /** The climate display: where Fisker's strip is (display 1), else the first 1280 x 400 secondary display. */
    private fun display(c: Context): Display? {
        val dm = c.getSystemService(DisplayManager::class.java) ?: return null
        return dm.getDisplay(1) ?: dm.displays.firstOrNull { it.displayId != Display.DEFAULT_DISPLAY && it.mode.physicalWidth == 1280 && it.mode.physicalHeight == 400 }
    }

    /** Call when Nova starts (ICC only). Asks for the overlay permission through ADB the first time. */
    fun start(context: Context) {
        val app = context.applicationContext
        appContext = app
        DriveSide.init(app)
        if (!enabled(app)) return
        if (!Settings.canDrawOverlays(app)) {
            thread(name = "overlay-grant", isDaemon = true) {
                runCatching { LocalAdb.exec("appops set ${app.packageName} SYSTEM_ALERT_WINDOW allow", 15_000) }
                main.postDelayed({ if (Settings.canDrawOverlays(app)) show(app, mode(app)) }, 800)
            }
            return
        }
        main.post { show(app, mode(app)) }
    }

    fun stop() = main.post { removeAll() }

    /** Redraws the strip in the current look's colours (Settings, Theme), if it is up. */
    fun restyle() = main.post {
        val c = appContext ?: return@post
        if (strip != null || swap != null) show(c, mode(c))
    }

    /** The current look's colours, as Android colour ints. */
    private val look get() = org.oceanlive.nova.ui.Themes.current.palette
    private fun androidx.compose.ui.graphics.Color.argb() = toArgb()

    private fun removeAll() {
        main.removeCallbacks(poll); main.removeCallbacks(hideNote)
        strip?.let { runCatching { wm?.removeView(it) } }; strip = null; frame = null; note = null; drawnFrom = null
        swap?.let { runCatching { wm?.removeView(it) } }; swap = null
        shownState.value = false
    }

    fun toggle() {
        val c = appContext ?: return
        val next = if (mode(c) == Mode.NOVA) Mode.FISKER else Mode.NOVA
        prefs(c).edit().putString("climateStripMode", next.name).apply()
        show(c, next)
    }

    private fun show(c: Context, m: Mode) {
        val d = display(c) ?: return
        val dc = c.createDisplayContext(d)
        wm = dc.getSystemService(WindowManager::class.java) ?: return
        removeAll()
        if (m == Mode.NOVA) {
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, VISIBLE,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.OPAQUE).apply { gravity = Gravity.TOP or Gravity.START }
            val v = stripView(dc)
            if (runCatching { wm!!.addView(v, lp) }.isSuccess) { strip = v; stripLp = lp; showPage(dc); shownState.value = true }
        } else {
            val size = VISIBLE - 8
            val lp = WindowManager.LayoutParams(size, size,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = 4 }
            val v = swapButton(dc, size)
            if (runCatching { wm!!.addView(v, lp) }.isSuccess) { swap = v; shownState.value = true }
        }
    }

    /** Presses a Fisker button underneath Nova's strip: touches pass through for a moment while the tap is written. */
    private fun press(b: ClimateStrip.Button) {
        val v = strip ?: return; val lp = stripLp ?: return
        lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        runCatching { wm?.updateViewLayout(v, lp) }
        main.postDelayed({
            ClimateStrip.press(b) {
                main.postDelayed({
                    lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                    if (strip === v) runCatching { wm?.updateViewLayout(v, lp) }
                }, 150)
            }
        }, 60)
    }

    // ---- views (plain Android views: this runs without an activity, on a 1280 x 400 screen) ----

    private fun px(c: Context, v: Float) = v                     // the strip is drawn in its own pixels

    /** The look's shape (Graphite nearly square, Arcade stepped): its corners, written for Ocean's [radius]. */
    private val shapeLook get() = org.oceanlive.nova.ui.Themes.current

    private fun round(fill: Int, stroke: Int, radius: Float) = LookDrawables.box(shapeLook, fill, stroke, 2, radius)

    private fun swapButton(c: Context, size: Int): View = TextView(c).apply {
        text = "⇄"; gravity = Gravity.CENTER; setTextColor(look.onAccent.argb())
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size * .5f)
        // the ring in the text colour, which ThemeTest keeps apart from the accent in every look
        background = LookDrawables.button(shapeLook, look.accent.argb(), look.ink.argb(), 3, size)
        setOnClickListener { toggle() }
    }

    /** The strip's frame (it takes the swipes) and the note over it; the page goes in with [showPage]. */
    private fun stripView(c: Context): View {
        val root = SwipeFrame(c) { dx -> setPage(ClimatePages.afterSwipe(page, dx)) }.apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(look.deep.argb(), look.navy.argb(), look.deep.argb()))
        }
        frame = root
        return root
    }

    private fun setPage(p: Int) {
        if (p == page) return
        page = p
        frame?.let { showPage(it.context) }
    }

    /** Draws [page] into the strip's frame (and starts or stops the Shortcuts page's poll; [read]: the states too). */
    private fun showPage(c: Context, read: Boolean = true) {
        val root = frame ?: return
        main.removeCallbacks(poll); main.removeCallbacks(hideNote)
        root.removeAllViews()
        drawnFrom = null
        val row = when (page) {
            ClimatePages.SHORTCUTS -> shortcutsRow(c)
            ClimatePages.HEAT -> heatRow(c)
            ClimatePages.AIR -> ctlRow(c, ClimatePages.airPage())
            else -> climateRow(c)
        }
        root.addView(row, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        note = TextView(c).apply {
            gravity = Gravity.CENTER; visibility = View.GONE; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            setTextColor(look.ink.argb()); setTextSize(TypedValue.COMPLEX_UNIT_PX, 24f); setPadding(24, 0, 24, 0)
            background = round(look.deep.argb(), look.accent.argb(), 28f)
            setOnClickListener { visibility = View.GONE }
        }
        root.addView(note, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT).apply { setMargins(8, 5, 8, 5) })
        if (page == ClimatePages.SHORTCUTS) main.post(poll) else if (read) readClimateStates(0)
    }

    /**
     * Feedback for the car's buttons (icc/CarButtonsRunner.kt: "Driver 21.5°", "Fan 3 of 7", "Volume 12 of 30"): on
     * the strip when Driftwood's strip is up (Nova mode), else a short toast on the main screen. Any thread. [refresh]:
     * reread the Air/Climate page's states afterwards (false for a held rocker's repeats and for volume).
     */
    fun flash(text: String, fallback: Context? = null, refresh: Boolean = true) = main.post {
        if (note != null && frame != null) { note(text); if (refresh && page != ClimatePages.SHORTCUTS) readClimateStates(1200, bridgeOnly = true) }
        else (appContext ?: fallback)?.let { c -> runCatching { android.widget.Toast.makeText(c, text, android.widget.Toast.LENGTH_SHORT).show() } }
    }

    /** A message on the strip for a few seconds (a tap hides it): the climate display has no toast of Driftwood's. */
    private fun note(text: String) = main.post {
        val n = note ?: return@post
        n.text = text; n.visibility = View.VISIBLE
        main.removeCallbacks(hideNote); main.postDelayed(hideNote, 3500)
    }

    /**
     * A strip button: a glyph and a word ([label] ends in "…" when long), lit when [lit]; [dim]: Park only now;
     * [neutral]: its state isn't known (a plain outline, the glyph in the text colour). Sizes: ClimatePages.Sizes.
     */
    private fun cell(c: Context, glyph: String, label: String, lit: Boolean = false, dim: Boolean = false,
                     neutral: Boolean = false, description: String? = null, onClick: () -> Unit) =
        LinearLayout(c).apply {
            val z = ClimatePages.Sizes
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(z.CELL_PAD, 0, z.CELL_PAD, 0)
            background = when {
                lit -> round(look.accent.argb(), look.ink.argb(), z.RADIUS)
                neutral -> round(look.ink.copy(alpha = 24 / 255f).argb(), look.ink.copy(alpha = 70 / 255f).argb(), z.RADIUS)
                else -> round(look.ink.copy(alpha = 40 / 255f).argb(), look.accent.copy(alpha = 80 / 255f).argb(), z.RADIUS)
            }
            val fg = if (lit) look.onAccent.argb() else look.ink.argb()
            addView(TextView(c).apply {
                text = glyph; setTextColor(if (lit || neutral) fg else look.accent.argb()); setTextSize(TypedValue.COMPLEX_UNIT_PX, z.GLYPH_PX)
                includeFontPadding = false
                alpha = if (dim) .5f else if (neutral) .75f else 1f
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(TextView(c).apply {
                text = label; setTextColor(fg); setTextSize(TypedValue.COMPLEX_UNIT_PX, z.LABEL_PX)
                includeFontPadding = false
                maxLines = 1; isSingleLine = true; ellipsize = TextUtils.TruncateAt.END; setPadding(z.GLYPH_GAP, 0, 0, 0)
                alpha = if (dim) .6f else 1f
            // the word takes at most what the glyph leaves (then "…"), centred with it when short
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            contentDescription = description ?: if (dim) "$label, Park only" else label
            setOnClickListener {
                alpha = .5f; animate().alpha(1f).setDuration(400).start()
                onClick()
            }
        }

    /** The middle: the swap button and the page switch (two dots and where a tap goes). */
    private fun middle(c: Context): Pair<View, LinearLayout.LayoutParams> {
        val sw = ClimatePages.Sizes.SWAP
        val box = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            val swapV = FrameLayout(c).apply { addView(swapButton(c, sw), FrameLayout.LayoutParams(sw, sw, Gravity.CENTER)) }
            val sv = pageSwitch(c)
            val parts = listOf(swapV to LinearLayout.LayoutParams(sw + 12, LinearLayout.LayoutParams.MATCH_PARENT),
                sv to LinearLayout.LayoutParams(ClimatePages.Sizes.SWITCH_W, LinearLayout.LayoutParams.MATCH_PARENT).apply { setMargins(4, 0, 4, 0) })
            (if (DriveSide.rhd) parts.reversed() else parts).forEach { (v, p) -> addView(v, p) }
        }
        return box to LinearLayout.LayoutParams(ClimatePages.Sizes.MIDDLE_W, LinearLayout.LayoutParams.MATCH_PARENT)
    }

    private fun pageSwitch(c: Context): View = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
        background = round(look.ink.copy(alpha = 24 / 255f).argb(), look.accent.copy(alpha = 120 / 255f).argb(), ClimatePages.Sizes.RADIUS)
        addView(LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            for (i in 0 until ClimatePages.PAGES) addView(View(c).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (i == page) look.accent.argb() else look.ink.copy(alpha = .3f).argb())
                }
            }, LinearLayout.LayoutParams(9, 9).apply { setMargins(3, 0, 3, 0) })
        })
        addView(TextView(c).apply {
            text = ClimatePages.switchLabel(page); gravity = Gravity.CENTER; setTextColor(look.ink.argb())
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 17f); maxLines = 1; setPadding(0, 3, 0, 0)
        })
        contentDescription = "Page ${page + 1} of ${ClimatePages.PAGES}, ${ClimatePages.title(page)}. Tap for ${ClimatePages.switchLabel(page).lowercase()}"
        setOnClickListener { setPage(ClimatePages.flip(page)) }
    }

    /** Lays out [left], the middle and [right] in a row, mirrored for right-hand drive (the driver's side first). */
    private fun row(c: Context, left: List<View?>, right: List<View?>): View {
        val z = ClimatePages.Sizes
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(z.ROW_PAD_H, z.ROW_PAD_V, z.ROW_PAD_H, z.ROW_PAD_V)
        }
        val lp = { LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply { setMargins(z.CELL_MARGIN, 0, z.CELL_MARGIN, 0) } }
        val cells: List<Pair<View, LinearLayout.LayoutParams>> =
            left.map { (it ?: View(c)) to lp() } + middle(c) + right.map { (it ?: View(c)) to lp() }
        (if (DriveSide.rhd) cells.reversed() else cells).forEach { (v, p) -> row.addView(v, p) }
        return row
    }

    /** One Climate or Heat page button, as ClimatePages decides it (null: a free place). */
    private fun ctlView(c: Context, ctl: ClimatePages.Ctl): View {
        fun look(l: ClimatePages.Look, onClick: () -> Unit) =
            cell(c, l.glyph, l.label, lit = l.lit, neutral = !l.known, description = l.description, onClick = onClick)
        return when (ctl) {
            is ClimatePages.Ctl.Fisker -> when (ctl.b) {
                ClimateStrip.Button.LINK -> cell(c, "⇄", "Link") { press(ctl.b) }
                ClimateStrip.Button.AC -> cell(c, "❄", "A/C") { pressOrSend(ctl) }
                ClimateStrip.Button.FRONT_DEFROST -> cell(c, "⛆", "Front", description = "Front defrost") { pressOrSend(ctl) }
                ClimateStrip.Button.REAR_DEFROST -> cell(c, "▦", "Rear", description = "Rear defrost") { pressOrSend(ctl) }
                ClimateStrip.Button.MUTE -> cell(c, "🔇", "Mute") { press(ctl.b) }
                ClimateStrip.Button.PASSENGER_UNLINK -> cell(c, "⇉", "Passenger", description = "Passenger unlink") { press(ctl.b) }
            }
            // Fisker's A/C button underneath (ClimatePages.Ctl.Ac): a plain A/C toggle
            ClimatePages.Ctl.Ac -> look(ClimatePages.acLook()) { pressOrSend(ctl) }
            is ClimatePages.Ctl.Temp -> look(ClimatePages.tempLook(ctl.driver, ctl.dir, if (ctl.driver) driverT else passengerT)) {
                CarButtonsRunner.temp(ctl.driver, ctl.dir)
            }
            is ClimatePages.Ctl.Fan -> look(ClimatePages.fanLook(ctl.dir, fanLevel)) { CarButtonsRunner.fan(ctl.dir) }
            ClimatePages.Ctl.Recirc -> look(ClimatePages.recircLook(recircOn)) { send(ctl) }
            ClimatePages.Ctl.Wheel -> look(ClimatePages.wheelLook(wheelOn)) { send(ctl) }
            is ClimatePages.Ctl.Seat -> look(ClimatePages.seatLook(ctl.driver, seatLevel[ctl.driver])) { send(ctl) }
        }
    }

    private fun ctlRow(c: Context, sides: Pair<List<ClimatePages.Ctl?>, List<ClimatePages.Ctl?>>): View =
        row(c, sides.first.map { it?.let { x -> ctlView(c, x) } }, sides.second.map { it?.let { x -> ctlView(c, x) } })

    /** Page 1: Fisker's buttons, pressed underneath, and Recirculation (mirrored for right-hand drive in [row]). */
    private fun climateRow(c: Context): View = ctlRow(c, ClimatePages.climatePage())

    /** Page 2: seat heat, wheel heat and A/C. */
    private fun heatRow(c: Context): View = ctlRow(c, ClimatePages.heatPage())

    /** Redraws the Climate or Heat page (after a state read or a tap), keeping a note that shows. */
    private fun redrawControls() {
        val root = frame ?: return
        if (page == ClimatePages.SHORTCUTS) return
        val n = note?.takeIf { it.visibility == View.VISIBLE }?.text
        showPage(root.context, read = false)
        if (n != null) note(n.toString())
    }

    /**
     * One press through the owner's VHAL bridge (VhalBridge.writeClimate: ClimateControl's recipe and values only,
     * any gear, never Demo), off the main thread; a refusal or error shows as a note. Then the states are read again.
     */
    /**
     * A button that used to press Fisker's strip underneath: through the bridge (writeClimate) when it answers and
     * the button has a ClimateControl entry (A/C, front and rear defrost: Fisker's strip app went with its home app),
     * else pressed underneath as before.
     */
    private fun pressOrSend(ctl: ClimatePages.Ctl) {
        val viaBridge = ClimatePages.bridgeFallback(ctl)
        if (viaBridge != null && VhalBridge.availableCached() == true) send(ctl, viaBridge)
        else ClimatePages.fiskerButton(ctl)?.let { press(it) }
    }

    private fun send(ctl: ClimatePages.Ctl, override: ClimateControl.Control? = null) {
        val control = override ?: ClimatePages.control(ctl) ?: return
        if (sending) return
        sending = true
        val value = ClimatePages.valueFor(ctl, (ctl as? ClimatePages.Ctl.Seat)?.let { seatLevel[it.driver] })
        thread(name = "climate-strip-write", isDaemon = true) {
            val r = runCatching { VhalBridge.writeClimate(control, value) }.getOrElse { VhalBridge.Result.Err(it.message ?: "failed") }
            main.post {
                sending = false
                if (r is VhalBridge.Result.Err) note("${control.label}: ${r.message}")
                else if (ctl is ClimatePages.Ctl.Seat) { seatLevel[ctl.driver] = value; redrawControls() }
                readClimateStates(1200, bridgeOnly = true)
            }
        }
    }

    /**
     * Reads the on/off states the Climate and Heat pages show, after [delayMs]: the live readings when Driftwood's
     * screens are polling them and they are recent ([ClimatePages.liveOnOff]), else one read each through the bridge
     * (VhalProps entries; nothing is written). After a tap ([bridgeOnly]) always through the bridge. Not read (no
     * bridge, an error), a button stays neutral. Seat heat isn't read: its status reading is unconfirmed.
     */
    private fun readClimateStates(delayMs: Long, bridgeOnly: Boolean = false) = main.postDelayed({
        if (frame == null || page == ClimatePages.SHORTCUTS) return@postDelayed
        thread(name = "climate-strip-read", isDaemon = true) {
            val polling = !bridgeOnly && runCatching { LiveCarData.isRunning }.getOrDefault(false)
            val live = if (polling) runCatching { LiveCarData.values.value }.getOrDefault(emptyMap()) else emptyMap()
            fun fromLive(prop: String): Boolean? = live[prop]?.let { v ->
                ClimatePages.liveOnOff(v.raw, polling, runCatching { LiveCarData.ageMs(v) }.getOrNull())
            }
            fun state(prop: String): Boolean? = fromLive(prop)
                ?: runCatching { (VhalBridge.read(prop) as? VhalBridge.Result.Ok)?.value }.getOrNull()?.let(ClimatePages::onOff)
            fun raw(prop: String): String? = live[prop]?.takeIf { v ->
                polling && runCatching { LiveCarData.ageMs(v) }.getOrNull()?.let { it in 0..ClimatePages.LIVE_MAX_AGE_MS } == true
            }?.raw ?: runCatching { (VhalBridge.read(prop) as? VhalBridge.Result.Ok)?.value }.getOrNull()
            if (page == ClimatePages.AIR) {
                val dt = ClimatePages.tempOf(raw(ClimateControl.Temp.DRIVER.status))
                val pt = ClimatePages.tempOf(raw(ClimateControl.Temp.PASSENGER.status))
                val fl = raw(LiveCatalog.FAN)?.trim()?.toDoubleOrNull()?.toInt()?.takeIf { it in 0..7 }
                main.post {
                    if (dt != driverT || pt != passengerT || fl != fanLevel) { driverT = dt; passengerT = pt; fanLevel = fl; redrawControls() }
                }
                return@thread
            }
            val rc = state(RECIRC_STATUS)
            val wh = state(WHEEL_STATUS)
            main.post {
                if (rc != recircOn || wh != wheelOn) { recircOn = rc; wheelOn = wh; redrawControls() }
            }
        }
    }, delayMs)

    private val RECIRC_STATUS = LiveCatalog.CLIMATE_STATUS.getValue(ClimateControl.Control.RECIRC)       // ECC_CIRCSTS
    private val WHEEL_STATUS = LiveCatalog.CLIMATE_STATUS.getValue(ClimateControl.Control.WHEEL_HEAT)

    // ---- page 3: the owner's shortcuts ----

    private fun parked() = org.oceanlive.nova.car.Driving.parked(org.oceanlive.nova.Hub.state.value.vehicle)
    private fun lookNow() = org.oceanlive.nova.ui.QuickControls.lookOf(org.oceanlive.nova.nav.map.MapTheme.mode.value)

    /** What this screen offers: Fisker's app (the ICC without Nova hardware), the dashcam with Developer options on. */
    private fun place(c: Context) = ShortcutPlace(
        fisker = runCatching { !org.oceanlive.nova.Demo.hardwarePresent(c) }.getOrDefault(true),
        devMode = runCatching { prefs(c).getBoolean("devMode", false) }.getOrDefault(false))

    /** The Shortcuts page's buttons now: the same saved choice the dock reads (DockShortcutsStore). */
    private fun items(c: Context): List<ClimatePages.Item> {
        val p = place(c)
        return ClimatePages.shortcutsPage(DockShortcuts.parse(DockShortcutsStore.raw(c).value, p), p)
    }

    private fun learned(c: Context) = runCatching { ClimateAutoOnStart.learned(c) }.getOrDefault(false)

    /** Redraws the Shortcuts page when what it shows changed (gear, switches, the owner's choice, the look). */
    private fun refresh() {
        val root = frame ?: return
        if (page != ClimatePages.SHORTCUTS) return
        val app = appContext ?: return
        val now = listOf(items(app), parked(), learned(app), states, lookNow(), org.oceanlive.nova.ui.Themes.current)
        if (now == drawnFrom) return
        val n = note?.takeIf { it.visibility == View.VISIBLE }?.text
        showPage(root.context)
        drawnFrom = now
        if (n != null) note(n.toString())
    }

    private fun host(app: Context) = StripHost(app, toast = { note(it) },
        go = { t, f -> org.oceanlive.nova.ui.openDriftwoodAt(app, t, f) },
        teachAuto = {
            note("Teach Driftwood AUTO first: Settings is open on the main screen")
            org.oceanlive.nova.ui.openDriftwoodAt(app, Tab.SETTINGS, "Driftwood while driving")
        })

    private fun glyph(id: ShortcutId): String = when (id) {
        ShortcutId.CLIMATE_AUTO -> "Ⓐ"
        ShortcutId.FIPILOT -> "◔"
        ShortcutId.DRIVER_DISPLAY -> "▭"
        ShortcutId.LOOK -> when (lookNow()) {
            org.oceanlive.nova.ui.QsLook.DAY -> "☀"; org.oceanlive.nova.ui.QsLook.NIGHT -> "☾"; org.oceanlive.nova.ui.QsLook.AUTO -> "◐"
        }
        ShortcutId.DND -> "⊘"
        ShortcutId.DASHCAM -> "●"
        ShortcutId.FISKER -> "⌂"
        ShortcutId.SURROUND_VIEW -> "◫"
        ShortcutId.VIEW_3D -> "⟲"
        ShortcutId.LEFT_CAMERA -> "◧"
        ShortcutId.RIGHT_CAMERA -> "◨"
        ShortcutId.SETTINGS -> "⚙"
        ShortcutId.APP -> "⊞"
    }

    /** Page 3: AUTO, the owner's shortcuts and Choose, 3 each side of the middle. */
    private fun shortcutsRow(c: Context): View {
        val app = appContext ?: c.applicationContext
        val parked = parked()
        val learned = learned(app)
        val list = items(app)
        drawnFrom = listOf(list, parked, learned, states, lookNow(), org.oceanlive.nova.ui.Themes.current)
        fun view(item: ClimatePages.Item): View {
            val dim = ClimatePages.gate(item, parked, learned) == ClimatePages.Gate.PARK_ONLY
            return when (item) {
                ClimatePages.Item.Auto -> cell(c, "Ⓐ", if (dim) "Park only" else "AUTO", dim = dim) { StripActions.auto(host(app), parked()) }
                ClimatePages.Item.Choose -> cell(c, "+", "Choose") {
                    note("Choose them in Settings, Dock shortcuts, on the main screen")
                    org.oceanlive.nova.ui.openDriftwoodAt(app, Tab.SETTINGS, "Dock shortcuts")
                }
                is ClimatePages.Item.Short -> {
                    val s = item.s
                    val on = when (s.id) {
                        ShortcutId.DND -> states.dnd
                        ShortcutId.DRIVER_DISPLAY -> states.driverDisplay
                        ShortcutId.DASHCAM -> states.dashcam
                        else -> null
                    }
                    val label = if (s.id == ShortcutId.APP) org.oceanlive.nova.ui.appName(app, s.pkg.orEmpty()) else s.id.short
                    cell(c, glyph(s.id), if (dim) "Park only" else label, lit = on == true, dim = dim) {
                        val v = org.oceanlive.nova.Hub.state.value.vehicle
                        states = StripActions.run(host(app), s, org.oceanlive.nova.car.Driving.parked(v), v, lookNow(), states)
                        refresh()
                    }
                }
            }
        }
        val (left, right) = ClimatePages.sides(list)
        return row(c, left.map { it?.let(::view) }, right.map { it?.let(::view) })
    }

    /**
     * The strip's frame: a horizontal swipe anywhere on it (over a button too) changes the page; taps still reach the
     * buttons. It takes the gesture from a button only once the finger has gone a whole page-change distance sideways
     * (ClimatePages.intercepts, 80 px), never at touch slop: a press that wobbles in a moving car stays a press of the
     * button under it, as before the pages. [onSwipe] gets how far the finger went (ClimatePages.afterSwipe decides).
     */
    private class SwipeFrame(c: Context, val onSwipe: (Float) -> Unit) : FrameLayout(c) {
        private var downX = 0f
        private var downY = 0f
        private var swiping = false

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; swiping = false }
                MotionEvent.ACTION_MOVE -> if (!swiping && ClimatePages.intercepts(e.rawX - downX, e.rawY - downY)) swiping = true
            }
            return swiping
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY }
                MotionEvent.ACTION_UP -> { onSwipe(e.rawX - downX); swiping = false }
                MotionEvent.ACTION_CANCEL -> swiping = false
            }
            return true
        }
    }
}
