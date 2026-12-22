package org.oceanlive.nova.ui

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The latest notifications for the quick settings sheet (ui/QuickSettings.kt), from the notification access Driftwood
 * already has (media/Media.kt's MediaListener or nav/NavGuidance.kt's NavListener, whichever the owner allowed). No new
 * permission is asked for. Kept in memory only (never saved, sent or logged), only while Settings, Quick settings,
 * "Show notifications" is on, and only the ones the owner could clear himself (no ongoing ones: media, navigation).
 */
object QuickNotes {
    private class Entry(val note: QsNote, val pkg: String, val open: PendingIntent?)

    private val entries = LinkedHashMap<String, Entry>()
    private val _notes = MutableStateFlow<List<QsNote>>(emptyList())
    val notes: StateFlow<List<QsNote>> = _notes.asStateFlow()

    /** The listeners connected now (either or both of the two): any of them can dismiss a notification. */
    private val listeners = ArrayList<java.lang.ref.WeakReference<NotificationListenerService>>()
    /** Reads apps' names, off the main thread (each is another app's resources), once per app (AppNames). */
    private val names by lazy { java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "note-names").apply { isDaemon = true } } }

    /** Whether the sheet lists notifications (Settings, Quick settings); off clears what was kept, on lists what is up now. */
    @Volatile var enabled = true
        private set

    fun load(context: Context) { setEnabled(QuickSettingsPrefs.notes(context)) }

    fun setEnabled(on: Boolean) {
        val before = enabled
        enabled = on
        if (!on) synchronized(this) { entries.clear(); publish() }
        else if (!before) reread()
    }

    /** A listener connected: it can dismiss, and what's up now is listed (not what went while none was connected). */
    fun connected(s: NotificationListenerService) {
        synchronized(this) { listeners.removeAll { it.get() == null || it.get() === s }; listeners.add(java.lang.ref.WeakReference(s)) }
        load(s)
        reread()
    }

    /** The notification listener now connected, or null (icc/BackgroundCloser.kt reads ongoing notifications with it). */
    @Synchronized
    fun activeListener(): NotificationListenerService? = listeners.lastOrNull { it.get() != null }?.get()

    @Synchronized
    fun disconnected(s: NotificationListenerService) { listeners.removeAll { it.get() == null || it.get() === s } }

    /** The list made again from the notifications that are up now. */
    private fun reread() {
        if (!enabled) return
        val s = activeListener() ?: return
        val up = runCatching { s.activeNotifications }.getOrNull() ?: return
        synchronized(this) {
            entries.clear()
            for (sbn in up.sortedBy { it.postTime }) entry(s, sbn)?.let { entries[sbn.key] = it }
            trim(); publish()
        }
    }

    @Synchronized
    fun posted(context: Context, sbn: StatusBarNotification) {
        if (!enabled) return
        val e = entry(context, sbn)
        // one listed before that became an ongoing one (a download that started, a call answered) goes from the list
        if (e == null) { removed(sbn.key); return }
        entries[sbn.key] = e
        trim(); publish()
    }

    /** Pure: whether a notification is listed: another app's, one the owner could clear himself, not a group's summary. */
    internal fun listed(own: Boolean, clearable: Boolean, ongoing: Boolean, flags: Int): Boolean =
        !own && clearable && !ongoing && flags and Notification.FLAG_GROUP_SUMMARY == 0

    private fun entry(context: Context, sbn: StatusBarNotification): Entry? {
        val n = sbn.notification ?: return null
        if (!listed(sbn.packageName == context.packageName, sbn.isClearable, sbn.isOngoing, n.flags)) return null
        val e = n.extras
        val title = e?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().take(120)
        val text = (e?.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: e?.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty().take(240)
        val pkg = sbn.packageName
        val app = AppNames.cached(pkg)
        if (app == null) {
            val c = context.applicationContext
            names.execute { val name = AppNames.load(c, pkg); named(pkg, name) }
        }
        return Entry(QsNote(sbn.key, app ?: pkg.substringAfterLast('.'), title, text, sbn.postTime), pkg, n.contentIntent)
    }

    /** [pkg]'s name was read: its notifications show it. */
    @Synchronized
    private fun named(pkg: String, name: String) {
        var changed = false
        for ((k, e) in entries.entries.toList()) if (e.pkg == pkg && e.note.app != name) {
            entries[k] = Entry(e.note.copy(app = name), e.pkg, e.open); changed = true
        }
        if (changed) publish()
    }

    /** Keeps the newest few only. */
    private fun trim() { while (entries.size > 20) entries.remove(entries.values.minByOrNull { it.note.postedAt }!!.note.key) }

    @Synchronized
    fun removed(key: String) { if (entries.remove(key) != null) publish() }

    /** The app a listed notification is from, or null. */
    @Synchronized
    fun packageOf(key: String): String? = entries[key]?.pkg

    /** Opens the notification's app (its own tap action). False when it has none. */
    fun open(key: String): Boolean {
        val pi = synchronized(this) { entries[key]?.open } ?: return false
        return runCatching { pi.send() }.isSuccess
    }

    /** Swiped away: gone from Android too, like the shade's swipe. */
    fun dismiss(key: String) {
        val s = synchronized(this) { listeners.mapNotNull { it.get() } }
        for (l in s) if (runCatching { l.cancelNotification(key) }.isSuccess) break
        removed(key)
    }

    private fun publish() { _notes.value = entries.values.map { it.note } }

    /** For the screenshot tests. */
    internal fun setForPreview(list: List<QsNote>) { synchronized(this) { entries.clear() }; _notes.value = list }
}
