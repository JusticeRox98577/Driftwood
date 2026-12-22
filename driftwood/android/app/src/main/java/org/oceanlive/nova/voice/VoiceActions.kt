package org.oceanlive.nova.voice

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Prefs
import org.oceanlive.nova.car.Battery12VGuard
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.car.V12Health
import org.oceanlive.nova.charge.Chargers
import org.oceanlive.nova.charge.ChargersState
import org.oceanlive.nova.charge.Geo
import org.oceanlive.nova.charge.LatLon
import org.oceanlive.nova.charge.NearCharger
import org.oceanlive.nova.cluster.Units
import org.oceanlive.nova.media.Media
import org.oceanlive.nova.obd.Obd
import org.oceanlive.nova.ui.ChargerText
import org.oceanlive.nova.ui.Tab
import java.util.Locale
import kotlin.math.roundToInt

/** The words Nova answers with. Pure (unit-tested in VoiceActionsTest), so the actions stay thin. */
object VoiceReplies {
    const val NOT_CAUGHT = "Sorry, I didn't catch that. Say \"what can I say\" for ideas."
    const val CAR_CONTROLS = "Car controls aren't available by voice yet."
    const val IN_PARK = "Video, games and browsers open in Park."
    const val CANCEL = "Okay."
    const val NOTHING_PLAYING = "Nothing is playing. Open a music app first."
    const val NO_MEDIA_ACCESS = "Driftwood can't see the music apps yet. Allow it in Settings, Media."
    const val ONLY_CHARGERS = "I can only give directions to chargers for now."
    const val IN_REVERSE = "That waits until you're out of Reverse."
    const val HELP = "Here are some things you can say."

    fun openTab(t: VoiceIntent.OpenTab) = if (t.page == "trips") "Here's your trip history." else "Opening ${VoiceCommands.tabName(t)}."
    fun tabHidden(t: VoiceIntent.OpenTab) = tabHiddenName(VoiceCommands.tabName(t))
    fun openApp(label: String) = "Opening $label."
    fun noApp(query: String) = if (query.isBlank()) "Which app?" else "I couldn't find an app called $query."

    fun media(a: MediaAction): String = when (a) {
        MediaAction.PLAY -> "Playing."
        MediaAction.PAUSE -> "Paused."
        MediaAction.NEXT -> "Next one."
        MediaAction.PREVIOUS -> "Going back."
        MediaAction.VOLUME_UP -> "Louder."
        MediaAction.VOLUME_DOWN -> "Quieter."
    }

    fun findCharger(fast: Boolean) = if (fast) "Here are the fast chargers nearby." else "Here are the chargers nearby."

    private fun dist(km: Double, units: Units): String {
        val d = units.distance(km)
        val unit = if (units == Units.MI) "mile" else "kilometer"
        return when {
            d < 0.15 -> "right here"
            d < 10 -> {
                val n = String.format(Locale.US, "%.1f", d).removeSuffix(".0")
                "$n ${if (n == "1") unit else unit + "s"} away"
            }
            else -> "${d.roundToInt()} ${unit}s away"
        }
    }

    /** "The nearest fast charger is Ionna Cary, 3.2 miles away. Starting directions." */
    fun navigating(c: NearCharger, fast: Boolean, units: Units, maps: Boolean): String {
        val kind = if (fast) "nearest fast charger" else "nearest charger"
        val head = "The $kind is ${c.charger.name.trim().ifEmpty { "unnamed" }}, ${dist(c.km, units)}."
        return if (maps) "$head Starting directions." else "$head There's no maps app for directions, so it's on the charger map."
    }

    /** Driving, and the maps app may only open in Park: the charger is shown on Nova's charger map instead. */
    fun navigatingInPark(c: NearCharger, fast: Boolean, units: Units): String {
        val kind = if (fast) "nearest fast charger" else "nearest charger"
        return "The $kind is ${c.charger.name.trim().ifEmpty { "unnamed" }}, ${dist(c.km, units)}. It's on the charger map; directions open in Park."
    }

    fun tabHiddenName(name: String) = "$name is hidden from the dock. Turn it on in Settings, Dock."
    /** A tab this device doesn't have at all (ui/DockTabs.kt platformTabs). */
    fun tabNotHere(t: VoiceIntent.OpenTab) = "${VoiceCommands.tabName(t)} isn't available on this screen."

    fun chargersNotReady(status: ChargersState.Status): String = when (status) {
        ChargersState.Status.NO_LOCATION -> "I don't know where the car is yet, so I can't find chargers."
        ChargersState.Status.ERROR -> "I couldn't load chargers. Check the internet connection."
        else -> "I'm looking for chargers. Ask again in a moment."
    }

