package org.oceanlive.nova.icc

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.WindowManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.Platform
import org.oceanlive.nova.SafeStart
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.icc.InlayTestRules.End
import org.oceanlive.nova.icc.InlayTestRules.Kept
import org.oceanlive.nova.icc.InlayTestRules.Look
import org.oceanlive.nova.icc.InlayTestRules.Read
import org.oceanlive.nova.icc.InlayTestRules.Seen
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The driver display test (ui/InlayTestPage.kt). Android has a display 2 whose picture lies under the car's own driver
 * display picture. This finds out whether, where and in which look of the driver display something of it shows through: a
 * still card with named fields goes there ([InlayCard]), and the driver taps the fields that can be seen.
 *
 * The owner's own car only ([here]). In Park, standing still, for 20 seconds at most, after the driver's own tick, and only
 * while the page is on the screen; the rules are [InlayTestRules]'s and the display [InlayDisplay]'s. It writes nothing to
 * the car and asks it for nothing. What goes out is one report, on a tap.
 *
 * Everything but the reading and the upload is on the main thread; [InlayGuard] looks after that.
 */
object InlayTest {
    /** Whether this car has the test at all: not a tester's. */
    fun here(context: Context): Boolean = OwnerPreview.untriedCommands && Platform.get(context) == Platform.ICC

    private val stateFlow = MutableStateFlow(InlaySession.State())
    internal val state: StateFlow<InlaySession.State> get() = stateFlow
    private val openFlow = MutableStateFlow(false)
    /** The page is open; Driftwood draws it wherever it is on the screen. */
    val open: StateFlow<Boolean> get() = openFlow

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var session: InlaySession? = null
    /** The page that is on a screen now. */
    private var page: Any? = null

    /** The card is on the driver display, or about to be. Main thread. */
    internal val busy: Boolean get() = session?.busy == true

    /** What was tapped before is still there, also after the car slept. */
    fun open(context: Context) {
        if (!here(context)) return
        val c = context.applicationContext ?: context
        if (session == null) session = InlaySession(InTheCar(c)) { stateFlow.value = it }
        openFlow.value = true
    }

    /** The page is closed: Close, Back, another page, reverse. */
    fun leave() {
        openFlow.value = false
        session?.stop(End.PAGE)
    }

    /** Driftwood's own Back button: closes the page if it is on the screen; false: Back is for something else. */
    fun back(): Boolean = (openFlow.value && page != null).also { if (it) leave() }

    /** The page came on a screen: the car is looked at. */
    fun on(who: Any) {
        val first = page == null
        page = who
        if (!first) return
        session?.opened()
        main.removeCallbacks(tick); main.post(tick)
    }

    /** It is on no screen any more (another app, the screen off): the card goes at once. */
    fun off(who: Any) {
        if (page !== who) return
        page = null
        main.removeCallbacks(tick)
        session?.stop(End.PAGE)
    }

    fun tickBox() { session?.tickBox() }
    fun start() { if (page != null) session?.start() }
    fun stop() { session?.stop(End.STOP) }
    fun pick(l: Look) { session?.pick(l) }
    fun tapped(field: String) { session?.tapped(field) }
    fun nothing() { session?.nothing() }
    fun clear(yes: Boolean) { session?.clear(yes) }
    fun send() { session?.send() }
    fun over() { session?.over() }

    /** The car for whoever shows something on the driver display ([InlayTestRules.car]). */
    internal fun car(without: Boolean = false): InlayTestRules.Car {
        val (v, at) = org.oceanlive.nova.CarFeed.lastHeadUnitVehicle()
        return InlayTestRules.car(BridgeGear.fresh(), v, at, HeadUnit.speedRead, SystemClock.elapsedRealtime(), without)
    }

    private const val TICK_MS = 200L
    private val tick = object : Runnable {
        override fun run() {
            if (page == null) return
            InlayGuard.beat()
            session?.tick()
            main.postDelayed(this, TICK_MS)
        }
    }

