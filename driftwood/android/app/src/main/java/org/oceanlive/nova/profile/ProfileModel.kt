package org.oceanlive.nova.profile

import org.json.JSONArray
import org.json.JSONObject
import org.oceanlive.nova.ui.AppOrder
import org.oceanlive.nova.ui.AppsArranged
import org.oceanlive.nova.ui.MusicRow
import org.oceanlive.nova.ui.MusicRowKept

/**
 * Driver profiles: what one driver's Nova looks like and remembers. Pure (org.json only), so it is unit tested
 * without Android; Profiles.kt wires it to the app's SharedPreferences and ProfileSync.kt to the Ocean Live account.
 *
 * A profile keeps four sections, each with the time it last changed (`_updated`, ms since 1970):
 *  - look: Nova's look (theme), the dock tabs and dock position, the floating buttons' anchor, the map's day/night
 *    choice and the units;
 *  - places: favourites (home and work are favourites named so) and recents, the route planner's own lists; those saved
 *    where the car stood (Place.here) are on this car only;
 *  - routes: the route planner's settings (arrival reserve, charge at each stop, smallest charger, caution, top speed);
 *  - media: the chosen media source (apps or the phone over Bluetooth).
 * Voice and copilot settings are never part of a profile: they stay with the car. Whether the driver uses the Stock look, and
 * how they hear the car, is kept on this car only ([Profile.stock], [Profile.sound]).
 */
object ProfileSections {
    const val LOOK = "look"
    const val PLACES = "places"
    const val ROUTES = "routes"
    const val MEDIA = "media"
    /**
     * What the driver saved of the car itself ([ProfileCar]): their climate, and where the seat, the mirrors and the steering wheel
     * stood. The app has no setting for it, icc/CarProfiles.kt keeps it. The server takes it as it is (at most 4 KB).
     */
    const val CAR = "car"
    /** What a [Profile] has in fields of its own ([ProfileOwn]): OV Oops or a theme of theirs, the order of the apps, the music apps, the sound. */
    const val OWN = "own"
    val ALL = listOf(LOOK, PLACES, ROUTES, MEDIA, CAR, OWN)
    /** Not read from the app's settings by [ProfileCodec], and unknown to an older Driftwood. */
    val BESIDE = setOf(CAR, OWN)
    /** The time a section last changed, inside the section. */
    const val UPDATED = "_updated"
    /** [BESIDE]: the time each of its parts last changed, so that two cars that changed different ones keep both. */
    const val TIMES = "_at"
    /** So large a section of [BESIDE] the server takes (ask-proxy/src/profiles.ts: 4 KB). */
    const val MOST_BYTES = 4_096
    /** What was there before its section was: whatever the account has is newer. */
    const val FIRST = 1L
    /** Places: position keys of favourites the driver removed (so a merge doesn't bring them back). */
    const val REMOVED = "favouritesRemoved"
    const val MAX_REMOVED = 32
}

/** How a setting is stored in SharedPreferences. JSON_LIST: a string holding a JSON array (the places lists). */
enum class KvType { STRING, INT, FLOAT, BOOL, STRING_SET, JSON_LIST }

/** One setting a profile carries: SharedPreferences [file] / [key], kept in [section] under [field]. */
data class Tracked(val section: String, val file: String, val key: String, val type: KvType, val field: String = key)

/** The app's settings store as the profile code sees it (SharedPreferences in the app, maps in the tests). */
interface Kv {
    /** The stored value (String, Int, Float, Boolean or Set<String>), or null when not set. */
    fun get(file: String, key: String, type: KvType): Any?
    /** Writes a whole batch per file at once; a null value removes the key (the feature's default applies). */
    fun put(changes: List<Pair<Tracked, Any?>>)
}

object ProfileKeys {
    /** Prefs files and keys, as the features read them (Themes, DockTabs, DockLift, BackButtonService, MapTheme, Prefs.units, RoutePrefs, BluetoothAudio). */
    val ALL: List<Tracked> = listOf(
        Tracked(ProfileSections.LOOK, "nova", "theme", KvType.STRING),
        Tracked(ProfileSections.LOOK, "nova", "dockHidden", KvType.STRING_SET),
        Tracked(ProfileSections.LOOK, "nova", "dockLift", KvType.INT),
        Tracked(ProfileSections.LOOK, "back_button", "floatAnchor", KvType.STRING),
        Tracked(ProfileSections.LOOK, "nav_map_theme", "mode", KvType.STRING, "mapMode"),
        Tracked(ProfileSections.LOOK, "nova", "units", KvType.STRING),
        Tracked(ProfileSections.PLACES, "nova_route", "favourites", KvType.JSON_LIST),
        Tracked(ProfileSections.PLACES, "nova_route", "recents", KvType.JSON_LIST),
        Tracked(ProfileSections.ROUTES, "nova_route", "reserve", KvType.INT),
        Tracked(ProfileSections.ROUTES, "nova_route", "stopMin", KvType.INT),
        Tracked(ProfileSections.ROUTES, "nova_route", "minKw", KvType.INT),
        Tracked(ProfileSections.ROUTES, "nova_route", "z", KvType.FLOAT),
        Tracked(ProfileSections.ROUTES, "nova_route", "cruiseCap", KvType.INT),
        Tracked(ProfileSections.MEDIA, "nova", "mediaSource", KvType.STRING),
    )
    val FILES: Set<String> = ALL.map { it.file }.toSet()