    fun noFastChargers() = "There's no fast charger nearby that fits the car. Say \"find a charger\" to see all of them."

    /** [onMap]: the charger map opens with it; not when the owner has hidden the Charge tab. */
    fun noChargers(onMap: Boolean) = "I didn't find a charger nearby that fits the car. " +
        if (onMap) "The charger map shows all of them." else tabHiddenName("Charge")

    fun battery(soc: Double?, charging: Boolean): String =
        if (soc == null) "I don't have the battery level right now."
        else "The battery is at ${soc.roundToInt().coerceIn(0, 100)} percent" + (if (charging) " and charging." else ".")

    fun range(km: Double?, units: Units, estimated: Boolean): String {
        if (km == null) return "I don't have the range right now."
        val d = units.distance(km).roundToInt()
        val unit = if (units == Units.MI) (if (d == 1) "mile" else "miles") else (if (d == 1) "kilometer" else "kilometers")
        return "You have ${if (estimated) "about " else ""}$d $unit of range."
    }

    fun battery12V(health: V12Health, volts: Double?): String {
        val v = volts?.let { String.format(Locale.US, ", %.1f volts", it) }.orEmpty()
        return when (health) {
            V12Health.Unknown -> if (volts != null) "The 12 volt battery reads ${String.format(Locale.US, "%.1f", volts)} volts. I need a few more readings to judge it."
                                 else "I don't have a 12 volt reading yet."
            V12Health.Ok -> "Your 12 volt battery looks good$v."
            V12Health.Watch -> "Your 12 volt battery is a bit low$v. Keep an eye on it."
            V12Health.Weak -> "Your 12 volt battery is weak$v. Have it checked soon."
            V12Health.Critical -> "Your 12 volt battery is critical$v. It may not start the car. Have it replaced."
        }
    }

    fun outside(celsius: Double?, units: Units): String {
        if (celsius == null) return "I don't have the outside temperature right now."
        val v = if (Units.fahrenheit(units)) celsius * 9 / 5 + 32 else celsius
        val n = v.roundToInt()
        return "It's $n ${if (n == 1 || n == -1) "degree" else "degrees"} outside."
    }
}

/**
 * Speaks Nova's replies: the one speak entry point (command confirmations, copilot answers, navigation prompts).
 *
 * With "Natural voice (online)" on and the copilot on and signed in, the reply's text goes to Ocean Live's server and
 * comes back as natural speech (CloudVoice, CloudTts.kt; cached on the car). Otherwise, or when that takes over 4 s or
 * fails, the offline voice speaks: eSpeak / RHVoice when installed (icc/Grants.kt FREE_VOICES), or the default engine
 * only when it is one of those open voices. The car maker's own engine is a cloud voice of theirs, so it is never used:
 * without a free voice, replies are shown on screen only. Ducks music while speaking (assistant usage). Safe from any
 * thread; the engines start on first use.
 */
object VoiceTts {
    @Volatile private var tts: TextToSpeech? = null
    @Volatile private var ready = false
    private var pending: String? = null
    /** When no offline voice could be started, or 0. Tried again after [RETRY_MS]: one may have been installed since. */
    private var failedAt = 0L
    private val failed: Boolean get() = failedAt != 0L && SystemClock.elapsedRealtime() - failedAt < RETRY_MS
    /** When the engine was last started again because it had died ([revive]). */
    private var revivedAt = 0L
    /** onInit came before the constructor returned (Android does that when no engine can be bound). */
    private var earlyStatus: Int? = null
    /** From say() until the reply has been spoken (or dropped). */
    @Volatile private var busySince = 0L
    private var duck: android.media.AudioFocusRequest? = null
    /** Utterances handed to the engine and not yet done or stopped (focus and busy end when none are left). */
    private val live = HashSet<String>()
    /** By when the engine must be through with what it was given; silent past that, it has died ([overdue]). */
    @Volatile private var deadline = 0L
    private val main by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    private val check = Runnable { overdue() }
    /** The navigation prompt being spoken (id and text), and the copilot reply being spoken (text). */
    private var navId: String? = null
    private var navText: String? = null
    private var replyId: String? = null
    private var replyText: String? = null
    /** A navigation prompt cut off before its end (mic opened, Cancel): NavSession may say it again ([takeDroppedNav]). */
    private var droppedNav: String? = null
    /** The reply the natural voice is fetching or playing, and its CloudVoice generation. */
    @Volatile private var cloudReply: String? = null
    private var cloudGen = 0L
    /** A reply waiting for the navigation prompt to end (or cut off by one: said again after it). */
    private var queuedReply: String? = null

