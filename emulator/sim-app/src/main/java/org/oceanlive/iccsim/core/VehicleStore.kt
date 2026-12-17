package org.oceanlive.iccsim.core

/**
 * The simulated car's current values: one per property and area (global properties use area 0). Starts from each
 * property's catalog default (zero when there is none). Thread-safe; [onChange] runs for each value that changes.
 */
class VehicleStore(val catalog: Catalog) {
    private val values = HashMap<Long, Value>()
    private val lock = Any()

    /** Called after a value changes (not when the same value is written again). */
    @Volatile var onChange: ((PropDef, Int, Value) -> Unit)? = null

    init { reset() }

    private fun key(id: Int, area: Int) = (id.toLong() shl 32) or (area.toLong() and 0xffffffffL)

    /** Every value back to its catalog default; [onChange] runs for each value that this changes. */
    fun reset() {
        val changed = ArrayList<Triple<PropDef, Int, Value>>()
        synchronized(lock) {
            val old = HashMap(values)
            values.clear()
            for (p in catalog.props) {
                val d = p.default ?: Value.zero(p.type)
                values[key(p.id, 0)] = d
                old.remove(key(p.id, 0))?.let { if (it != d) changed += Triple(p, 0, d) }
            }
            // values of other areas of zoned properties are dropped: they read as the default again
            for (k in old.keys) {
                val p = catalog.byId[(k ushr 32).toInt()] ?: continue
                val d = p.default ?: Value.zero(p.type)
                if (old[k] != d) changed += Triple(p, k.toInt(), d)
            }
        }
        val cb = onChange ?: return
        for ((p, area, v) in changed) cb(p, area, v)
    }

    fun get(p: PropDef, area: Int = 0): Value = synchronized(lock) {
        values[key(p.id, area)] ?: p.default ?: Value.zero(p.type)
    }

    fun get(name: String): Value? = catalog.byName[name]?.let { get(it) }

    /** Sets [p] (area 0 for a global property). Returns whether the value changed. */
    fun set(p: PropDef, v: Value, area: Int = 0): Boolean {
        val changed = synchronized(lock) {
            val k = key(p.id, if (p.global) 0 else area)
            val old = values[k]
            values[k] = v
            old != v
        }
        if (changed) onChange?.invoke(p, if (p.global) 0 else area, v)
        return changed
    }

    /** Sets the property called [name] to the number [n] (converted to its type); false when there's no such property. */
    fun setNumber(name: String?, n: Double): Boolean {
        val p = name?.let { catalog.byName[it] } ?: return false
        set(p, Value.of(p.type, n))
        return true
    }

    fun number(name: String?): Double? = name?.let { get(it) }?.number()
}
