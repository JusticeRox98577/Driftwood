package org.oceanlive.iccsim.core

/** In-memory mechanism for Ocean Lab. No transport, motor commands or vehicle writes. */
internal class PositionLab {
    var values: PositionValues = PositionAxis.entries.zip(listOf(30,40,50,60,70,50,60,40,80)).toMap()
        private set
    private var destination: PositionValues = emptyMap()
    val active get() = destination.isNotEmpty()
    var message = "Simulated positions"
        private set
    var linked = true
        private set
    var automatic = false
        private set

    fun link(available: Boolean) {
        linked = available
        stop(if (available) "Link restored" else "Link lost")
    }

    /** An activation is one event. Never wait for Park or a later reconnect. */
    fun selectDriver(saved: PositionValues, parked: Boolean) {
        stop("No steering position saved")
        val wheel = saved.filterKeys { it.group == PositionGroup.WHEEL }
        if (wheel.size != 2 || wheel.values.any { it !in 0..100 }) return
        if (!parked || !linked) return stop("Steering skipped · check Park and connection")
        if (wheel.all { (axis, value) -> values[axis] == value }) return stop("Steering matched")
        destination = wheel
        automatic = true
        message = "Recalling steering…"
    }

    fun stop(reason: String) { automatic = false; destination = emptyMap(); message = reason }
    fun recall(target: PositionValues, parked: Boolean) {
        automatic = false
        if (!parked || !linked || target.isEmpty() || target.values.any { it !in 0..100 }) return stop("Recall unavailable")
        destination = target.toMap()
        message = "Recalling…"
    }
    fun tick(parked: Boolean, connected: Boolean) {
        if (!active) return
        if (!parked || !connected || !linked) return stop("Cancelled · check Park and connection")
        values = values.mapValues { (axis, now) -> now + ((destination[axis] ?: now) - now).coerceIn(-1, 1) }
        if (destination.all { (axis, goal) -> values[axis] == goal }) stop(if (automatic) "Steering matched" else "At saved position")
    }
    fun manual(axis: PositionAxis, delta: Int) {
        stop(if (active) "Cancelled · manual override" else "Manual adjustment")
        values = values + (axis to (values.getValue(axis) + delta).coerceIn(0,100))
    }
    fun offset() {
        stop("Test offset applied")
        values = values.mapValues { (_, n) -> if (n > 50) n - 25 else n + 25 }
    }
}

internal enum class PositionGroup { SEAT, LEFT, RIGHT, WHEEL }
internal enum class PositionAxis(val group: PositionGroup) {
    TRACK(PositionGroup.SEAT), HEIGHT(PositionGroup.SEAT), BACK(PositionGroup.SEAT),
    LEFT_X(PositionGroup.LEFT), LEFT_Y(PositionGroup.LEFT),
    RIGHT_X(PositionGroup.RIGHT), RIGHT_Y(PositionGroup.RIGHT),
    TILT(PositionGroup.WHEEL), REACH(PositionGroup.WHEEL)
}
internal typealias PositionValues = Map<PositionAxis, Int>

/** Test fixture only. Simulate an explicit pick after climate completes. No Android or vehicle IO. */
internal class SimulatedPickup(val model: PositionLab) {
    enum class Source { TAP, PHONE, KEY, RESTART }
    data class Driver(val id: String, val saved: PositionValues, val optedIn: Boolean = false)
    private var pending: Driver? = null
    private var due: Long? = null
    val countingDown get() = due != null

    fun choose(previous: String, next: Driver, source: Source, parked: Boolean) {
        val interrupted = pending != null || model.active
        cancel()
        if (interrupted || previous == next.id || source != Source.TAP || !parked || !model.linked || !next.optedIn) return
        if (listOf(PositionAxis.TILT,PositionAxis.REACH).any { next.saved[it] !in 0..100 }) return
        pending = next.copy(saved = next.saved.toMap())
    }

    fun climateSent(id: String, now: Long) {
        if (pending?.id == id && due == null) due = now + 3000L
    }

    fun cancel() {
        pending = null
        due = null
        model.stop("Cancelled")
    }

    fun tick(now: Long, parked: Boolean = true, connected: Boolean = true) {
        if (!parked || !connected || !model.linked) return cancel()
        pending?.let {
            if (now < (due ?: return)) return
            pending = null
            due = null
            model.selectDriver(it.saved, parked)
        }
        model.tick(parked, connected)
    }
}