    /** Whether replies are spoken at all (the UI may offer a switch). */
    @Volatile var enabled = true
    /** Camping mode's quiet option (icc/CampingMode.kt): nothing is spoken while it runs, replies are text only. */
    @Volatile var quiet = false

    private const val RETRY_MS = 60_000L

    /** Pure: the longest the engine may take over [chars] characters: slow speech, and time to start on a busy car. */
    fun atMostMs(chars: Int): Long = 10_000L + 150L * chars.coerceAtLeast(0)

    /** Pure: the engine package to speak with, or null for none (never a cloud or locked engine). */
    fun engineFor(current: String?, installed: Set<String>): String? {
        val free = org.oceanlive.nova.icc.Grants.FREE_VOICES
        return if (current != null && current in free && current in installed) current else free.firstOrNull { it in installed }
    }

    /** A copilot reply or command answer. Waits for a navigation prompt that is being spoken, never cuts it off. */
    @Synchronized
    fun say(context: Context, text: String) {
        if (!enabled || quiet || text.isBlank()) return
        queuedReply = null                                  // a newer reply replaces one still waiting
        speakReply(context.applicationContext, text)
    }

    /**
     * A navigation prompt: offline voice only (never waits on the network), and it goes first: a copilot reply being
     * spoken is cut off and said again, in full, right after the prompt (a natural-voice reply through the natural voice
     * again). A prompt cut off by the mic or Cancel is kept for [takeDroppedNav].
     */
    @Synchronized
    fun sayNav(context: Context, text: String) {
        if (!enabled || quiet || text.isBlank()) return
        val app = context.applicationContext
        appRef = app
        cloudReply?.let { r -> queuedReply = r; CloudVoice.stop(); cloudReply = null }
        speak(app, text, nav = true)
        startQueued()                                       // no offline voice: the prompt is text only, the reply goes on
    }

    /** The navigation prompt cut off since the last call, if any (cleared by reading it). */
    @Synchronized
    fun takeDroppedNav(): String? = droppedNav.also { droppedNav = null }

    /**
     * A reply: the natural voice when wanted, else the offline voice. Both wait until no navigation prompt is left
     * ([SpeechQueue]).
     */
    @Synchronized
    private fun speakReply(app: Context, text: String) {
        appRef = app
        CloudVoice.stop(); cloudReply = null                // a newer reply replaces one still coming
        if (!CloudVoice.wanted(app, text)) {
            speak(app, text, nav = false)
            if (failed && live.isEmpty()) finished()        // no offline voice: text only (a stopped clip's busy ends)
            return
        }
        busySince = SystemClock.elapsedRealtime()
        if (navId != null || pendingNav != null) { queuedReply = text; return }
        // an offline reply being spoken is replaced (no prompt is live here); its late callbacks change nothing
        if (live.isNotEmpty()) { live.clear(); replyId = null; replyText = null; runCatching { tts?.stop() } }
        pending = null
        cloudReply = text
        cloudGen = CloudVoice.speak(app, text, started = { gen -> cloudStarted(app, gen) }, done = { cloudDone() },
            fallback = { gen, rest -> sayOfflineFor(app, rest, gen) })
    }

    /** The reply that waited behind a navigation prompt, once no prompt is live. */
    @Synchronized
    private fun startQueued() {
        val q = queuedReply ?: return
        if (navId != null || pendingNav != null) return
        val app = appRef ?: return
        queuedReply = null
        speakReply(app, q)
    }

    /** The natural voice starts to speak; a stop a moment before leaves the music alone. */
    @Synchronized
    private fun cloudStarted(app: Context, gen: Long) { if (CloudVoice.current(gen)) duck(app) }

    /** The natural voice spoke the whole reply. */
    @Synchronized
    private fun cloudDone() {
        if (!CloudVoice.current(cloudGen)) return
        cloudReply = null
        if (live.isEmpty()) finished()
    }

    /**
     * The natural voice gave up on [rest] (the part of the reply not yet spoken): the offline voice says it, unless a
     * stop, a newer reply or a navigation prompt came meanwhile (checked under this object's lock, so a stop can't slip
     * in between).
     */
    @Synchronized
    private fun sayOfflineFor(context: Context, rest: String, gen: Long) {
        if (!CloudVoice.current(gen)) return
        cloudReply = null
        if (failed) { if (live.isEmpty()) finished(); return }
        speak(context, rest, nav = false)
    }

