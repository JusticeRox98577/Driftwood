package org.oceanlive.nova.nav.phone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.oceanlive.nova.nav.NavPhase
import org.oceanlive.nova.route.MapGateway
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Trips from the phone, the car's side: while Driftwood is awake and signed in to Ocean Live, it asks the map gateway
 * (hardware/src/trip.ts, GET /api/maps/trip/latest) for a trip the owner sent from the Ocean Live app or the web page.
 * A cheap conditional poll: the last trip's ETag goes along, so "nothing new" is a 304 or 204 with no body. 10 s for
 * the first 3 minutes after a wake (and while navigating), 30 s otherwise; quiet (no request) when signed out,
 * offline or asleep; backs off on errors ([PhoneTripRules.nextPollMs]).
 *
 * A new trip is first claimed ("picked_up", with If-Match: with two cars on one account, the first one wins), then
 * started by itself ([org.oceanlive.nova.nav.NavSession.startPhoneTrip]: the owner's choice, no tap, replacing a
 * running trip with Undo). Status goes back to the server: started, done, or dismissed (Undo).
 *
 * Off with "Trips from your phone" in Settings, Copilot (prefs "nova"/"phoneTrips" = false). Needs Driftwood's own
 * navigation here (Navigate in the dock, signed in: [org.oceanlive.nova.nav.NavHandoff.available]); otherwise the trip
 * is left for another car. A generation counter (as in icc/RemoteDiag) ends a poller from before a stop/start.
 */
object PhoneTripPoll {
    private const val PREFS = "nova"
    private const val KEY_ON = "phoneTrips"
    private const val KEY_SEEN = "phoneTripSeen"
    /** The device label the server stores with a trip the car took. */
    const val DEVICE = "car"

    private val generation = AtomicInteger()
    @Volatile private var worker: Thread? = null
    @Volatile private var running = false
    /** Wakes a waiting poller early (a flag and notify, never an interrupt: that would break a request in flight). */
    private val wakeLock = Object()
    private var wakeUp = false
    @Volatile private var wokeAt = SystemClock.elapsedRealtime()
    @Volatile var status = "Off"; private set
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Status reports go out one at a time, in order, so each uses the newest ETag of its trip. */
    private val reports = OneByOne(scope)
    /** The newest ETag the server gave for each trip this car reported on (id -> "<id>.<version>"). */
    private val latest = ConcurrentHashMap<String, String>()
    private var receiver: BroadcastReceiver? = null
    /** A trip whose claim got no answer (or a server error): the server may have given it to this car, and then never offers it again. */
    @Volatile private var unanswered: PhoneTrip? = null

