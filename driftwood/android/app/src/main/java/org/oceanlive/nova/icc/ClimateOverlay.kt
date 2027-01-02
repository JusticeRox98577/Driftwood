package org.oceanlive.nova.icc

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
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
import org.oceanlive.nova.ui.StockClimateNews
import org.oceanlive.nova.ui.Tab
import kotlin.concurrent.thread

/**
 * Driftwood's climate strip on the climate display (display 1, 1280 x 400; only its top 66 rows show and take
 * touches). Where Fisker's home app and its strip are hidden on the car, this is the strip: a single rounded bar in
 * the look's deep teal (icc/ClimateColours.kt), thin white line icons, two pages and one that can be switched on (icc/ClimatePages.kt) changed by swiping the
 * bar left or right, with tiny page dots at its foot. No swap button, no page switch, nothing pressed underneath.
 *
 * Every press goes through Driftwood's own confirmed paths: VhalBridge.writeClimate (ClimateControl's list, any gear,
 * never Demo), the set temperatures through ClimateControl.setTemp (VhalBridge.writeTemp) via CarButtonsRunner.temp,
 * the fan via CarButtonsRunner.fan, the amplifier's volume via CarButtonsRunner.volume (VhalBridge.writeVolume;
 * Android's media volume without the bridge), MAX A/C as a macro of those
 * (ClimateActions). The values come from the car's status readings: one batched read-only request every
 * [ClimatePages.POLL_MS] while the strip is up (and the car's buttons and the screen's own reads in between).
 *
 * On the Stock look the same window, readings and presses are drawn and laid out as the car's own strip
 * (icc/StockStripPages.kt, icc/StockStripFace.kt). If that ever fails, the strip below takes its place until Driftwood
 * starts again: this display is never left without its controls.
 *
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
    private const val ADJUST_PAGE = "stockClimateAdjustPage"
    fun adjustPageEnabled(c: Context) = prefs(c).getBoolean(ADJUST_PAGE, false)
    fun setAdjustPageEnabled(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean(ADJUST_PAGE, enabled).apply()
        strip?.setAdjustPage(enabled)
    }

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
     * [keepBar]: the bar on screen stays while Fisker's launcher is there (just brought back it shows its own only after a restart).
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
                main.post { launcherState.value = st; if (!keepBar || st != FiskerLauncher.State.INSTALLED) apply(app) }
                runCatching { ScreenSleep.launcherSeen(app, st) }     // back by itself, at a screen sleep time it doesn't know?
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

    /**
     * A tap on Fisker's or Driftwood's bar in Settings (ui/StockFirst.kt): shows that one, with Driftwood's strip switched on
     * again if it was off (that switch is another thing: it leaves the display to whatever is there). Returns why it couldn't, or null.
     */
    fun pick(c: Context, fisker: Boolean): String? {
        ClimateBar.refused(fisker, launcherState.value, org.oceanlive.nova.SafeStart.paused)?.let { return it }
        if (!enabled(c)) setEnabled(c, true)
        setChoice(c, if (fisker) ClimateBar.Choice.FISKER else ClimateBar.Choice.DRIFTWOOD)
        return null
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
    /** The display the strip's window is on (null: it isn't up). Main thread. */
    internal val displayNow: Int? get() = stripDisplay.takeIf { strip != null }
    private var watching = false

    /** Whether this screen has the climate display at all (no display, no "Climate bar" tile). */
    fun hasDisplay(c: Context): Boolean = runCatching { display(c) != null }.getOrDefault(false)

    private val shownState = MutableStateFlow(false)
    /** Whether the strip is really up on the climate display now (its window added), not just switched on. */
    val shown: StateFlow<Boolean> get() = shownState

    /** The climate display (InlayDisplay.strip): never the driver display. Until it is there the strip waits ([armRetry], [displays]). */
    private fun display(c: Context): Display? {
        val dm = c.getSystemService(DisplayManager::class.java) ?: return null
        return InlayDisplay.strip(dm.displays.map { InlayDisplay.Info(it.displayId, true, it.mode.physicalWidth, it.mode.physicalHeight) })?.let(dm::getDisplay)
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
            apply(app) // Both the service and Home can start the same strip.
        }
    }

    fun stop() = main.post {
        main.removeCallbacks(bridgeWatch); main.removeCallbacks(retry)
        if (watching) { watching = false; runCatching { appContext?.getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(displays) } }
        removeAll()
    }

    /**
     * Redraws the strip in the current look's colours (Settings, Theme changes, or Driftwood's day and night): they are
     * read at each draw, with the thin glowing rim of a look that has a strip accent (Galaxy). To or from Stock it is
     * another strip, which reads the car at once.
     */
    fun restyle() = main.post {
        val s = strip ?: return@post
        s.invalidate()
        // a theme of the driver's own has another font than the rest (ui/AppFonts.kt)
        if ((org.oceanlive.nova.ui.Themes.current.mine != null) != ownFont) (s as? StripView)?.refont()
        if (stockNow() != stockRead) { main.removeCallbacks(poll); main.post(poll) }
    }

    /** Whether the strip was given its font for a theme of the driver's own. */
    private var ownFont = false

    /** Another font (ui/AppFonts.kt): the strip is drawn with it from now on. */
    fun refont() = main.post { (strip as? StripView)?.refont() }

    // ---- the Stock look's own strip ----

    /** Why the Stock look's strip isn't used any more in this run of Driftwood; null: it works. */
    @Volatile private var stockBroken: Throwable? = null
    /** Whether the last look at the car asked for what only the Stock look's strip shows. */
    @Volatile private var stockRead = false

    /** Whether the strip is the Stock look's: that look, as long as its strip works. */
    private fun stockNow(): Boolean = org.oceanlive.nova.ui.Themes.current.stock && stockBroken == null

    private fun stockFailed(t: Throwable) {
        if (stockBroken != null) return
        stockBroken = t
        DriveLog.add("climate strip: the Stock look's one failed (${t.javaClass.simpleName}); Driftwood's own shows")
        strip?.invalidate()
    }

    /** Where its pictures come from, and what makes it in [View] with a way to take the note away (both replaceable in tests). */
    private var stockPictures: org.oceanlive.nova.ui.StripPictures = org.oceanlive.nova.ui.StripArt
    private val ownStockFace: (View, () -> Unit) -> StripFace = { v, noteOff ->
        StockStripFace(v, { StockStripFace.Shown(feedback.shown(readings), fahrenheit(), DriveSide.rhd, StockClimate.offers.value) }, ::act, noteOff, ::stockFailed, stockPictures, adjustEnabled = adjustPageEnabled(v.context))
    }
    private var stockFace = ownStockFace

    /** For the screenshot tests: the strip view itself, not added to any window. */
    internal fun previewStrip(c: Context): View = StripView(c)

    /**
     * Tests: shows [r] whatever the car says; [face]: in place of the Stock look's own; [pictures]: in place of its own; as
     * at the start with nothing given. [up]: a [previewStrip] that counts as the one on the climate display.
     */
    internal fun setForPreview(r: ClimatePages.Readings = ClimatePages.Readings(), pictures: org.oceanlive.nova.ui.StripPictures? = null, up: View? = null, face: ((View) -> StripFace)? = null) {
        readings = r; stockBroken = null; fromBefore = false; frontAt = Long.MIN_VALUE / 2
        heldUntil.clear(); steppedAt.clear(); seatPress.clear(); cancelAirflow(); feedback.clear()
        main.removeCallbacks(earlyRead); earlyQueued = false
        stockPictures = pictures ?: org.oceanlive.nova.ui.StripArt
        stockFace = face?.let { f -> { v, _ -> f(v) } } ?: ownStockFace
        strip = up as StripView?; appContext = up?.context
    }
    /** Tests: a note on a [previewStrip]; what the strip shows; the screens went dark; a tap that does [a]. */
    internal fun previewNote(v: View, text: String) = (v as StripView).note(text)
    internal val previewReadings: ClimatePages.Readings get() = readings
    internal fun previewDark() = dark()
    internal fun previewAct(a: StockStripPages.Act): Boolean = act(a)

    private fun removeAll() {
        cancelAirflow(); feedback.clear()
        main.removeCallbacks(earlyRead); earlyQueued = false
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
     * Feedback (the car's buttons, the strip's presses, the screen turn): on the strip when it is up, else a short message
     * with [icon] on the main screen. Any thread. [refresh]: reread the car soon after (false for a held rocker's repeats).
     * [sent]: the value [text] tells of just went out, for a press made at [asked] (elapsedRealtime): the Stock look's
     * strip shows it in its place at once, and says it in words only where that place isn't in sight.
     */
    fun flash(text: String, fallback: Context? = null, refresh: Boolean = true, sent: ClimatePages.Sent? = null, asked: Long = 0,
              icon: org.oceanlive.nova.message.MessageIcon = org.oceanlive.nova.message.MessageIcon.CLIMATE) = main.post {
        val s = strip
        // Roller feedback is immediate, but the amplifier needs time to settle before verification.
        if (s != null) { if (sent == null || !showSent(s, sent, asked)) s.note(text); if (refresh) { main.removeCallbacks(poll); main.postDelayed(poll, 1200) } }
        else (appContext ?: fallback)?.let { c -> org.oceanlive.nova.message.Messages.show(c, text, icon) }
    }

    /** [v] on the Stock look's strip at once, as after a step from the strip; whether it can be seen there now. Main thread. */
    private fun showSent(s: StripView, v: ClimatePages.Sent, asked: Long): Boolean {
        if (!stockNow()) return false
        // a step made on the strip since then already shows further on
        val newer = ClimatePages.heldFor(v).filter { (steppedAt[it] ?: Long.MIN_VALUE) > asked }.toSet()
        readings = ClimatePages.withSent(readings, v, newer)
        for (h in ClimatePages.heldFor(v) - newer) hold(h)
        s.invalidate()
        return s.showsAlready(v)
    }

    // ---- the readings ----

    @Volatile private var readings = ClimatePages.Readings()
    /** The [readings] are from before the screens went dark: no press takes its way from them. Main thread. */
    private var fromBefore = false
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

    /** What goes with the readings (see StripRequest). [reader]'s alone. */
    private val request = StripRequest(left = { DriveLog.add("climate strip: no answer with the climate's switch and SYNC in the request; left out") }) { names ->
        VhalBridge.readBatch(names.mapNotNull { VhalProps.byName[it] })
    }

    /** The screens are dark, so nothing is read. Main thread. */
    private fun dark() { cancelAirflow(); feedback.clear(); fromBefore = true; strip?.rest() }

    private var showingCall = false
    private val poll = object : Runnable {
        override fun run() {
            val c = appContext ?: return
            if (strip == null) return
            if (!interactive(c)) {
                dark()
                main.removeCallbacks(this)
                main.postDelayed(this, DARK_POLL_MS)
                return
            }
            lookCheck(c)
            if (!reading) {
                reading = true
                val stock = stockNow()
                stockRead = stock
                val submitted = runCatching { reader.execute {
                    val asked = SystemClock.elapsedRealtime()
                    try {
                        // with power, SYNC and the seat levels in the same request
                        val raw = if (VhalBridge.available()) runCatching { request.raw() }.getOrDefault(emptyList()) else emptyList()
                        var r = StockStripPages.more(raw, ClimatePages.readings(raw, readings).copy(seats = ClimateActions.seats.value))
                        // what is heard is the amplifier's volume (read above); Android's only without it
                        val amp = AmpVolume.reading(raw.getOrNull(ClimatePages.VOLUME_INDEX))
                        if (amp == null && stock) r = r.copy(volume = null, volumeMax = null)      // no number rather than a wrong one
                        else if (amp == null) {
                            val (vol, max) = ClimateActions.volumeNow(c)
                            r = r.copy(volume = vol, volumeMax = max)
                        }
                        if (raw.isNotEmpty()) ClimateActions.observe(r)
                        val had = StockClimate.offers.value
                        StockClimate.heard(StockStripPages.heard(raw))
                        val changed = StockClimate.offers.value != had
                        r = r.copy(maxAc = ClimateActions.maxAc.value.engaged)
                        // only the car itself says whether the speakers are on again, and whether it kept the level sent last
                        val notKept = CarButtonsRunner.observeVolume(c, amp, asked)
                        r = r.copy(muted = CarButtonsRunner.mutedShown(c, amp))
                        val call = AmpVolume.inCall(c)
                        if (call) r = r.copy(volume = AmpVolume.phoneShown(), volumeMax = AmpVolume.MAX, muted = false)
                        if (CarButtonsRunner.fanOffByStrip && r.toggles[ClimateControl.Control.AC] == true) CarButtonsRunner.fanOffByStrip = false
                        r = r.copy(fanOff = fanOffShown(CarButtonsRunner.fanOffByStrip, r.toggles[ClimateControl.Control.AC]))
                        main.post {
                            fromBefore = false
                            // values just stepped from here stay as shown until the car's reading catches up
                            if (call != showingCall) heldUntil.remove(ClimatePages.Held.VOLUME)
                            showingCall = call
                            if (notKept && !call) heldUntil.remove(ClimatePages.Held.VOLUME)       // it has, and is another one
                            val shown = ClimatePages.held(r, readings, heldNow())
                            if (feedback.observe(r, asked) || shown != readings || changed) { readings = shown; strip?.invalidate() }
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
    // One early batched read per burst. Do not keep pushing the next poll back on every tap.
    private var earlyQueued = false
    private val earlyRead = Runnable {
        earlyQueued = false
        if (strip != null && !reading) {
            main.removeCallbacks(poll)
            poll.run()
        }
    }
    private fun reread() {
        main.post {
            if (strip != null && !earlyQueued) earlyQueued = main.postDelayed(earlyRead, 300L)
        }
    }

    private val feedback = StripFeedback()
    private fun preview(key: StockStripPages.Act, value: Int): StripFeedback.Change {
        val change = feedback.begin(key, value, SystemClock.elapsedRealtime())
        strip?.invalidate()
        main.postDelayed({
            if (feedback.finish(change)) strip?.invalidate()
        }, CarButtons.PENDING_MS)
        return change
    }

    private fun reject(change: StripFeedback.Change?) {
        if (change != null && feedback.finish(change)) strip?.invalidate()
    }

    // Both air-direction icons change the same setting. Only send the final choice.
    private val airSlot = ClimatePages.Slot.Airflow(true)
    private val airKey = StockStripPages.Act.Press(airSlot)
    private var queuedAir: StripFeedback.Change? = null
    private var airRevision = 0L
    private val sendAir = Runnable {
        val choice = queuedAir ?: return@Runnable
        queuedAir = null
        if (airRevision == ClimateActions.directionRevision()) tap(airSlot, choice.value)
        else reject(choice)
    }
    private fun cancelAirflow() {
        main.removeCallbacks(sendAir)
        reject(queuedAir)
        queuedAir = null
    }

    private fun tap(s: ClimatePages.Slot, settledAir: Int? = null) {
        val app = appContext ?: return
        if (s is ClimatePages.Slot.Airflow && settledAir == null) {
            val revision = ClimateActions.directionRevision()
            if (airRevision != revision) cancelAirflow()
            airRevision = revision
            val next = ClimateControl.airflowNext(queuedAir?.value ?: feedback.shown(readings).airflow)
            main.removeCallbacks(sendAir)
            queuedAir = preview(airKey, next)
            main.postDelayed(sendAir, 400L)
            return
        }
        if (s == ClimatePages.Slot.MaxAc || s is ClimatePages.Slot.Toggle &&
            (s.control == ClimateControl.Control.FRONT_DEFROST || s.control == ClimateControl.Control.AUTO)) cancelAirflow()
        when (s) {
            ClimatePages.Slot.OpenClimate -> runCatching { org.oceanlive.nova.ui.openDriftwoodAt(app, Tab.CLIMATE, null) }
            ClimatePages.Slot.MaxAc -> ClimateActions.pressMaxAc { note(it); main.post { readings = readings.copy(maxAc = ClimateActions.maxAc.value.engaged); strip?.invalidate() }; reread() }
            is ClimatePages.Slot.Toggle, is ClimatePages.Slot.Seat, is ClimatePages.Slot.Airflow -> {
                val control = ClimatePages.control(s) ?: return
                val level = when (s) {
                    // a press still on its way counts as sent, or a quick second tap would send its level again
                    is ClimatePages.Slot.Seat -> seatPress[s.driver]?.level ?: feedback.shown(readings).seats[s.driver]
                    is ClimatePages.Slot.Airflow -> readings.airflow
                    else -> null
                }
                val value = settledAir ?: ClimatePages.valueFor(s, level)
                val change = feedback.previewValue(s, value, readings)?.let { preview(StockStripPages.Act.Press(s), it) }
                val press = (s as? ClimatePages.Slot.Seat)?.let { SeatPress(value).also { p -> seatPress[s.driver] = p } }
                val done = { r: VhalBridge.Result ->
                    if (r is VhalBridge.Result.Err) note("${control.label}: ${r.message}")
                    main.post {
                        if (s is ClimatePages.Slot.Seat && seatPress[s.driver] === press) seatPress.remove(s.driver)
                        if (r is VhalBridge.Result.Err) {
                            reject(change)
                            // the defrost didn't go out: the next tap may
                            if (control == ClimateControl.Control.FRONT_DEFROST) frontAt = Long.MIN_VALUE / 2
                            return@post
                        }
                        readings = when (s) {
                            is ClimatePages.Slot.Seat -> readings.copy(seats = readings.seats + (s.driver to value))
                            else -> readings
                        }
                        strip?.invalidate()
                    }
                    reread()
                }
                if (control == ClimateControl.Control.FRONT_DEFROST) ClimateActions.frontDefrost(readings.toggles[control], done)
                else ClimateActions.send(control, value, done)
            }
            else -> {}                                  // adjustable places: their "−" / "+" step (StripView)
        }
    }

    /** The seat levels on their way to the car, by side (driver true). Main thread. */
    private class SeatPress(val level: Int)
    private val seatPress = HashMap<Boolean, SeatPress>()

    /** When the windshield defrost was last pressed on the Stock look's strip (uptime ms). Main thread. */
    private var frontAt = Long.MIN_VALUE / 2

    /**
     * What a tap on the Stock look's strip does: the presses and steps of every look's strip ([tap], [step]); SYNC and the
     * climate's switch go the climate page's way. Returns whether it was taken: only then the place lights up.
     */
    private fun act(a: StockStripPages.Act): Boolean {
        when (a) {
            is StockStripPages.Act.Press -> {
                if (ClimatePages.control(a.slot) == ClimateControl.Control.FRONT_DEFROST) {
                    val now = SystemClock.uptimeMillis()
                    if (!StockStripPages.frontMayGo(now - frontAt)) return false
                    frontAt = now
                }
                tap(a.slot)
            }
            is StockStripPages.Act.Step -> return step(a.slot, a.dir)
            StockStripPages.Act.Mute -> return toggleMute()
            StockStripPages.Act.Sync -> {
                if (fromBefore) return notRead("SYNC")
                val on = readings.sync ?: return notRead("SYNC")
                val change = preview(a, if (on) 0 else 1)
                StockClimate.sync(!on) { said("SYNC", it, change) }
                sayNew()
                reread()
            }
            StockStripPages.Act.AutoOn -> {
                cancelAirflow()
                val power = preview(StockStripPages.Act.Power, 1)
                val auto = preview(StockStripPages.Act.Press(ClimatePages.Slot.Toggle(ClimateControl.Control.AUTO)), 1)
                strip?.note("AUTO", 900)
                StockClimate.autoOn(fanStopped = readings.fanOff || readings.fan == 0) { result ->
                    main.post {
                        if (result.isOk) {
                            CarButtonsRunner.fanOffByStrip = false
                            readings = readings.copy(fanOff = false)
                        } else reject(power)
                    }
                    said("AUTO", result, auto)
                }
                reread()
            }
            StockStripPages.Act.Power -> {
                cancelAirflow()
                if (fromBefore) return notRead("Climate")
                // off by stepping the fan down past 1: back on the same way
                if (readings.fanOff && readings.power != false) return step(ClimatePages.Slot.Fan, 1)
                val on = StockStripPages.powerPress(readings) ?: return notRead("Climate")
                val change = preview(a, if (on) 1 else 0)
                StockClimate.power(on) { said("Climate", it, change) }
                sayNew()
                reread()
            }
            // for the first the strip slides by itself, and the other is nothing
            StockStripPages.Act.ToAdjust, StockStripPages.Act.None -> return false
        }
        return true
    }

    /** The first press of climate power or SYNC, wherever that is, says once that they are new. */
    private fun sayNew() { appContext?.let { StockClimateNews.take(it, StockClimateNews.keys(StockClimate.offers.value)) }?.let(::note) }

    /** Nobody knows which way a tap on [what] should go: nothing is sent, and the car is read at once for the next one. */
    private fun notRead(what: String): Boolean {
        note("$what: ${StockClimate.NOT_READ}")
        main.removeCallbacks(poll); main.post(poll)
        return false
    }

    private fun said(what: String, r: VhalBridge.Result, change: StripFeedback.Change) {
        if (r is VhalBridge.Result.Err) {
            main.post { reject(change) }
            note("$what: ${r.message}")
        }
        reread()
    }

    /** When each value stepped from here stops standing in for the car's reading (uptime ms). Main thread. */
    private val heldUntil = HashMap<ClimatePages.Held, Long>()
    /** When each was last stepped on the strip itself (elapsedRealtime). Main thread. */
    private val steppedAt = HashMap<ClimatePages.Held, Long>()

    private fun heldNow(): Set<ClimatePages.Held> {
        val now = SystemClock.uptimeMillis()
        return heldUntil.filterValues { it > now }.keys
    }

    private fun hold(s: ClimatePages.Slot) { ClimatePages.heldFor(s)?.let { hold(it) } }
    private fun hold(h: ClimatePages.Held) { heldUntil[h] = SystemClock.uptimeMillis() + CarButtons.PENDING_MS }

    /**
     * One step [dir] on a temperature, the fan or the volume (its "−" or "+" tapped), through the same paths as the car's
     * own buttons: CarButtonsRunner.temp / fan / volume (fan "−" at 1: ClimateControl.fanPlan; volume "+" while the
     * speakers are off puts them back on). The new value shows at once, but only when the runner took the step (it
     * drops a press while two changes are in flight: then a note, and the shown value stays), then the car is reread.
     * Returns whether it did. Main thread.
     */
    private fun step(s: ClimatePages.Slot, dir: Int): Boolean {
        appContext ?: return false
        val asked = SystemClock.elapsedRealtime()
        val taken = when (s) {
            is ClimatePages.Slot.Temp -> CarButtonsRunner.temp(s.driver, dir)
            ClimatePages.Slot.Fan -> CarButtonsRunner.fan(dir)
            ClimatePages.Slot.Volume -> CarButtonsRunner.volume(dir) { v, m -> volumeShown(v, m) }
            else -> return false
        }
        if (taken) { ClimatePages.heldFor(s)?.let { steppedAt[it] = asked }; readings = ClimatePages.stepped(readings, s, dir, fahrenheit()); hold(s); strip?.invalidate() }
        else note("Busy, tap again")
        reread()
        return taken
    }

    /** A volume just set from here (the strip, the roller, the wheel, quick settings), shown at once, and the speaker's slash with it. Any thread. */
    internal fun volumeShown(v: Int?, m: Int?) {
        // without the bridge it is Android's volume, which isn't what is heard
        if (v == null || (stockNow() && VhalBridge.availableCached() != true)) return
        val muted = !AmpVolume.inCall(appContext) && (appContext?.let { CarButtonsRunner.mutedShown(it, v) } ?: false)
        main.post { readings = readings.copy(volume = v, volumeMax = m, muted = muted); hold(ClimatePages.Slot.Volume); strip?.invalidate() }
    }

    /** The middle of the volume place tapped: speakers off, or back on (CarButtonsRunner.toggleMute); whether it was taken. Main thread. */
    private fun toggleMute(): Boolean {
        val app = appContext ?: return false
        // the call's volume stands there: a tap on it would turn the music off, unseen
        if (AmpVolume.inCall(app)) return false
        // speakers on/off is the amplifier's: it needs the bridge (CarButtonsRunner.toggleMute sends nothing without)
        if (VhalBridge.availableCached() != true) {
            note(if (CarButtonsRunner.speakersOff(app)) AmpMute.OFF_NO_BRIDGE else "Speakers on/off: bridge not answering"); return false
        }
        val taken = CarButtonsRunner.toggleMute(app) { v, m -> volumeShown(v, m) }
        if (!taken) note("Busy, tap again")
        reread()
        return taken
    }

    // ---- the view ----

    /**
     * The whole strip, drawn in its own pixels: the black strip, the rounded bar, its places, the page dots and
     * a note. It handles its touches itself: a tap on a place (ClimatePages.tapAction), a finger that stays on the fan, and a
     * horizontal swipe (the page follows the finger once it is past the tap slop, then slides into place).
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
        /** How many pages there are: the third only where the driver wants it. */
        private var count = ClimatePages.pageCount(adjustPageEnabled(c))
        /** The page's offset while it follows a finger or slides in (px, 0 at rest). */
        private var offset = 0f
        private var from: Int? = null
        private var anim: ValueAnimator? = null
        /** The Stock look's strip while that look is on; null: this one. */
        private var face: StripFace? = null
        private var noteText: String? = null
        private var noteUntil = 0L
        private val endNote = Runnable { noteText = null; invalidate() }

        fun note(t: String, ms: Long = 3_500) {
            noteText = t; noteUntil = SystemClock.uptimeMillis() + ms
            removeCallbacks(endNote); postDelayed(endNote, ms); invalidate()
            face?.used()
        }
        private fun noteOff() { removeCallbacks(endNote); endNote.run() }

        /** The Stock look's strip: a value that was just sent is in sight, so no words are needed. */
        fun showsAlready(v: ClimatePages.Sent): Boolean = face?.let { it.used(); StockStripPages.inSight(it.page, v, readings) } ?: false
        /** The screens are dark. */
        fun rest() { face?.rest() }
        fun setAdjustPage(enabled: Boolean) {
            (face as? StockStripFace)?.setAdjustPage(enabled)
            count = ClimatePages.pageCount(enabled)
            removeCallbacks(hold); downHit = null; over = true; anim?.cancel(); from = null; offset = 0f
            if (page >= count) page = ClimatePages.CLIMATE
            invalidate()
        }

        /** Runs [what] on the Stock look's strip; null: another look, or it failed, and the strip below draws and takes the touch. */
        private inline fun <T : Any> onStock(what: (StripFace) -> T): T? {
            if (stockNow()) try {
                return what(face ?: stockFace(this) { noteOff() }.also { face = it })
            } catch (t: Throwable) { stockFailed(t) }
            face?.let { f -> face = null; downHit = null; runCatching { f.gone() } }
            return null
        }

        /** Both strips' words in the font as it is now; the Stock look's one is made anew. */
        fun refont() {
            ownFont = org.oceanlive.nova.ui.Themes.current.mine != null
            val f = org.oceanlive.nova.ui.AppFonts.face(context, 700)
            text.typeface = f ?: Typeface.create(Typeface.DEFAULT, Typeface.BOLD); small.typeface = f ?: Typeface.DEFAULT_BOLD
            face?.let { old -> face = null; downHit = null; runCatching { old.gone() } }
            invalidate()
        }
        init { refont() }

        override fun onDetachedFromWindow() { super.onDetachedFromWindow(); removeCallbacks(hold); face?.let { f -> face = null; runCatching { f.gone() } } }

        /** The look [fill], [notePaint] and [lit] are made for; null: to make again. */
        private var shownLook: org.oceanlive.nova.ui.NovaLook? = null
        /** What stands behind a sign that is on, and the sign's own colour there. */
        private var lit = Color.WHITE
        private var onLit = Color.BLACK
        /** The words and icons. */
        private var ink = Color.WHITE
        private var radius = ClimatePages.Sizes.RADIUS
        /** The bar of a theme of the driver's own with a design or words of its own (icc/StripDesigns.kt); null: this one. */
        private var design: StripPainter? = null
        private val painter by lazy { StripPainter(context) }
        /** What is painted: the bar, or with a design without round corners the strip from edge to edge. */
        private val ground = RectF()

        /** The bar's paints in the current look's colours, made again only when it (or the bar's size) changed. */
        private fun colours() {
            val look = org.oceanlive.nova.ui.Themes.current
            if (look == shownLook) return
            shownLook = look
            val c = ClimateColours.of(look)
            val end = c.end.toArgb(); val mid = c.mid.toArgb()
            fill.shader = LinearGradient(bar.left, 0f, bar.right, 0f, intArrayOf(end, mid, end), floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP)
            notePaint.color = c.note.copy(alpha = .94f).toArgb()
            lit = c.onFill.toArgb(); onLit = c.onText.toArgb()
            ink = c.ink.toArgb()
            radius = ClimatePages.Sizes.RADIUS * (look.strip?.corners ?: 1f)
            design = look.strip?.takeIf { it.drawn }?.let { s -> painter.also { it.wear(s, c) } }
            ground.set(bar)
            if (design?.flat == true && radius < 1f) ground.inset(-z.INSET.toFloat(), -z.INSET.toFloat())
        }

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
            bar.set(z.INSET.toFloat(), z.INSET.toFloat(), w - z.INSET.toFloat(), minOf(h, z.STRIP_H) - z.INSET.toFloat())
            shownLook = null
            glow.shader = LinearGradient(0f, bar.top, 0f, bar.bottom,
                intArrayOf(Color.argb(30, 255, 255, 255), Color.argb(0, 255, 255, 255), Color.argb(22, 0, 0, 0)),
                floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP)
        }

        override fun onDraw(cv: Canvas) {
            val whole = cv.save()
            val drawn = onStock { it.draw(cv, noteText) }
            cv.restoreToCount(whole)
            if (drawn != null) return
            colours()
            cv.drawColor(Color.BLACK)
            val r = radius
            cv.drawRoundRect(ground, r, r, fill)
            if (design?.flat != true) cv.drawRoundRect(bar, r, r, glow)   // the slight vertical sheen
            if (shownLook?.strip?.rim == true) {
                // a theme of the driver's own: the same rim in its highlight's colour
                rim.color = lit
                rim.alpha = 70; rim.strokeWidth = 7f; cv.drawRoundRect(bar, r, r, rim)
                rim.alpha = 235; rim.strokeWidth = 2f; cv.drawRoundRect(bar, r, r, rim)
            }
            org.oceanlive.nova.ui.Themes.current.stripAccent?.let { a ->
                // the look's accent (Galaxy): a soft glow and a thin bright rim round the bar, two strokes, no allocation
                rim.color = android.graphics.Color.argb(255, (a.red * 255).toInt(), (a.green * 255).toInt(), (a.blue * 255).toInt())
                rim.alpha = 70; rim.strokeWidth = 7f; cv.drawRoundRect(bar, r, r, rim)
                rim.alpha = 235; rim.strokeWidth = 2f; cv.drawRoundRect(bar, r, r, rim)
            }
            cv.save()
            cv.clipRect(ground)
            design?.ground(cv, ground)
            drawPage(cv, page, offset)
            from?.let { drawPage(cv, it, offset + (if (offset > 0) -bar.width() else bar.width())) }
            cv.restore()
            // the page dots, tiny, at the bar's foot
            for (i in 0 until count) {
                small.color = ink; small.alpha = if (i == page) 255 else 90
                cv.drawCircle(bar.centerX() + (i - (count - 1) / 2f) * 12f, design?.dotsAt(ground) ?: (bar.bottom - 3.5f), 2.2f, small)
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
            val rd = feedback.shown(readings); val f = fahrenheit()
            for ((i, s) in slots.withIndex()) {
                val cx = bar.left + w * (i + .5f) + dx
                if (cx < bar.left - w || cx > bar.right + w) continue
                val steps = ClimatePages.steps(p, s)
                val l = ClimatePages.look(s, rd, f, steps)
                // what a tap or holding it does is said under the figure while it is on
                val line = when {
                    p != ClimatePages.CLIMATE -> null
                    s is ClimatePages.Slot.Temp && rd.sync == true -> "SYNC"
                    s == ClimatePages.Slot.Fan && rd.toggles[ClimateControl.Control.AUTO] == true && l.text != "Off" -> "AUTO"
                    else -> null
                }
                val lift = if (line != null || design == null && s == ClimatePages.Slot.Fan) 7f else 0f
                design?.place(cv, ground, s, l, rd, cx, w, DriveSide.rhd, f, steps, lift) ?: draw(cv, s, l, cx, bar.centerY() - 2f, rd, w, steps, lift, levels = line == null)
                // (in a theme of the driver's own the highlight may be too dark for words)
                if (line != null) { small.color = if (design == null) lit else ink; small.alpha = 255; small.textSize = 14f; cv.drawText(line, cx, bar.centerY() + 17f, small) }
            }
        }

        /**
         * One place, [w] wide round [cx]. A value with its "−" and "+" stands in a tray of its own; what is on stands on the
         * look's bright colour with dark signs, as the tiles of the climate page do; what warms on [ClimatePages.Sizes.WARM].
         */
        private fun draw(cv: Canvas, s: ClimatePages.Slot, l: ClimatePages.Look, cx: Float, cy: Float, rd: ClimatePages.Readings, w: Float, steps: Boolean, lift: Float, levels: Boolean) {
            val on = l.tone == ClimatePages.Tone.ACTIVE
            val warm = on && (s is ClimatePages.Slot.Seat || s is ClimatePages.Slot.Toggle && s.control == ClimateControl.Control.WHEEL_HEAT)
            val sz = z.ICON_PX
            val sign = when (s) {
                ClimatePages.Slot.OpenClimate -> 14f
                ClimatePages.Slot.Fan -> 27f
                ClimatePages.Slot.Volume -> 24f
                ClimatePages.Slot.MaxAc -> 25f
                is ClimatePages.Slot.Toggle -> if (s.control == ClimateControl.Control.AC) 25f else 0f
                else -> 0f
            }
            val words = if (s is ClimatePages.Slot.Seat) null else l.text
            val size = when (s) {
                is ClimatePages.Slot.Temp -> if (lift > 0f) 40f else if (fahrenheit()) z.WARMTH_F_PX else z.VALUE_PX
                ClimatePages.Slot.Fan -> 35f                                // (its steps, or AUTO, stand under it)
                ClimatePages.Slot.Volume -> z.VALUE_PX
                ClimatePages.Slot.OpenClimate -> z.NAME_PX
                else -> z.WORD_PX
            }
            val wide = if (words != null) measured(words, sign, size, if (steps) w - 2 * (ClimatePages.STEP_HIT_PX / 2 + STEP_R + 5f) else w - 2 * (GAP + PAD)) else if (s is ClimatePages.Slot.Seat) sz + SEAT_BARS else sz
            // what it stands on
            when {
                steps -> tray(cv, cx, cy, w / 2f - GAP, ink, 20)
                ClimatePages.adjustable(s) -> tray(cv, cx, cy, maxOf(wide / 2f + PAD + 6f, 54f), ink, 20)
                s == ClimatePages.Slot.OpenClimate -> tray(cv, cx, cy, wide / 2f + PAD + 4f, ink, 46)
                warm -> tray(cv, cx, cy, wide / 2f + PAD, z.WARM, 255)
                on && s !is ClimatePages.Slot.Airflow -> tray(cv, cx, cy, wide / 2f + PAD, lit, 255)
            }
            val own = when { warm -> WARM_INK; on && s !is ClimatePages.Slot.Airflow -> onLit; else -> ink }
            stroke.color = own; stroke.alpha = if (on || steps || words != null || s is ClimatePages.Slot.Airflow) 255 else 200
            stroke.strokeWidth = if (on) 3f else 2.6f
            text.color = own; text.alpha = 255
            val y = cy - lift
            val left = cx - wide / 2f
            val at = left + sign / 2f
            if (words != null) {
                text.textSize = measuredSize
                cv.drawText(words, left + (if (sign > 0f) sign + 7f else 0f) + measuredWords / 2f, y + text.textSize * .355f, text)
                text.textSize = z.TEXT_PX
            }
            when (s) {
                is ClimatePages.Slot.Temp -> {}
                ClimatePages.Slot.OpenClimate -> StripIcons.thermometer(cv, stroke, at, y, sz * .77f)
                ClimatePages.Slot.Fan -> {
                    StripIcons.fan(cv, stroke, at, y, sz * .62f)
                    if (levels) levels(cv, cx, cy + 14f, if (rd.fanOff) 0 else rd.fan ?: 0)
                }
                ClimatePages.Slot.Volume -> StripIcons.speaker(cv, stroke, at + 3f, y, sz * .68f, muted = rd.muted)
                ClimatePages.Slot.MaxAc -> StripIcons.snowflake(cv, stroke, at, y, sz * .64f)
                is ClimatePages.Slot.Toggle -> when (s.control) {
                    ClimateControl.Control.FRONT_DEFROST -> StripIcons.frontDefrost(cv, stroke, cx, y, sz)
                    ClimateControl.Control.REAR_DEFROST -> StripIcons.rearDefrost(cv, stroke, cx, y, sz)
                    ClimateControl.Control.WHEEL_HEAT -> StripIcons.wheelHeat(cv, stroke, cx, y, sz)
                    ClimateControl.Control.RECIRC -> StripIcons.recirc(cv, stroke, cx, y, sz)
                    ClimateControl.Control.AC -> StripIcons.snowflake(cv, stroke, at, y, sz * .64f)
                    else -> {}
                }
                is ClimatePages.Slot.Seat -> {
                    // the level as a gauge on the side of the middle, filling from below
                    val right = s.driver == DriveSide.rhd
                    val inward = if (right) -1f else 1f
                    StripIcons.seatHeat(cv, stroke, cx - inward * SEAT_BARS / 2f, y, sz, null, mirror = right)
                    for (i in 0..2) {
                        plain.color = own; plain.alpha = if (i < (l.dots ?: 0)) 255 else 70
                        val foot = y + 17f - 12f * i; val x = cx + inward * sz / 2f
                        cv.drawRoundRect(x - 4f, foot - 9f, x + 4f, foot, 3f, 3f, plain)
                    }
                }
                is ClimatePages.Slot.Airflow -> StripIcons.airflow(cv, stroke, cx, y, sz, rd.airflow, mirror = !s.driver xor DriveSide.rhd)
            }
            if (steps) steps(cv, cx, cy, w)
        }

        private var measuredSize = 0f
        private var measuredWords = 0f
        /** How wide [words] of [size] are with a sign [sign] wide before them (0: none), smaller where that is more than [room]. */
        private fun measured(words: String, sign: Float, size: Float, room: Float): Float {
            val before = if (sign > 0f) sign + 7f else 0f
            text.textSize = size
            val full = text.measureText(words)
            measuredSize = if (before + full > room) size * (room - before) / full else size
            text.textSize = measuredSize
            measuredWords = text.measureText(words)
            text.textSize = z.TEXT_PX
            return before + measuredWords
        }

        private val plain = Paint(Paint.ANTI_ALIAS_FLAG)
        private fun tray(cv: Canvas, cx: Float, cy: Float, half: Float, color: Int, alpha: Int) {
            plain.color = color; plain.alpha = alpha
            val r = minOf(TRAY_R, radius)
            cv.drawRoundRect(cx - half, cy - TRAY_H / 2f, cx + half, cy + TRAY_H / 2f, r, r, plain)
        }

        /** The fan's seven steps under its number. */
        private fun levels(cv: Canvas, cx: Float, y: Float, level: Int) {
            for (i in 0..6) {
                plain.color = if (i < level) lit else ink; plain.alpha = if (i < level) 255 else 60
                val x = cx + (i - 3) * 9f
                cv.drawRoundRect(x - 3.2f, y - 1.6f, x + 3.2f, y + 1.6f, 1.6f, 1.6f, plain)
            }
        }

        private val notePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val notePill = RectF()

        /** The "−" and "+" of a place [w] wide centred on [cx]: round keys, each in the middle of its STEP_HIT_PX hit area. */
        private fun steps(cv: Canvas, cx: Float, cy: Float, w: Float) {
            val hit = minOf(ClimatePages.STEP_HIT_PX, w / 3f)
            stroke.color = ink; stroke.strokeWidth = 3.2f; stroke.alpha = 255
            for (dir in listOf(-1, 1)) {
                val x = cx + dir * (w / 2f - hit / 2f)
                plain.color = ink; plain.alpha = 38
                cv.drawCircle(x, cy, STEP_R, plain)
                if (dir < 0) StripIcons.minus(cv, stroke, x, cy, 16f) else StripIcons.plus(cv, stroke, x, cy, 16f)
            }
        }

        // a place's tray: how high, how round, how far from the next one, and the air beside what it holds
        private val TRAY_H = 46f
        private val TRAY_R = 23f
        private val GAP = 5f
        private val PAD = 12f
        private val STEP_R = 17f
        private val SEAT_BARS = 12f
        /** The signs on [ClimatePages.Sizes.WARM]. */
        private val WARM_INK = 0xFF2A0A06.toInt()

        // ---- touches ----

        private var downX = 0f
        private var downY = 0f
        /** What the finger came down on (the page as it was then, the place, and where in it). */
        private var downHit: ClimatePages.Hit? = null
        private var horizontal = false
        /** The pages changed under the finger: what it does until it comes down again means nothing. */
        private var over = false
        /** The finger stayed on the fan: AUTO was asked for, and lifting it is no tap. */
        private var held = false
        private val hold = Runnable {
            if (downHit == null || horizontal) return@Runnable
            held = true
            if (act(StockStripPages.Act.AutoOn)) performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (onStock { it.touch(e) } != null) return true
            if (e.actionMasked != MotionEvent.ACTION_MOVE || ClimatePages.gesture(e.x - downX, e.y - downY) != ClimatePages.Gesture.TAP) removeCallbacks(hold)
            if (e.actionMasked == MotionEvent.ACTION_DOWN) over = false else if (over) return true
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    anim?.cancel(); from = null; offset = 0f
                    downX = e.x; downY = e.y; horizontal = false; held = false
                    downHit = ClimatePages.hitAt(e.x, bar.left, bar.right, page, DriveSide.rhd)
                    if (downHit?.slot?.let { ClimatePages.holds(page, it) } == true) postDelayed(hold, ClimatePages.HOLD_MS)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.x - downX; val dy = e.y - downY
                    if (horizontal || ClimatePages.swiping(dx, dy)) {
                        horizontal = true
                        // the page follows the finger (from where it passed the tap slop), a little stiffly at the ends
                        val follow = dx - Math.signum(dx) * ClimatePages.TAP_SLOP_PX
                        val atEnd = (dx > 0 && page == 0) || (dx < 0 && page == count - 1)
                        offset = if (atEnd) follow / 4f else follow
                        invalidate()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    val dx = e.x - downX; val dy = e.y - downY
                    when (ClimatePages.gesture(dx, dy)) {
                        ClimatePages.Gesture.NEXT_PAGE, ClimatePages.Gesture.PREVIOUS_PAGE -> {
                            val next = ClimatePages.afterSwipe(page, dx, pages = count)
                            if (next != page) slideTo(next, dx, offset) else settle()
                        }
                        ClimatePages.Gesture.TAP -> { settle(); if (!held && ClimatePages.tapAfter(horizontal)) downHit?.let { tapped(it) } }
                        ClimatePages.Gesture.NONE -> settle()
                    }
                    downHit = null
                }
                MotionEvent.ACTION_CANCEL -> { downHit = null; settle() }
            }
            return true
        }

        private fun tapped(h: ClimatePages.Hit) {
            val action = ClimatePages.tapAction(h.slot, h.zone, ClimatePages.steps(page, h.slot))
            val has = StockClimate.offers.value
            // a car without the one or the other: the page with "−" and "+" instead, where there is one
            if (action == ClimatePages.TapAction.SYNC && !has.sync || action == ClimatePages.TapAction.POWER && !has.power) {
                if (count == ClimatePages.PAGES) slideTo(ClimatePages.ADJUST, -1f, 0f)
                return
            }
            if (action == ClimatePages.TapAction.NONE) return
            blink()
            when (action) {
                ClimatePages.TapAction.STEP_DOWN, ClimatePages.TapAction.STEP_UP -> step(h.slot, ClimatePages.stepDir(action))
                ClimatePages.TapAction.MUTE -> toggleMute()
                ClimatePages.TapAction.PRESS -> tap(h.slot)
                ClimatePages.TapAction.SYNC -> act(StockStripPages.Act.Sync)
                ClimatePages.TapAction.POWER -> act(StockStripPages.Act.Power)
                ClimatePages.TapAction.NONE -> {}
            }
        }

        /** The short sign that a tap was taken. */
        private fun blink() { performClick(); alpha = .85f; animate().alpha(1f).setDuration(250).start() }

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
            contentDescription = "Climate strip, page ${page + 1} of $count: ${ClimatePages.title(page)}"
        }
    }
}
