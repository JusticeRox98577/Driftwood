package org.oceanlive.nova.icc

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/**
 * Some of Driftwood's settings for CoastPlay, to read and to change: the car's buttons and keys (Settings, Car buttons),
 * so CoastPlay can offer the same choices and never act on a press Driftwood already acts on; and "Ambient lighting"
 * (on and brightness), so CoastPlay's slider changes the one value Driftwood keeps sending instead of fighting it.
 *
 *   content://org.oceanlive.nova.settings/settings  ->  rows (key TEXT, value TEXT, type TEXT): every key of [rows],
 *   plus the row "schema" (type "int", value [SCHEMA_VERSION]). update() with ContentValues (key -> value) changes them.
 *   content://org.oceanlive.nova.settings/claimed   ->  rows (kind TEXT, id TEXT, action TEXT, long TEXT): the buttons
 *   and key codes Driftwood acts on now ([claimed]).
 *
 *   call("carKey", extras)  ->  a car key that came to CoastPlay's window and that CoastPlay has no use for ([call]).
 *
 * CoastPlay is told (read both again) whenever one of these settings changes, here or in Driftwood's own Settings, when
 * Fisker's launcher is found shown or hidden, and when Driftwood starts or stops getting the presses ([Reach]; with the
 * car's log read, also when CoastPlay comes on screen or leaves it, or plays behind another app without taking the track
 * buttons: the track keys are its own then). In two
 * ways for now ([tell]): the broadcast [ACTION_CHANGED] (no data) to the packages that may read, by name, their
 * certificate checked each time ([readersOf]); and ContentResolver.notifyChange on both URIs, for the CoastPlay versions
 * that watch those. Any app may watch an exported provider's URI, and so learns when Driftwood gets or loses the screen
 * (a signature readPermission would keep CoastPlay out too: it has another signer), so notifyChange goes once CoastPlay
 * listens for the broadcast.
 *
 * Who may: reading the same as CarDataProvider (CoastPlay signed with its maintainer's certificate), writing through
 * [mayWrite], today the same set. Anything else gets a SecurityException. An unknown key, a read-only key or a value
 * that isn't allowed fails the whole update with an IllegalArgumentException, and nothing is written.
 * A write goes through CarButtonsRunner, as Settings' own does, so the poller and the key handling use it at once. Only
 * what differs from the setting in force is written ([changes]): the same value again changes nothing, and above all
 * doesn't turn a default into the owner's choice. Nor does a real change of "carButtonsOn", unlike the switch in Settings:
 * off is saved, on goes back to the default (CarButtons.savedFromCoastPlay). The owner's choice makes Driftwood act on the
 * buttons next to Fisker's launcher, and only Settings here says so.
 * "Ambient lighting" goes through AmbientLightRunner, which sends it at once. There a value from CoastPlay is the owner's
 * choice (they moved its slider), also when it is the default in force and nothing was saved yet ([ambientToSave]): else
 * nothing would be sent next to Fisker's launcher.
 */
