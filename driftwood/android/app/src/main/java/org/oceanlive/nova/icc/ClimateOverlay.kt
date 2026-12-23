package org.oceanlive.nova.icc

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.oceanlive.nova.ui.Tab
import kotlin.concurrent.thread

/**
 * Driftwood's climate strip on the climate display (display 1, 1280 x 400; only its top 66 rows show and take
 * touches). Where Fisker's home app and its strip are hidden on the car, this is the strip: a single rounded bar in
 * the look's deep teal (icc/ClimateColours.kt), thin white line icons, exactly three pages (icc/ClimatePages.kt) changed by swiping the
 * bar left or right, with tiny page dots at its foot. No swap button, no page switch, nothing pressed underneath.
 *
 * Every press goes through Driftwood's own confirmed paths: VhalBridge.writeClimate (ClimateControl's list, any gear,
 * never Demo), the set temperatures through ClimateControl.setTemp (VhalBridge.writeTemp) via CarButtonsRunner.temp,
 * the fan via CarButtonsRunner.fan, the amplifier's volume via CarButtonsRunner.volume (VhalBridge.writeVolume;
 * Android's media volume without the bridge), MAX A/C as a macro of those
 * (ClimateActions). The values come from the car's status readings: one batched read-only request every
 * [ClimatePages.POLL_MS] while the strip is up (and the car's buttons and the screen's own reads in between).
 * The windows come from a display context (createDisplayContext) for the climate display.
 *
 * Quick settings' "Climate bar" swaps it for Fisker's own strip (icc/ClimateBar.kt): Driftwood then takes this window
 * away, only while Fisker's launcher is installed and shown, so the display is never left without a bar.
 */
object ClimateOverlay {
    const val VISIBLE = ClimatePages.Sizes.STRIP_H

    private val main = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var strip: StripView? = null
    private var appContext: Context? = null

    private fun prefs(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)
    fun enabled(c: Context) = prefs(c).getBoolean("climateStrip", true)
    fun setEnabled(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean("climateStrip", on).apply()
        if (on) start(c) else stop()
    }

    // ---- which bar: Driftwood's or Fisker's (icc/ClimateBar.kt; quick settings' "Climate bar" tile) ----

    private var choiceFlow: MutableStateFlow<ClimateBar.Choice>? = null
    /** The owner's choice of bar (ClimateBar.PREF). */
    fun choice(c: Context): StateFlow<ClimateBar.Choice> =
        choiceFlow ?: MutableStateFlow(ClimateBar.parse(prefs(c).getString(ClimateBar.PREF, null))).also { choiceFlow = it }

    private val launcherState = MutableStateFlow<FiskerLauncher.State?>(null)
    /** Fisker's launcher as last read (null: not read yet: Driftwood's bar until it is). */
    val launcher: StateFlow<FiskerLauncher.State?> get() = launcherState
    private val launcherLock = Any()
    private var readingLauncher = false   // under launcherLock
    private var launcherPending = false   // under launcherLock: asked again while a read ran (one more read follows)

    /**
     * Reads Fisker's launcher state off the main thread (it may ask the car's ADB), then puts up the right bar. A call
     * while a read is running is not dropped: one more read follows it (so the read after a Remove always happens).
     * [keepBar]: the bar on screen stays (Fisker's launcher just brought back shows its own only after a restart).
     */
    fun refreshLauncher(context: Context, keepBar: Boolean = false) {
        val app = context.applicationContext ?: context
        synchronized(launcherLock) {
            if (readingLauncher) { launcherPending = true; return }
            readingLauncher = true
        }
        thread(name = "climate-bar-launcher", isDaemon = true) {
            while (true) {
                val st = runCatching { FiskerLauncher.state(app) }.getOrDefault(FiskerLauncher.State.UNKNOWN)
                main.post { launcherState.value = st; if (!keepBar) apply(app) }
                synchronized(launcherLock) {
                    if (launcherPending) launcherPending = false
                    else { readingLauncher = false; return@thread }
                }
            }
        }
    }

    /** What the climate display shows now, by the rules in ClimateBar.decide. */
    fun decision(c: Context): ClimateBar.Decision {
        // no choice saved: Fisker's working bar stays while Fisker is there and the bridge isn't (ClimateBar.effective)
        val saved = if (prefs(c).contains(ClimateBar.PREF)) choice(c).value else null
        val ch = ClimateBar.effective(saved, launcherState.value, VhalBridge.availableCached())
        return ClimateBar.decide(ch, launcherState.value, enabled(c), org.oceanlive.nova.SafeStart.paused)
    }

