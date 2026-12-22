package org.oceanlive.nova.icc

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.oceanlive.nova.Platform
import org.oceanlive.nova.Prefs
import org.oceanlive.nova.nav.NavNotifications
import org.oceanlive.nova.nav.guide.ClusterTurn
import org.oceanlive.nova.nav.guide.ClusterTurnMap

/**
 * Nova's turn-by-turn on the car's own driver display (docs/icc-cluster-nav.md), on the Ocean's ICC only: elsewhere
 * every call is a no-op. The rules live in [ClusterNavEngine] (pure, tested); this object runs it on its own thread
 * ([HandlerThread] "IccClusterNav": the Binder call is two-way and must never block guidance or the UI), owns the
 * transport ([BinderClusterTransport]) and watches for other sources guiding (CarPlay through CoastPlay, the car's own
 * navigation, Google Maps / Waze), to which Nova always yields.
 *
 * Display only: event 1026 through transaction 4 of `clusterproxyservice`, nothing else. No other transaction, no
 * listener registration with the cluster proxy, no vehicle property writes, never CarAppFocus, never stops an app.
 */
object IccClusterNav {
    private const val TAG = "IccClusterNav"
    /** A Nova that died mid-trip left its turn: cleared this long after start, once the other sources are known. */
    private const val STARTUP_CLEAR_DELAY_MS = 10_000L
    /** How often the car's own navigation focus is checked while a trip guides. */
    private const val FOCUS_POLL_MS = 5_000L
    /** The startup clear waits for a real answer from the car's focus manager: tries this many times, every 5 s. */
    private const val STARTUP_TRIES = 12
    /** "input failed" / "pump failed" are logged at most this often (no per-update logs, §8). */
    private const val FAIL_LOG_EVERY_MS = 60_000L

    /**
     * CoastPlay's cluster state (`up` true/false), to be agreed with CoastPlay's maintainer (docs §7, §10.9): Nova
     * listens for it and sends the mirror for its own state. PROVISIONAL names until that agreement.
     */
    const val COASTPLAY_STATE = "com.coastplay.action.CLUSTER_NAV_STATE"
    const val NOVA_STATE = "org.oceanlive.nova.action.CLUSTER_NAV_STATE"
    const val EXTRA_UP = "up"

    @Volatile private var app: Context? = null
    @Volatile private var enabledNow = true
    @Volatile private var handler: Handler? = null
    /** Touched only on [handler]'s thread. */
    private var engine: ClusterNavEngine? = null
    private val runner = Runnable { run() }

    /** When CoastPlay last said its turn is on the cluster (elapsedRealtime), 0 after "down" (see [coastUpNow]). */
    @Volatile private var coastPlayUpAt = 0L
    /** CoastPlay's "up" counts this long: one that died, or a message somebody else sent, never holds Nova's turns back for good. */
    const val COASTPLAY_UP_MS = 10 * 60_000L

    /** Pure: whether an "up" from [upAt] (0: none) still counts at [now]. */
    fun coastUpNow(upAt: Long, now: Long): Boolean = upAt > 0 && now - upAt in 0 until COASTPLAY_UP_MS
    private var focusCheckedAt = Long.MIN_VALUE / 4
    private var focusTypes: IntArray? = null
    private val focus = CarNavFocus()
    private var failLoggedAt = Long.MIN_VALUE / 4

    /** The latest snapshot not yet handed to the engine: one post at a time, however slow the thread is. */
    private class Pending(val turn: ClusterTurn?, val trip: Long)
    private val pending = java.util.concurrent.atomic.AtomicReference<Pending?>(null)

    private val _status = MutableStateFlow(ClusterNavStatus.READY)
    val status: StateFlow<ClusterNavStatus> = _status.asStateFlow()

    /** The car-test switches (Settings, Driver display, with Developer options on). */
    @Volatile var options = ClusterTurnMap.Options()
        private set

    /** On the ICC and switched on: only then does NavSession build snapshots. */
    val active: Boolean get() = app != null && enabledNow