class SettingsProvider : ContentProvider() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** A setting changed (a save of several calls [listener] for each, on the main thread). */
    private val edited = Channel<Unit>(Channel.CONFLATED)

    /** Held here: SharedPreferences keeps its listeners only weakly. */
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == null || watched(key)) edited.trySend(Unit) }

    override fun onCreate(): Boolean {
        val ctx = context ?: return true
        prefs(ctx).registerOnSharedPreferenceChangeListener(listener)
        // fiskerLauncherHidden and /claimed follow Fisker's launcher, the poller, the key focus and the car's log. The short
        // wait: one notice for a save of several settings, a focus that only moves between Driftwood's own windows, or a bridge that
        // misses one answer.
        scope.launch {
            val log = combine(CarKeyLogReader.state, BackButtonService.frontApp, BackButtonService.coastUp, org.oceanlive.nova.media.Media.last,
                org.oceanlive.nova.media.Media.besidesCoast) { _, _, _, _, _ -> }
            val reached = combine(ClimateOverlay.launcher, CarButtonsRunner.status, KeyFocus.held, log) { l, s, k, _ ->
                listOf(l, s == CarButtonsRunner.LISTENING, k, CarKeyLogReader.claims(ctx))
            }.distinctUntilChanged().drop(1).map { }
            merge(edited.receiveAsFlow(), reached).collectLatest { delay(NOTIFY_AFTER_MS); tell(ctx) }
        }
        return true
    }

    /** Tells CoastPlay to read again. Off the main thread: it reads the packages' certificates. */
    private fun tell(c: Context) {
        // the CoastPlay versions out now watch the URIs (see the class comment for when this goes)
        runCatching { c.contentResolver.notifyChange(SETTINGS_URI, null); c.contentResolver.notifyChange(CLAIMED_URI, null) }
        // only to a receiver it registered: CoastPlay is never started for this
        for (p in readersOf { CarDataProvider.certsOf(c.packageManager, it) }) runCatching {
            c.sendBroadcast(Intent(ACTION_CHANGED).setPackage(p)
                .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY or Intent.FLAG_RECEIVER_FOREGROUND))
        }
    }

    private fun prefs(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)

    private fun reach(c: Context) = Reach(CarButtonsRunner.status.value == CarButtonsRunner.LISTENING, KeyFocus.held.value,
        VhalBridge.lately(), CarKeyLogReader.claims(c))

    private fun current(c: Context) = State(CarButtonsRunner.enabled(c), CarButtonsRunner.load(c), CarButtonsRunner.loadKeys(c),
        AmbientLightRunner.load(c))

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
        val ctx = context ?: throw SecurityException("no context")
        if (!mayRead(ctx, Binder.getCallingUid())) throw SecurityException("Driftwood's settings are for CoastPlay only")
        val s = Binder.clearCallingIdentity().let { id -> try { current(ctx) } finally { Binder.restoreCallingIdentity(id) } }
        val launcher = ClimateOverlay.launcher.value
        return when (uri.pathSegments.singleOrNull()) {
            PATH_SETTINGS -> MatrixCursor(arrayOf("key", "value", "type")).apply {
                for (r in rows(s, launcher)) addRow(arrayOf<Any?>(r.key, r.value, r.type))
            }
            PATH_CLAIMED -> MatrixCursor(arrayOf("kind", "id", "action", "long")).apply {
                val now = claimed(s, prefs(ctx).contains(CarButtons.ENABLED_KEY), launcher, reach(ctx))
                CarKeyLogReader.listed = now.mapNotNullTo(HashSet()) { c -> c.id.toIntOrNull()?.takeIf { c.kind == "key" } }
                for (c in now) addRow(arrayOf<Any?>(c.kind, c.id, c.action, c.long))
            }
            else -> throw IllegalArgumentException("unknown path: $uri")
        }
    }

    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int {
        val ctx = context ?: throw SecurityException("no context")
        if (!mayWrite(ctx, Binder.getCallingUid())) throw SecurityException("Driftwood's settings may be changed by CoastPlay only")
        if (uri.pathSegments.singleOrNull() != PATH_SETTINGS) throw IllegalArgumentException("unknown path: $uri")
        val asked = values?.keySet()?.associateWith { values.get(it)?.toString() }.orEmpty()
        val id = Binder.clearCallingIdentity()
        try {
            CarButtonsRunner.changing {
                val now = current(ctx)
                val new = changes(now, edit(now, asked))            // throws before anything is written
                val ambient = ambientToSave(now, asked, AmbientLightRunner.saved(ctx))
                new.on?.let { CarButtonsRunner.setEnabledByCoastPlay(ctx, it) }
                new.buttons?.let { CarButtonsRunner.save(ctx, it, was = now.buttons) }
                new.keys?.let { CarButtonsRunner.saveKeys(ctx, it) }
                ambient?.let { AmbientLightRunner.save(ctx, it) }
            }
        } finally { Binder.restoreCallingIdentity(id) }
        return asked.size
    }

    /**
     * A key of the car that came to CoastPlay's window: the car hands its keys to the focused window only, and CoastPlay
     * passes on what it doesn't use itself. It goes the way of a key at one of Driftwood's own windows
     * (CarButtonsRunner.onKey), so the choices, the switch and the bridge count as ever, and its line in the car's log is
     * the same press (icc/CarKeyOnce.kt). Extras: "code", "action" (KeyEvent.ACTION_DOWN / ACTION_UP), "repeat",
     * "eventTime" (the event's own). Answer: "taken", whether Driftwood took it. Only for those who may write; any other
     * method: null, as from a provider without call().
     */
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != METHOD_CAR_KEY) return super.call(method, arg, extras)
        val ctx = context ?: throw SecurityException("no context")
        if (!mayWrite(ctx, Binder.getCallingUid())) throw SecurityException("Car keys are taken from CoastPlay only")
        val key = passedKey(extras?.getInt("code", 0) ?: 0, extras?.getInt("action", -1) ?: -1, extras?.getInt("repeat", 0) ?: 0)
            ?: throw IllegalArgumentException("not a key of the car")
        val id = Binder.clearCallingIdentity()
        try {
            val taken = CarButtonsRunner.onKey(ctx, key.code, key.down, key.repeat, "CoastPlay's window", extras?.getLong("eventTime", 0L) ?: 0L)
            return Bundle().apply { putBoolean("taken", taken) }
        } finally { Binder.restoreCallingIdentity(id) }
    }

    override fun getType(uri: Uri) = "vnd.android.cursor.dir/vnd.org.oceanlive.nova.settings"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("update /settings instead")
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = throw UnsupportedOperationException("nothing to delete")

    /** The settings served here, as Driftwood has them. */
    data class State(val on: Boolean, val buttons: CarButtons.Config, val keys: CarKeys.Config,
                     val ambient: AmbientLight.Settings = AmbientLight.Settings())

    /** What a write really changes in the buttons and keys; null: as it is. The ambient lighting: [ambientToSave]. */
    data class Changes(val on: Boolean?, val buttons: CarButtons.Config?, val keys: CarKeys.Config?)

    /**
     * Whether presses reach Driftwood now: [buttons] the poller reads them (CarButtonsRunner: the service runs, the
     * vehicle-data bridge answers); [keys] one of Driftwood's windows has the key focus ([KeyFocus]: the car sends its
     * keys to the focused window only); [bridge] it can change the volume (CarKeys.volumeNeedsBridge); [log] what it takes
     * from the car's log, whichever app is in front (CarKeyLog.Scope: not the tracks while they are CoastPlay's).
     */
    data class Reach(val buttons: Boolean, val keys: Boolean, val bridge: Boolean, val log: CarKeyLog.Scope = CarKeyLog.Scope.NONE)

    /** One event of a key CoastPlay passed on ([passedKey]). */
    data class PassedKey(val code: Int, val down: Boolean, val repeat: Int)

    data class Row(val key: String, val value: String?, val type: String)

    /** One button or key Driftwood acts on: kind "button" (id a CarButtons.Button name) or "key" (id the key code). */
    data class Claim(val kind: String, val id: String, val action: String, val long: String?)

    companion object {
        const val AUTHORITY = "org.oceanlive.nova.settings"
        const val PATH_SETTINGS = "settings"
        const val PATH_CLAIMED = "claimed"
        val SETTINGS_URI: Uri get() = Uri.parse("content://$AUTHORITY/$PATH_SETTINGS")
        val CLAIMED_URI: Uri get() = Uri.parse("content://$AUTHORITY/$PATH_CLAIMED")

        /** Broadcast to CoastPlay only ([readersOf]), without data: something at either path changed. */
        const val ACTION_CHANGED = "org.oceanlive.nova.settings.CHANGED"

        const val METHOD_CAR_KEY = "carKey"

        /** Pure: a passed event, or null: not one of the car's own codes (CarKeyLog.FIRST_CAR_CODE), or neither down (0) nor up (1). */
        fun passedKey(code: Int, action: Int, repeat: Int): PassedKey? =
            if (code !in CarKeyLog.FIRST_CAR_CODE..0xFFFF || action !in 0..1 || repeat < 0) null
            else PassedKey(code, down = action == 0, repeat = repeat)

        /** Raised when a key, a value or a column changes meaning (a reader checks it before relying on the rest). */
        const val SCHEMA_VERSION = 1
        const val SCHEMA_KEY = "schema"
        /** Read only: Fisker's launcher hidden ("true"), shown ("false"), or not known / not on this car (null). */
        const val FISKER_HIDDEN_KEY = "fiskerLauncherHidden"

        /** Changes within this long are one notice. */
        const val NOTIFY_AFTER_MS = 300L

        const val TYPE_INT = "int"
        const val TYPE_BOOLEAN = "boolean"
        /** A CarButtons.Rocker name. */
        const val TYPE_ROCKER = "rocker"
        /** A CarButtons.Action name. */
        const val TYPE_ACTION = "action"

        /** Whether the app with [uid] may read: CoastPlay signed with its maintainer's certificate (CarDataProvider). */
        fun mayRead(c: Context, uid: Int): Boolean = CarDataProvider.allowedUid(c.packageManager, uid)

        /** Whether the app with [uid] may write ([writeAllowedOf]). */
        fun mayWrite(c: Context, uid: Int): Boolean = CarDataProvider.allowedUidBy(c.packageManager, uid, ::writeAllowedOf)

        /**
         * Pure: whether a caller with these packages and certificate digests may write. The same apps as may read
         * (CarDataProvider.allowedOf) for now; kept apart so writing can be narrowed on its own.
         */
        fun writeAllowedOf(packages: List<String>, certsOf: (String) -> List<String>): Boolean =
            CarDataProvider.allowedOf(packages, certsOf)

        /** Pure: the packages sent [ACTION_CHANGED]: the ones that may read (CarDataProvider.allowedOf), no other app. */
        fun readersOf(certsOf: (String) -> List<String>): List<String> =
            CoastPlaySwap.PACKAGES.filter { CarDataProvider.allowedOf(listOf(it), certsOf) }

        private fun watched(key: String) =
            key == CarButtons.ENABLED_KEY || key.startsWith(CarButtons.PREFIX) || key.startsWith(CarKeys.PREFIX) ||
                key == AmbientLight.ON_KEY || key == AmbientLight.BRIGHTNESS_KEY

        private fun bool(b: Boolean) = if (b) "true" else "false"

        /**
         * Pure: the rows of /settings: "schema"; "carButtonsOn"; for each button "carButtons.<BUTTON>" (a rocker: its
         * Rocker and "carButtons.<BUTTON>.flip"; a push button: its Action and "carButtons.<BUTTON>.long", NOTHING for
         * none); "carKeys.<code>" for every key Settings lists or the owner mapped, with what it does now (defaults
         * included); "ambientLightOn" and "ambientLightBrightness" (0..15); and "fiskerLauncherHidden" ([launcher]).
         */
        fun rows(s: State, launcher: FiskerLauncher.State?): List<Row> = buildList {
            add(Row(SCHEMA_KEY, SCHEMA_VERSION.toString(), TYPE_INT))
            add(Row(CarButtons.ENABLED_KEY, bool(s.on), TYPE_BOOLEAN))
            for (b in CarButtons.BUTTONS) when (b.kind) {
                CarButtons.Kind.ROCKER -> {
                    add(Row(CarButtons.actionKey(b), (s.buttons.rockers[b] ?: CarButtons.Rocker.NOTHING).name, TYPE_ROCKER))
                    add(Row(CarButtons.flipKey(b), bool(s.buttons.isFlipped(b)), TYPE_BOOLEAN))
                }
                CarButtons.Kind.PUSH -> {
                    add(Row(CarButtons.actionKey(b), (s.buttons.pushes[b] ?: CarButtons.Action.NOTHING).name, TYPE_ACTION))
                    add(Row(CarButtons.longKey(b), (s.buttons.long(b) ?: CarButtons.Action.NOTHING).name, TYPE_ACTION))
                }
            }
            for (code in s.keys.codes()) add(Row(CarKeys.key(code), (s.keys.action(code) ?: CarButtons.Action.NOTHING).name, TYPE_ACTION))
            add(Row(AmbientLight.ON_KEY, bool(s.ambient.on), TYPE_BOOLEAN))
            add(Row(AmbientLight.BRIGHTNESS_KEY, s.ambient.brightness.toString(), TYPE_INT))
            val hidden = when (launcher) {
                FiskerLauncher.State.REMOVED -> "true"
                FiskerLauncher.State.INSTALLED -> "false"
                else -> null
            }
            add(Row(FISKER_HIDDEN_KEY, hidden, TYPE_BOOLEAN))
        }

        /** The most keys that may have a choice of their own (a car has about 20). */
        const val MAX_KEYS = 100

        /** Pure: what differs between the settings in force ([now]) and [next]. */
        fun changes(now: State, next: State) = Changes(next.on.takeIf { it != now.on },
            next.buttons.takeIf { it != now.buttons }, next.keys.takeIf { it != now.keys })

        /**
         * Pure: the ambient lighting to save after [values] (already checked by [edit]): null when they don't name it, or
         * when it is the one in force and [saved] before.
         */
        fun ambientToSave(now: State, values: Map<String, String?>, saved: Boolean): AmbientLight.Settings? {
            if (AmbientLight.ON_KEY !in values && AmbientLight.BRIGHTNESS_KEY !in values) return null
            return edit(now, values).ambient.takeIf { it != now.ambient || !saved }
        }

        /**
         * Pure: [s] with [values] (key -> value, as in /settings) applied. Every key and value is checked first: an
         * unknown or read-only key, a missing value or one that isn't allowed throws IllegalArgumentException.
         */
        fun edit(s: State, values: Map<String, String?>): State {
            if (values.isEmpty()) throw IllegalArgumentException("no settings given")
            var on = s.on
            val rockers = s.buttons.rockers.toMutableMap()
            val pushes = s.buttons.pushes.toMutableMap()
            val flipped = s.buttons.flipped.toMutableSet()
            val longs = s.buttons.longs.toMutableMap()
            var keys = s.keys
            var ambient = s.ambient
            fun action(k: String, v: String) = CarButtons.Action.entries.firstOrNull { it.name == v }
                ?: throw IllegalArgumentException("$k: not an action: $v")
            fun boolean(k: String, v: String) = when (v) { "true" -> true; "false" -> false
                else -> throw IllegalArgumentException("$k: not true or false: $v") }
            for ((k, value) in values) {
                val v = value ?: throw IllegalArgumentException("$k: no value")
                when {
                    k == CarButtons.ENABLED_KEY -> on = boolean(k, v)
                    k == AmbientLight.ON_KEY -> ambient = ambient.copy(on = boolean(k, v))
                    // the car keeps only the low 4 bits of anything larger: refused, never cut
                    k == AmbientLight.BRIGHTNESS_KEY -> ambient = ambient.copy(brightness =
                        v.takeIf { t -> t.isNotEmpty() && t.length <= 2 && t.all { it in '0'..'9' } }?.toInt()
                            ?.takeIf { it in AmbientLight.RANGE && it.toString() == v }
                            ?: throw IllegalArgumentException("$k: not ${AmbientLight.RANGE.first} to ${AmbientLight.RANGE.last}: $v"))
                    k == SCHEMA_KEY || k == FISKER_HIDDEN_KEY -> throw IllegalArgumentException("$k is read only")
                    k.startsWith(CarButtons.PREFIX) -> {
                        val rest = k.removePrefix(CarButtons.PREFIX)
                        val b = CarButtons.BUTTONS.firstOrNull { it.name == rest.substringBefore('.') }
                            ?: throw IllegalArgumentException("unknown button: $k")
                        when {
                            k == CarButtons.actionKey(b) && b.kind == CarButtons.Kind.ROCKER ->
                                rockers[b] = CarButtons.Rocker.entries.firstOrNull { it.name == v }
                                    ?: throw IllegalArgumentException("$k: not a rocker choice: $v")
                            k == CarButtons.actionKey(b) -> pushes[b] = action(k, v)
                            k == CarButtons.flipKey(b) && b.kind == CarButtons.Kind.ROCKER ->
                                if (boolean(k, v)) flipped += b else flipped -= b
                            k == CarButtons.longKey(b) && b.kind == CarButtons.Kind.PUSH ->
                                action(k, v).let { if (it == CarButtons.Action.NOTHING) longs -= b else longs[b] = it }
                            else -> throw IllegalArgumentException("unknown setting: $k")
                        }
                    }
                    k.startsWith(CarKeys.PREFIX) -> {
                        val code = k.removePrefix(CarKeys.PREFIX).takeIf { t -> t.all { it in '0'..'9' } && !t.startsWith('0') }?.toIntOrNull()
                            ?.takeIf { it in 1..0xFFFF } ?: throw IllegalArgumentException("not a key code: $k")
                        val a = action(k, v)
                        // what the key does already (its default included) isn't a choice to keep
                        if (a != (keys.action(code) ?: CarButtons.Action.NOTHING)) keys = keys.with(code, a)
                        if (keys.chosen.size > MAX_KEYS) throw IllegalArgumentException("more than $MAX_KEYS keys")
                    }
                    else -> throw IllegalArgumentException("unknown setting: $k")
                }
            }
            return State(on, CarButtons.Config(rockers, pushes, flipped, longs), keys, ambient)
        }

        /**
         * Pure: what Driftwood acts on now, only what reaches it ([reach]): a press listed here is left alone by
         * CoastPlay, so one Driftwood never sees must not be. Nothing while "Use the car's buttons" is off. The buttons
         * (read through the vehicle-data bridge) only while Driftwood may act on them ([FiskerLauncher.defaultMayAct]:
         * [ownerSaved] the switch was saved, else Fisker's launcher not shown); a rocker unless set to NOTHING, a push
         * button with a press or hold action. The keys whose press Driftwood takes ([CarKeys.decide]), from its own window
         * or from the car's log ([CarKeyLog.takes]), not while Fisker's launcher is shown (its input service gets the keys
         * before any window); a media key doing its own thing (next, previous, play/pause) goes on to the media session and
         * isn't listed.
         */
        fun claimed(s: State, ownerSaved: Boolean, launcher: FiskerLauncher.State?, reach: Reach): List<Claim> = buildList {
            if (!s.on) return@buildList
            if (reach.buttons && FiskerLauncher.defaultMayAct(ownerSaved, launcher)) for (b in CarButtons.BUTTONS) when (b.kind) {
                CarButtons.Kind.ROCKER -> (s.buttons.rockers[b] ?: CarButtons.Rocker.NOTHING)
                    .takeIf { it != CarButtons.Rocker.NOTHING }?.let { add(Claim("button", b.name, it.name, null)) }
                CarButtons.Kind.PUSH -> {
                    val press = s.buttons.pushes[b] ?: CarButtons.Action.NOTHING
                    val hold = s.buttons.long(b)
                    if (press != CarButtons.Action.NOTHING || hold != null) add(Claim("button", b.name, press.name, hold?.name))
                }
            }
            if (launcher != FiskerLauncher.State.INSTALLED) for (code in (s.keys.codes() + CarKeys.DEFAULTS.keys).distinct().sorted()) {
                if (!reach.keys && !CarKeyLog.takes(reach.log, code, s.keys.action(code))) continue
                if (CarKeys.decide(code, s.keys, mediaToInApp = false) == CarKeys.Decision.CONSUME &&
                    !CarKeys.volumeNeedsBridge(s.keys.action(code), reach.bridge))
                    add(Claim("key", code.toString(), s.keys.action(code)!!.name, null))
            }
        }
    }
}
