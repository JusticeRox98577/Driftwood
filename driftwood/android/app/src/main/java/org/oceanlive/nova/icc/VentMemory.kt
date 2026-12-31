package org.oceanlive.nova.icc

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.oceanlive.nova.icc.StockClimate.Vent
import org.oceanlive.nova.icc.StockClimate.VentAt

/** Display only. Never returned by the reader, profile capture or the startup vent routine. */
internal class VentMemory {
    data class Saved(val closed: Boolean, val x: Int?, val y: Int?) {
        // Keep the last open direction through a close, including across restarts.
        fun encode() = if (x == null) "closed" else "${if (closed) 1 else 0},$x,$y"

        companion object {
            fun decode(value: String?): Saved? {
                if (value == "closed") return Saved(true, null, null)
                val parts = value?.split(',') ?: return null
                if (parts.size != 3 || parts[0] !in listOf("0", "1")) return null
                fun axis(i: Int) = parts[i].toIntOrNull()?.takeIf { it in -100..100 }
                return Saved(parts[0] == "1", axis(1) ?: return null, axis(2) ?: return null)
            }
        }
    }

    data class Entry(val saved: Saved? = null, val sentAt: Long? = null)
    private val entries = Vent.entries.associateWith { MutableStateFlow(Entry()) }
    fun state(v: Vent): StateFlow<Entry> = entries.getValue(v)
    private var store: ((Vent, String) -> Unit)? = null

    fun attach(context: Context) {
        val prefs = context.getSharedPreferences(VhalBridge.CAR_STATE_PREFS, Context.MODE_PRIVATE)
        fun key(v: Vent) = "vent_${v.name}"
        attach({ prefs.getString(key(it), null) }) { v, value -> prefs.edit().putString(key(v), value).apply() }
    }

    @Synchronized fun attach(load: (Vent) -> String?, save: (Vent, String) -> Unit) {
        if (store != null) return
        for ((v, state) in entries) {
            val current = state.value.saved
            if (current == null) state.value = Entry(Saved.decode(load(v)))
            else save(v, current.encode())
        }
        store = save
    }

    /** Only a successful write of the entire request starts the settling interval. */
    @Synchronized fun update(v: Vent, at: VentAt, now: Long, sent: Boolean = false) {
        val state = entries.getValue(v)
        val old = state.value
        if (!sent && old.sentAt != null && now - old.sentAt < SETTLE_MS) return
        val next = when {
            at.closed == true -> Saved(true, old.saved?.x, old.saved?.y)
            at.x != null && at.y != null -> Saved(false, at.x.coerceIn(-100, 100), at.y.coerceIn(-100, 100))
            else -> return // neither a zero code nor one axis tells us where the vent stands
        }
        state.value = Entry(next, if (sent) now else null)
        if (next != old.saved) runCatching { store?.invoke(v, next.encode()) }
    }

    companion object { const val SETTLE_MS = 9_000L }
}
