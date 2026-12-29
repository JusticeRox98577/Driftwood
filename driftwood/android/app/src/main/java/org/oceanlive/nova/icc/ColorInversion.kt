package org.oceanlive.nova.icc

import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.provider.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Android's "Color inversion" (Settings, Accessibility): it turns the whole screen round, the car's cameras too. Driftwood never
 * switches it on; while it is on, a notice says so and offers to switch it off (ui/ColorInversionNotice.kt).
 */
object ColorInversion {
    internal const val KEY = "accessibility_display_inversion_enabled"
    private const val KEPT = "colorInversionKept"
    private val onFlow = MutableStateFlow(false)
    private val keptFlow = MutableStateFlow(false)
    val on: StateFlow<Boolean> = onFlow
    /** The driver wants it like this; forgotten when it goes off. */
    val kept: StateFlow<Boolean> = keptFlow
    private var watched = false

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("nova", Context.MODE_PRIVATE)

    /** Reads it, and from now on whenever it changes. */
    fun watch(context: Context) {
        val c = context.applicationContext
        if (!watched) {
            watched = true
            runCatching {
                c.contentResolver.registerContentObserver(Settings.Secure.getUriFor(KEY), false,
                    object : ContentObserver(null) { override fun onChange(selfChange: Boolean) = read(c) })
            }
        }
        read(c)
    }

    private fun read(c: Context) {
        val now = runCatching { Settings.Secure.getInt(c.contentResolver, KEY, 0) }.getOrDefault(0) == 1
        if (!now && prefs(c).contains(KEPT)) prefs(c).edit().remove(KEPT).apply()
        keptFlow.value = now && prefs(c).getBoolean(KEPT, false)
        onFlow.value = now
    }

    fun keep(c: Context) { prefs(c).edit().putBoolean(KEPT, true).apply(); keptFlow.value = true }

    /** Not on the main thread. Null: it is off now; otherwise what to do instead. */
    fun turnOff(context: Context): String? {
        val c = context.applicationContext
        if (runCatching { Setup.adbWorks() }.getOrDefault(false)) runCatching { LocalAdb.exec("settings put secure $KEY 0", 15_000) }
        read(c)
        return if (on.value) "Switch Color inversion off in Android's settings, Accessibility." else null
    }

    fun openSettings(c: Context) { runCatching { c.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }

    internal fun setForTest(on: Boolean, kept: Boolean = false) { onFlow.value = on; keptFlow.value = kept }
}