    /** Starts it on the ICC (a no-op anywhere else, and the second time). Safe from any thread. */
    fun init(context: Context) {
        if (app != null) return
        val c = context.applicationContext
        if (!runCatching { Platform.isIcc(c) }.getOrDefault(false)) return
        synchronized(this) {
            if (app != null) return
            val prefs = Prefs(c)
            enabledNow = prefs.iccClusterNav
            options = ClusterTurnMap.Options(prefs.iccClusterSwapUTurn, prefs.iccClusterSwapRoundabout, prefs.iccClusterOffRamp)
            val t = HandlerThread("IccClusterNav").also { it.start() }
            val h = Handler(t.looper)
            handler = h
            val transport = BinderClusterTransport()
            h.post {
                try {
                    val e = ClusterNavEngine(
                        transport,
                        log = { Log.i(TAG, it) },
                        onUp = { up -> runCatching { prefs.iccClusterNavUp = up }; mirror(c, up) },
                        onFailureMark = { failed -> runCatching { prefs.iccClusterNavFailAt = if (failed) System.currentTimeMillis() else 0L } },
                    )
                    e.setEnabled(enabledNow)
                    e.restore(persistedUp = false, failedBefore = runCatching { prefs.iccClusterNavFailAt != 0L }.getOrDefault(false))
                    engine = e
                    publish()
                } catch (t: Throwable) { Log.w(TAG, "start failed", t) }
            }
            // the car's focus manager is connected now, so the first focus check of a trip has a real answer
            focus.ensure(c)
            // a turn left by a Nova that died mid-trip: cleared once the other sources had time to show up
            if (runCatching { prefs.iccClusterNavUp }.getOrDefault(false)) h.postDelayed({ startupClear(STARTUP_TRIES) }, STARTUP_CLEAR_DELAY_MS)
            registerCoastPlay(c)
            app = c
        }
    }

    /**
     * On the thread, [STARTUP_CLEAR_DELAY_MS] after start: clears a turn left by a dead Nova, but only once the car's
     * focus manager has answered (it may hold the car's own navigation, whose turn must not be wiped). No answer after
     * [tries] more tries: no clear, and the persisted flag stays for the next start.
     */
    private fun startupClear(tries: Int) {
        try {
            val e = engine ?: return
            if (e.guiding) return                        // a trip already runs: its snapshots replace the old turn
            val types = focus.activeTypes(app)
            if (types == null) {
                if (tries > 1) handler?.postDelayed({ startupClear(tries - 1) }, FOCUS_POLL_MS)
                else Log.i(TAG, "car focus unknown: left the old turn alone")
                return
            }
            focusTypes = types; focusCheckedAt = SystemClock.elapsedRealtime()
            checkOthers(force = false)
            e.restore(persistedUp = true, failedBefore = false)
            run()
        } catch (t: Throwable) { logFailure("startup clear failed", t) }
    }

    /**
     * One fix of the Nova trip [trip] that is guiding: the snapshot to show, or null (arrived: clear). Only the latest
     * snapshot is kept while the thread is busy (a slow renderer never makes a queue).
     */
    fun offer(context: Context, turn: ClusterTurn?, trip: Long) {
        init(context)
        if (pending.getAndSet(Pending(turn, trip)) != null) return     // a post is on its way and takes this one
        post { e, now ->
            val p = pending.getAndSet(null) ?: return@post
            e.offer(p.turn, now, p.trip)
            checkOthers(force = false)
        }
    }

    /** Trip [trip] ended: clear Nova's turn (if it is Nova's, and nobody else guides: asked again now). */
    fun tripEnded(trip: Long) = post { e, _ ->
        // a snapshot of this trip still waiting goes in first, so its trip is the one ended
        pending.getAndSet(null)?.let { p -> e.offer(p.turn, SystemClock.elapsedRealtime(), p.trip) }
        checkOthers(force = true)
        e.tripEnded(trip)
    }

    /** A new trip took over without a gap: the next snapshot goes out in full at once. */
    fun routeChanged() = post { e, _ -> e.routeChanged() }