    /** The tracked setting for a prefs change, or null when the change isn't part of a profile. */
    fun of(file: String, key: String?): Tracked? = ALL.firstOrNull { it.file == file && it.key == key }

    /** Whether the driver uses Stock in this car (Themes.STOCK_KEY): beside the profile's settings, never among them ([Profile.stock]). */
    val STOCK = Tracked(ProfileSections.LOOK, "nova", org.oceanlive.nova.ui.Themes.STOCK_KEY, KvType.BOOL)
    /** Which of the themes made in this car is on (Themes.MINE_KEY), beside them as well: another car hasn't got it ([Profile.mine]). */
    val MINE = Tracked(ProfileSections.LOOK, "nova", org.oceanlive.nova.ui.Themes.MINE_KEY, KvType.STRING)
    /** The driver's own order of the apps (ui/AppOrder.kt), beside them too: another car has other apps on it ([Profile.apps]). */
    val APPS_FIRST = Tracked(ProfileSections.LOOK, AppsArranged.FILE, AppsArranged.FIRST, KvType.STRING)
    val APPS_HIDDEN = Tracked(ProfileSections.LOOK, AppsArranged.FILE, AppsArranged.HIDDEN, KvType.STRING_SET)
    /** The driver's own row of music apps (ui/MusicRow.kt), beside them as the order is ([Profile.music]). */
    val MUSIC_APPS = Tracked(ProfileSections.MEDIA, MusicRowKept.FILE, MusicRowKept.KEY, KvType.STRING)
    /** The car's sound as the driver set it (media/CarSound.kt), beside them as well: another car sounds different ([Profile.sound]). */
    val SOUND = Tracked(ProfileSections.LOOK, "nova", org.oceanlive.nova.media.CarSound.KEY, KvType.STRING)
    /** There while that one is the sound of the driver before, and the driver now has set none yet. */
    val SOUND_BEFORE = Tracked(ProfileSections.LOOK, "nova", org.oceanlive.nova.media.CarSound.KEY_BEFORE, KvType.BOOL)
    /** What a driver has in this car only. */
    fun here(file: String, key: String?): Boolean = listOf(STOCK, MINE, APPS_FIRST, APPS_HIDDEN, MUSIC_APPS, SOUND, SOUND_BEFORE).any { it.file == file && it.key == key }
}

/** The settings of one profile: a JSON object per section (fields as [ProfileKeys], plus `_updated`). */
class ProfileData(val sections: Map<String, JSONObject> = emptyMap()) {
    fun section(name: String): JSONObject = sections[name] ?: JSONObject()
    fun updated(name: String): Long = sections[name]?.optLong(ProfileSections.UPDATED, 0L) ?: 0L

    fun with(name: String, s: JSONObject) = ProfileData(sections + (name to s))

    /** The sections as one object (the "data" on disk and, plus name and colour, on the server). */
    fun toJson(): JSONObject = JSONObject().also { o -> ProfileSections.ALL.forEach { n -> sections[n]?.let { o.put(n, Json.copy(it)) } } }

    /** What of it may go to the account: all but the places that stay in this car (Place.here: Home and Work saved where it stood). */
    fun forAccount(): ProfileData = sections[ProfileSections.PLACES]?.let { s ->
        with(ProfileSections.PLACES, Json.copy(s).apply { for (l in Places.LISTS) if (has(l)) put(l, JSONArray(Places.list(optJSONArray(l)).filterNot(Places::here))) })
    } ?: this

    /** This, with the places of [local] that stay in this car: the account doesn't know them, so they aren't missing there. */
    fun withHere(local: ProfileData): ProfileData {
        val mine = Places.LISTS.associateWith { l -> Places.list(local.section(ProfileSections.PLACES).optJSONArray(l)).filter(Places::here) }.filterValues { it.isNotEmpty() }
        if (mine.isEmpty()) return this
        val s = Json.copy(section(ProfileSections.PLACES))
        for ((l, own) in mine) {
            val theirs = Places.list(s.optJSONArray(l)); val known = theirs.mapNotNull(Places::key).toSet()
            // the same spot was saved in another car too: the account has it, so it keeps it, by the name it has here
            val ours = own.map { if (Places.key(it) in known) Json.without(it, org.oceanlive.nova.route.Place.HERE) else it }
            s.put(l, JSONArray(Places.union(ours, theirs, emptySet(), Int.MAX_VALUE)))
        }
        return with(ProfileSections.PLACES, s)
    }