    /** The offline voice (eSpeak and friends), with the navigation-first order of [SpeechQueue]. */
    @Synchronized
    private fun speak(context: Context, text: String, nav: Boolean) {
        if (!enabled || text.isBlank() || failed) return
        val t = tts
        busySince = SystemClock.elapsedRealtime()
        if (t != null && ready) { speakNow(context, t, text, nav); return }
        // not started yet: the prompt goes first, the reply waits behind it
        if (!nav && pendingNav != null) { queuedReply = text; return }
        if (nav && pendingNav == null) pending?.let { queuedReply = it }
        pending = text; pendingNav = if (nav) text else null
        watch(text)
        if (t != null) return
        val app = context.applicationContext
        appRef = app
        val current = runCatching { android.provider.Settings.Secure.getString(app.contentResolver, "tts_default_synth") }.getOrNull()
        val installed = org.oceanlive.nova.icc.Grants.FREE_VOICES.filter { runCatching { app.packageManager.getPackageInfo(it, 0) }.isSuccess }.toSet()
        val engine = engineFor(current, installed)
        if (engine == null) { noVoice(); return }                                                           // no offline voice: text only
        earlyStatus = null
        val made = runCatching { TextToSpeech(app, { status -> onInit(status) }, engine) }.getOrNull()
        if (made == null) { noVoice(); return }
        tts = made
        earlyStatus?.let { onInit(it) }
    }

    private fun noVoice() {
        failedAt = SystemClock.elapsedRealtime(); pending = null; pendingNav = null; busySince = 0L; deadline = 0L
        if (live.isEmpty() && cloudReply == null) finished()        // the music comes back up: a natural-voice reply that broke off had lowered it
    }

    /** Expects [text] to be spoken in time, after whatever is still to be said. */
    private fun watch(text: String) {
        val now = SystemClock.elapsedRealtime()
        deadline = maxOf(deadline, now) + atMostMs(text.length)
        main.removeCallbacks(check); main.postDelayed(check, deadline - now + 100)
    }

    /**
     * The engine never said it was done (its process died or hangs): without this the music would stay low and every
     * later reply would wait. It is let go, the next words start a new one, and a waiting reply goes on.
     */
    @Synchronized
    private fun overdue() {
        if (live.isEmpty() && pending == null) return
        val left = deadline - SystemClock.elapsedRealtime()
        if (left > 0) { main.removeCallbacks(check); main.postDelayed(check, left + 100); return }
        android.util.Log.w("NovaVoiceTts", "the offline voice doesn't answer: started anew next time")
        letGo()
        pending = null; pendingNav = null
        startQueued()
        if (live.isEmpty() && cloudReply == null && pending == null) finished()
    }

    /** Forgets the engine and everything it was saying (its late callbacks change nothing). */
    private fun letGo() {
        val dead = tts
        tts = null; ready = false; live.clear(); deadline = 0L
        navId = null; navText = null; replyId = null; replyText = null
        if (dead != null) Thread({ runCatching { dead.shutdown() } }, "tts-shutdown").start()     // may wait for a process that hangs
    }