    /** Rerouting ([on]): nothing is sent meanwhile (the old distance is wrong); cleared after 15 s. */
    fun holdForReroute(on: Boolean) = post { e, now -> e.hold(on, now) }

    /** Settings: the switch. Off clears Nova's turn at once. */
    fun setEnabled(context: Context, on: Boolean) {
        runCatching { Prefs(context).iccClusterNav = on }
        enabledNow = on
        post { e, _ -> if (!on) checkOthers(force = true); e.setEnabled(on) }
    }

    /** Settings (Developer options): the car-test switches. */
    fun setOptions(context: Context, o: ClusterTurnMap.Options) {
        val p = Prefs(context)
        p.iccClusterSwapUTurn = o.swapUTurn; p.iccClusterSwapRoundabout = o.swapRoundabout; p.iccClusterOffRamp = o.offRampCodes
        options = o
        post { e, _ -> e.routeChanged() }
    }

    private fun post(block: (ClusterNavEngine, Long) -> Unit) {
        val h = handler ?: return
        h.post {
            val e = engine ?: return@post
            try { block(e, SystemClock.elapsedRealtime()) } catch (t: Throwable) { logFailure("input failed", t) }
            run()
        }
    }

    /** On the thread: a failure, logged at most once a minute. */
    private fun logFailure(what: String, t: Throwable) {
        val now = SystemClock.elapsedRealtime()
        if (now - failLoggedAt < FAIL_LOG_EVERY_MS) return
        failLoggedAt = now
        Log.w(TAG, what, t)
    }

    /** On the thread: whatever is due now, then the next run. Nothing here may reach guidance or the screens. */
    private fun run() {
        val h = handler ?: return
        val e = engine ?: return
        h.removeCallbacks(runner)
        val next = try { e.pump(SystemClock.elapsedRealtime()) } catch (t: Throwable) { logFailure("pump failed", t); null }
        if (next != null) h.postDelayed(runner, next)
        publish()
    }

    private fun publish() { engine?.let { _status.value = it.status() } }

    /**
     * On the thread: whether anyone else is guiding now (the car's focus at most every [FOCUS_POLL_MS]; asked again on
     * the next fix while the focus manager is not connected yet).
     */
    private fun checkOthers(force: Boolean) {
        val e = engine ?: return
        val now = SystemClock.elapsedRealtime()
        if (force || now - focusCheckedAt >= FOCUS_POLL_MS) {
            val t = focus.activeTypes(app)
            focusTypes = t
            if (t != null) focusCheckedAt = now
        }
        e.setOthers(
            writing = ClusterOwners.otherWriting(focusTypes, coastUpNow(coastPlayUpAt, now)),
            notWriting = NavNotifications.externalActive,
        )
    }


    private fun registerCoastPlay(c: Context) {
        val r = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, i: Intent?) {
                if (i?.action != COASTPLAY_STATE || !i.hasExtra(EXTRA_UP)) return
                // believed only while a CoastPlay signed by its maintainer is installed, and only for a while: the
                // receiver is exported and Android 8 doesn't say who sent it. (Moving this and SHOW_NOVA to a call that
                // names its sender needs CoastPlay to change too.)
                val up = i.getBooleanExtra(EXTRA_UP, false)
                post { _, now ->
                    coastPlayUpAt = if (up && runCatching { CoastPlaySwap.installed(c.packageManager) != null }.getOrDefault(false)) now else 0L
                    checkOthers(force = false)
                }
            }
        }
        runCatching {
            val f = IntentFilter(COASTPLAY_STATE)
            if (Build.VERSION.SDK_INT >= 33) c.registerReceiver(r, f, Context.RECEIVER_EXPORTED) else c.registerReceiver(r, f)
        }
    }

    /** Tells CoastPlay whether Nova's turn is on the cluster (the mirror of [COASTPLAY_STATE]). */
    private fun mirror(c: Context, up: Boolean) {
        for (p in CoastPlaySwap.PACKAGES) runCatching {
            c.sendBroadcast(Intent(NOVA_STATE).setPackage(p).putExtra(EXTRA_UP, up))
        }
    }
}