    /** This, with [local]'s [ProfileSections.BESIDE] where it has none: a Driftwood that doesn't know them yet saved the account's copy without. */
    fun withBeside(local: ProfileData): ProfileData =
        ProfileSections.BESIDE.fold(this) { d, n -> local.sections[n]?.takeIf { n !in d.sections }?.let { d.with(n, Json.copy(it)) } ?: d }

    /** Same settings (the `_updated` times aside). */
    fun sameAs(other: ProfileData): Boolean = ProfileSections.ALL.all { sameSection(section(it), other.section(it)) }
    /** ... and since the same time, what is gone too: the account has to know the latest, or a third car brings it back. */
    fun sameTimes(other: ProfileData): Boolean = ProfileSections.BESIDE.all { Json.canonical(section(it).opt(ProfileSections.TIMES)) == Json.canonical(other.section(it).opt(ProfileSections.TIMES)) }

    companion object {
        fun fromJson(o: JSONObject?): ProfileData {
            if (o == null) return ProfileData()
            val m = LinkedHashMap<String, JSONObject>()
            for (n in ProfileSections.ALL) o.optJSONObject(n)?.let { m[n] = Json.copy(it) }
            return ProfileData(m)
        }

        fun sameSection(a: JSONObject, b: JSONObject): Boolean = plain(a) == plain(b)
        private fun plain(o: JSONObject) = Json.canonical(Json.copy(o).also { it.remove(ProfileSections.UPDATED); it.remove(ProfileSections.TIMES) })

        private fun parts(vararg o: JSONObject): Set<String> = o.flatMap { it.keys().asSequence().toList() }.toSet() - setOf(ProfileSections.UPDATED, ProfileSections.TIMES)
        /** The parts [o] has a time for, those that are gone too: a car that still has one must not bring it back. */
        private fun timed(o: JSONObject): Set<String> = o.optJSONObject(ProfileSections.TIMES)?.keys()?.asSequence()?.toSet().orEmpty()
        private fun time(o: JSONObject, part: String): Long = o.optJSONObject(ProfileSections.TIMES)?.optLong(part) ?: o.optLong(ProfileSections.UPDATED)

        /** [after] in place of [before] ([ProfileSections.BESIDE]): the parts that changed did so [now]; the very first time, before anything the account has. */
        fun stamped(before: JSONObject?, after: JSONObject, now: Long): JSONObject = Json.copy(after).apply {
            if (before == null) { put(ProfileSections.UPDATED, ProfileSections.FIRST); return@apply }
            val times = JSONObject()
            for (k in parts(before, after) + timed(before)) {
                val t = if (Json.canonical(before.opt(k)) != Json.canonical(after.opt(k))) now else time(before, k)
                if (t > 0) times.put(k, t)
            }
            put(ProfileSections.TIMES, times).put(ProfileSections.UPDATED, now)
        }

        /** Each part as the car that changed it last has it; a tie keeps the account's ([r]). */
        fun joined(l: JSONObject, r: JSONObject): JSONObject = JSONObject().apply {
            val times = JSONObject()
            for (k in parts(l, r) + timed(l) + timed(r)) {
                val from = if (time(l, k) > time(r, k)) l else r
                from.opt(k)?.let { put(k, it) }
                time(from, k).takeIf { it > 0 }?.let { times.put(k, it) }
            }
            put(ProfileSections.TIMES, times).put(ProfileSections.UPDATED, maxOf(l.optLong(ProfileSections.UPDATED), r.optLong(ProfileSections.UPDATED)))
        }.let(Json::copy).let { both ->
            // each car's fits the server, the two together may not: then the later one as it is
            if (both.toString().toByteArray().size <= ProfileSections.MOST_BYTES) both
            else Json.copy(if (l.optLong(ProfileSections.UPDATED) > r.optLong(ProfileSections.UPDATED)) l else r)
        }
    }
}

/**
 * One driver. [token]/[email]: the Ocean Live account it is linked to (null: local only). [version]: the server's
 * version this copy is based on (0: never saved there). [updated]: when the driver last changed anything (ms).
 * [dirty]: changed since the last save to the server.
 */
