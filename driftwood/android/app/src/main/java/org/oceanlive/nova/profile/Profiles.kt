package org.oceanlive.nova.profile

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors

/**
 * Driver profiles in the app: who is driving, and their look, places, route settings and media choice.
 *
 * The features keep reading their own settings (prefs "nova", "back_button", "nav_map_theme", "nova_route"), so a
 * profile works by putting its values there when it is chosen ([choose]) and capturing every later change back into
 * the driver's profile (a listener on those prefs, a second after the last change). A profile linked to an Ocean Live
 * account is then saved there too (15 s after the last change; on a conflict the copies are merged, ProfileMerge),
 * and the account's copy is read when the profile is chosen, when the car wakes and every 10 minutes while it drives.
 *
 * Who's driving: a picker when Nova starts and when the car wakes from sleep (the screen off for 2 minutes or more),
 * if there is more than one profile and "ask at start" is on; it carries on with the last driver after 15 s.
 * The first run makes the existing settings into the first profile ("Driver 1", or the copilot account's name).
 *
 * A driver the car knows by their phone or their key ([WhoDrives]) is chosen by itself in the first minute after a start or a
 * wake, before the car moves: their settings and, if they saved one, their climate, once per start and never against what
 * somebody in the car wanted (icc/OwnClimate.kt). One line says who, with "Change".
 *
 * All changes run on one worker thread, in order; the screens read [state].
 */
object Profiles {
    data class State(
        val profiles: List<Profile> = emptyList(),
        val active: String? = null,
        val last: String? = null,
        val askAtStart: Boolean = true,
        /** The "Who's driving?" picker is up (since [pickerSince], elapsed realtime). */
        val picker: Boolean = false,
        val pickerSince: Long = 0L,
        /** The picker came up by itself (start or wake), not from the driver button: it stays away while the car drives. */
        val pickerAuto: Boolean = false,
        /** Who was just known by their phone or key: said in one line for a moment. */
        val known: Known? = null,
        /** Counts every time a profile's settings were put in place, for screens that read those settings once. */
        val applied: Int = 0,
        /** Words for the driver per profile id (a failed save, a sign-in needed). */
        val problems: Map<String, String> = emptyMap(),
        val savedAt: Map<String, Long> = emptyMap(),
        val saving: Set<String> = emptySet(),
        val loaded: Boolean = false,
        /** There while a guest drives ([Profile.guest]). */
        val guest: Profile? = null,
        /** A guest was just chosen: what they may want to set up first is on the screen (ui/GuestSetup.kt). */
        val settingUp: Boolean = false,
    ) {
        val current: Profile? get() = if (active == Profile.GUEST) guest else profiles.firstOrNull { it.id == active }
        /** Who drives, if it is one of this car's drivers: what is saved for somebody is saved for them. */
        val driver: Profile? get() = current?.takeIf { !it.isGuest }
        /** Who carries on when nobody says who drives: a guest is one for that drive alone. */
        val carriesOn: String? get() = PickerPolicy.autoChoice(active?.takeIf { it != Profile.GUEST } ?: last, profiles.map { it.id })
    }