    /** The engine refused [text]: its process has died. Started again once; false when that was tried a moment ago. */
    private fun revive(context: Context, text: String, nav: Boolean): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (revivedAt != 0L && now - revivedAt < RETRY_MS) return false
        revivedAt = now
        letGo()
        speak(context, text, nav)
        return true
    }

    @Volatile private var appRef: Context? = null
    /** [pending] is a navigation prompt (its text). */
    private var pendingNav: String? = null

    @Synchronized
    private fun onInit(status: Int) {
        val t = tts ?: run { earlyStatus = status; return }
        earlyStatus = null
        if (status != TextToSpeech.SUCCESS) {
            runCatching { t.shutdown() }; tts = null; noVoice()
            startQueued()                                   // a reply that waited for the prompt
            return
        }
        failedAt = 0L
        runCatching {
            t.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            val loc = Locale.getDefault()
            if (t.isLanguageAvailable(loc) >= TextToSpeech.LANG_AVAILABLE) t.language = loc else t.language = Locale.US
            t.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = startedNow(utteranceId)
                override fun onDone(utteranceId: String?) = ended(utteranceId, cut = false)
                @Deprecated("Deprecated in Java") override fun onError(utteranceId: String?) = ended(utteranceId, cut = false)
                override fun onStop(utteranceId: String?, interrupted: Boolean) = ended(utteranceId, cut = true)
            })
        }
        ready = true
        val p = pending
        val nav = pendingNav != null
        pending = null; pendingNav = null
        if (p != null) appRef?.let { speakNow(it, t, p, nav) } else busySince = 0L
    }

    private var seq = 0L

    /** An utterance starts: the music goes down, unless it was stopped a moment before. */
    @Synchronized
    private fun startedNow(id: String?) { if (id in live) appRef?.let { duck(it) } }

    @Synchronized
    private fun speakNow(context: Context, t: TextToSpeech, text: String, nav: Boolean) {
        val cutReply = if (nav) replyText else null
        val plan = SpeechQueue.plan(nav, navSpeaking = navId != null, replySpeaking = replyId != null)
        if (plan.wait) { queuedReply = text; return }
        duck(context)
        if (plan.flush) { live.clear(); navId = null; replyId = null; replyText = null }
        val id = "nova-voice-" + (++seq)
        if (nav) { navId = id; navText = text } else { replyId = id; replyText = text }
        val mode = if (plan.flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        // the copilot reply the prompt cut off: said again, in full, after the prompt (and any prompt that follows it)
        if (plan.replayReply && cutReply != null && queuedReply == null) queuedReply = cutReply
        if (plan.flush) deadline = 0L
        val r = runCatching { t.speak(text, mode, Bundle(), id) }.getOrNull()
        if (r != TextToSpeech.SUCCESS) {
            if (revive(context, text, nav)) return
            ended(id, cut = false); if (live.isEmpty() && cloudReply == null) finished()
            return
        }
        live.add(id)
        watch(text)
    }

    /** One utterance is over ([cut]: stopped before its end). */
    @Synchronized
    private fun ended(id: String?, cut: Boolean) {
        val navOver = id != null && id == navId
        if (navOver) { if (cut) droppedNav = navText; navId = null; navText = null }
        if (id != null && id == replyId) { replyId = null; replyText = null }
        // (an utterance flushed by a newer one is no longer in live: its late callback changes nothing)
        val was = id != null && live.remove(id)
        if (navOver) startQueued()                          // a reply that waited for (or was cut by) it
        if (was && live.isEmpty() && cloudReply == null && pending == null) finished()
    }

    /** Lowers other audio while speaking (music playing because "pause music while listening" is off). */
    @Synchronized
    private fun duck(context: Context) {
        if (duck != null) return
        val am = context.getSystemService(AudioManager::class.java) ?: return
        val r = android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .build()
        if (runCatching { am.requestAudioFocus(r) }.getOrNull() == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) duck = r
    }

    @Synchronized
    private fun finished() {
        busySince = 0L; deadline = 0L
        val r = duck ?: return
        duck = null
        runCatching { appRef?.getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(r) }
    }

    /** Stops speaking (cancel, or the mic is about to open). */
    fun stop() {
        synchronized(this) {
            CloudVoice.stop()                               // under this lock: a natural-voice fallback can't slip in
            // a prompt being spoken, or still waiting for the engine, is kept for NavSession to say again
            (navText ?: pendingNav)?.let { droppedNav = it }
            navId = null; navText = null; replyId = null; replyText = null; pending = null; pendingNav = null; live.clear()
            cloudReply = null; queuedReply = null
        }
        runCatching { tts?.stop() }
        finished()
    }

    /**
     * Whether a reply is still being spoken, however long it is (each voice gives up by itself when it hangs), or
     * waits for its engine (at most 25 s).
     */
    fun busy(): Boolean {
        val since = busySince
        if (since == 0L) return false
        val now = SystemClock.elapsedRealtime()
        return now - since < 25_000L || now < deadline || cloudReply != null
    }

    /** Whether it is speaking now (the engine should not listen to its own voice). */
    fun speaking(): Boolean = CloudVoice.playing || runCatching { tts?.isSpeaking == true }.getOrDefault(false)

    @Synchronized
    fun shutdown() {
        CloudVoice.stop(); finished(); runCatching { tts?.shutdown() }; tts = null; ready = false; pending = null; pendingNav = null; failedAt = 0L
        navId = null; navText = null; replyId = null; replyText = null; live.clear()
        cloudReply = null; queuedReply = null
    }
}

/**
 * Who goes first in Nova's voice (pure). A navigation prompt cuts off a copilot reply (the reply is then said again
 * after it) but never another prompt; a copilot reply waits until no prompt is left ([Plan.wait]: Driftwood keeps it,
 * the engine's own queue would put it before a second prompt), and replaces an older reply.
 */
object SpeechQueue {
    data class Plan(val flush: Boolean, val replayReply: Boolean, val wait: Boolean = false)

    fun plan(nav: Boolean, navSpeaking: Boolean, replySpeaking: Boolean): Plan = when {
        nav && navSpeaking -> Plan(flush = false, replayReply = false)       // two prompts: one after the other
        nav -> Plan(flush = true, replayReply = replySpeaking)
        navSpeaking -> Plan(flush = false, replayReply = false, wait = true) // a reply waits for the prompt
        else -> Plan(flush = true, replayReply = false)
    }
}

/**
 * Carries out a [VoiceIntent] and returns the short reply (also spoken by [VoiceTts] unless [run]'s speak is false).
 * Nova never sends anything to the car here: car and climate controls answer [VoiceReplies.CAR_CONTROLS].
 *
 * Threads: [run] does a PackageManager query (cached a minute) and starts activities; call it from a background
 * thread or Dispatchers.Default. Tabs open through [VoiceNav] (Nova's main screen is brought to the front).
 */