data class Profile(
    val id: String,
    val name: String,
    val colour: Int = 0,
    val email: String? = null,
    val token: String? = null,
    val version: Int = 0,
    val updated: Long = 0L,
    val data: ProfileData = ProfileData(),
    val dirty: Boolean = false,
    /** The account asked for a new sign-in (the token was refused): still linked by email, not syncing. */
    val needsSignIn: Boolean = false,
    /**
     * This driver uses the Stock look. Not among the settings in [data], whose look an older Driftwood in another car shows;
     * the account has it in a section of its own ([ProfileOwn]), as it has the other fields down to [music], [sound] and [mine].
     */
    val stock: Boolean = false,
    /** What the driver chose to be shown by ([ProfilePicture.encode]); empty: the first letter of the name. */
    val picture: String = "",
    /** The driver's own order of the apps, as [stock]. */
    val apps: AppOrder.Arranged = AppOrder.Arranged(),
    /** The driver's own row of music apps, as [apps]. Null: it fills itself. */
    val music: List<String>? = null,
    /** The phone the car knows this driver by (its Bluetooth address and name): in this car only, never in [data], a log or a report. */
    val phone: String? = null,
    val phoneName: String? = null,
    /** The driver's own climate, one of those in icc/CarProfiles.kt (its id; what is in it: [ProfileCar]). */
    val climate: String? = null,
    /** The driver's own sound, as media/SoundRules.kt writes it. Null: none yet, they hear what plays there until they set something. */
    val sound: String? = null,
    /** The theme of their own that the driver uses (ui/MyLook.kt, its id). Null: one of Driftwood's own. */
    val mine: String? = null,
) {
    val linked: Boolean get() = email != null
    val syncing: Boolean get() = token != null
    /** Nobody of this car's drivers ([guest]). */
    val isGuest: Boolean get() = id == GUEST
    val initial: String get() = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"

    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("colour", colour).put("version", version)
        .put("updated", updated).put("dirty", dirty).put("needsSignIn", needsSignIn).put("data", data.toJson())
        .apply { email?.let { put("email", it) }; token?.let { put("token", it) }; put("stock", stock); if (picture.isNotEmpty()) put("picture", picture)
             phone?.let { put("phone", it) }; phoneName?.let { put("phoneName", it) }; climate?.let { put("climate", it) }; sound?.let { put("sound", it) }; mine?.let { put("mine", it) }
             if (apps.first.isNotEmpty()) put("appsFirst", apps.first.joinToString(",")); if (apps.hidden.isNotEmpty()) put("appsHidden", JSONArray(apps.hidden.sorted()))
             MusicRow.write(music)?.let { put(MusicRowKept.KEY, it) } }

    companion object {
        /** The guest's id: in the index as who drives, never a file, a row of the drivers or anything for the account. */
        const val GUEST = "guestdriver"
        /** Somebody else at the wheel for once: Driftwood as it comes, and nothing they change is kept. [stock]: the look it comes with here. */
        fun guest(stock: Boolean, sound: String? = null) = Profile(GUEST, "Guest", colour = ProfileColours.COUNT - 1, stock = stock, sound = sound)
        const val MAX_NAME = 40
        fun fromJson(o: JSONObject): Profile? = runCatching {
            Profile(
                id = o.getString("id").takeIf { it.isNotBlank() } ?: return null,
                name = cleanName(o.optString("name")) ?: "Driver",
                colour = o.optInt("colour", 0).coerceIn(0, ProfileColours.COUNT - 1),
                email = o.optString("email").takeIf { it.isNotEmpty() },
                token = o.optString("token").takeIf { it.isNotEmpty() },
                version = o.optInt("version", 0).coerceAtLeast(0),
                updated = o.optLong("updated", 0L),
                data = ProfileData.fromJson(o.optJSONObject("data")),
                dirty = o.optBoolean("dirty", false),
                needsSignIn = o.optBoolean("needsSignIn", false),
                // not written: from before every driver was put on Stock (Themes.everyoneOnce); since then a no is written too
                stock = o.optBoolean("stock", true),
                picture = ProfilePicture.clean(o.optString("picture")),
                phone = o.optString("phone").takeIf { it.isNotEmpty() },
                phoneName = o.optString("phoneName").takeIf { it.isNotEmpty() },
                climate = o.optString("climate").takeIf { it.isNotEmpty() },
                sound = o.optString("sound").takeIf { it.isNotEmpty() },
                mine = o.optString("mine").takeIf { it.isNotEmpty() },
                apps = AppOrder.Arranged(AppsArranged.first(o.optString("appsFirst")), Places.strings(o.optJSONArray("appsHidden")).toSet()),
                // there but empty: the driver took every one off
                music = if (o.has(MusicRowKept.KEY)) MusicRow.read(o.optString(MusicRowKept.KEY)) else null,
            )
        }.getOrNull()

        /** A name as typed: trimmed, control characters out, at most [MAX_NAME] characters; null when empty. */
        fun cleanName(s: String?): String? = s?.filter { !it.isISOControl() }?.trim()?.take(MAX_NAME)?.takeIf { it.isNotEmpty() }
    }
}

/** The tile colours (ARGB), picked in turn for new profiles. */
object ProfileColours {
    val ARGB = longArrayOf(0xFF3DD6F5, 0xFFFF8A5B, 0xFF8BE36B, 0xFFC792FF, 0xFFFFD25C, 0xFFFF6FA8, 0xFF5B9CFF, 0xFF4FE0B6)
    val COUNT get() = ARGB.size
    /** The first colour no other profile has, else the next in turn. */
    fun next(taken: List<Int>): Int = (0 until COUNT).firstOrNull { it !in taken } ?: (taken.size % COUNT)
}