/**
 * The Binder transport: `clusterproxyservice` looked up through ServiceManager (reflection; Android 8.1 has no hidden-
 * API limits), cached, dropped on death or failure. Builds the call itself: interface token, event 1026, the non-null
 * marker, the Bundle; transaction 4, two-way; then only the reply's exception. Never throws.
 */
internal class BinderClusterTransport : ClusterTransport {
    @Volatile private var binder: IBinder? = null
    /** The binder our death recipient is linked to (one link per binder object, unlinked when it changes). */
    private var linkedTo: IBinder? = null
    private var recipient: IBinder.DeathRecipient? = null

    override fun send(values: Map<String, ClusterEvent.Value>): ClusterSendResult {
        val b = binder ?: lookup() ?: return ClusterSendResult.NoService
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(ClusterEvent.INTERFACE)
            data.writeInt(ClusterEvent.EVENT_NAVIGATION)
            data.writeInt(1)                         // the Bundle is not null
            bundle(values).writeToParcel(data, 0)
            val ok = try { b.transact(ClusterEvent.TX_SEND_EVENT, data, reply, 0) }
                catch (e: RemoteException) { drop(b); return ClusterSendResult.Failed(e.javaClass.simpleName) }
            if (!ok) { drop(b); return ClusterSendResult.Failed("transact returned false") }
            return try { reply.readException(); ClusterSendResult.Ok }
                catch (e: Exception) { ClusterSendResult.Refused(e.javaClass.name) }
        } catch (t: Throwable) {
            drop(b)
            return ClusterSendResult.Failed(t.javaClass.simpleName)
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun lookup(): IBinder? {
        val b = runCatching {
            Class.forName("android.os.ServiceManager").getMethod("checkService", String::class.java)
                .invoke(null, ClusterEvent.SERVICE) as? IBinder
        }.getOrNull() ?: return null
        if (b !== linkedTo) {
            val old = linkedTo; val oldR = recipient
            if (old != null && oldR != null) runCatching { old.unlinkToDeath(oldR, 0) }
            linkedTo = null; recipient = null
            val r = IBinder.DeathRecipient { drop(b) }
            if (runCatching { b.linkToDeath(r, 0) }.isFailure) return null     // already dead
            linkedTo = b; recipient = r
        }
        binder = b
        return b
    }

    private fun drop(b: IBinder) { if (binder === b) binder = null }

    /** Only putByte and putString: nothing the receiver might fail to unparcel. */
    private fun bundle(values: Map<String, ClusterEvent.Value>) = Bundle().apply {
        for ((k, v) in values) when (v) {
            is ClusterEvent.Value.B -> putByte(k, v.v)
            is ClusterEvent.Value.S -> putString(k, v.v)
        }
    }
}

/**
 * Reads whether some app holds the car's NAVIGATION focus (CarAppFocusManager.getActiveAppTypes), through the Car API
 * by reflection. Reads only: Nova never requests focus (FiskerHome could drop its own guidance) and registers no
 * listener. Unknown (no Car API, no answer) reads as nobody.
 */
private class CarNavFocus {
    @Volatile private var car: Any? = null
    @Volatile private var manager: Any? = null
    @Volatile private var tried = false

    /** Connects once (on the main thread, which the Car API wants), when IccClusterNav starts. */
    fun ensure(c: Context?) {
        if (tried || c == null) return
        tried = true
        Handler(Looper.getMainLooper()).post {
            runCatching {
                val cls = Class.forName("android.car.Car")
                val conn = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                        manager = runCatching { cls.getMethod("getCarManager", String::class.java).invoke(car, "app_focus") }.getOrNull()
                    }
                    override fun onServiceDisconnected(name: ComponentName?) { manager = null }
                }
                car = cls.getMethod("createCar", Context::class.java, ServiceConnection::class.java).invoke(null, c, conn)
                cls.getMethod("connect").invoke(car)
            }
        }
    }

    fun activeTypes(c: Context?): IntArray? {
        ensure(c)
        val m = manager ?: return null
        return runCatching { m.javaClass.getMethod("getActiveAppTypes").invoke(m) as? IntArray }.getOrNull()
    }
}
