package org.oceanlive.nova.nav.map

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

/**
 * Which map style the Navigate screen loads (pure, so it's unit-tested):
 *  - first Ocean Live's own style (gateway /api/maps/styles/oceanlive-dark.json: Protomaps tiles from Ocean Live's
 *    own server, through the gateway's edge cache)
 *  - then OpenFreeMap's dark style (and its other styles), as before, when ours is missing or broken
 *
 * Falling back: when our style can't be downloaded or MapLibre can't load it, or its tiles fail [TileHealth.LIMIT]
 * times in a row, while the device has working internet (a dead spot never counts), Nova switches to OpenFreeMap for
 * [Session.RETRY_MS] (20 min), then tries ours again on the next map. The gateway's list (/api/maps/tiles) only names
 * our style while our tiles answer and the car is in their region, so a server without them never makes the car try;
 * a day-old copy of our style is only reused while the last list read still named it (or the list couldn't be read).
 */
object MapStyleChoice {
    enum class Kind { OCEAN_LIVE, OPENFREEMAP }

    /**
     * A style to try. [version]: our style's content hash (the list's style_versions, else the URL's ?v=), which keys
     * the cached copy so a style changed on the server is fetched again on the next map; null when unknown.
     * [night]: whether it is a dark style (the route's casing follows it).
     */
    data class Candidate(val url: String, val kind: Kind, val version: String? = null, val night: Boolean = true)

    const val OCEAN_LIVE_PATH = "/api/maps/styles/oceanlive-dark.json"
    const val OCEAN_LIVE_LIGHT_PATH = "/api/maps/styles/oceanlive-light.json"
    const val DARK_KEY = "oceanlive-dark"
    const val LIGHT_KEY = "oceanlive-light"
    /** Used when the gateway's list can't be read at all. */
    const val OPENFREEMAP_DARK = "https://tiles.openfreemap.org/styles/dark"

    /** What the map credits (ODbL needs OpenStreetMap shown; Protomaps / OpenFreeMap / OpenMapTiles by their terms). */
    fun attribution(kind: Kind?): String = when (kind) {
        Kind.OCEAN_LIVE -> "© OpenStreetMap contributors, Protomaps"
        Kind.OPENFREEMAP -> "© OpenFreeMap © OpenMapTiles © OpenStreetMap contributors"
        null -> "© OpenStreetMap contributors"
    }

    /**
     * The styles to try, in order. [listJson]: the gateway's /api/maps/tiles answer, or null when it couldn't be read
     * (then our style at its usual place on [gatewayBase], then OpenFreeMap's dark one). [fellBack]: this session
     * already gave up on our style, so it's left out. [night]: the dark styles first (ours, then OpenFreeMap's dark);
     * by day our light style (our dark one when the list has no light one), then OpenFreeMap's positron / liberty.
     */
    fun candidates(listJson: String?, gatewayBase: String, fellBack: Boolean, night: Boolean = true): List<Candidate> {
        val o = listJson?.let { runCatching { JSONObject(it) }.getOrNull() }
        if (o == null) {
            val own = gatewayBase.trimEnd('/') + (if (night) OCEAN_LIVE_PATH else OCEAN_LIVE_LIGHT_PATH)
            return listOfNotNull(
                if (fellBack || !own.startsWith("https://")) null else Candidate(own, Kind.OCEAN_LIVE, night = night),
                Candidate(OPENFREEMAP_DARK, Kind.OPENFREEMAP))
        }
        val styles = o.optJSONObject("styles")
        fun s(key: String) = styles?.optString(key)?.takeIf { it.startsWith("https://") }
        val dark = s(DARK_KEY)
        val light = s(LIGHT_KEY)
        // ours in the theme asked for, else the other one of ours (an older list has only the dark one)
        val ownNight = if (night) dark != null || light == null else light == null
        val own = if (ownNight) dark else light
        val ownVersion = own?.let { version(o, if (ownNight) DARK_KEY else LIGHT_KEY, it) }
        // style_url is OpenFreeMap's liberty (kept for older Nova builds, which read it and styles.dark)
        val main = o.optString("style_url").takeIf { it.startsWith("https://") && it != own }
        val positron = s("positron")
        val liberty = s("liberty")
        val fallback = o.optString("fallback_style_url").takeIf { it.startsWith("https://") }
        // OpenFreeMap's dark: listed as "dark" by a self-hosted list, else next to its other styles
        val ofmDark = s("dark")?.takeIf { it != own && !isOceanLive(it) }
            ?: (positron ?: liberty ?: fallback ?: main)?.let { Regex("/styles/[^/]+$").replace(it, "/styles/dark") }
        val order = if (night) listOf(ofmDark, positron, main, fallback, liberty) else listOf(positron, liberty, main, fallback, ofmDark)
        val ofm = order.filterNotNull().distinct()
            .filter { it != own && !isOceanLive(it) }.map { Candidate(it, Kind.OPENFREEMAP, night = it == ofmDark) }
        val ours = if (own != null && !fellBack) listOf(Candidate(own, Kind.OCEAN_LIVE, ownVersion, ownNight)) else emptyList()
        return ours + ofm
    }

    private fun isOceanLive(url: String) = "/api/maps/styles/oceanlive-" in url