/** Reading the settings into a profile, and writing a profile's settings back. */
object ProfileCodec {
    /** The current settings as sections, with no `_updated` times. */
    fun read(kv: Kv): ProfileData {
        val m = LinkedHashMap<String, JSONObject>()
        for (t in ProfileKeys.ALL) {
            val v = kv.get(t.file, t.key, t.type) ?: continue
            val j: Any = when (t.type) {
                KvType.STRING_SET -> JSONArray((v as Set<*>).map { it.toString() }.sorted())
                KvType.JSON_LIST -> runCatching { JSONArray(v as String) }.getOrNull() ?: continue
                KvType.FLOAT -> (v as Number).toDouble()
                else -> v
            }
            m.getOrPut(t.section) { JSONObject() }.put(t.field, j)
        }
        return ProfileData(m)
    }

    /**
     * Captures the settings into [old] at [now]: a section whose settings changed gets `_updated = now`, the others
     * keep theirs. Favourites that disappeared are remembered as removed ([ProfileSections.REMOVED]). Returns null
     * when nothing changed.
     */
    fun capture(old: ProfileData, kv: Kv, now: Long): ProfileData? {
        val cur = read(kv)
        var changed = false
        val m = LinkedHashMap<String, JSONObject>()
        for (n in ProfileSections.ALL) {
            // not one of the app's settings: it changes as the driver saves it
            if (n in ProfileSections.BESIDE) { old.sections[n]?.let { m[n] = Json.copy(it) }; continue }
            val before = old.section(n)
            val after = Json.copy(cur.section(n))
            if (n == ProfileSections.PLACES) carryRemoved(before, after)
            if (ProfileData.sameSection(before, after)) {
                if (old.sections.containsKey(n)) m[n] = Json.copy(before)
            } else {
                changed = true
                after.put(ProfileSections.UPDATED, now)
                m[n] = after
            }
        }
        return if (changed) ProfileData(m) else null
    }

    /** Places: removed favourites from [before] to [after], plus those taken out now; re-added ones are dropped from the list. */
    private fun carryRemoved(before: JSONObject, after: JSONObject) {
        val nowKeys = Places.keys(after.optJSONArray("favourites"))
        // one that stayed in this car was never on the account, and its position doesn't go there now either
        val gone = Places.list(before.optJSONArray("favourites")).filterNot(Places::here).mapNotNull(Places::key) - nowKeys
        val removed = (Places.strings(before.optJSONArray(ProfileSections.REMOVED)) + gone).filter { it !in nowKeys }
            .distinct().takeLast(ProfileSections.MAX_REMOVED)
        if (removed.isNotEmpty()) after.put(ProfileSections.REMOVED, JSONArray(removed))
    }

    /** The writes that put [data]'s settings in place; a setting the profile doesn't have is removed (its default). */
    fun changesFor(data: ProfileData): List<Pair<Tracked, Any?>> = ProfileKeys.ALL.map { t ->
        val s = data.sections[t.section]
        val v = s?.opt(t.field)?.takeIf { it != JSONObject.NULL }
        t to v?.let { valueFor(t.type, it) }
    }

    fun apply(data: ProfileData, kv: Kv) = kv.put(changesFor(data))

    /** Whether Stock is the look in this car now, and putting a driver's own answer in place ([Profile.stock]). */
    fun stock(kv: Kv): Boolean = ProfileKeys.STOCK.let { kv.get(it.file, it.key, it.type) } == true
    fun applyStock(on: Boolean, kv: Kv) = kv.put(listOf(ProfileKeys.STOCK to if (on) true else null))

    /** The theme made in this car that is on now, and putting a driver's own in place ([Profile.mine]). */
    fun mine(kv: Kv): String? = kept(kv, ProfileKeys.MINE) as? String
    fun applyMine(id: String?, kv: Kv) = kv.put(listOf(ProfileKeys.MINE to id))

    /** The order of the apps in this car now, and putting a driver's own in place ([Profile.apps]). */
    fun apps(kv: Kv): AppOrder.Arranged = AppOrder.Arranged(AppsArranged.first(ProfileKeys.APPS_FIRST.let { kv.get(it.file, it.key, it.type) } as? String),
        (ProfileKeys.APPS_HIDDEN.let { kv.get(it.file, it.key, it.type) } as? Set<*>).orEmpty().map { it.toString() }.toSet())
    fun applyApps(a: AppOrder.Arranged, kv: Kv) = kv.put(listOf(ProfileKeys.APPS_FIRST to a.first.joinToString(",").ifEmpty { null }, ProfileKeys.APPS_HIDDEN to a.hidden.ifEmpty { null }))

    /** The row of music apps in this car now, and putting a driver's own in place ([Profile.music]). */
    fun music(kv: Kv): List<String>? = MusicRow.read(kept(kv, ProfileKeys.MUSIC_APPS) as? String)
    fun applyMusic(own: List<String>?, kv: Kv) = kv.put(listOf(ProfileKeys.MUSIC_APPS to MusicRow.write(own)))

