package org.oceanlive.nova.nav

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The kind of the next turn, for the arrow. */
enum class Turn { STRAIGHT, SLIGHT_LEFT, LEFT, SHARP_LEFT, SLIGHT_RIGHT, RIGHT, SHARP_RIGHT, U_TURN, ROUNDABOUT, EXIT_LEFT, EXIT_RIGHT, MERGE, ARRIVE }

/** The next maneuver while a navigation app is guiding. Text only: no pictures from the other app. */
data class Maneuver(
    val turn: Turn,
    /** As the navigation app wrote it ("350 ft", "0.3 mi", "200 m"); null if it gave none. */
    val distance: String?,
    /** Street or direction ("Main St", "toward I-5 N"); may be empty. */
    val street: String,
    /** Which app it came from, e.g. "Google Maps". */
    val app: String,
)

/** Whether Nova may read navigation notifications. */
enum class NavAccess { NOT_GRANTED, GRANTED }

/**
 * Where turn-by-turn comes from. Kept apart from the screens: the driver display only reads [maneuver].
 * The source is [NavNotifications]: Google Maps and Waze guidance notifications, or Nova's own turn-by-turn
 * (nav/NavSession.kt, through [NavNotifications.setNova]), which wins while a Nova trip is running.
 */
interface NavGuidanceSource {
    /** The next maneuver, or null when nothing is guiding (the driver display hides the panel). */
    val maneuver: StateFlow<Maneuver?>
    val access: StateFlow<NavAccess>
}

/**
 * Reads the ongoing guidance notification that Google Maps and Waze post while navigating. Needs
 * notification access for [NavListener] (Settings, Driver display, "Allow"). Without it [maneuver] stays
 * null and the driver display simply shows no turn panel.
 */
object NavNotifications : NavGuidanceSource {
    private val _maneuver = MutableStateFlow<Maneuver?>(null)
    override val maneuver: StateFlow<Maneuver?> = _maneuver.asStateFlow()
    private val _access = MutableStateFlow(NavAccess.NOT_GRANTED)
    override val access: StateFlow<NavAccess> = _access.asStateFlow()

    // CoastPlay publishes route totals, not a maneuver. Keep them out of the cluster turn parser.
    private var coastKey: String? = null
    @Volatile internal var coastRoute: CoastRoute? = null
        private set

    internal fun coastPosted(key: String, route: CoastRoute?) {
        if (route == null && key != coastKey) return
        coastKey = if (route == null) null else key
        coastRoute = route
    }

    private var fromKey: String? = null

    fun component(context: Context) = ComponentName(context, NavListener::class.java)

    fun checkAccess(context: Context) {
        val flat = runCatching { Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") }.getOrNull().orEmpty()
        val granted = flat.split(':').any { ComponentName.unflattenFromString(it) == component(context) }
        _access.value = if (granted) NavAccess.GRANTED else NavAccess.NOT_GRANTED
        if (!granted) disconnected()
    }

    /** Opens Android's page for allowing Nova's navigation listener (falls back to the list of listeners). */
    fun askForAccess(context: Context) {
        val detail = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component(context).flattenToString())
        else null
        val fallback = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        for (i in listOfNotNull(detail, fallback)) {
            if (runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
        }
    }

    /** The other app's latest maneuver, kept apart so Nova's own guidance ([setNova]) can take the cluster over. */
    @Volatile private var external: Maneuver? = null
    @Volatile private var nova: Maneuver? = null

    /** Another navigation app (Google Maps, Waze) is guiding right now. Nova's own voice stays quiet then. */
    val externalActive: Boolean get() = external != null

    /** Nova's own turn-by-turn (nav/NavSession.kt): shown instead of another app's while set; null hands back. */
    fun setNova(m: Maneuver?) { nova = m; publish() }

    private fun publish() { _maneuver.value = nova ?: external }

    internal fun connected() { _access.value = NavAccess.GRANTED }
    internal fun disconnected() {
        coastKey = null
        coastRoute = null
        external = null
        fromKey = null
        publish()
    }

    /**
     * A notification was posted or changed. [ongoing]: it can't be swiped away, as guidance is (a tip or "time to
     * leave" can). The one guidance came from turning into something else ends that guidance.
     */
    internal fun posted(key: String, pkg: String, title: String?, text: String?, sub: String?, ongoing: Boolean) {
        val m = (if (ongoing) NavParse.parse(pkg, title, text, sub) else null) ?: return removed(key)
        fromKey = key
        external = m
        publish()
    }

    internal fun removed(key: String) {
        if (key == coastKey) coastPosted(key, null)
        if (key == fromKey) { external = null; fromKey = null; publish() }
    }

    /** For the screenshot tests and the Demo drive. */
    fun setForPreview(m: Maneuver?) { external = m; publish() }
}

/**
 * The notification listener behind [NavNotifications]. Declared in the manifest. Besides the guidance, the only reader
 * through it is the quick settings sheet's list (ui/QuickNotes.kt: in memory, only while its setting is on).
 */
class NavListener : NotificationListenerService() {
    override fun onListenerConnected() {
        NavNotifications.connected()
        org.oceanlive.nova.ui.QuickNotes.connected(this)
        runCatching { activeNotifications?.forEach(::onNotificationPosted) }
    }