    fun enabled(c: Context): Boolean = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ON, true)

    fun setEnabled(c: Context, on: Boolean) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ON, on).apply()
        if (on) start(c) else stop()
    }

    private fun seen(c: Context): String? = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_SEEN, null)
    private fun setSeen(c: Context, etag: String) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_SEEN, etag).apply()

    fun stop() {
        running = false
        generation.incrementAndGet()
        worker?.interrupt()
        worker = null
        unanswered = null
        synchronized(wakeLock) { wakeUp = true; wakeLock.notifyAll() }
        status = "Off"
    }

    /** Poll again soon (the screen came on, or the owner opened Navigate): fast polling restarts. */
    fun wake() {
        wokeAt = SystemClock.elapsedRealtime()
        synchronized(wakeLock) { wakeUp = true; wakeLock.notifyAll() }
    }

    fun start(context: Context) {
        val app = context.applicationContext
        if (!enabled(app) || running) return
        running = true
        val mine = generation.incrementAndGet()
        fun live() = running && generation.get() == mine
        wokeAt = SystemClock.elapsedRealtime()
        if (receiver == null) runCatching {
            val r = object : BroadcastReceiver() { override fun onReceive(c: Context?, i: Intent?) { wake() } }
            app.registerReceiver(r, IntentFilter(Intent.ACTION_SCREEN_ON))
            receiver = r
        }
        worker = thread(name = "phone-trip-poll", isDaemon = true) {
            var last = PhoneTripRules.Last.NONE
            var fails = 0
            while (live()) {
                val state = PhoneTripRules.PollState(
                    signedIn = MapGateway.signedIn(app), online = online(app), awake = awake(app),
                    msSinceWake = SystemClock.elapsedRealtime() - wokeAt, last = last, fails = fails,
                    navigating = org.oceanlive.nova.nav.NavSession.ui.value.phase != NavPhase.IDLE)
                if (PhoneTripRules.shouldAsk(state) && usableHere(app)) {
                    val code = runCatching { runBlocking { pollOnce(app, ::live) } }.getOrElse { -1 }
                    last = PhoneTripRules.outcome(code)
                    fails = if (last == PhoneTripRules.Last.OK) 0 else fails + 1
                    status = when (last) {
                        PhoneTripRules.Last.OK -> "Waiting for trips from your phone"
                        PhoneTripRules.Last.SIGNED_OUT -> "Sign in to Ocean Live to get trips from your phone"
                        PhoneTripRules.Last.NOT_ENABLED -> "Trips from the phone aren't turned on for this account yet"
                        PhoneTripRules.Last.OFF -> "Trips from the phone aren't available yet"
                        PhoneTripRules.Last.LIMITED -> "Too many requests: trying again in a few minutes"
                        else -> "Can't reach Ocean Live right now"
                    }
                } else {
                    status = if (!state.signedIn) "Sign in to Ocean Live to get trips from your phone" else "Waiting"
                }
                val wait = PhoneTripRules.nextPollMs(state.copy(last = last, fails = fails))
                try {
                    synchronized(wakeLock) {
                        val until = SystemClock.elapsedRealtime() + wait
                        while (!wakeUp && live()) {
                            val left = until - SystemClock.elapsedRealtime()
                            if (left <= 0) break
                            wakeLock.wait(left)
                        }
                        wakeUp = false
                    }
                } catch (_: InterruptedException) { if (!live()) break }
            }
            if (generation.get() == mine) status = "Off"
        }
    }

    /** Driftwood's own navigation can run here (Navigate in the dock, signed in). */
    private fun usableHere(c: Context): Boolean = runCatching {
        org.oceanlive.nova.nav.NavHandoff.available(c, org.oceanlive.nova.Demo.hardwarePresent(c))
    }.getOrDefault(false)

    /** One poll; returns the HTTP status (or -1 for network trouble). A new trip is claimed and started. */
    private suspend fun pollOnce(app: Context, live: () -> Boolean): Int {
        val seen = seen(app)
        val r = MapGateway.callConditional(app, "GET", "/api/maps/trip/latest", ifNoneMatch = seen)
        if (r.status == 204 || r.status == 304) unanswered?.let { return takeUnanswered(app, it, r.status, live) }
        if (r.status != 200) return r.status
        val trip = PhoneTrip.parse(r.body) ?: return r.status       // malformed: ignored (the server checks too)
        if (!live()) return r.status
        val nav = org.oceanlive.nova.nav.NavSession
        val busy = nav.ui.value.phase != NavPhase.IDLE
        when (PhoneTripRules.decide(trip, busy, nav.runningPhoneEtag(), seen)) {
            PhoneTripRules.Action.IGNORE -> return r.status
            else -> Unit
        }
        // claim it first: with two cars, only the first gets it (the other's If-Match is stale: 409)
        val claim = try {
            MapGateway.callConditional(app, "POST", "/api/maps/trip/${trip.id}/state",
                body = JSONObject().put("state", "picked_up").put("device", DEVICE).toString(), ifMatch = trip.etag)
        } catch (e: java.io.IOException) { unanswered = trip; throw e }
        unanswered = if (PhoneTripRules.claimUnsure(claim.status)) trip else null
        // marked seen only once the server answered for good: a 429 or 5xx leaves it for the next poll to try again
        if (PhoneTripRules.claimSettled(claim.status)) setSeen(app, trip.etag)
        // 409: another car took it, or it changed; 404: deleted meanwhile (trips themselves still work). The next poll sees
        if (claim.status == 409 || claim.status == 404) return r.status
        if (claim.status !in 200..299) return claim.status          // 429 / 5xx: backs off, then tries again
        startClaimed(app, trip, claim.etag ?: "${trip.id}.${trip.version + 1}")
        return r.status
    }

    private fun startClaimed(app: Context, trip: PhoneTrip, etag: String) {
        latest[trip.id] = PhoneTripRules.newerEtag(etag, latest[trip.id])
        android.os.Handler(android.os.Looper.getMainLooper()).post { org.oceanlive.nova.nav.NavSession.startPhoneTrip(app, trip, etag) }
    }

    /**
     * The claim on [trip] got no answer (or a server error) and the server has no trip waiting any more: asks for that trip, and starts it
     * when the claim did go through. Returns the poll's status ([polled]), or why asking failed (then tried again).
     */
    private suspend fun takeUnanswered(app: Context, trip: PhoneTrip, polled: Int, live: () -> Boolean): Int {
        val r = MapGateway.callConditional(app, "GET", "/api/maps/trip/${trip.id}")
        if (!live()) return polled
        if (r.status != 200 && r.status != 404) return r.status
        unanswered = null
        val now = if (r.status == 200) PhoneTrip.parse(r.body) else null
        if (now != null && PhoneTripRules.claimWentThrough(trip, now, PhoneTrip.takenBy(r.body))) {
            setSeen(app, trip.etag)
            startClaimed(app, now, now.etag)
        }
        return polled
    }

    /**
     * Tells the server what happened to a phone trip ([state]: "started", "done" or "dismissed"). Reports go out one
     * at a time in order, each with the newest ETag known for the trip ([etag] or a newer one from an earlier report);
     * [onEtag] gets the new one. A 409 "version_conflict" is tried once more with the server's version, unless the
     * trip is already finished there. Tried twice on network trouble, then left (the 30-day cleanup tidies up).
     */
    fun report(context: Context, id: String, etag: String, state: String, onEtag: (String) -> Unit = {}) {
        val app = context.applicationContext
        reports.launch {
            var tag = PhoneTripRules.newerEtag(etag, latest[id])
            var conflictRetried = false
            var attempt = 0
            while (attempt < 2) {
                val r = runCatching {
                    MapGateway.callConditional(app, "POST", "/api/maps/trip/$id/state",
                        body = JSONObject().put("state", state).put("device", DEVICE).toString(), ifMatch = tag)
                }.getOrNull()
                if (r != null && r.status in 200..299) {
                    r.etag?.let { latest[id] = it; onEtag(it) }
                    return@launch
                }
                if (r != null && r.status == 409 && !conflictRetried) {
                    val o = runCatching { JSONObject(r.body ?: "") }.getOrNull()
                    val server = o?.optJSONObject("trip")
                    val status = server?.optString("status")
                    val newer = r.etag ?: server?.let { t -> "${t.optString("id")}.${t.optInt("version")}" }
                    if (newer != null) latest[id] = PhoneTripRules.newerEtag(newer, latest[id])
                    if (o?.optString("code") != "version_conflict" || PhoneTripRules.finalStatus(status) || newer == null) return@launch
                    conflictRetried = true
                    tag = newer
                    continue
                }
                if (r != null && r.status in 400..499 && r.status != 429) return@launch   // a wrong move: nothing to retry
                if (attempt == 0) delay(5_000)
                attempt++
            }
        }
    }

    /** Jobs that wait on the network, one after the other in the order they were given (the next starts when one is over). */
    internal class OneByOne(private val scope: CoroutineScope) {
        @OptIn(ExperimentalCoroutinesApi::class)
        private val inOrder = Dispatchers.IO.limitedParallelism(1)
        private val busy = Mutex()
        fun launch(job: suspend () -> Unit) { scope.launch(inOrder) { busy.withLock { job() } } }
    }

    internal fun online(c: Context): Boolean = runCatching {
        val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        @Suppress("DEPRECATION")
        cm.activeNetworkInfo?.isConnected == true
    }.getOrDefault(true)

    private fun awake(c: Context): Boolean = runCatching {
        (c.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).isInteractive
    }.getOrDefault(true)
}