    /**
     * The sound the driver now has of their own, and putting a driver's in place ([Profile.sound]). One who has none yet leaves
     * what plays there, marked as the driver's before: it doesn't become theirs by itself.
     */
    fun sound(kv: Kv): String? = if (kept(kv, ProfileKeys.SOUND_BEFORE) == true) null else kept(kv, ProfileKeys.SOUND) as? String
    fun applySound(sound: String?, kv: Kv) = kv.put(
        if (sound != null) listOf(ProfileKeys.SOUND to sound, ProfileKeys.SOUND_BEFORE to null)
        else listOf(ProfileKeys.SOUND_BEFORE to if (kept(kv, ProfileKeys.SOUND) != null) true else null))
    private fun kept(kv: Kv, t: Tracked): Any? = kv.get(t.file, t.key, t.type)

    private fun valueFor(type: KvType, v: Any): Any? = runCatching {
        when (type) {
            KvType.STRING -> v as? String
            KvType.INT -> (v as Number).toInt()
            KvType.FLOAT -> (v as Number).toFloat()
            KvType.BOOL -> v as Boolean
            KvType.STRING_SET -> (v as JSONArray).let { a -> (0 until a.length()).map { a.get(it).toString() }.toSet() }
            KvType.JSON_LIST -> (v as? JSONArray)?.toString()
        }
    }.getOrNull()
}

/** The places lists inside a profile: JSON arrays of RoutePrefs places ({name, lat, lon, kind, detail?}). */
object Places {
    val LISTS = listOf("favourites", "recents")
    /** It stays in this car (Place.here). */
    fun here(o: JSONObject): Boolean = o.optBoolean(org.oceanlive.nova.route.Place.HERE, false)

    /** A place's identity: its position to about 100 m (as RoutePrefs.same). */
    fun key(o: JSONObject?): String? {
        if (o == null) return null
        val lat = o.optDouble("lat"); val lon = o.optDouble("lon")
        if (lat.isNaN() || lon.isNaN()) return null
        return String.format(java.util.Locale.US, "%.3f,%.3f", lat, lon)
    }

    fun keys(a: JSONArray?): List<String> = list(a).mapNotNull(::key)
    fun list(a: JSONArray?): List<JSONObject> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    fun strings(a: JSONArray?): List<String> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optString(it).takeIf { s -> s.isNotEmpty() } }

    /** [first]'s places in order, then [second]'s not already there and not in [skip], at most [max]. */
    fun union(first: List<JSONObject>, second: List<JSONObject>, skip: Set<String>, max: Int): List<JSONObject> {
        val seen = HashSet<String>()
        val out = ArrayList<JSONObject>()
        for (p in first) { val k = key(p) ?: continue; if (seen.add(k)) out.add(p) }
        for (p in second) { val k = key(p) ?: continue; if (k !in skip && seen.add(k)) out.add(p) }
        return out.take(max)
    }
}

/**
 * Two copies of one profile (this car's and the account's) made into one: for each section the one changed last
 * wins; favourites are merged by position (the newer list's order first, then places only the other copy has, except
 * those removed on either side), recents are the newer copy's.
 */
object ProfileMerge {
    const val MAX_FAVOURITES = 8     // RoutePrefs.MAX_FAVOURITES
    const val MAX_RECENTS = 12       // RoutePrefs.MAX_RECENTS

    fun merge(local: ProfileData, remote: ProfileData): ProfileData {
        val m = LinkedHashMap<String, JSONObject>()
        for (n in ProfileSections.ALL) {
            val l = local.sections[n]; val r = remote.sections[n]
            val s = when {
                l == null && r == null -> null
                l == null -> Json.copy(r!!)
                r == null -> Json.copy(l)
                n == ProfileSections.PLACES -> places(l, r)
                n in ProfileSections.BESIDE -> ProfileData.joined(l, r)
                // a tie keeps the account's copy: it's what every other car has
                local.updated(n) > remote.updated(n) -> Json.copy(l)
                else -> Json.copy(r)
            }
            if (s != null) m[n] = s
        }
        return ProfileData(m)
    }

    /** The account's copy, with this car's places merged in (linking a profile to an account that has one). */
    fun adoptAccount(local: ProfileData, remote: ProfileData): ProfileData {
        val m = LinkedHashMap<String, JSONObject>()
        for (n in ProfileSections.ALL) {
            val l = local.sections[n]; val r = remote.sections[n]
            val s = when {
                r == null -> l?.let(Json::copy)   // the account has nothing for it: this car's stays
                n == ProfileSections.PLACES && l != null -> places(l, r, joinRecents = true)
                else -> Json.copy(r)
            }
            if (s != null) m[n] = s
        }
        return ProfileData(m)
    }

