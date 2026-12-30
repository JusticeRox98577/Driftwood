package org.oceanlive.nova.icc

import org.oceanlive.nova.icc.ClimateControl.Control
import org.oceanlive.nova.icc.ClimatePages.Readings
import org.oceanlive.nova.icc.ClimatePages.Slot
import org.oceanlive.nova.icc.StockStripPages.Act

/** Main thread only. Display feedback and the next step of a sequence. Power and SYNC decisions use real readings. */
internal class StripFeedback {
    class Change(val key: Act, val value: Int, val since: Long)
    private val pending = mutableMapOf<Act, Change>()

    fun clear() = pending.clear()
    fun begin(key: Act, value: Int, now: Long): Change =
        Change(key, value, now).also { pending[key] = it }

    /** Ignore a timeout or rejection for a tap already superseded by another one. */
    fun finish(change: Change): Boolean = pending.remove(change.key, change)

    private fun value(key: Act, r: Readings): Int? {
        fun flag(on: Boolean?) = on?.let { if (it) 1 else 0 }
        return when (key) {
            Act.Sync -> flag(r.sync)
            Act.Power -> when {
                StockStripPages.off(r) -> 0
                r.power == true && (r.fan ?: 0) > 0 -> 1
                else -> null
            }
            is Act.Press -> when (val s = key.slot) {
                is Slot.Seat -> r.seats[s.driver]
                is Slot.Airflow -> r.airflow
                is Slot.Toggle -> flag(r.toggles[s.control])
                else -> null
            }
            else -> null
        }
    }

    /** A batch already in flight when a finger lifted cannot acknowledge that tap. */
    fun observe(r: Readings, asked: Long): Boolean = pending.values.removeAll {
        asked > it.since && value(it.key, r) == it.value
    }

    fun shown(actual: Readings): Readings {
        if (pending.isEmpty()) return actual
        var r = actual
        for ((key, change) in pending) {
            if (key !is Act.Press) continue
            val n = change.value
            r = when (val s = key.slot) {
                is Slot.Seat -> r.copy(seats = r.seats + (s.driver to n))
                is Slot.Airflow -> r.copy(airflow = n)
                is Slot.Toggle -> r.copy(toggles = r.toggles + (s.control to (n == 1)))
                else -> r
            }
        }
        pending[Act.Sync]?.let { r = r.copy(sync = it.value == 1) }
        return when (pending[Act.Power]?.value) {
            0 -> r.copy(power = false, fan = 0, fanOff = true, toggles = r.toggles + (Control.AC to false))
            1 -> r.copy(power = true, fanOff = false, fan = r.fan?.takeIf { it > 0 })
            else -> r
        }
    }

    /** Only controls with known on/off state. Keep both defrost indicators tied to real readings. */
    fun previewValue(s: Slot, command: Int, r: Readings): Int? = when (s) {
        is Slot.Seat, is Slot.Airflow -> command
        is Slot.Toggle -> when (s.control) {
            Control.AC, Control.AUTO, Control.RECIRC, Control.WHEEL_HEAT ->
                shown(r).toggles[s.control]?.let { if (it) 0 else 1 }
            else -> null
        }
        else -> null
    }
}