    private class InTheCar(private val app: Context) : InlaySession.Io {
        private var card: InlayCard? = null
        private var wm: WindowManager? = null
        private var display: Display? = null
        private val reader by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "inlay-test").apply { isDaemon = true } } }
        private val prefs by lazy { app.getSharedPreferences("inlay_test", Context.MODE_PRIVATE) }
        // as the car's log writes it, so that both can be laid side by side
        private val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.ROOT)

        override fun now() = SystemClock.elapsedRealtime()
        override fun car() = InlayTest.car()

        // (what the car itself said, never the Demo car's)
        override fun look(): Look = InlayTestRules.lookOf(BackgroundCar.signals()[CarKeys.CHARGING], org.oceanlive.nova.nav.NavSession.active())

        override fun display(): InlayDisplay.Choice = when {
            SafeStart.paused -> InlayDisplay.Choice(null, "Driftwood started safely after a crash. Try again in five minutes")
            !Settings.canDrawOverlays(app) -> InlayDisplay.Choice(null, "Android doesn't let Driftwood show windows yet. Restart Driftwood")
            ScreenTest.running -> InlayDisplay.Choice(null, "The Screen test is still running. Try again when its labels are gone")
            else -> InlayDisplay.pick(app)
        }

        override fun strip(): Int? = ClimateOverlay.displayNow

        override fun show(d: InlayDisplay.Info): String? {
            if (card != null) return "The card is up already"
            val on = app.getSystemService(android.hardware.display.DisplayManager::class.java)?.getDisplay(d.id) ?: return "Display 2 went away"
            val c = app.createDisplayContext(on)
            val w = c.getSystemService(WindowManager::class.java) ?: return "Android has no windows for display 2"
            val (wide, high) = InlayDisplay.window(d.width, d.height)
            val lp = WindowManager.LayoutParams(
                wide, high,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.OPAQUE).apply { gravity = Gravity.TOP or Gravity.START; title = InlayTestRules.TITLE }
            val v = InlayCard(c)
            return runCatching { w.addView(v, lp) }.fold({ card = v; wm = w; display = on; InlayGuard.up(InlayTestRules.LASTS_MS); null }) { "Android didn't take the card (${it.javaClass.simpleName})" }
        }

        override fun hide() {
            // (at once, not with the next frame)
            card?.let { runCatching { wm?.removeViewImmediate(it) } }
            card = null; wm = null; display = null
            InlayGuard.down()
        }

        override fun alive(): Boolean = card != null && display?.isValid == true &&
            runCatching { app.getSystemService(PowerManager::class.java).isInteractive }.getOrDefault(true)

        override fun read(command: String, afterMs: Long, quick: Boolean, then: (String) -> Unit) {
            val go = Runnable {
                reader.execute {
                    LocalAdb.forgetAbsent()                      // asked by the owner: really try, even if adbd was missing just now
                    val out = runCatching {
                        if (quick) LocalAdb.exec(command, 4_000, waitMs = 1_500, retry = false) else LocalAdb.exec(command, 15_000, waitMs = 5_000)
                    }.getOrElse { LocalAdb.failedText(it) }
                    main.post { then(out) }
                }
            }
            if (afterMs > 0) main.postDelayed(go, afterMs) else go.run()
        }

        override fun upload(report: String, then: (String) -> Unit) = reader.execute { val r = CarProbe.upload(report); main.post { then(r) } }

        override fun saved(): String? = runCatching { prefs.getString(KEY, null) }.getOrNull()
        override fun save(text: String?) = prefs.edit().putString(KEY, text).apply()

        override fun version(): String = "Driftwood ${org.oceanlive.nova.BuildConfigInfo.version(app)} (${org.oceanlive.nova.BuildConfigInfo.versionCode(app)}), Android ${Build.DISPLAY}"
        override fun clock(): String = android.text.format.DateFormat.getTimeFormat(app).format(Date())
        override fun stamp(): String = stamp.format(Date())
        override fun log(line: String) { runCatching { DriveLog.add("driver display test: $line") } }

        private companion object { const val KEY = "kept" }
    }
}