    /**
     * The places of both copies: favourites joined. Recents only from the newer copy, or places the driver took out of the
     * list would come back from the older one; [joinRecents] (linking a profile: nothing was taken out yet) joins them too.
     */
    fun places(local: JSONObject, remote: JSONObject, joinRecents: Boolean = false): JSONObject {
        val lu = local.optLong(ProfileSections.UPDATED, 0L); val ru = remote.optLong(ProfileSections.UPDATED, 0L)
        val (newer, older) = if (lu > ru) local to remote else remote to local
        val removed = (Places.strings(newer.optJSONArray(ProfileSections.REMOVED)) + Places.strings(older.optJSONArray(ProfileSections.REMOVED))).toSet()
        val newerFav = Places.list(newer.optJSONArray("favourites"))
        // a favourite in the newer list stays even if the other copy removed it (added again since)
        val newerKeys = newerFav.mapNotNull(Places::key).toSet()
        val skip = removed - newerKeys + Places.strings(newer.optJSONArray(ProfileSections.REMOVED))
        val fav = Places.union(newerFav, Places.list(older.optJSONArray("favourites")), skip, MAX_FAVOURITES)
        val rec = when {
            joinRecents -> Places.union(Places.list(newer.optJSONArray("recents")), Places.list(older.optJSONArray("recents")), emptySet(), MAX_RECENTS)
            else -> Places.list((if (newer.has("recents")) newer else older).optJSONArray("recents")).take(MAX_RECENTS)
        }
        val favKeys = fav.mapNotNull(Places::key).toSet()
        val keptRemoved = removed.filter { it !in favKeys }.sorted().takeLast(ProfileSections.MAX_REMOVED)
        val out = JSONObject()
        if (newer.has("favourites") || older.has("favourites")) out.put("favourites", JSONArray(fav))
        if (newer.has("recents") || older.has("recents")) out.put("recents", JSONArray(rec))
        if (keptRemoved.isNotEmpty()) out.put(ProfileSections.REMOVED, JSONArray(keptRemoved))
        out.put(ProfileSections.UPDATED, maxOf(lu, ru))
        return out
    }
}

/**
 * The profile as the server has it (GET /nova/profile, or the copy in a 409). [picture] empty: the first letter; null: saved
 * by a Driftwood that doesn't know pictures, which says nothing about it.
 */
data class RemoteProfile(val version: Int, val updated: Long, val name: String?, val colour: Int?, val data: ProfileData, val picture: String? = null)

/** The server's wire format (ask-proxy src/profiles.ts). */
object ProfileWire {
    fun putBody(p: Profile): JSONObject = JSONObject()
        .put("version", p.version)
        .put("updated", iso(p.updated))
        .put("data", p.data.forAccount().toJson().put("name", p.name.take(60)).put("colour", p.colour).put("picture", p.picture))

    fun parse(o: JSONObject?): RemoteProfile? {
        if (o == null) return null
        val data = o.optJSONObject("data") ?: return null
        return RemoteProfile(
            version = o.optInt("version", 0),
            updated = parseIso(o.optString("updated")) ?: 0L,
            name = Profile.cleanName(data.optString("name")),
            colour = if (data.has("colour")) data.optInt("colour", 0).coerceIn(0, ProfileColours.COUNT - 1) else null,
            data = ProfileData.fromJson(data),
            picture = if (data.has("picture")) ProfilePicture.clean(data.optString("picture")) else null,
        )
    }

    fun iso(ms: Long): String = java.time.Instant.ofEpochMilli(ms.coerceAtLeast(0L)).toString()
    fun parseIso(s: String?): Long? = runCatching { java.time.Instant.parse(s).toEpochMilli() }.getOrNull()

    /**
     * [p] with the account just signed in to. The same account again (its session had ended): this copy is still based
     * on the saved [Profile.version], so what changed here meanwhile is kept and saved. Another account: version 0,
     * never saved there, and dirty so that it is (or is merged with the account's copy).
     */
    fun linked(p: Profile, email: String, token: String): Profile {
        val again = p.version > 0 && p.email.equals(email, ignoreCase = true)
        return p.copy(email = email, token = token, version = if (again) p.version else 0, dirty = !again || p.dirty, needsSignIn = false)
    }

    /**
     * This car's copy after the account's: merged section by section ([ProfileMerge]); the name, colour and picture follow
     * the copy changed last. A copy an older Driftwood saved has no picture: this car's stays, and is saved again. [dirty]
     * in the result: the merge holds something the account doesn't have yet.
     */
    fun mergeRemote(local: Profile, remote: RemoteProfile): Profile {
        // Just linked (never saved to the account) to an account that already has the driver's profile: the
        // account's copy is the driver's (a reinstall, another Ocean), so its look, routes, media, name and colour
        // come in; only places are merged, so none made on this car are lost. Times can't decide this: a new
        // profile here is stamped "now", which would beat everything on the account.
        if (local.version == 0) {
            val data = ProfileMerge.adoptAccount(local.data, remote.data).withHere(local.data).withBeside(local.data)
            val name = remote.name ?: local.name
            val colour = remote.colour ?: local.colour
            val picture = remote.picture ?: local.picture
            return local.copy(name = name, colour = colour, picture = picture, data = data, version = remote.version,
                updated = maxOf(local.updated, remote.updated), dirty = !data.forAccount().let { it.sameAs(remote.data) && it.sameTimes(remote.data) } || picture != remote.picture.orEmpty())
        }
        val data = (if (local.dirty) ProfileMerge.merge(local.data, remote.data) else remote.data).withHere(local.data).withBeside(local.data)
        val remoteNewer = remote.updated >= local.updated || !local.dirty
        val name = if (remoteNewer) remote.name ?: local.name else local.name
        val colour = if (remoteNewer) remote.colour ?: local.colour else local.colour
        val picture = if (remoteNewer) remote.picture ?: local.picture else local.picture
        val dirty = !data.forAccount().let { it.sameAs(remote.data) && it.sameTimes(remote.data) } || name != (remote.name ?: name) || colour != (remote.colour ?: colour) || picture != remote.picture.orEmpty()
        return local.copy(name = name, colour = colour, picture = picture, data = data, version = remote.version,
            updated = maxOf(local.updated, remote.updated), dirty = dirty)
    }
}

