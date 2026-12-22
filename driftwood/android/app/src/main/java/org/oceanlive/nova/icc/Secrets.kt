package org.oceanlive.nova.icc

import android.content.Context
import android.content.SharedPreferences

/**
 * Codes that must not leave this screen in an Android backup or a device transfer: the owner's ABRP token, the Iternio
 * API key and this unit's Library ID (what the server knows it by). Their own preferences file, left out in
 * res/xml/backup_rules.xml and data_extraction_rules.xml; they used to be in the backed-up "nova" preferences and move
 * here once.
 */
internal object Secrets {
    /** The preferences file ("secrets.xml" in the backup rules). */
    const val FILE = "secrets"
    val KEYS = listOf("abrpToken", "abrpKey", "libraryId")

    @Volatile private var moved = false

    fun prefs(c: Context): SharedPreferences {
        val to = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        if (!moved) synchronized(this) {
            if (!moved) { move(c.getSharedPreferences("nova", Context.MODE_PRIVATE), to); moved = true }
        }
        return to
    }

    /** Moves [KEYS] from the old file: gone there only once they are safely in the new one, which wins if both have one. */
    private fun move(from: SharedPreferences, to: SharedPreferences) {
        val old = KEYS.filter { from.contains(it) }
        if (old.isEmpty()) return
        val e = to.edit()
        for (k in old) if (!to.contains(k)) e.putString(k, from.getString(k, null))
        if (!e.commit()) return
        from.edit().apply { old.forEach { remove(it) } }.apply()
    }
}