    override fun onListenerDisconnected() { NavNotifications.disconnected(); org.oceanlive.nova.ui.QuickNotes.disconnected(this) }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        org.oceanlive.nova.ui.QuickNotes.posted(this, sbn)
        if (sbn.packageName == CoastRoute.PACKAGE) {
            val n = sbn.notification
            @Suppress("DEPRECATION") // Bundle.get preserves the difference between missing and zero on Oreo.
            val route = runCatching { CoastRoute.read(n.category) { n.extras?.get(it) }?.copy(postedAtMs = sbn.postTime) }.getOrNull()
            NavNotifications.coastPosted(sbn.key, route)
            return
        }
        if (sbn.packageName !in NavParse.APPS) return
        val n = sbn.notification ?: return
        val e = n.extras ?: return
        NavNotifications.posted(
            sbn.key, sbn.packageName,
            e.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            e.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            e.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString(),
            ongoing = n.flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE) != 0,
        )
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) { NavNotifications.removed(sbn.key); org.oceanlive.nova.ui.QuickNotes.removed(sbn.key) }
}

/**
 * Turns a navigation notification's text into a [Maneuver]. Pure, so it is tested without Android.
 *
 * Google Maps' guidance notification: title = distance ("350 ft", "0.2 mi", "200 m") or an instruction,
 * text = the instruction or street ("Turn right onto Main St", "toward Main St"). Waze: title = instruction
 * with the street, text = the distance, or the other way round. Both change wording with the language and
 * their versions, so anything not understood becomes "straight" with the text shown as written, and
 * notifications that aren't guidance (no distance and no instruction) are ignored.
 */
object NavParse {
    val APPS = mapOf("com.google.android.apps.maps" to "Google Maps", "com.waze" to "Waze")

    private val DISTANCE = Regex("""^\s*(\d+(?:[.,]\d+)?)\s*(ft|feet|mi|miles?|m|km|yd|yards?)\b\.?""", RegexOption.IGNORE_CASE)
    private val GUIDANCE_WORDS = Regex("""\b(turn|keep|continue|head|exit|take|merge|roundabout|make a u-turn|u-turn|arrive|destination|slight|sharp|toward|onto)\b""", RegexOption.IGNORE_CASE)

    fun turnOf(s: String): Turn {
        val t = s.lowercase()
        return when {
            "arriv" in t || "destination" in t -> Turn.ARRIVE
            "u-turn" in t || "u turn" in t || "uturn" in t -> Turn.U_TURN
            "roundabout" in t || "traffic circle" in t || "rotary" in t -> Turn.ROUNDABOUT
            "exit" in t && "left" in t -> Turn.EXIT_LEFT
            "exit" in t || "ramp" in t -> Turn.EXIT_RIGHT
            "merge" in t -> Turn.MERGE
            "slight left" in t || "keep left" in t || "bear left" in t -> Turn.SLIGHT_LEFT
            "slight right" in t || "keep right" in t || "bear right" in t -> Turn.SLIGHT_RIGHT
            "sharp left" in t -> Turn.SHARP_LEFT
            "sharp right" in t -> Turn.SHARP_RIGHT
            Regex("""\bleft\b""").containsMatchIn(t) -> Turn.LEFT
            Regex("""\bright\b""").containsMatchIn(t) -> Turn.RIGHT
            else -> Turn.STRAIGHT
        }
    }

    /** The street out of an instruction: the part after "onto" / "toward" / "on", else the whole text. */
    fun streetOf(s: String): String {
        val m = Regex("""\b(?:onto|toward|towards|on|to)\s+(.+)$""", RegexOption.IGNORE_CASE).find(s)
        return (m?.groupValues?.get(1) ?: s).trim().trimEnd('.')
    }

    fun parse(pkg: String, title: String?, text: String?, sub: String?): Maneuver? {
        val app = APPS[pkg] ?: return null
        val parts = listOfNotNull(title, text).map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        val distPart = parts.firstOrNull { DISTANCE.containsMatchIn(it) }
        val distance = distPart?.let { DISTANCE.find(it)!!.value.trim() }
        // the instruction: the other line, or what's left of the distance line after the number
        val rest = parts.filter { it != distPart } + listOfNotNull(distPart?.replace(DISTANCE, "")?.trim()?.trimStart('-', '·', ',')?.trim()?.takeIf { it.isNotEmpty() })
        val instruction = rest.firstOrNull().orEmpty()
        if (distance == null && !GUIDANCE_WORDS.containsMatchIn(instruction)) return null
        return Maneuver(turnOf(instruction), distance, streetOf(instruction), app)
    }
}