/**
 * One owner's test from the first card to the report, without Android ([Io]), so that it can be tested. Main thread only.
 * It takes several goes, one for each look of the driver display, and the car sleeps in between: what was tapped and read is
 * kept until the driver starts over, and every report has all of it.
 */
internal class InlaySession(private val io: Io, private val say: (State) -> Unit) {
    interface Io {
        /** Since boot. */
        fun now(): Long
        fun car(): InlayTestRules.Car
        /** The driver display's look, as far as Driftwood knows. */
        fun look(): Look
        fun display(): InlayDisplay.Choice
        /** The display the climate strip is on now; null: it isn't up. */
        fun strip(): Int?
        /** Puts the card on [d]; null: it is up, else why not. */
        fun show(d: InlayDisplay.Info): String?
        fun hide()
        /** The card, its display and the screen are still on. */
        fun alive(): Boolean
        /** Runs a [command] that only reads, [afterMs] from now and off the main thread; [then] is back on it. [quick]: the driver waits for it. */
        fun read(command: String, afterMs: Long = 0, quick: Boolean = false, then: (String) -> Unit)
        fun upload(report: String, then: (String) -> Unit)
        /** What [save] was given last. */
        fun saved(): String?
        fun save(text: String?)
        fun version(): String
        /** The time of day, as the driver's clocks show it. */
        fun clock(): String
        /** The same as the car's log has it. */
        fun stamp(): String
        fun log(line: String)
    }

    /**
     * What the page shows. [ticked]: the driver is in Park and looks at the driver display; for one go. [looking]: Android is
     * asked which display is which. [left]: the seconds the card still has. [blocked]: why it can't come up now. [note]: why
     * the last one went. [look]: the one the fields are tapped for. [picture]: how large Android's picture there came out.
     * [begun]: there is something to send. [sent]: how the upload went. [done]: all of it was sent.
     */
    data class State(
        val ticked: Boolean = false, val looking: Boolean = false, val up: Boolean = false, val left: Int = 0,
        val blocked: String? = null, val note: String? = null, val warn: Boolean = false, val goes: Int = 0,
        val look: Look = Look.NORMAL, val seen: Map<Look, Seen> = emptyMap(), val picture: String? = null,
        val begun: Boolean = false, val sending: Boolean = false, val sent: String? = null, val done: Boolean = false,
    )

    private var kept = InlayTestRules.load(io.saved())
    private var s = of(State(), kept)
    private fun of(st: State, k: Kept) = st.copy(goes = k.goes.size, seen = k.seen, begun = k.events.isNotEmpty(), done = k.sent)
    private fun set(n: State) { if (n != s) { s = n; say(n) } }
    val state: State get() = s
    init { say(s) }

    /** Changes what is kept; it has to be sent again then. */
    private fun keep(k: Kept) { kept = k.copy(sent = false); io.save(InlayTestRules.save(kept)); set(of(s, kept).copy(sent = if (s.sending) s.sent else null)) }

    private var upAt: Long? = null
    /** Android was asked then which display is which. */
    private var whichAt: Long? = null
    private var display: InlayDisplay.Info? = null
    /** The go that is on, or was last. */
    private var go = kept.goes.size
    /** The look follows what Driftwood knows until the first go; [byHand]: the driver chose it, for the next go too. */
    private var follow = true
    private var byHand = false
    /** Goes up when the driver starts over: a reading from before is nobody's then. */
    private var round = 0
    /** Readings on their way, and since when a report waits for them. */
    private var coming = 0
    private var waits: Long? = null

    val busy: Boolean get() = upAt != null || whichAt != null

    private fun event(text: String) {
        keep(kept.copy(events = with(text)))
        io.log(text)
    }
    private fun with(event: String) = (kept.events + "${io.stamp()}  $event").takeLast(MAX_EVENTS)

    /** The page is on the screen again. */
    fun opened() { follow = true; byHand = false; set(s.copy(ticked = false, note = null, warn = false)) }

    /** The driver's own word that the car is in Park and the driver display is looked at: for the next go only. */
    fun tickBox() { if (!busy && s.blocked == null) set(s.copy(ticked = !s.ticked)) }