    /** Pure: our style's version: the list's style_versions[key], else the URL's v= query; null when neither. */
    fun version(list: JSONObject, key: String, url: String): String? =
        list.optJSONObject("style_versions")?.optString(key)?.takeIf { it.isNotEmpty() && VERSION.matches(it) }
            ?: queryVersion(url)

    /** Pure: the v= query of a style URL (letters, digits, '-', '_' only), or null. */
    fun queryVersion(url: String): String? = Regex("[?&]v=([^&#]+)").find(url)?.groupValues?.get(1)?.takeIf { VERSION.matches(it) }

    /** Pure: style_versions of a list (only well-formed entries); empty when it has none or isn't a list. */
    fun versions(listJson: String): Map<String, String> {
        val v = runCatching { JSONObject(listJson) }.getOrNull()?.optJSONObject("style_versions") ?: return emptyMap()
        return v.keys().asSequence().mapNotNull { k -> v.optString(k).takeIf { VERSION.matches(it) }?.let { k to it } }.toMap()
    }

    /**
     * Pure: whether a cached copy saved with version [stored] may be used when the server's version is [wanted].
     * An unknown server version (list not read, an older server) keeps the copy; a known one must match.
     */
    fun cacheMatches(stored: String?, wanted: String?): Boolean = wanted == null || stored == wanted

    private val VERSION = Regex("[A-Za-z0-9_-]{1,64}")

    /** Whether a list read from the gateway names our style (null: not a list). */
    fun offersOwn(listJson: String): Boolean? {
        val o = runCatching { JSONObject(listJson) }.getOrNull() ?: return null
        return o.optJSONObject("styles")?.optString("oceanlive-dark")?.startsWith("https://") == true
    }

    /**
     * Counts tile failures of our style's tiles. [onError] answers true once, when [LIMIT] tiles in a row failed with
     * none loading in between (a server that is down, or an archive that's missing); a tile that loads (from the
     * network or MapLibre's cache) starts the count again, so a short dead spot doesn't switch maps.
     */
    class TileHealth(private val limit: Int = LIMIT) {
        private var inARow = 0
        private var tripped = false

        fun onError(): Boolean {
            if (tripped) return false
            inARow++
            if (inARow >= limit) { tripped = true; return true }
            return false
        }

        fun onLoaded() { inARow = 0 }

        companion object { const val LIMIT = 8 }
    }

    /** This Nova process's state: after a fallback, maps made in the next [RETRY_MS] load OpenFreeMap. */
    object Session {
        /** How long a fallback lasts: then the next map tries our style again (a server back up, a car out of a tunnel). */
        const val RETRY_MS = 20 * 60_000L

        @Volatile private var fellBackAt = 0L
        val fellBack: Boolean get() = fellBackAt(System.currentTimeMillis())
        fun fellBackAt(now: Long): Boolean = fellBackAt != 0L && now - fellBackAt in 0 until RETRY_MS

        /** The gateway's list was read once this process (so a fresh OpenFreeMap copy can be used without asking). */
        @Volatile var checkedList = false
        /** Whether the last list read named our style; null before one was read. A cached copy of ours is only used unless false. */
        @Volatile var offersOwn: Boolean? = null
        /** When the list was last read (elapsed ms; 0: never). It's read again after [LIST_TTL_MS], so a new style shows up. */
        @Volatile var listReadAt = 0L
        /** Our styles' versions from the last list read (empty: unknown). */
        @Volatile var versions: Map<String, String> = emptyMap()
        /** How often a map opening reads the list again (it's small; the server lets caches keep it an hour). */
        const val LIST_TTL_MS = 10 * 60_000L

        /** When the gateway last didn't answer with the list (elapsed ms; 0: it did since). Not asked again for [LIST_RETRY_MS]. */
        @Volatile var listFailedAt = 0L
        const val LIST_RETRY_MS = 60_000L

        /** Pure: the list didn't come a moment ago: asking again now would only keep the map waiting. */
        fun listFailedLately(now: Long): Boolean = listFailedAt != 0L && now - listFailedAt in 0 until LIST_RETRY_MS

        /** Pure: whether a map opening at [now] should read the list again (when online). */
        fun listDue(now: Long): Boolean = !listFailedLately(now) && (listReadAt == 0L || now - listReadAt !in 0 until LIST_TTL_MS)

        /**
         * Pure: whether a fresh OpenFreeMap copy is used at [now] without trying ours: while ours is given up, or when
         * the server doesn't offer it (the list says so, or the server doesn't answer at all).
         */
        fun freeMapFirst(now: Long): Boolean = fellBack || offersOwn != true && (checkedList || listFailedLately(now))

        private val _active = MutableStateFlow<Kind?>(null)
        /** The style on screen (for the attribution line), null before one has loaded. */
        val active: StateFlow<Kind?> = _active

        /** Gives up on our style for [RETRY_MS]; true when it wasn't already given up. */
        fun fallBack(now: Long = System.currentTimeMillis()): Boolean {
            val first = !fellBackAt(now); if (first) fellBackAt = now; return first
        }

        fun loaded(kind: Kind) { _active.value = kind }

        /** Tests only. */
        fun resetForTest() { fellBackAt = 0L; checkedList = false; offersOwn = null; listReadAt = 0L; listFailedAt = 0L; versions = emptyMap(); _active.value = null }
    }
}
