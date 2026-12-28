package org.oceanlive.nova.icc

import android.content.Context
import android.provider.Settings
import android.view.View
import android.view.WindowManager

/**
 * Camping mode's own windows (the chip, the dark screen, the Workshop Mode prompt) and Driftwood's short messages (message/Messages.kt), above the floating Driftwood
 * (DriveOverlay.kt) and the floating buttons (BackButtonService.kt). Those are accessibility overlays, which Android 8.1
 * draws above every ordinary overlay, so while the buttons service runs these windows go through it too, and are raised
 * again whenever the buttons are ([again]). Without the service they are ordinary overlays. Main thread only.
 */
internal object CampingWindows {
    /** From the bottom up. */
    enum class Level { CHIP, DARK, MESSAGE, PROMPT }

    private class Entry(val app: Context, val view: View, val lp: WindowManager.LayoutParams, val level: Level) { var wm: WindowManager? = null }

    private val entries = ArrayList<Entry>()

    /** Whether a window can be shown at all. */
    fun allowed(c: Context): Boolean = BackButtonService.overlayService() != null || Settings.canDrawOverlays(c)

    /** Shows [view] at its [level]; false: it can't be shown. */
    fun add(c: Context, view: View, lp: WindowManager.LayoutParams, level: Level): Boolean {
        val e = Entry(c, view, lp, level)
        if (!attach(e)) return false
        entries += e
        raise(entries.filter { it.level > level })
        return true
    }

    fun remove(view: View) { entries.firstOrNull { it.view === view }?.let { entries.remove(it); detach(it) } }

    /** [view]'s place was changed in its own layout. */
    fun moved(view: View) { entries.firstOrNull { it.view === view }?.let { e -> e.wm?.let { w -> runCatching { w.updateViewLayout(view, e.lp) } } } }

    /** The buttons were raised, or the buttons service came or went: these windows go back on top, each at its level. */
    fun again() = raise(entries.toList())

    private fun raise(es: List<Entry>) { for (e in es.sortedBy { it.level }) { detach(e); attach(e) } }

    private fun attach(e: Entry): Boolean {
        BackButtonService.overlayService()?.let { if (attach(e, it, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)) return true }
        return Settings.canDrawOverlays(e.app) && attach(e, e.app, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
    }

    private fun attach(e: Entry, c: Context, type: Int): Boolean {
        val w = c.getSystemService(WindowManager::class.java) ?: return false
        e.lp.type = type
        e.lp.token = null                                            // the one of the service it was shown through before
        return runCatching { w.addView(e.view, e.lp) }.isSuccess.also { if (it) e.wm = w }
    }

    private fun detach(e: Entry) { e.wm?.let { w -> runCatching { w.removeViewImmediate(e.view) } }; e.wm = null }
}