object VoiceActions {
    /** A launchable app: its label and package. */
    data class App(val label: String, val pkg: String)

    @Volatile private var appsCache: Pair<Long, List<App>>? = null
    private const val APPS_TTL_MS = 60_000L

    /** Launchable apps other than Nova (cached for a minute). Blocking: off the main thread. */
    fun apps(context: Context): List<App> {
        val now = SystemClock.elapsedRealtime()
        appsCache?.let { (at, list) -> if (now - at < APPS_TTL_MS) return list }
        return loadApps(context, now)
    }

    @Volatile private var refreshing = false

    /**
     * The app list at once when one was read before (even if older than a minute: it is then re-read in the
     * background), else read now. For the grammar, so the microphone opens without waiting for the PackageManager.
     */
    fun appsQuick(context: Context): List<App> {
        val c = appsCache ?: return apps(context)
        if (SystemClock.elapsedRealtime() - c.first >= APPS_TTL_MS && !refreshing) {
            refreshing = true
            Thread({ try { loadApps(context.applicationContext, SystemClock.elapsedRealtime()) } finally { refreshing = false } }, "voice-apps").start()
        }
        return c.second
    }

    private fun loadApps(context: Context, now: Long): List<App> {
        val pm = context.packageManager
        val list = runCatching {
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .filter { it.activityInfo.packageName != context.packageName }
                .map { App(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
                .distinctBy { it.pkg }
        }.getOrDefault(emptyList())
        appsCache = now to list
        return list
    }

    /** Labels for [VoiceCommands.vocabulary] and [VoiceCommands.parse]. */
    fun appLabels(context: Context): List<String> = apps(context).map { it.label }

    /** Text to intent with the installed apps known (so "spotify" alone opens Spotify). */
    fun parse(context: Context, text: String): VoiceIntent {
        // The engine marked these words as a copilot question (dictation, not a command, not a car control).
        val st = VoiceEngine.state.value
        if (st is VoiceState.Result && st.ask && st.text == text.trim()) {
            val cs = org.oceanlive.nova.copilot.Copilot.load(context)
            // Ready, or switched on but just signed out (the transcription's 401): askCopilot then says to sign in
            // again instead of "didn't catch that".
            if (cs.enabled) return VoiceIntent.AskCopilot(st.text)
        }
        return VoiceCommands.parse(text, appLabels(context))
    }

    /** Parse and run in one go: returns the reply. */
    fun handle(context: Context, text: String, speak: Boolean = true): String = run(context, parse(context, text), speak)

    fun run(context: Context, intent: VoiceIntent, speak: Boolean = true): String {
        if (intent is VoiceIntent.AskCopilot) return askCopilot(context.applicationContext, intent.question, speak)
        val reply = runCatching { act(context.applicationContext, intent) }.getOrElse { "Sorry, that didn't work." }
        if (intent is VoiceIntent.Cancel) VoiceTts.stop()
        else if (speak) VoiceTts.say(context, reply)
        return reply
    }

    private fun units(context: Context) = Units.of(Prefs(context).units)

    /** Pure: [intent] would put a screen in front (it must wait while the car is in Reverse: the camera shows). */
    fun opensScreen(intent: VoiceIntent): Boolean = intent is VoiceIntent.OpenTab || intent is VoiceIntent.OpenApp ||
        intent is VoiceIntent.FindCharger || intent is VoiceIntent.NavigateToCharger

    private fun inReverse() = Driving.reversing(Hub.state.value.vehicle)

    /** Whether this device has [tab] at all, before the owner's choice. */
    private fun tabOffered(context: Context, tab: Tab): Boolean =
        tab in org.oceanlive.nova.ui.DockTabs.platformTabs(org.oceanlive.nova.Demo.hardwarePresent(context), org.oceanlive.nova.Platform.get(context))

    /** Whether [tab] is in the dock right now (the owner may hide tabs in Settings, Dock). */
    private fun tabShown(context: Context, tab: Tab): Boolean =
        org.oceanlive.nova.ui.DockTabs.filter(listOf(tab), org.oceanlive.nova.ui.DockTabs.flow(context).value).isNotEmpty()

    private fun act(context: Context, intent: VoiceIntent): String = if (opensScreen(intent) && inReverse()) VoiceReplies.IN_REVERSE else when (intent) {
        is VoiceIntent.OpenTab -> {
            val tab = Tab.valueOf(intent.tab.name)
            when {
                // an AI box has no Navigate tab: "open the map" opens its maps app
                !tabOffered(context, tab) -> if (tab == Tab.NAVIGATE) openApp(context, VoiceIntent.OpenApp("maps")) else VoiceReplies.tabNotHere(intent)
                !tabShown(context, tab) -> VoiceReplies.tabHidden(intent)
                else -> { openTab(context, tab, page = intent.page); VoiceReplies.openTab(intent) }
            }
        }
        is VoiceIntent.OpenApp -> openApp(context, intent)
        is VoiceIntent.Media -> media(context, intent.action)
        is VoiceIntent.FindCharger -> {
            Chargers.refresh(context)
            if (!tabShown(context, Tab.CHARGE)) VoiceReplies.tabHiddenName("Charge")
            else { openTab(context, Tab.CHARGE, dcFast = intent.fast); VoiceReplies.findCharger(intent.fast) }
        }
        is VoiceIntent.NavigateToCharger -> navigateToCharger(context, intent.fast)
        is VoiceIntent.NavigateElsewhere -> VoiceReplies.ONLY_CHARGERS
        is VoiceIntent.Status -> status(context, intent.what)
        is VoiceIntent.CarControl -> VoiceReplies.CAR_CONTROLS
        is VoiceIntent.Navigation -> navigation(context, intent.action)
        VoiceIntent.Help -> VoiceReplies.HELP     // the panel lists the phrases (VoiceCommands.HELP)
        VoiceIntent.Cancel -> VoiceReplies.CANCEL
        is VoiceIntent.Unknown -> VoiceReplies.NOT_CAUGHT
        is VoiceIntent.AskCopilot -> VoiceReplies.NOT_CAUGHT      // handled in run()
    }

    /**
     * A copilot question. Blocks this (background) thread until the answer (CopilotSession: up to a minute; closing the
     * voice panel cancels it). Offline, the closest local command answers instead. Returns the text for the panel;
     * the spoken version may be shorter.
     */
    private fun askCopilot(app: Context, question: String, speak: Boolean): String {
        val cs = org.oceanlive.nova.copilot.Copilot.load(app)
        if (!cs.ready) {
            // Signed out meanwhile (a 401 from /copilot/stt forgot the token), or switched off.
            val words = if (cs.enabled && !cs.signedIn) org.oceanlive.nova.copilot.CopilotFallback.SIGNED_OUT
                else org.oceanlive.nova.copilot.CopilotFallback.DISABLED
            if (speak) VoiceTts.say(app, words)
            return words
        }
        val a = org.oceanlive.nova.copilot.CopilotSession.askBlocking(app, question) { local ->
            runCatching { act(app, local) }.getOrNull()
        }
        if (speak && a.speech.isNotBlank()) VoiceTts.say(app, a.speech)
        return a.display
    }

    /** Brings Nova's main screen to the front on [tab] (its dock rules still apply: a hidden tab stays closed). */
    fun openTab(context: Context, tab: Tab, page: String? = null, dcFast: Boolean? = null) {
        VoiceNav.open(tab, page, dcFast)
        // (the tab request above still reaches a Driftwood already on its way to the front: NovaLaunch.kt)
        org.oceanlive.nova.icc.NovaLaunch.start(context, Intent(context, org.oceanlive.nova.ui.MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
    }

    private fun openApp(context: Context, i: VoiceIntent.OpenApp): String {
        val all = apps(context)
        val label = i.label ?: VoiceCommands.matchApp(i.query, all.map { it.label }) ?: return VoiceReplies.noApp(i.query)
        val app = all.firstOrNull { it.label == label } ?: return VoiceReplies.noApp(i.query)
        if (!Driving.mayOpen(app.pkg, Hub.state.value.vehicle)) return VoiceReplies.IN_PARK
        val launch = context.packageManager.getLaunchIntentForPackage(app.pkg) ?: return VoiceReplies.noApp(i.query)
        // CoastPlay ("open CoastPlay", "CarPlay", "Android Auto"): its drive window while driving, like the swap button
        if (!org.oceanlive.nova.icc.CoastPlaySwap.openFromNova(context, app.pkg)) context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return VoiceReplies.openApp(app.label)
    }

    /** "Stop navigation", "mute directions": Nova's own trip only (another maps app is never touched). */
    private fun navigation(context: Context, a: NavAction): String {
        val nav = org.oceanlive.nova.nav.NavSession
        if (!nav.active()) return "Driftwood isn't navigating right now."
        return when (a) {
            NavAction.STOP -> { nav.end(context); "Navigation stopped." }
            NavAction.MUTE -> { nav.setMuted(true); "Directions muted." }
            NavAction.UNMUTE -> { nav.setMuted(false); "Directions unmuted." }
        }
    }

    private fun media(context: Context, a: MediaAction): String {
        when (a) {
            MediaAction.VOLUME_UP, MediaAction.VOLUME_DOWN -> {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                    if (a == MediaAction.VOLUME_UP) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0)
                return VoiceReplies.media(a)
            }
            else -> {}
        }
        if (a == MediaAction.PAUSE) VoiceEngine.keepMusicPaused()     // whatever the mic paused stays paused
        if (!Media.allowed.value) { Media.checkAllowed(context); if (!Media.allowed.value) return VoiceReplies.NO_MEDIA_ACCESS }
        val now = Media.now.value ?: return VoiceReplies.NOTHING_PLAYING
        when (a) {
            // Not toggles: the player may look paused only because the microphone had the audio focus.
            MediaAction.PLAY -> Media.play()
            MediaAction.PAUSE -> { Media.pause(); VoiceEngine.keepMusicPaused() }
            MediaAction.NEXT -> Media.next()
            MediaAction.PREVIOUS -> Media.previous()
            else -> {}
        }
        return VoiceReplies.media(a)
    }

    private fun navigateToCharger(context: Context, fast: Boolean): String {
        val st = Chargers.state.value
        val tab = tabShown(context, Tab.CHARGE)
        /** [words] with the charger map in front; says so when the owner has hidden that tab. */
        fun onTheMap(words: String): String = if (!tab) VoiceReplies.tabHiddenName("Charge") else { openTab(context, Tab.CHARGE, dcFast = fast); words }
        if (st.items.isEmpty()) {
            Chargers.refresh(context)
            if (tab) openTab(context, Tab.CHARGE, dcFast = fast)
            return VoiceReplies.chargersNotReady(st.status)
        }
        // The list stays from when it was loaded: from somewhere else (or yesterday) its "nearest" isn't, so load it again.
        val at = org.oceanlive.nova.nav.LiveMap.location.value?.let { LatLon(it.latitude, it.longitude) } ?: st.here
        if (at != null && st.outdated(at, System.currentTimeMillis())) {
            Chargers.refresh(context)
            if (tab) openTab(context, Tab.CHARGE, dcFast = fast)
            return VoiceReplies.chargersNotReady(if (st.status == ChargersState.Status.READY) ChargersState.Status.LOADING else st.status)
        }
        val near = if (at != null) Geo.sortByDistance(st.items.map { it.charger }, at) else st.items
        val pick = near.firstOrNull { it.charger.fits(fast) }
        if (pick == null) {
            if (tab) openTab(context, Tab.CHARGE, dcFast = false)
            return if (fast) VoiceReplies.noFastChargers() else VoiceReplies.noChargers(onMap = tab)
        }
        val geo = Intent(Intent.ACTION_VIEW, Uri.parse(ChargerText.geoUri(pick.charger)))
        val maps = context.packageManager.resolveActivity(geo, 0)?.activityInfo?.packageName
            ?.takeIf { it != "android" && it != context.packageName }   // "android" = the chooser
            ?: context.packageManager.queryIntentActivities(geo, 0).firstOrNull()?.activityInfo?.packageName?.takeIf { it != context.packageName }
        val units = units(context)
        if (maps == null) return onTheMap(VoiceReplies.navigating(pick, fast, units, maps = false))
        if (!Driving.mayOpen(maps, Hub.state.value.vehicle)) return onTheMap(VoiceReplies.navigatingInPark(pick, fast, units))
        // Tied to the app that was checked: no chooser, so no other (not allowed) app can open while driving.
        geo.setPackage(maps).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (runCatching { context.startActivity(geo) }.isSuccess) VoiceReplies.navigating(pick, fast, units, maps = true)
        else onTheMap(VoiceReplies.navigating(pick, fast, units, maps = false))
    }

    private fun status(context: Context, what: StatusKind): String {
        val sig = Hub.signals.value
        val units = units(context)
        return when (what) {
            StatusKind.BATTERY -> VoiceReplies.battery(sig[CarKeys.SOC] ?: Obd.recentSoc(),
                (sig[CarKeys.CHARGING] ?: 0.0) >= 1.0 || sig[CarKeys.DRIVE_STATE] == 2.0)
            StatusKind.RANGE -> VoiceReplies.range(sig[CarKeys.RANGE_KM], units, (sig[CarKeys.RANGE_ESTIMATED] ?: 0.0) >= 1.0)
            StatusKind.BATTERY_12V -> Battery12VGuard.state.value.let { VoiceReplies.battery12V(it.verdict.health, it.lastVolts) }
            StatusKind.OUTSIDE_TEMP -> VoiceReplies.outside(sig[CarKeys.OUTSIDE_C], units)
        }
    }
}
