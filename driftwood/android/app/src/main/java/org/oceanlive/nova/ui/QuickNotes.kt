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
    private class Entry(val note: QsNote, val open: PendingIntent?)

    private val entries = LinkedHashMap<String, Entry>()
    private val _notes = MutableStateFlow<List<QsNote>>(emptyList())
    val notes: StateFlow<List<QsNote>> = _notes.asStateFlow()

    /** The listener that can dismiss a notification (the last one connected). */
    @Volatile private var listener: java.lang.ref.WeakReference<NotificationListenerService>? = null

    /** Whether the sheet lists notifications (Settings, Quick settings); off clears what was kept. */
    @Volatile var enabled = true
        private set

    fun load(context: Context) { setEnabled(QuickSettingsPrefs.notes(context)) }

    @Synchronized
    fun setEnabled(on: Boolean) {
        enabled = on
        if (!on) { entries.clear(); publish() }
    }

    /** A listener connected: it can dismiss, and what's already up is listed. */
    fun connected(s: NotificationListenerService) {
        listener = java.lang.ref.WeakReference(s)
        load(s)
        runCatching { s.activeNotifications?.forEach { posted(s, it) } }
    }

    /** The notification listener now connected, or null (icc/BackgroundCloser.kt reads ongoing notifications with it). */
    fun activeListener(): NotificationListenerService? = listener?.get()

    fun disconnected(s: NotificationListenerService) {
        if (listener?.get() === s) listener = null
    }

    @Synchronized
    fun posted(context: Context, sbn: StatusBarNotification) {
        if (!enabled) return
        val n = sbn.notification ?: return
        if (sbn.packageName == context.packageName || !sbn.isClearable || sbn.isOngoing) return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val e = n.extras
        val title = e?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().take(120)
        val text = (e?.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: e?.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty().take(240)
        val app = runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(sbn.packageName, 0)).toString()
        }.getOrDefault(sbn.packageName)
        entries[sbn.key] = Entry(QsNote(sbn.key, app, title, text, sbn.postTime), n.contentIntent)
        // keep the newest few only
        while (entries.size > 20) entries.remove(entries.values.minByOrNull { it.note.postedAt }!!.note.key)
        publish()
    }

    @Synchronized
    fun removed(key: String) { if (entries.remove(key) != null) publish() }

    /** Opens the notification's app (its own tap action). False when it has none. */
    fun open(key: String): Boolean {
        val pi = synchronized(this) { entries[key]?.open } ?: return false
        return runCatching { pi.send() }.isSuccess
    }

    /** Swiped away: gone from Android too, like the shade's swipe. */
    fun dismiss(key: String) {
        runCatching { listener?.get()?.cancelNotification(key) }
        removed(key)
    }

    private fun publish() { _notes.value = entries.values.map { it.note } }

    /** For the screenshot tests. */
    internal fun setForPreview(list: List<QsNote>) { synchronized(this) { entries.clear() }; _notes.value = list }
}