    /** [at]: elapsed realtime. */
    data class Known(val id: String, val by: WhoDrives.By, val at: Long)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val dispatcher = Executors.newSingleThreadExecutor { r -> Thread(r, "nova-profiles") }.asCoroutineDispatcher()
    /** A failure in one job (the storage is full, a feature throws) is logged; profiles and Driftwood carry on. */
    private val worker = CoroutineScope(SupervisorJob() + dispatcher +
        CoroutineExceptionHandler { _, e -> runCatching { android.util.Log.w("NovaProfile", "job failed: ${e.javaClass.simpleName}") } })
    private val syncLock = Mutex()
    private var app: Context? = null
    private var store: ProfileStore? = null
    private var kv: PrefsKv? = null
    @Volatile private var started = false
    private var captureJob: Job? = null
    private val uploads: ProfileUploads = ProfileUploads(worker) { app?.let { pushAll(it); offlineAgain(it) } }
    private var pullLoop: Job? = null
    private var screenOffAt: Long? = null
    private var upAtDark = 0L

    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { sp, key ->
        val file = kv?.fileOf(sp) ?: return@OnSharedPreferenceChangeListener
        if (key == null || ProfileKeys.of(file, key) != null || ProfileKeys.here(file, key) || key == org.oceanlive.nova.ui.MyLooks.KEY) scheduleCapture()
    }

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val now = SystemClock.elapsedRealtime()
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> { flushOnExit(); screenOffAt = now; upAtDark = SystemClock.uptimeMillis() }
                Intent.ACTION_SCREEN_ON -> {
                    val dark = screenOffAt
                    screenOffAt = null
                    val slept = dark != null && WhoDrives.slept(now - dark, SystemClock.uptimeMillis() - upAtDark)
                    if (PickerPolicy.askAfterWake(dark, now)) worker.launch { woke(dark, slept) }
                }
            }
        }
    }

    /** Once per process, before the first frame if possible (MainActivity, the floating Nova). */
    fun init(context: Context) {
        if (started) return
        synchronized(this) { if (started) return; started = true }
        val c = context.applicationContext
        app = c
        store = ProfileStore(File(c.filesDir, "profiles"))
        val k = PrefsKv(c).also { kv = it }
        // listeners are held weakly by SharedPreferences: this object keeps them
        k.all().forEach { it.registerOnSharedPreferenceChangeListener(listener) }
        runCatching {
            c.registerReceiver(screen, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) })
        }
        worker.launch {
            if (load(c)) _state.value.current?.let { finishSwitch(c, it) }
            // the songs played last are each driver's own
            withContext(Dispatchers.Main) { runCatching { org.oceanlive.nova.media.PlayedStore.driver(c, _state.value.active) } }
            // only Driftwood started again (an update, a crash), or this is its first window long after the car's start: the
            // driver sits there already, nobody gets in
            if (org.oceanlive.nova.icc.CarStart.justNow(c)) whoGetsIn(c, org.oceanlive.nova.icc.CarProfiles.GetsIn.atStart(c)) else if (_state.value.active != Profile.GUEST) ask()
            startPullLoop(c)
            // a profile from before its own section has it from now on
            withContext(Dispatchers.Main) { runCatching { org.oceanlive.nova.ui.MyLooks.load(c) } }
            // Recover a prefs edit that outlived its debounce, then replay persisted unsent profiles.
            flushCapture()
            // a climate or a position that is saved, changed or deleted, wherever in Driftwood
            withContext(Dispatchers.IO) { org.oceanlive.nova.icc.CarProfiles.load(c) }
            carSaved(c)
            uploads.now()
            org.oceanlive.nova.icc.CarProfiles.profiles.collect { carSaved(c) }
        }
    }

    /** What each driver saved of the car goes into their profile, and so to their account if it is linked. */
    private fun carSaved(c: Context) {
        val list = org.oceanlive.nova.icc.CarProfiles.load(c)
        var push = false
        for (p in _state.value.profiles) {
            val own = p.climate ?: continue
            val now = ProfileCar.of(list.firstOrNull { it.id == own })
            if (ProfileCar.same(now, p.data.section(ProfileSections.CAR))) continue
            val t = System.currentTimeMillis()
            val before = p.data.sections[ProfileSections.CAR]
            put(p.copy(data = p.data.with(ProfileSections.CAR, ProfileData.stamped(before, now, t)), updated = if (before == null) p.updated else t, dirty = p.linked || p.dirty))
            push = push || p.syncing
        }
        if (push) schedulePush()
    }

    /** [id] has no climate of their own any more: on the account neither, or it would come back from there. */
    private fun noCar(id: String) {
        val p = _state.value.profiles.firstOrNull { it.id == id } ?: return
        val before = p.data.sections[ProfileSections.CAR] ?: return
        if (ProfileCar.same(before, org.json.JSONObject())) return
        val t = System.currentTimeMillis()
        put(p.copy(data = p.data.with(ProfileSections.CAR, ProfileData.stamped(before, org.json.JSONObject(), t)), updated = t, dirty = p.linked || p.dirty))
        if (p.syncing) schedulePush()
    }

    /** What the account has of it goes into this car's list, for [id]. It only waits there: nothing is sent to the car. */
    private fun carFromAccount(c: Context, id: String) {
        val p = _state.value.profiles.firstOrNull { it.id == id } ?: return
        val section = p.data.sections[ProfileSections.CAR] ?: return
        val cars = org.oceanlive.nova.icc.CarProfiles
        val own = cars.load(c).firstOrNull { it.id == p.climate }
        if (ProfileCar.same(ProfileCar.of(own), section)) return
        val q = ProfileCar.into(section, own, cars.newId(), p.name)
        // (no room in this car's list: it stays on the account)
        if (cars.save(c, q) == null && p.climate != q.id) put(p.copy(climate = q.id))
    }

    /** Whether it ended in the middle of a switch: the settings in place may be another driver's, in part or all of them. */
    private fun load(c: Context): Boolean {
        val st = store ?: return false
        var index = st.loadIndex()
        var all = st.loadAll(index)
        if (all.isEmpty()) {
            // First run with profiles: today's settings are the first driver's.
            val email = runCatching { org.oceanlive.nova.copilot.Copilot.load(c).email }.getOrNull()
            val p = ProfileMigration.first(ProfileStore.newId(), kv!!, email, System.currentTimeMillis())
            // Couldn't be written (a full storage)? This driver's profile works all the same, and the next change saves it.
            runCatching { st.save(p) }
            all = listOf(p)
            index = ProfileStore.Index(order = listOf(p.id), active = p.id, last = p.id, askAtStart = index.askAtStart)
            runCatching { st.saveIndex(index) }
        }
        // the settings in place are the guest's still: they must not be taken for a driver's
        val guest = if (index.active == Profile.GUEST) Profile.guest(kv?.let { ProfileCodec.stock(it) } ?: true) else null
        val active = guest?.id ?: index.active?.takeIf { id -> all.any { it.id == id } } ?: all.first().id
        val last = (index.last ?: active).takeIf { id -> guest == null || all.any { it.id == id } } ?: all.first().id
        _state.update { it.copy(profiles = all, active = active, last = last, askAtStart = index.askAtStart, loaded = true, guest = guest) }
        return index.switching
    }

    /** Whether it is on the storage. [switching]: see [ProfileStore.Index.switching]. */
    private fun saveIndex(s: State = _state.value, switching: Boolean = false): Boolean =
        runCatching { store?.saveIndex(ProfileStore.Index(s.profiles.map { it.id }, s.active, s.last, s.askAtStart, switching)) != null }.getOrDefault(false)

    /** [p]'s settings go in place, and only then is the switch over: nothing is captured in between (one thread does both). */
    private suspend fun finishSwitch(c: Context, p: Profile) { applyToApp(c, p.data, p); saveIndex() }

    /** Changes a profile this car has. One deleted meanwhile (a save to the account was under way) stays deleted. */
    private fun put(p: Profile) {
        if (_state.value.profiles.none { it.id == p.id }) return
        runCatching { store?.save(p) }
        _state.update { s -> s.copy(profiles = s.profiles.map { if (it.id == p.id) p else it }) }
    }

    private fun problem(id: String, why: String?) {
        _state.update { s -> s.copy(saving = s.saving - id, savedAt = s.savedAt - id, problems = if (why == null) s.problems - id else s.problems + (id to why)) }
    }

    // ---- the picker

    /** [auto]: Nova asks by itself (start, wake); such a picker is not shown while the car is known to be driving. */
    fun showPicker(auto: Boolean = false) {
        _state.update { s -> if (s.picker) s else s.copy(picker = true, pickerSince = SystemClock.elapsedRealtime(), pickerAuto = auto) }
    }

    /** Somebody closed the picker: the driver stays who it was, and nobody is looked for any more. */
    fun closePicker() { looking?.cancel(); hidePicker() }

    /** The picker goes away by itself (untouched for 15 s, or the car drives); a phone that connects a little later still counts. */
    fun hidePicker() { _state.update { it.copy(picker = false) } }

    /** The guest is done setting up. */
    fun setUp() { _state.update { it.copy(settingUp = false) } }

    /** Untouched for 15 s: [id] drives. */
    fun carryOn(context: Context, id: String) { hidePicker(); worker.launch { drives(context.applicationContext, id) } }

    /** "Who's driving?", if there is more than one driver and they want it. A guest was one until here. */
    private fun ask() {
        val s = _state.value
        val guest = s.active == Profile.GUEST
        if (PickerPolicy.shouldAsk(s.profiles.size + if (guest) 1 else 0, s.askAtStart)) showPicker(auto = true)
        else if (guest) app?.let { c -> s.carriesOn?.let { id -> worker.launch { drives(c, id) } } }
    }

    /** The screen came on again, after it had been dark since [dark] (elapsed realtime); [slept]: the head unit had slept too, so the car starts anew. */
    private suspend fun woke(dark: Long?, slept: Boolean) {
        val c = app ?: return ask()
        if (WhoDrives.getsIn(org.oceanlive.nova.icc.CampingMode.active, org.oceanlive.nova.icc.DogMode.busy)) whoGetsIn(c, org.oceanlive.nova.icc.CarProfiles.GetsIn(c, woke = !slept, darkSince = dark)) else ask()
        _state.value.current?.takeIf { it.syncing }?.let { pull(c, it.id) }
    }

    // ---- known by phone or key

    @Volatile private var looking: Job? = null

    /** The key that was chosen for [p], kept with their own climate (icc/CarProfiles.kt); null: none. */
    private fun keyOf(c: Context, p: Profile): Int? = p.climate?.let { id -> org.oceanlive.nova.icc.CarProfiles.load(c).firstOrNull { it.id == id }?.fobSlot }

    /** The car started, or woke: looks for a known phone or key for a minute at most, else asks as before. [first]: watches the climate from here on. */
    private fun whoGetsIn(c: Context, first: org.oceanlive.nova.icc.CarProfiles.GetsIn) {
        looking?.cancel()
        val drivers = _state.value.profiles.map { WhoDrives.Driver(it.id, it.phone, keyOf(c, it)) }
        if (!WhoDrives.looks(drivers) || org.oceanlive.nova.Demo.on.value) { ask(); return }
        if (drivers.any { it.phone != null }) org.oceanlive.nova.media.BtDevices.start(c)
        val began = SystemClock.elapsedRealtime()
        val climates = _state.value.profiles.any { it.climate != null }
        looking = worker.launch {
            var asked = false
            var seen: Long? = null
            var key: Int? = null
            while (true) {
                val (phones, k) = withContext(Dispatchers.IO) {
                    // how it stood as they got in: what somebody sets before the phone connects isn't undone
                    if (climates) first.look()
                    (if (drivers.any { it.phone != null }) org.oceanlive.nova.media.BtDevices.connectedNow() else emptySet()) to
                        (if (drivers.any { it.key != null }) org.oceanlive.nova.icc.CarProfiles.readFob() else null)
                }
                val since = SystemClock.elapsedRealtime() - began
                if (seen == null && drivers.any { it.phone in phones }) seen = since
                // a key counts once it reads the same twice
                val sure = k.takeIf { it == key }
                key = k
                val moving = org.oceanlive.nova.car.Driving.knownDriving(org.oceanlive.nova.Hub.state.value.vehicle)
                when (val n = WhoDrives.next(drivers, phones, sure, since, seen, moving)) {
                    WhoDrives.Next.Wait -> if (!asked && since >= WhoDrives.ASK_MS) { asked = true; ask() }
                    is WhoDrives.Next.Known -> {
                        if (_state.value.profiles.none { it.id == n.id }) return@launch
                        _state.update { it.copy(picker = false, known = Known(n.id, n.by, SystemClock.elapsedRealtime())) }
                        drives(c, n.id)
                        climateByItself(c, n.id, first, until = began + WhoDrives.OVER_MS)
                        return@launch
                    }
                    else -> { if (!asked) ask(); return@launch }
                }
                delay(WhoDrives.LOOK_MS)
            }
        }
    }

    /** The line about who was known has been read. */
    fun knownSeen() { _state.update { it.copy(known = null) } }

    private fun climateOf(c: Context, id: String) = _state.value.profiles.firstOrNull { it.id == id }?.climate?.let { own -> org.oceanlive.nova.icc.CarProfiles.load(c).firstOrNull { it.id == own } }

    /** [id]'s own climate after they were known, once: as soon as [first] says it may go out, [until] then (elapsed realtime) and only while the car stands. */
    private suspend fun climateByItself(c: Context, id: String, first: org.oceanlive.nova.icc.CarProfiles.GetsIn, until: Long) {
        // a program from before the start gives the climate back first
        org.oceanlive.nova.icc.ClimatePrograms.atServiceStart(c)
        var last = until
        while (!org.oceanlive.nova.car.Driving.knownDriving(org.oceanlive.nova.Hub.state.value.vehicle)) {
            val next = withContext(Dispatchers.IO) { climateOf(c, id)?.let { org.oceanlive.nova.icc.CarProfiles.byItself(it, first, "driver known").first } }
            val now = SystemClock.elapsedRealtime()
            // it comes after what is set for the start in Fisker's app, however long that takes
            if (first.waits) last = maxOf(last, now + org.oceanlive.nova.icc.CarProfiles.AFTER_RUNS_MS)
            if (next != org.oceanlive.nova.icc.OwnClimate.Next.WAIT || now >= last) return
            delay(WhoDrives.LOOK_MS)
        }
    }

    /** [id]'s own climate now, or not at all: they were chosen by a tap. */
    private suspend fun ownClimate(c: Context, id: String) = withContext(Dispatchers.IO) {
        val cars = org.oceanlive.nova.icc.CarProfiles
        climateOf(c, id)?.let { if (org.oceanlive.nova.icc.VhalBridge.available() && !cars.justApplied(it.id)) cars.apply(it, "driver chosen") }
    }

    /** [phone] ([name]) is how the car knows [id] from now on; null: it doesn't any more. One phone is one driver's. */
    fun setPhone(id: String, phone: String?, name: String?) {
        worker.launch { val now = _state.value.profiles; WhoDrives.givePhone(now, id, phone, name).filter { it !in now }.forEach(::put) }
    }

    /** The driver [id]'s own climate is [climate] (icc/CarProfiles.kt); null: none. */
    fun setClimate(id: String, climate: String?) {
        worker.launch { _state.value.profiles.firstOrNull { it.id == id }?.let { if (it.climate != climate) {
            put(it.copy(climate = climate))
            app?.let(::carSaved)
            if (climate == null) noCar(id)
        } } }
    }

    // ---- choosing

    /** Somebody tapped [id]: they drive now, and another driver than before gets their own climate too, if they saved one. */
    fun choose(context: Context, id: String) {
        val c = context.applicationContext
        looking?.cancel()
        _state.update { it.copy(picker = false, known = null, settingUp = id == Profile.GUEST) }
        worker.launch { if (drives(c, id)) ownClimate(c, id) }
    }

    /** [id] drives now: their settings go in place (and the account's copy is read, if linked). Whether it is another driver than before. */
    private suspend fun drives(c: Context, id: String): Boolean {
        flushCapture()
        val now = _state.value
        val p = (if (id == Profile.GUEST) guest(c, now.current) else now.profiles.firstOrNull { it.id == id }) ?: return false
        val was = now.active
        val next = { s: State -> s.copy(active = id, last = if (p.isGuest) s.carriesOn else id, guest = p.takeIf { g -> g.isGuest }) }
        // before the settings change: ended in between, the next start goes on with it. Not at all if that can't be kept: one driver's settings would end up as the other's
        if (!saveIndex(next(now), switching = was != id) && was != id) return false
        _state.update(next)
        if (was != id) finishSwitch(c, p)
        // what the guest played goes with them
        if (was == Profile.GUEST && was != id) withContext(Dispatchers.Main) { org.oceanlive.nova.media.PlayedStore.gone(c, was) }
        if (p.syncing) worker.launch { pull(c, id) }
        return was != id
    }

    /** A guest after [before]: every setting a driver has at its default, the sound too if [before] has one of their own to come back to. */
    private fun guest(c: Context, before: Profile?): Profile = Profile.guest(org.oceanlive.nova.Platform.isIcc(c),
        before?.sound?.let { org.oceanlive.nova.media.SoundRules.encode(org.oceanlive.nova.media.SoundRules.Settings()) })

    /**
     * The profile's settings into the app's prefs, then the features that keep them in memory read them again. [other]:
     * another driver, whose own things of this car go in place too ([Profile.stock], [Profile.apps], [Profile.music], [Profile.sound]); null: the same driver's
     * settings came from the account, which knows nothing of those.
     */
    private suspend fun applyToApp(c: Context, data: ProfileData, other: Profile? = null) {
        val k = kv ?: return
        val oldSource = k.get("nova", "mediaSource", KvType.STRING)
        ProfileCodec.apply(data, k)
        if (other != null) { ProfileCodec.applyStock(other.stock, k); ProfileCodec.applyMine(other.mine, k); ProfileCodec.applyApps(other.apps, k); ProfileCodec.applyMusic(other.music, k) }
        // the car's sound puts it in place itself: a change of the driver before may still be going out
        if (other != null) runCatching { org.oceanlive.nova.media.CarSound.driver(c) { ProfileCodec.applySound(other.sound, k) } }
        withContext(Dispatchers.Main) {
            runCatching { org.oceanlive.nova.ui.Themes.reload(c) }
            runCatching { org.oceanlive.nova.ui.DockTabs.reload(c) }
            runCatching { org.oceanlive.nova.ui.DockLift.reload(c) }
            runCatching { org.oceanlive.nova.ui.AppsArranged.reload(c) }
            runCatching { org.oceanlive.nova.ui.MusicRowKept.reload(c) }
            if (other != null) runCatching { org.oceanlive.nova.media.PlayedStore.driver(c, other.id) }
            runCatching { org.oceanlive.nova.icc.BackButtonService.floatingAnchorChanged() }
            runCatching { org.oceanlive.nova.nav.map.MapTheme.reload(c) }
            runCatching { org.oceanlive.nova.cluster.ClusterConfig.load(c) }
            val newSource = k.get("nova", "mediaSource", KvType.STRING)
            if (newSource != oldSource) runCatching {
                val bt = org.oceanlive.nova.media.BluetoothAudio
                if (newSource == org.oceanlive.nova.media.BluetoothAudio.Source.BLUETOOTH.name) bt.restore(c) else bt.select(c, org.oceanlive.nova.media.BluetoothAudio.Source.APPS)
            }
        }
        _state.update { it.copy(applied = it.applied + 1) }
    }

    // ---- capture

    /** From the prefs listener (main thread): the capture job is only touched on the worker. */
    private fun scheduleCapture() {
        worker.launch {
            captureJob?.cancel()
            captureJob = worker.launch { delay(CAPTURE_DELAY_MS); capture() }
        }
    }

    private suspend fun flushCapture(push: Boolean = true) { captureJob?.cancel(); capture(push) }

    /** Whether [pkg] isn't on this car. */
    private fun missing(pkg: String): Boolean = app?.let { c -> runCatching { c.packageManager.getPackageInfo(pkg, 0) }.exceptionOrNull() is android.content.pm.PackageManager.NameNotFoundException } ?: false

    /** Today's settings into the driver's profile; if linked, a save to the account follows ([push] false: one is under way). */
    private fun capture(push: Boolean = true) {
        val k = kv ?: return
        val p = _state.value.driver ?: return                     // what a guest changes is nobody's
        val now = System.currentTimeMillis()
        val stock = ProfileCodec.stock(k)
        val apps = ProfileCodec.apps(k)
        val music = ProfileCodec.music(k)
        val sound = ProfileCodec.sound(k)
        val mine = ProfileCodec.mine(k)
        val fields = p.copy(stock = stock, apps = apps, music = music, sound = sound, mine = mine)
        // theirs beside the settings, in a section of its own. The first time as old as the rest: what another car has may be newer
        val had = p.data.sections[ProfileSections.OWN]
        val own = ProfileOwn.of(fields, org.oceanlive.nova.ui.MyLooks.find(mine)).let { o -> if (had == null) o else ProfileOwn.keep(had, o, themeWaits = p.mine == null && mine == null, ::missing) }
        val settings = ProfileCodec.capture(p.data, k, now)
        val data = if (ProfileData.sameSection(own, p.data.section(ProfileSections.OWN))) settings
            else (settings ?: p.data).with(ProfileSections.OWN, ProfileData.stamped(had, own, now))
        if (data == null) {
            if (fields != p) put(fields)
            return
        }
        val q = fields.copy(data = data, updated = now, dirty = p.linked || p.dirty)
        put(q)
        if (push && q.syncing) schedulePush()
    }

    // ---- managing (Settings, Profiles)

    /** A new driver: this car's look and settings, no places. Returns the new id. */
    fun add(name: String?): String {
        val id = ProfileStore.newId()
        worker.launch {
            flushCapture()
            val s = _state.value
            val clean = Profile.cleanName(name) ?: ProfileMigration.nextName(s.profiles.map { it.name })
            val cur = s.driver
            val base = cur?.data ?: kv?.let { ProfileCodec.read(it) } ?: ProfileData()
            val p = ProfileMigration.newDriver(id, clean, ProfileColours.next(s.profiles.map { it.colour }), base, System.currentTimeMillis())
                .copy(stock = cur?.stock ?: kv?.let { ProfileCodec.stock(it) } ?: true, apps = cur?.apps ?: org.oceanlive.nova.ui.AppOrder.Arranged(), music = cur?.music, sound = cur?.sound, mine = cur?.mine)
            runCatching { store?.save(p) }
            _state.update { it.copy(profiles = it.profiles + p) }
            saveIndex()
        }
        return id
    }

    fun rename(id: String, name: String) {
        val clean = Profile.cleanName(name) ?: return
        worker.launch {
            val p = _state.value.profiles.firstOrNull { it.id == id } ?: return@launch
            if (p.name == clean) return@launch
            put(p.copy(name = clean, updated = System.currentTimeMillis(), dirty = p.linked))
            if (p.syncing) schedulePush()
        }
    }

    /** How a driver is shown: the [picture] ([ProfilePicture.encode]; empty: the first letter) and the [colour]; null: as it is. */
    fun show(id: String, picture: String? = null, colour: Int? = null) {
        worker.launch {
            val p = _state.value.profiles.firstOrNull { it.id == id } ?: return@launch
            val q = p.copy(picture = picture?.let { ProfilePicture.clean(it) } ?: p.picture, colour = colour?.coerceIn(0, ProfileColours.COUNT - 1) ?: p.colour)
            if (q == p) return@launch
            put(q.copy(updated = System.currentTimeMillis(), dirty = p.linked))
            if (p.syncing) schedulePush()
        }
    }

    /** Deletes a profile from this car (a linked one stays on the account). The driver now can't be deleted while alone. */
    fun delete(context: Context, id: String) {
        val c = context.applicationContext
        worker.launch {
            val s = _state.value
            if (s.profiles.size <= 1) return@launch
            val p = s.profiles.firstOrNull { it.id == id } ?: return@launch
            val rest = s.profiles - p
            val active = if (s.active == id) rest.first().id else s.active
            // Gone from the list first, then the file: nothing that runs meanwhile can write it again.
            _state.update { it.copy(profiles = it.profiles.filter { q -> q.id != id }, active = active, last = if (it.last == id) active?.takeIf { a -> a != Profile.GUEST } ?: rest.first().id else it.last, problems = it.problems - id) }
            saveIndex(switching = s.active == id)
            runCatching { store?.delete(id) }
            org.oceanlive.nova.media.PlayedStore.gone(c, id)
            if (s.active == id) rest.first().let { finishSwitch(c, it) }
            p.token?.let { ProfileSync.signOut(c, it) }
        }
    }

    fun setAskAtStart(on: Boolean) {
        worker.launch { _state.update { it.copy(askAtStart = on) }; saveIndex() }
    }

    // ---- the Ocean Live account

    /** Links [id] to the account just signed in to: the account's copy (if any) and this one are merged. Null when done. */
    suspend fun link(context: Context, id: String, signIn: ProfileSync.SignIn): String? {
        val c = context.applicationContext
        val other = _state.value.profiles.firstOrNull { it.id != id && it.email.equals(signIn.email, ignoreCase = true) }
        if (other != null) {
            ProfileSync.signOut(c, signIn.token)
            return "${other.name} is already linked to ${signIn.email} on this car."
        }
        return withContext(dispatcher) {
            flushCapture()
            val p = _state.value.profiles.firstOrNull { it.id == id } ?: return@withContext "That profile is gone."
            put(ProfileWire.linked(p, signIn.email, signIn.token))
            problem(id, null)
            pull(c, id, justLinked = true)
            null
        }
    }

    /** The copilot signed out and ended [token] on the server: a profile linked with it needs its own sign-in now. */
    fun copilotSignedOut(token: String) {
        worker.launch { _state.value.profiles.filter { it.token == token }.forEach { signedOut(it.id) } }
    }

    /** Links [id] with the account the copilot is signed in to (no typing). Null when done. */
    suspend fun linkWithCopilot(context: Context, id: String): String? {
        val c = context.applicationContext
        val st = org.oceanlive.nova.copilot.Copilot.load(c)
        val token = org.oceanlive.nova.copilot.Copilot.token(c) ?: return "The copilot isn't signed in."
        return link(c, id, ProfileSync.SignIn(token, st.email ?: return "The copilot isn't signed in.", null))
    }

    /**
     * Stops saving [id] to the account; [removeFromAccount] also deletes the account's copy. The profile stays here.
     * Null when done, else words for the driver: if the account's copy couldn't be removed the profile stays linked
     * (signed in), so the driver can try again.
     */
    suspend fun unlink(context: Context, id: String, removeFromAccount: Boolean): String? {
        val c = context.applicationContext
        return withContext(dispatcher) {
            // no save may run (or start) while unlinking: one in flight could put the profile back on the account
            val token = syncLock.withLock {
                val p = _state.value.profiles.firstOrNull { it.id == id } ?: return@withContext null
                val token = p.token
                if (removeFromAccount && token != null) {
                    ProfileSync.delete(c, token)?.let { why -> problem(id, why); return@withContext why }
                }
                // re-read: a capture may have run during the delete
                val q = _state.value.profiles.firstOrNull { it.id == id } ?: return@withContext null
                put(q.copy(email = null, token = null, version = 0, dirty = false, needsSignIn = false))
                problem(id, null)
                token
            }
            token?.let { ProfileSync.signOut(c, it) }
            null
        }
    }

    // ---- sync

    private fun schedulePush() = uploads.schedule()

    /** Both screens share this process worker. A stopped process catches up in init. */
    fun flushOnExit() {
        val c = app ?: return
        worker.launch {
            if (!_state.value.loaded) return@launch
            flushCapture()
            carSaved(c)
            uploads.now()
        }
    }

    private fun saving(id: String) {
        _state.update { it.copy(saving = it.saving + id, problems = it.problems - id) }
    }

    private fun saved(id: String) {
        _state.update { s ->
            val current = s.profiles.firstOrNull { it.id == id }
            if (current == null || !current.syncing || current.dirty || current.version <= 0) s
            else s.copy(saving = s.saving - id, problems = s.problems - id,
                savedAt = s.savedAt + (id to System.currentTimeMillis()))
        }
    }

    private fun failed(id: String, reason: String) {
        problem(id, when (reason) {
            "offline" -> OFFLINE
            "bad reply" -> "Ocean Live couldn't confirm the save. Try again."
            else -> reason
        })
        if (reason == "offline") uploads.retry()
    }

    /** "No connection" stands on a profile with nothing left to save: asked again, or the words would stay long after it is back. */
    private suspend fun offlineAgain(c: Context) =
        _state.value.profiles.filter { it.syncing && !it.dirty && _state.value.problems[it.id] == OFFLINE }.forEach { pull(c, it.id) }

    /** Saves every profile with changes, not only the driver's: someone else may have been chosen since they were made. */
    private suspend fun pushAll(c: Context) = _state.value.profiles.filter { it.syncing && it.dirty }.forEach { push(c, it.id) }

    /** Saves [id] to the account if it changed; merges on a conflict. */
    private suspend fun push(c: Context, id: String) = syncLock.withLock {
        repeat(3) {
            val p = _state.value.profiles.firstOrNull { it.id == id }?.takeIf { it.syncing && it.dirty } ?: return@withLock
            saving(id)
            val reply = try { ProfileSync.put(c, p) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { ProfileSync.Put.Failed("bad reply") }
            when (val r = reply) {
                is ProfileSync.Put.Saved -> {
                    val cur = _state.value.profiles.firstOrNull { it.id == id } ?: return@withLock
                    // changed again while saving: stays dirty, the next save is based on the new version
                    if (cur.token != p.token) return@withLock
                    val same = sameUpload(cur, p)
                    put(cur.copy(version = r.version, dirty = !same))
                    if (same) saved(id) else schedulePush()
                    return@withLock
                }
                is ProfileSync.Put.Conflict -> {
                    // Capture edits for the current driver too, even if someone else started this upload.
                    flushCapture()
                    carSaved(c)
                    val cur = _state.value.profiles.firstOrNull { it.id == id } ?: return@withLock
                    if (cur.token != p.token) return@withLock
                    if (r.remote == null) {
                        // saved there before, gone now: removed from the account on another car; that choice stands
                        if (cur.version > 0) { removedElsewhere(c, id); return@withLock }
                        put(cur.copy(version = 0, dirty = true))
                    } else {
                        adopt(c, cur, r.remote)
                        if (_state.value.profiles.any { it.id == id && !it.dirty }) { saved(id); return@withLock }
                    }
                }
                ProfileSync.Put.SignedOut -> { signedOut(id); return@withLock }
                is ProfileSync.Put.Failed -> { failed(id, r.why); return@withLock }
            }
        }
        failed(id, "Ocean Live couldn't confirm the save. Try again.")
    }

    private const val OFFLINE = "No connection"
    /** Pure: whether a look at the account that failed is said on the profile ([asked]: by the driver; [shown]: what stands there). */
    internal fun tellsFailure(why: String, asked: Boolean, dirty: Boolean, shown: String?) = why != "offline" || asked || dirty || shown == OFFLINE

    internal fun sameUpload(a: Profile, b: Profile) = a.data.sameAs(b.data) && a.data.sameTimes(b.data) &&
        a.name == b.name && a.colour == b.colour && a.picture == b.picture

    /**
     * Reads the account's copy of [id] and merges it in; saves back what the account doesn't have. [justLinked]: the
     * driver signed in to this account a moment ago, so a copy missing there is saved again.
     */
    private suspend fun pull(c: Context, id: String, justLinked: Boolean = false, manual: Boolean = false) {
        syncLock.withLock {
            val before = _state.value.profiles.firstOrNull { it.id == id }?.takeIf { it.syncing } ?: return
            val r = try { ProfileSync.get(c, before.token!!, before.version) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { ProfileSync.Get.Failed("bad reply") }
            carSaved(c)
            // the GET can take seconds: changes the driver made meanwhile are captured, and merged from the copy as it is now
            flushCapture()
            val p = _state.value.profiles.firstOrNull { it.id == id }?.takeIf { it.syncing } ?: return
            if (p.token != before.token) return
            when (r) {
                is ProfileSync.Get.Found -> if (r.remote.version != p.version || p.version == 0) adopt(c, p, r.remote)
                ProfileSync.Get.Unchanged -> {}
                ProfileSync.Get.None ->
                    // saved there before, gone now: removed from the account on another car; that choice stands
                    if (p.version > 0 && !justLinked) { removedElsewhere(c, id); return }
                    // never saved there (just linked): this copy is saved
                    else put(p.copy(version = 0, dirty = true))
                ProfileSync.Get.SignedOut -> { signedOut(id); return }
                is ProfileSync.Get.Failed -> {
                    // nobody waits for the look every ten minutes, and there is nothing to save
                    if (tellsFailure(r.why, manual || justLinked, p.dirty, _state.value.problems[id])) failed(id, r.why)
                    return
                }
            }
        }
        if (_state.value.profiles.any { it.id == id && it.dirty }) push(c, id)
        else if (manual || justLinked) saved(id)
        else if (_state.value.problems[id] == OFFLINE) problem(id, null)
    }

    /** The account's copy was removed on another car: this car stops saving it there (the profile stays here, unlinked). */
    private suspend fun removedElsewhere(c: Context, id: String) {
        val p = _state.value.profiles.firstOrNull { it.id == id } ?: return
        put(p.copy(email = null, token = null, version = 0, dirty = false, needsSignIn = false))
        problem(id, "Removed from the Ocean Live account on another car. It stays on this car only.")
        p.token?.let { ProfileSync.signOut(c, it) }
    }

    /** [remote] merged into [local]; if [local] is the driver now, the merged settings go in place. */
    private suspend fun adopt(c: Context, local: Profile, remote: RemoteProfile) {
        val account = ProfileWire.mergeRemote(local, remote)
        val own = account.data.sections[ProfileSections.OWN]?.takeIf { !ProfileData.sameSection(it, local.data.section(ProfileSections.OWN)) }
        val merged = if (own == null) account else ownFromAccount(c, account, own)
        put(merged)
        carFromAccount(c, local.id)
        problem(local.id, null)
        if (_state.value.active != local.id) return
        if (own != null) applyToApp(c, merged.data, merged)
        else if (!merged.data.sameAs(local.data)) applyToApp(c, merged.data)
    }

    /** Their own theme first, so that it is there as it is put on. No room for it here: the look it started from, as the account says. */
    private suspend fun ownFromAccount(c: Context, p: Profile, own: org.json.JSONObject): Profile = withContext(Dispatchers.Main) {
        val looks = org.oceanlive.nova.ui.MyLooks
        looks.load(c)
        val theme = ProfileOwn.theme(own, looks::find)?.takeIf { looks.bring(c, it) }
        ProfileOwn.into(p, own, theme?.id)
    }

    private fun signedOut(id: String) {
        val p = _state.value.profiles.firstOrNull { it.id == id } ?: return
        put(p.copy(token = null, needsSignIn = true))
        problem(id, "Ocean Live asked to sign in again.")
    }

    private fun startPullLoop(c: Context) {
        pullLoop?.cancel()
        pullLoop = worker.launch {
            while (true) {
                delay(PULL_EVERY_MS)
                try {
                    _state.value.current?.takeIf { it.syncing }?.let { pull(c, it.id) }
                    pushAll(c)
                } catch (e: CancellationException) { throw e } catch (_: Exception) {}      // the next round tries again
            }
        }
    }

    /** Settings' "Save now": the driver's profile read from and saved to the account. */
    fun syncNow(context: Context, id: String) {
        val c = context.applicationContext
        worker.launch {
            val p = _state.value.driver?.takeIf { it.id == id } ?: return@launch
            if (!p.syncing) {
                problem(id, if (p.needsSignIn) "Ocean Live asked to sign in again." else "Link an account to save this profile.")
                return@launch
            }
            saving(id)
            flushCapture()
            carSaved(c)
            pull(c, id, manual = true)
        }
    }

    const val CAPTURE_DELAY_MS = 1_000L
    const val PUSH_DELAY_MS = 15_000L
    const val PULL_EVERY_MS = 10 * 60_000L
}

/** The app's SharedPreferences as a [Kv]: the files ProfileKeys names, written with commit (on the worker thread). */
internal class PrefsKv(private val c: Context) : Kv {
    private val files: Map<String, SharedPreferences> = ProfileKeys.FILES.associateWith { c.getSharedPreferences(it, Context.MODE_PRIVATE) }

    fun all(): Collection<SharedPreferences> = files.values
    fun fileOf(sp: SharedPreferences): String? = files.entries.firstOrNull { it.value === sp }?.key

    override fun get(file: String, key: String, type: KvType): Any? {
        val sp = files[file] ?: return null
        if (!sp.contains(key)) return null
        return runCatching {
            when (type) {
                KvType.STRING, KvType.JSON_LIST -> sp.getString(key, null)
                KvType.INT -> sp.getInt(key, 0)
                KvType.FLOAT -> sp.getFloat(key, 0f)
                KvType.BOOL -> sp.getBoolean(key, false)
                KvType.STRING_SET -> sp.getStringSet(key, null)?.toSet()
            }
        }.getOrNull()
    }

    @Suppress("UNCHECKED_CAST")
    override fun put(changes: List<Pair<Tracked, Any?>>) {
        for ((file, list) in changes.groupBy { it.first.file }) {
            val sp = files[file] ?: continue
            val e = sp.edit()
            for ((t, v) in list) {
                if (v == null) { e.remove(t.key); continue }
                when (t.type) {
                    KvType.STRING, KvType.JSON_LIST -> e.putString(t.key, v as String)
                    KvType.INT -> e.putInt(t.key, v as Int)
                    KvType.FLOAT -> e.putFloat(t.key, v as Float)
                    KvType.BOOL -> e.putBoolean(t.key, v as Boolean)
                    KvType.STRING_SET -> e.putStringSet(t.key, HashSet(v as Set<String>))
                }
            }
            e.commit()
        }
    }
}

/** Called on the profile worker only. Timers own the wait, never an upload in progress.
 * A new edit can bring a retry forward. Closing either host flushes all dirty drivers. */
internal class ProfileUploads(private val worker: CoroutineScope, private val wait: suspend (Long) -> Unit = { delay(it) },
                              private val send: suspend () -> Unit) {
    private var timer: Job? = null
    private var retrying = false

    fun schedule() = after(Profiles.PUSH_DELAY_MS, false)
    fun retry() = after(60_000L, true)

    private fun after(ms: Long, retry: Boolean) {
        if (timer != null && (retry || !retrying)) return
        timer?.cancel()
        retrying = retry
        timer = worker.launch {
            wait(ms)
            timer = null
            send()
        }
    }

    fun now() {
        timer?.cancel()
        timer = null
        worker.launch { send() }
    }
}