    /** How often, while Fisker's bar is up only because the bridge hasn't answered, it is looked whether it has. */
    private const val BRIDGE_WATCH_MS = 15_000L
    private val bridgeWatch = Runnable {
        val c = appContext ?: return@Runnable
        // asked here (off the main thread): with the car's buttons switched off nothing else asks the bridge
        runCatching { reader.execute { runCatching { VhalBridge.available() }; main.post { apply(c) } } }
    }

    /**
     * Fisker's bar up only by default (no choice saved, the bridge not known up): Driftwood's comes up once the bridge
     * answers. Main thread.
     */
    private fun armBridgeWatch(c: Context) {
        main.removeCallbacks(bridgeWatch)
        if (decision(c).shown == ClimateBar.Shown.FISKER && !prefs(c).contains(ClimateBar.PREF) && VhalBridge.availableCached() != true)
            main.postDelayed(bridgeWatch, BRIDGE_WATCH_MS)
    }

    /** Quick settings' "Climate bar": keeps [ch] and shows that bar at once (Driftwood's if Fisker's isn't there). */
    fun setChoice(c: Context, ch: ClimateBar.Choice) {
        val app = c.applicationContext ?: c
        prefs(app).edit().putString(ClimateBar.PREF, ch.name).apply()
        (choice(app) as MutableStateFlow).value = ch
        DriveLog.add("Climate bar: ${ch.label} chosen")
        main.post { apply(app) }
    }

    /** Main thread: Driftwood's strip up or taken away, as [decision] says (nothing while the strip is off). */
    private fun apply(c: Context) {
        appContext = appContext ?: c
        if (!enabled(c)) return
        main.removeCallbacks(bridgeWatch)
        when (decision(c).shown) {
            ClimateBar.Shown.FISKER -> { removeAll(); armBridgeWatch(c) }
            ClimateBar.Shown.DRIFTWOOD -> if (strip == null) { if (Settings.canDrawOverlays(c)) show(c) else askOverlay(c) }
            ClimateBar.Shown.OFF -> {}
        }
    }

    /** The waits before the strip is tried again after it couldn't come up (the last one repeats). */
    private val RETRY_MS = longArrayOf(5_000L, 15_000L, 60_000L)
    private var tries = 0
    private val retry = Runnable { appContext?.let { apply(it) } }

    /** The strip should be up and isn't ([why], logged once): tried again, and at once when a display shows up. Main thread. */
    private fun armRetry(why: String) {
        if (tries == 0) DriveLog.add("climate strip: $why; trying again")
        main.removeCallbacks(retry)
        main.postDelayed(retry, RETRY_MS[minOf(tries, RETRY_MS.size - 1)])
        tries++
    }

    /** "Display over other apps" through the car's ADB, then the strip. Main thread. */
    private fun askOverlay(app: Context) {
        thread(name = "overlay-grant", isDaemon = true) {
            runCatching { LocalAdb.exec("appops set ${app.packageName} SYSTEM_ALERT_WINDOW allow", 15_000) }
            main.postDelayed({
                if (!enabled(app)) return@postDelayed
                if (Settings.canDrawOverlays(app)) show(app) else armRetry("\"Display over other apps\" isn't allowed")
            }, 800)
        }
    }