    /** A tap on Start, after the tick. Android is asked first which display is which: the card is only for the driver display. */
    fun start() {
        if (busy || s.sending) return
        if (!s.ticked) { set(s.copy(note = "Tick the line over Start first", warn = true)); return }
        set(s.copy(ticked = false))
        val no = InlayTestRules.whyNot(io.car())
        if (no != null) { set(s.copy(note = no, warn = true)); return }
        go = kept.goes.size + 1
        val look = io.look().takeIf { it != Look.NORMAL } ?: if (byHand) s.look else Look.NORMAL
        follow = false; byHand = false
        val choice = io.display()
        if (choice.display == null) { set(s.copy(look = look)); refused(choice.why ?: "There is no display for the card"); return }
        val asked = io.now()
        whichAt = asked
        set(s.copy(look = look, looking = true, note = null, warn = false, picture = null))
        read("before the card", InlayTestRules.WHICH, quick = true) { out -> if (whichAt == asked) which(out) }
    }

    /** Android's answer ("": none in time): the card comes up, or it is said why not. */
    private fun which(out: String) {
        whichAt = null
        set(s.copy(looking = false))
        val stack = InlayTestRules.stack(out)
        val choice = io.display(); val d = choice.display
        val no = InlayTestRules.whyNot(io.car()) ?: when {
            stack != null && stack != InlayDisplay.ID -> "Android has mixed up its displays today. Lock the car, let it sleep and try again"
            // nobody says it: then at least the climate strip has to be seen where it belongs
            stack == null && io.strip() != InlayDisplay.STRIP -> "Android doesn't say which display is which. Try again in a minute"
            d == null -> choice.why ?: "There is no display for the card"
            else -> io.show(d)
        }
        if (no != null || d == null) { refused(no ?: "There is no display for the card"); return }
        upAt = io.now(); display = d
        keep(kept.copy(goes = kept.goes + s.look, display = "${d.width} x ${d.height}"))
        set(s.copy(up = true, left = InlayTestRules.secondsLeft(0), blocked = null, note = null, warn = false))
        event("go $go, ${s.look.label}: card up on display ${d.id} (${d.width} x ${d.height})")
        lookAtCard()
        read("card up", InlayTestRules.DISPLAYS, SETTLE_MS)
        read("card up", InlayTestRules.ASKED, SETTLE_MS)
    }

    /** No card: that is a result too, with what Android says about its displays. */
    private fun refused(why: String) {
        event("go $go, no card: $why"); set(s.copy(note = why, warn = true))
        read("no card", InlayTestRules.DISPLAYS)
    }

    /** The card goes, whatever took it away. */
    fun stop(why: End) {
        if (whichAt != null) { whichAt = null; set(s.copy(looking = false, note = "Stopped", warn = false)); return }
        if (upAt == null) return
        upAt = null
        io.hide()
        set(s.copy(up = false, left = 0, note = why.words, warn = why != End.STOP && why != End.TIME))
        event("go $go: ${why.words}")
        read("the card gone", InlayTestRules.AFTER, AFTER_MS)
    }

    /** Several times a second while the page is on the screen. */
    fun tick() {
        val now = io.now()
        val car = io.car()
        upAt?.let { at -> (InlayTestRules.end(car, now - at) ?: End.GONE.takeIf { !io.alive() })?.let { stop(it) } }
        whichAt?.let { if (now - it >= InlayTestRules.WHICH_MS) which("") }
        waits?.let { if (now - it >= WAITS_MS) upload() }
        val no = InlayTestRules.whyNot(car)
        set(s.copy(left = upAt?.let { InlayTestRules.secondsLeft(now - it) } ?: 0, blocked = no.takeIf { upAt == null }, ticked = s.ticked && no == null,
            look = if (follow && !busy) io.look() else s.look))
    }

    // ---- what Android says ----

    private fun read(what: String, command: String, afterMs: Long = 0, quick: Boolean = false, then: (String) -> Unit = {}) {
        val mine = round; val g = go
        coming++
        io.read(command, afterMs, quick) { out ->
            coming--
            if (mine == round) { note(Read(g, if (what == "card up" && (upAt == null || g != go)) "card gone by then" else what, io.stamp(), command, out.take(MAX_OUT))); then(out) }
            if (coming == 0 && waits != null) upload()
        }
    }

