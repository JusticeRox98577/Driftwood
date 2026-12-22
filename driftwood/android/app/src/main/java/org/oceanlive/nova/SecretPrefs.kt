package org.oceanlive.nova

import android.content.Context
import android.content.SharedPreferences

/**
 * The settings that work like passwords or open the car to somebody, in a preferences file of their own ([FILE]) that
 * Android's backup leaves out (res/xml/backup_rules.xml, data_extraction_rules.xml): the car's library ID, the ABRP token
 * and key, and the remote-diagnostics and ADB-bridge switches. A backup restored on another car must not take over
 * this car's ID with remote diagnostics still on. They were in "nova" before: moved once, on first use.
 */
object SecretPrefs {
    const val FILE = "secrets"
    val KEYS = listOf("libraryId", "abrpToken", "abrpKey", "remoteDiag", "remoteDiagUntil", "remoteDiagSet",
        "adbBridge", "adbBridgeHost", "adbBridgePort", "adbBridgeUntil", "adbBridgeWifi")
    @Volatile private var moved = false

    fun of(c: Context): SharedPreferences {
        val to = c.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        if (!moved) synchronized(this) {
            if (!moved) { move(c.applicationContext.getSharedPreferences("nova", Context.MODE_PRIVATE), to); moved = true }
        }
        return to
    }

    /** Moves [KEYS] from the old file. Written to the new file before they go from the old one: a power cut loses nothing. */
    internal fun move(from: SharedPreferences, to: SharedPreferences) {
        val old = from.all.filterKeys { it in KEYS }
        if (old.isEmpty()) return
        val e = to.edit()
        for ((k, v) in old) if (!to.contains(k)) when (v) {
            is String -> e.putString(k, v)
            is Boolean -> e.putBoolean(k, v)
            is Int -> e.putInt(k, v)
            is Long -> e.putLong(k, v)
        }
        if (!e.commit()) return
        from.edit().apply { old.keys.forEach { remove(it) } }.apply()
    }
}