/** When the "Who's driving?" picker shows, and when it carries on by itself. */
object PickerPolicy {
    /** The picker carries on with the last driver after this long untouched. */
    const val AUTO_CONTINUE_MS = 15_000L
    /** The screen off at least this long counts as the car having slept (a picker when it wakes). */
    const val MIN_SLEEP_MS = 2 * 60_000L

    fun shouldAsk(profiles: Int, askAtStart: Boolean): Boolean = profiles > 1 && askAtStart

    fun askAfterWake(offAtMs: Long?, onAtMs: Long): Boolean = offAtMs != null && onAtMs - offAtMs >= MIN_SLEEP_MS

    /** Whole seconds left before carrying on (15 .. 0). */
    fun secondsLeft(shownAtMs: Long, nowMs: Long): Int =
        ((AUTO_CONTINUE_MS - (nowMs - shownAtMs).coerceAtLeast(0L) + 999) / 1000).toInt().coerceIn(0, (AUTO_CONTINUE_MS / 1000).toInt())

    fun timedOut(shownAtMs: Long, nowMs: Long): Boolean = nowMs - shownAtMs >= AUTO_CONTINUE_MS

    /** Who carries on: the last driver if still there, else the first profile. */
    fun autoChoice(lastId: String?, ids: List<String>): String? = lastId?.takeIf { it in ids } ?: ids.firstOrNull()
}

/** The first profile, made from the settings Nova already has. */
object ProfileMigration {
    const val DEFAULT_NAME = "Driver 1"

    /** "Driver 1", or a name from the copilot's account email ("jane.doe@x" -> "Jane"). */
    fun firstName(copilotEmail: String?): String {
        val local = copilotEmail?.substringBefore('@')?.split('.', '_', '-', '+')?.firstOrNull()?.filter { it.isLetter() }
        return local?.takeIf { it.length >= 2 }?.let { it.lowercase().replaceFirstChar { c -> c.uppercaseChar() } } ?: DEFAULT_NAME
    }

    fun first(id: String, kv: Kv, copilotEmail: String?, now: Long): Profile {
        val read = ProfileCodec.read(kv)
        val data = ProfileData(read.sections.mapValues { (_, s) -> Json.copy(s).put(ProfileSections.UPDATED, now) })
        return Profile(id = id, name = firstName(copilotEmail), colour = 0, updated = now, data = data)
    }

    /** A new driver: this car's current look, route settings and media, and no places of their own. */
    fun newDriver(id: String, name: String, colour: Int, current: ProfileData, now: Long): Profile {
        val m = LinkedHashMap<String, JSONObject>()
        for ((n, s) in current.sections) if (n != ProfileSections.PLACES && n !in ProfileSections.BESIDE) m[n] = Json.copy(s).put(ProfileSections.UPDATED, now)
        m[ProfileSections.PLACES] = JSONObject().put("favourites", JSONArray()).put("recents", JSONArray()).put(ProfileSections.UPDATED, now)
        return Profile(id = id, name = name, colour = colour, updated = now, data = ProfileData(m))
    }

    /** The next free "Driver N". */
    fun nextName(names: List<String>): String = (1..99).map { "Driver $it" }.first { it !in names }
}

/** JSON helpers (canonical text for comparing, deep copies). */
object Json {
    fun copy(o: JSONObject): JSONObject = JSONObject(o.toString())

    fun without(o: JSONObject, key: String): JSONObject = copy(o).also { it.remove(key) }

    /** Text with keys sorted at every level, so two objects with the same content compare equal. */
    fun canonical(v: Any?): String = when (v) {
        null, JSONObject.NULL -> "null"
        is JSONObject -> v.keys().asSequence().toList().sorted().joinToString(",", "{", "}") { k -> JSONObject.quote(k) + ":" + canonical(v.opt(k)) }
        is JSONArray -> (0 until v.length()).joinToString(",", "[", "]") { canonical(v.opt(it)) }
        is String -> JSONObject.quote(v)
        is Number -> v.toDouble().let { d -> if (d == Math.floor(d) && !d.isInfinite() && Math.abs(d) < 1e15) d.toLong().toString() else d.toString() }
        else -> v.toString()
    }
}