    /** A reading goes with the report, but isn't one more thing the driver would have to send. */
    private fun note(r: Read) { kept = kept.copy(reads = (kept.reads + r).takeLast(MAX_READS)); io.save(InlayTestRules.save(kept)) }

    /** How the card came out, and on which display. */
    private fun lookAtCard() {
        val run = upAt
        read("card up", InlayTestRules.LAYERS, SETTLE_MS) { out ->
            val l = InlayTestRules.layer(out)
            if (l != null) judge(run, l)
            // not there: once more under any number
            else read("card up", InlayTestRules.CARD_LAYER) { more -> judge(run, InlayTestRules.layer(more)) }
        }
    }

    /** The size only goes in the report and on the page. What takes the card away is another display than the driver's. */
    private fun judge(run: Long?, l: InlayTestRules.Layer?) {
        val d = display
        if (run == null || run != upAt || d == null) return      // that card is gone
        if (l == null) { event("the card's size can't be read"); set(s.copy(picture = "Android doesn't say how large its picture there is")); return }
        val picture = l.picture(d)
        keep(kept.copy(size = "${l.words}. Android's picture there: $picture"))
        event("the card: ${l.words}, listed under display ${l.display ?: "?"}; Android's picture there: $picture")
        set(s.copy(picture = "Android's picture there is $picture"))
        if (l.display != null && l.display != InlayDisplay.ID) stop(End.DISPLAY)
    }

    // ---- what the driver says ----

    /** What the driver display shows now; what is tapped from here on is for that one. */
    fun pick(l: Look) {
        if (l == s.look && !follow) return
        follow = false; byHand = true
        set(s.copy(look = l))
        // (only looking at another one is nothing new to send)
        if (s.begun) { kept = kept.copy(events = with("the driver chose: ${l.label}")); io.save(InlayTestRules.save(kept)) }
    }

    private fun seen(change: (Seen) -> Seen) { if (s.goes > 0 && !s.sending) keep(kept.copy(seen = kept.seen + (s.look to change(kept.seen[s.look] ?: Seen())))) }
    fun tapped(field: String) { if (field in InlayTestRules.FIELDS) seen { it.tapped(field) } }
    fun nothing() = seen { it.nothing() }
    fun clear(yes: Boolean) {
        if (s.goes == 0 || s.sending) return
        seen { it.copy(clear = yes) }
        event("${s.look.label}, as clear as before: ${if (yes) "yes" else "NO"}")
    }

    /** One report with everything so far, once the card is gone and what was still to be read is in. */
    fun send() {
        if (!s.begun || busy || s.sending || s.done) return
        set(s.copy(sending = true, sent = null))
        if (coming > 0) waits = io.now() else upload()
    }

    private fun upload() {
        waits = null
        val mine = round
        io.upload(InlayTestRules.report(kept, io.version())) { r ->
            io.log("report: $r")
            if (mine != round) return@upload
            val ok = r.startsWith("Uploaded")
            if (ok) { kept = kept.copy(sent = true); io.save(InlayTestRules.save(kept)) }
            set(s.copy(sending = false, sent = InlayTestRules.sent(r, io.clock()), done = ok))
        }
    }

    /** Everything tapped and read is thrown away. */
    fun over() {
        if (busy || s.sending) return
        round++; kept = Kept(); go = 0; follow = true; byHand = false
        io.save(null)
        set(State(blocked = s.blocked))
    }

    companion object {
        /** Until what was just shown can be read, and until what just went is gone from Android's lists too. */
        const val SETTLE_MS = 1_500L
        const val AFTER_MS = 2_000L
        /** A report waits this long for its last readings (another command may hold the car's ADB); then it goes without. */
        const val WAITS_MS = 30_000L
        private const val MAX_EVENTS = 200
        /** The readings of about twelve goes. */
        private const val MAX_READS = 72
        private const val MAX_OUT = 8_000
    }
}