    /** The climate display coming (late at a cold start) or going: the strip follows. */
    private val displays = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) { if (strip == null) appContext?.let { tries = 0; apply(it) } }
        override fun onDisplayRemoved(id: Int) {
            if (strip != null && id == stripDisplay) { removeAll(); armRetry("the climate display went away") }
        }
        override fun onDisplayChanged(id: Int) {}
    }
    private var stripDisplay = Display.INVALID_DISPLAY
    private var watching = false

    /** Whether this screen has the climate display at all (no display, no "Climate bar" tile). */
    fun hasDisplay(c: Context): Boolean = runCatching { display(c) != null }.getOrDefault(false)

    private val shownState = MutableStateFlow(false)
    /** Whether the strip is really up on the climate display now (its window added), not just switched on. */
    val shown: StateFlow<Boolean> get() = shownState

    /** The climate display: display 1, else the first 1280 x 400 secondary display. */
    private fun display(c: Context): Display? {
        val dm = c.getSystemService(DisplayManager::class.java) ?: return null
        return dm.getDisplay(1) ?: dm.displays.firstOrNull { it.displayId != Display.DEFAULT_DISPLAY && it.mode.physicalWidth == 1280 && it.mode.physicalHeight == 400 }
    }

    /** Call when Driftwood starts (ICC only). Asks for the overlay permission through ADB the first time. */
    fun start(context: Context) {
        val app = context.applicationContext
        appContext = app
        DriveSide.init(app)
        // also with the strip switched off: Driftwood's other defaults ask what Fisker's launcher does (defaultMayAct)
        if (launcherState.value == null) refreshLauncher(app)
        if (!enabled(app)) return
        main.post {
            if (!watching) watching = runCatching { app.getSystemService(DisplayManager::class.java)!!.registerDisplayListener(displays, main) }.isSuccess
            tries = 0
            if (Settings.canDrawOverlays(app)) show(app) else askOverlay(app)
        }
    }

    fun stop() = main.post {
        main.removeCallbacks(bridgeWatch); main.removeCallbacks(retry)
        if (watching) { watching = false; runCatching { appContext?.getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(displays) } }
        removeAll()
    }

    /**
     * Redraws the strip in the current look's colours (Settings, Theme changes, or Driftwood's day and night): they are
     * read at each draw, with the thin glowing rim of a look that has a strip accent (Galaxy).
     */
    fun restyle() = main.post { strip?.invalidate() }

    /** For the screenshot tests: the strip view itself, not added to any window. */
    internal fun previewStrip(c: Context): View = StripView(c)

    private fun removeAll() {
        main.removeCallbacks(poll)
        strip?.let { runCatching { wm?.removeView(it) } }; strip = null
        shownState.value = false
    }

    private fun show(c: Context) {
        // Fisker's own bar chosen (and there): Driftwood's stays away (ClimateBar.decide)
        armBridgeWatch(c)
        if (decision(c).shown == ClimateBar.Shown.FISKER) { removeAll(); return }
        val d = display(c) ?: run { removeAll(); armRetry("no climate display yet"); return }
        val dc = c.createDisplayContext(d)
        removeAll()                                  // with the window manager it was added with
        wm = dc.getSystemService(WindowManager::class.java) ?: return
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, VISIBLE,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.OPAQUE).apply { gravity = Gravity.TOP or Gravity.START }
        val v = StripView(dc)
        runCatching { wm!!.addView(v, lp) }.onSuccess {
            if (tries > 0) DriveLog.add("climate strip: up")
            tries = 0; main.removeCallbacks(retry)
            strip = v; stripDisplay = d.displayId; shownState.value = true
            main.post(poll)
        }.onFailure { armRetry("not up (${it.javaClass.simpleName})") }
    }

    /**
     * Feedback (the car's buttons, the strip's presses, the screen turn): on the strip when it is up, else a short toast
     * on the main screen. Any thread. [refresh]: reread the car soon after (false for a held rocker's repeats).
     */
    fun flash(text: String, fallback: Context? = null, refresh: Boolean = true) = main.post {
        val s = strip
        if (s != null) { s.note(text); if (refresh) { main.removeCallbacks(poll); main.postDelayed(poll, 1200) } }
        else (appContext ?: fallback)?.let { c -> runCatching { android.widget.Toast.makeText(c, text, android.widget.Toast.LENGTH_SHORT).show() } }
    }

    // ---- the readings ----

    @Volatile private var readings = ClimatePages.Readings()
    @Volatile private var reading = false

    /** One reused reader thread (not a new thread every [ClimatePages.POLL_MS], which is costly on the head unit). */
    private val reader by lazy {
        java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "climate-strip-read").apply { isDaemon = true } }
    }
    /** While the screens are dark nothing is read: the strip is looked at again this often, and at once on a tap. */
    private const val DARK_POLL_MS = 10_000L

    private fun interactive(c: Context): Boolean =
        runCatching { (c.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).isInteractive }.getOrDefault(true)

    /**
     * Galaxy on May 4 and off on May 5 also while only the strip runs (Driftwood's screen closed: NovaTheme's minute
     * check is gone with it), so the strip's rim follows the date; its colours follow the hour and the sun the same
     * way (Night Sky, Driftwood's day and night). A prefs read once a minute, main thread; the sun on the reader.
     */
    private var lookCheckedAt = 0L
    private fun lookCheck(c: Context) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (lookCheckedAt != 0L && now - lookCheckedAt < 60_000L) return
        lookCheckedAt = now
        runCatching {
            org.oceanlive.nova.ui.Themes.load(c)   // once per process: the owner's look before Galaxy can end over it
            org.oceanlive.nova.ui.Themes.galaxyChanged(org.oceanlive.nova.ui.GalaxyTheme.activeNow(c))
            org.oceanlive.nova.ui.Themes.tick()
        }
        runCatching {
            reader.execute { org.oceanlive.nova.ui.Themes.nightNow(c)?.let { n -> main.post { org.oceanlive.nova.ui.Themes.nightChanged(n) } } }
        }
    }

    private val poll = object : Runnable {
        override fun run() {
            val c = appContext ?: return
            if (strip == null) return
            if (!interactive(c)) {
                main.removeCallbacks(this)
                main.postDelayed(this, DARK_POLL_MS)
                return
            }
            lookCheck(c)
            if (!reading) {
                reading = true
                val submitted = runCatching { reader.execute {
                    try {
                        val props = ClimatePages.STATUS_PROPS.mapNotNull { VhalProps.byName[it] }
                        val raw = if (VhalBridge.available()) runCatching { VhalBridge.readBatch(props) }.getOrDefault(emptyList())
                            .map { (it as? VhalBridge.Result.Ok)?.value } else emptyList()
                        var r = ClimatePages.readings(raw, readings).copy(seats = ClimateActions.seats.value)
                        // what is heard is the amplifier's volume (read above); Android's only without it
                        val amp = AmpVolume.reading(raw.getOrNull(ClimatePages.VOLUME_INDEX))
                        if (amp == null) {
                            val (vol, max) = ClimateActions.volumeNow(c)
                            r = r.copy(volume = vol, volumeMax = max)
                        }
                        if (raw.isNotEmpty()) ClimateActions.observe(r)
                        r = r.copy(maxAc = ClimateActions.maxAc.value.engaged)
                        // only the amplifier's own level says whether the speakers were turned up again
                        CarButtonsRunner.observeVolume(c, amp)
                        r = r.copy(muted = CarButtonsRunner.mutedShown(c, amp))
                        if (CarButtonsRunner.fanOffByStrip && r.toggles[ClimateControl.Control.AC] == true) CarButtonsRunner.fanOffByStrip = false
                        r = r.copy(fanOff = fanOffShown(CarButtonsRunner.fanOffByStrip, r.toggles[ClimateControl.Control.AC]))
                        main.post {
                            // values just stepped from here stay as shown until the car's reading catches up
                            val shown = ClimatePages.held(r, readings, heldNow())
                            if (shown != readings) { readings = shown; strip?.invalidate() }
                        }
                    } finally { reading = false }
                } }.isSuccess
                if (!submitted) reading = false
            }
            main.removeCallbacks(this)
            main.postDelayed(this, ClimatePages.POLL_MS)
        }
    }

    private fun fahrenheit(): Boolean = runCatching {
        org.oceanlive.nova.cluster.Units.fahrenheit(org.oceanlive.nova.cluster.ClusterConfig.settings.value.units)
    }.getOrDefault(false)

    // ---- what a tap does ----

    private fun note(text: String) = main.post { strip?.note(text) }
    private fun reread() { main.removeCallbacks(poll); main.postDelayed(poll, 1200) }

    private fun tap(s: ClimatePages.Slot) {
        val app = appContext ?: return
        when (s) {
            ClimatePages.Slot.OpenClimate -> runCatching { org.oceanlive.nova.ui.openDriftwoodAt(app, Tab.CLIMATE, null) }
            is ClimatePages.Slot.SeatCool -> note(ClimatePages.UNAVAILABLE_NOTE)
            ClimatePages.Slot.MaxAc -> ClimateActions.pressMaxAc { note(it); main.post { readings = readings.copy(maxAc = ClimateActions.maxAc.value.engaged); strip?.invalidate() }; reread() }
            is ClimatePages.Slot.Toggle, is ClimatePages.Slot.Seat, is ClimatePages.Slot.Airflow -> {
                val control = ClimatePages.control(s) ?: return
                val level = when (s) {
                    is ClimatePages.Slot.Seat -> readings.seats[s.driver]
                    is ClimatePages.Slot.Airflow -> readings.airflow
                    else -> null
                }
                val value = ClimatePages.valueFor(s, level)
                ClimateActions.send(control, value) { r ->
                    if (r is VhalBridge.Result.Err) note("${control.label}: ${r.message}")
                    else main.post {
                        readings = when (s) {
                            is ClimatePages.Slot.Seat -> readings.copy(seats = readings.seats + (s.driver to value))
                            is ClimatePages.Slot.Airflow -> readings.copy(airflow = value)
                            else -> readings
                        }
                        strip?.invalidate()
                    }
                    reread()
                }
            }
            else -> {}                                  // adjustable places: their "−" / "+" step (StripView)
        }
    }

    /** When each value stepped from here stops standing in for the car's reading (uptime ms). Main thread. */
    private val heldUntil = HashMap<ClimatePages.Held, Long>()

    private fun heldNow(): Set<ClimatePages.Held> {
        val now = SystemClock.uptimeMillis()
        return heldUntil.filterValues { it > now }.keys
    }

    private fun hold(s: ClimatePages.Slot) {
        ClimatePages.heldFor(s)?.let { heldUntil[it] = SystemClock.uptimeMillis() + CarButtons.PENDING_MS }
    }

    /**
     * One step [dir] on a temperature, the fan or the volume (its "−" or "+" tapped), through the same paths as the car's
     * own buttons: CarButtonsRunner.temp / fan / volume (fan "−" at 1: ClimateControl.fanPlan; volume "+" while the
     * speakers are off puts them back on). The new value shows at once, but only when the runner took the step (it
     * drops a press while two changes are in flight: then a note, and the shown value stays), then the car is reread.
     * Main thread.
     */
    private fun step(s: ClimatePages.Slot, dir: Int) {
        appContext ?: return
        val taken = when (s) {
            is ClimatePages.Slot.Temp -> CarButtonsRunner.temp(s.driver, dir)
            ClimatePages.Slot.Fan -> CarButtonsRunner.fan(dir)
            ClimatePages.Slot.Volume -> CarButtonsRunner.volume(dir) { v, m -> volumeShown(v, m) }
            else -> return
        }
        if (taken) { readings = ClimatePages.stepped(readings, s, dir, fahrenheit()); hold(s); strip?.invalidate() }
        else note("Busy, tap again")
        reread()
    }

    /** A volume just set from here, shown at once (and the speaker's slash with it). */
    private fun volumeShown(v: Int?, m: Int?) {
        if (v == null) return
        val muted = appContext?.let { CarButtonsRunner.mutedShown(it, v) } ?: false
        main.post { readings = readings.copy(volume = v, volumeMax = m, muted = muted); hold(ClimatePages.Slot.Volume); strip?.invalidate() }
    }

    /** The middle of the volume place tapped: speakers off, or back on (CarButtonsRunner.toggleMute). Main thread. */
    private fun toggleMute() {
        val app = appContext ?: return
        // speakers on/off is the amplifier's volume: it needs the bridge (CarButtonsRunner.toggleMute sends nothing without)
        if (VhalBridge.availableCached() != true) { note("Speakers on/off: bridge not answering"); return }
        CarButtonsRunner.toggleMute(app) { v, m -> volumeShown(v, m) }
        reread()
    }

    // ---- the view ----

    /**
     * The whole strip, drawn in its own pixels: the black strip, the rounded bar, seven places, the page dots and
     * a note. It handles its touches itself: a tap on a place (on a temperature, the fan or the volume: its "−", its
     * "+" or, for the volume, the speaker in the middle), and a horizontal swipe (the page follows the finger once it
     * is past the tap slop, then slides into place).
     */
    @SuppressLint("ViewConstructor")
    private class StripView(c: Context) : View(c) {
        private val z = ClimatePages.Sizes
        private val bar = RectF()
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; strokeWidth = 2.6f; style = Paint.Style.STROKE }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textSize = z.TEXT_PX; textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 15f; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private var page = ClimatePages.CLIMATE
        /** The page's offset while it follows a finger or slides in (px, 0 at rest). */
        private var offset = 0f
        private var from: Int? = null
        private var anim: ValueAnimator? = null
        private var noteText: String? = null
        private var noteUntil = 0L
        private val endNote = Runnable { noteText = null; invalidate() }

        fun note(t: String, ms: Long = 3_500) {
            noteText = t; noteUntil = SystemClock.uptimeMillis() + ms
            removeCallbacks(endNote); postDelayed(endNote, ms); invalidate()
        }

        /** The look [fill], [notePaint] and [lit] are made for; null: to make again. */
        private var shownLook: org.oceanlive.nova.ui.NovaLook? = null
        /** The glow behind an icon that is on. */
        private var lit = Color.WHITE

        /** The bar's paints in the current look's colours, made again only when it (or the bar's size) changed. */
        private fun colours() {
            val look = org.oceanlive.nova.ui.Themes.current
            if (look == shownLook) return
            shownLook = look
            val c = ClimateColours.of(look)
            val end = c.end.toArgb(); val mid = c.mid.toArgb()
            fill.shader = LinearGradient(bar.left, 0f, bar.right, 0f, intArrayOf(end, mid, end), floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP)
            notePaint.color = c.note.copy(alpha = .94f).toArgb()
            lit = c.onFill.toArgb()
        }

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
            bar.set(z.INSET.toFloat(), z.INSET.toFloat(), w - z.INSET.toFloat(), minOf(h, z.STRIP_H) - z.INSET.toFloat())
            shownLook = null
            glow.shader = LinearGradient(0f, bar.top, 0f, bar.bottom,
                intArrayOf(Color.argb(30, 255, 255, 255), Color.argb(0, 255, 255, 255), Color.argb(22, 0, 0, 0)),
                floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP)
        }

        override fun onDraw(cv: Canvas) {
            colours()
            cv.drawColor(Color.BLACK)
            val r = ClimatePages.Sizes.RADIUS
            cv.drawRoundRect(bar, r, r, fill)
            cv.drawRoundRect(bar, r, r, glow)                       // the slight vertical sheen
            org.oceanlive.nova.ui.Themes.current.stripAccent?.let { a ->
                // the look's accent (Galaxy): a soft glow and a thin bright rim round the bar, two strokes, no allocation
                rim.color = android.graphics.Color.argb(255, (a.red * 255).toInt(), (a.green * 255).toInt(), (a.blue * 255).toInt())
                rim.alpha = 70; rim.strokeWidth = 7f; cv.drawRoundRect(bar, r, r, rim)
                rim.alpha = 235; rim.strokeWidth = 2f; cv.drawRoundRect(bar, r, r, rim)
            }
            cv.save()
            cv.clipRect(bar)
            drawPage(cv, page, offset)
            from?.let { drawPage(cv, it, offset + (if (offset > 0) -bar.width() else bar.width())) }
            cv.restore()
            // the page dots, tiny, at the bar's foot
            for (i in 0 until ClimatePages.PAGES) {
                small.alpha = if (i == page) 255 else 90
                cv.drawCircle(bar.centerX() + (i - 1) * 12f, bar.bottom - 5f, 2.6f, small)
            }
            small.alpha = 255
            noteText?.let { t ->
                // a pill just wide enough for the words, in the middle, never wider than the three middle places: the
                // ends (temperatures, the fan and the volume with their "−" and "+") stay in sight. Long notes get
                // smaller words, then an ellipsis.
                text.alpha = 255; text.color = Color.WHITE
                val maxW = bar.width() * ClimatePages.NOTE_PLACES / ClimatePages.laidOut(page, DriveSide.rhd).size
                val room = maxW - 48f
                if (text.measureText(t) > room) text.textSize = z.NOTE_SMALL_PX
                var shown = t
                while (shown.length > 1 && text.measureText(shown) > room) shown = shown.dropLast(2) + "…"
                val half = minOf(maxW, text.measureText(shown) + 48f) / 2f
                notePill.set(bar.centerX() - half, bar.top, bar.centerX() + half, bar.bottom)
                cv.drawRoundRect(notePill, r, r, notePaint)
                cv.drawText(shown, bar.centerX(), bar.centerY() + text.textSize * .35f, text)
                text.textSize = z.TEXT_PX
            }
        }

        private fun drawPage(cv: Canvas, p: Int, dx: Float) {
            val slots = ClimatePages.laidOut(p, DriveSide.rhd)
            val w = bar.width() / slots.size
            val rd = readings; val f = fahrenheit()
            for ((i, s) in slots.withIndex()) {
                val cx = bar.left + w * (i + .5f) + dx
                if (cx < bar.left - w || cx > bar.right + w) continue
                draw(cv, s, ClimatePages.look(s, rd, f), cx, bar.centerY() - 2f, rd, w)
            }
        }

        private fun draw(cv: Canvas, s: ClimatePages.Slot, l: ClimatePages.Look, cx: Float, cy: Float, rd: ClimatePages.Readings, w: Float) {
            val a = (l.tone.alpha * 255).toInt()
            val grey = l.tone == ClimatePages.Tone.UNAVAILABLE
            stroke.color = if (grey) Color.rgb(170, 175, 190) else Color.WHITE
            stroke.alpha = a; text.alpha = a; text.color = stroke.color; text.alpha = a
            stroke.strokeWidth = if (l.tone == ClimatePages.Tone.ACTIVE) 3.2f else 2.6f
            val sz = ClimatePages.Sizes.ICON_PX
            if (l.tone == ClimatePages.Tone.ACTIVE) {
                glowPaint.shader = RadialGradient(cx, cy, sz * 1.1f, lit and 0xFFFFFF or (ClimateColours.GLOW_ALPHA shl 24), lit and 0xFFFFFF, Shader.TileMode.CLAMP)
                cv.drawCircle(cx, cy, sz * 1.1f, glowPaint)
            }
            val mirror = DriveSide.rhd
            when (s) {
                is ClimatePages.Slot.Temp -> {
                    text.textSize = 30f
                    cv.drawText(l.text ?: "", cx, cy + 10f, text)
                    text.textSize = z.TEXT_PX
                    steps(cv, cx, cy, w)
                }
                ClimatePages.Slot.OpenClimate -> {
                    StripIcons.thermometer(cv, stroke, cx - 40f, cy, sz * .9f)
                    text.textSize = 21f
                    cv.drawText(l.text ?: "Climate", cx + 10f, cy + 8f, text)
                    text.textSize = z.TEXT_PX
                }
                ClimatePages.Slot.Fan -> { StripIcons.fan(cv, stroke, cx - 14f, cy, sz * .8f); cv.drawText(l.text ?: "", cx + 18f, cy + 9f, text); steps(cv, cx, cy, w) }
                ClimatePages.Slot.Volume -> {
                    StripIcons.speaker(cv, stroke, cx - 10f, cy, sz * .8f, muted = rd.muted)
                    text.textSize = if ((l.text?.length ?: 0) > 2) 22f else z.TEXT_PX
                    cv.drawText(l.text ?: "", cx + 20f, cy + 9f, text)
                    text.textSize = z.TEXT_PX
                    steps(cv, cx, cy, w)
                }
                is ClimatePages.Slot.Toggle -> when (s.control) {
                    ClimateControl.Control.FRONT_DEFROST -> StripIcons.frontDefrost(cv, stroke, cx, cy, sz)
                    ClimateControl.Control.REAR_DEFROST -> StripIcons.rearDefrost(cv, stroke, cx, cy, sz)
                    ClimateControl.Control.WHEEL_HEAT -> StripIcons.wheelHeat(cv, stroke, cx, cy, sz)
                    ClimateControl.Control.RECIRC -> StripIcons.recirc(cv, stroke, cx, cy, sz)
                    ClimateControl.Control.AC -> { StripIcons.snowflake(cv, stroke, cx - 26f, cy, sz * .8f); cv.drawText("A/C", cx + 16f, cy + 9f, text) }
                    else -> cv.drawText(l.text ?: s.control.label, cx, cy + 9f, text)
                }
                is ClimatePages.Slot.Seat -> StripIcons.seatHeat(cv, stroke, cx, cy - 3f, sz, l.dots ?: 0, mirror = !s.driver xor mirror)
                is ClimatePages.Slot.SeatCool -> StripIcons.seatCool(cv, stroke, cx, cy, sz, mirror = !s.driver xor mirror)
                ClimatePages.Slot.MaxAc -> { StripIcons.snowflake(cv, stroke, cx - 30f, cy, sz * .8f); cv.drawText("MAX", cx + 16f, cy + 9f, text) }
                is ClimatePages.Slot.Airflow -> StripIcons.airflow(cv, stroke, cx, cy, sz, rd.airflow, mirror = !s.driver xor mirror)
            }
        }

        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val notePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val notePill = RectF()

        /** The "−" and "+" of a place [w] wide centred on [cx]: each in the middle of its STEP_HIT_PX hit area. */
        private fun steps(cv: Canvas, cx: Float, cy: Float, w: Float) {
            val hit = minOf(ClimatePages.STEP_HIT_PX, w / 3f)
            val sw = stroke.strokeWidth
            stroke.strokeWidth = 3.2f; stroke.alpha = 255
            StripIcons.minus(cv, stroke, cx - w / 2f + hit / 2f, cy, 18f)
            StripIcons.plus(cv, stroke, cx + w / 2f - hit / 2f, cy, 18f)
            stroke.strokeWidth = sw
        }

        // ---- touches ----

        private var downX = 0f
        private var downY = 0f
        /** What the finger came down on (the page as it was then, the place, and where in it). */
        private var downHit: ClimatePages.Hit? = null
        private var horizontal = false

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    anim?.cancel(); from = null; offset = 0f
                    downX = e.x; downY = e.y; horizontal = false
                    downHit = ClimatePages.hitAt(e.x, bar.left, bar.right, page, DriveSide.rhd)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.x - downX; val dy = e.y - downY
                    if (horizontal || ClimatePages.swiping(dx, dy)) {
                        horizontal = true
                        // the page follows the finger (from where it passed the tap slop), a little stiffly at the ends
                        val follow = dx - Math.signum(dx) * ClimatePages.TAP_SLOP_PX
                        val atEnd = (dx > 0 && page == 0) || (dx < 0 && page == ClimatePages.PAGES - 1)
                        offset = if (atEnd) follow / 4f else follow
                        invalidate()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    val dx = e.x - downX; val dy = e.y - downY
                    when (ClimatePages.gesture(dx, dy)) {
                        ClimatePages.Gesture.NEXT_PAGE, ClimatePages.Gesture.PREVIOUS_PAGE -> {
                            val next = ClimatePages.afterSwipe(page, dx)
                            if (next != page) slideTo(next, dx, offset) else settle()
                        }
                        ClimatePages.Gesture.TAP -> { settle(); if (ClimatePages.tapAfter(horizontal)) downHit?.let { tapped(it) } }
                        ClimatePages.Gesture.NONE -> settle()
                    }
                    downHit = null
                }
                MotionEvent.ACTION_CANCEL -> { downHit = null; settle() }
            }
            return true
        }

        private fun tapped(h: ClimatePages.Hit) {
            val action = ClimatePages.tapAction(h.slot, h.zone)
            if (action == ClimatePages.TapAction.NONE) return
            performClick()
            alpha = .85f; animate().alpha(1f).setDuration(250).start()
            when (action) {
                ClimatePages.TapAction.STEP_DOWN, ClimatePages.TapAction.STEP_UP -> step(h.slot, ClimatePages.stepDir(action))
                ClimatePages.TapAction.MUTE -> toggleMute()
                ClimatePages.TapAction.PRESS -> tap(h.slot)
                ClimatePages.TapAction.NONE -> {}
            }
        }

        override fun performClick(): Boolean { super.performClick(); return true }

        private fun settle() {
            if (offset == 0f) { invalidate(); return }
            val start = offset
            anim = ValueAnimator.ofFloat(start, 0f).apply {
                duration = 160
                addUpdateListener { offset = it.animatedValue as Float; invalidate() }
                start()
            }
        }

        /** Slides to page [next]: the old page leaves the way the finger went, the new one comes in from the other side. */
        private fun slideTo(next: Int, dx: Float, followed: Float) {
            val w = bar.width()
            from = page
            page = next
            // the new page starts a whole bar away on the far side, minus how far the finger already went
            val start = if (dx < 0) w + minOf(followed, 0f) else -w + maxOf(followed, 0f)
            offset = start
            anim = ValueAnimator.ofFloat(start, 0f).apply {
                duration = 220
                addUpdateListener { offset = it.animatedValue as Float; invalidate() }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) { from = null; invalidate() }
                })
                start()
            }
            contentDescription = "Climate strip, page ${page + 1} of ${ClimatePages.PAGES}: ${ClimatePages.title(page)}"
        }
    }
}
