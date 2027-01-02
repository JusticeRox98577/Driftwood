package org.oceanlive.nova.icc

import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.icc.CarProfileModel.Profile
import org.oceanlive.nova.icc.CarProfileModel.Seat

/** Raw DSMC feedback only. No commands, calibration assumptions or percentages. */
enum class PositionGroup(val label: String) {
    SEAT("Driver’s seat"), LEFT("Left mirror"), RIGHT("Right mirror"), WHEEL("Steering wheel")
}

enum class PositionAxis(val group: PositionGroup, val label: String, val signal: String) {
    TRACK(PositionGroup.SEAT, "Slide", "DRVRSEATTRACKPOSN"),
    HEIGHT(PositionGroup.SEAT, "Height", "DRVRSEATHEIPOSN"),
    BACK(PositionGroup.SEAT, "Backrest", "DRVRSEATBACKPOSN"),
    LEFT_X(PositionGroup.LEFT, "Horizontal", "LEMIRRRXPOSN"),
    LEFT_Y(PositionGroup.LEFT, "Vertical", "LEMIRRRYPOSN"),
    RIGHT_X(PositionGroup.RIGHT, "Horizontal", "RIMIRRRXDIECPOSN"),
    RIGHT_Y(PositionGroup.RIGHT, "Vertical", "RIMIRRRYDIRCPOSN"),
    TILT(PositionGroup.WHEEL, "Tilt", "STEERWHLYDIRPOSN"),
    REACH(PositionGroup.WHEEL, "Reach", "STEERWHLZDIRPOSN");

    // Earlier builds persisted Y under REACH and Z under TILT. Preserve the
    // physical signal for existing profiles, including partial snapshots.
    val storageKey: String get() = when (this) {
        TILT -> "REACH"
        REACH -> "TILT"
        else -> name
    }

    val property get() = "FISKER_BUS1_DSMC_$signal"
}

typealias PositionValues = Map<PositionAxis, Int>

object DriverPositions {
    val axes = PositionAxis.values().toList()
    fun parked() = DogMode.gear() == Gear.P

    fun saved(p: Profile): PositionValues = buildMap {
        putAll(p.mirrorAndWheel)
        p.seat.track?.let { put(PositionAxis.TRACK, it) }
        p.seat.height?.let { put(PositionAxis.HEIGHT, it) }
        p.seat.back?.let { put(PositionAxis.BACK, it) }
    }.filterValues { it in 0..100 }

    // Keep the legacy seat fields canonical. Never create a mixed old/new group.
    fun update(p: Profile, groups: Set<PositionGroup>, live: PositionValues): Profile? {
        val selected = axes.filter { it.group in groups }
        if (selected.isEmpty() || !selected.all { live[it]?.let { value -> value in 0..100 } == true }) return null
        val values = saved(p) + live.filterKeys { it in selected }
        // what isn't saved now stays as it was written, also a reading this can't show
        return p.copy(seat = if (PositionGroup.SEAT !in groups) p.seat else Seat(values[PositionAxis.TRACK], values[PositionAxis.HEIGHT], values[PositionAxis.BACK]),
            mirrorAndWheel = p.mirrorAndWheel + live.filterKeys { it in selected && it.group != PositionGroup.SEAT })
    }

    fun read(): PositionValues {
        if (!parked() || !VhalBridge.available()) return emptyMap()
        val present = axes.mapNotNull { a -> VhalProps.byName[a.property]?.let { a to it } }
        val results = runCatching { VhalBridge.readBatch(present.map { it.second }) }.getOrNull() ?: return emptyMap()
        if (results.size != present.size || !parked()) return emptyMap()
        return buildMap {
            present.forEachIndexed { i, (axis, _) ->
                val raw = (results[i] as? VhalBridge.Result.Ok)?.value
                CarProfileModel.parseRaw(raw)?.takeIf { it in 0..100 }?.let { put(axis, it) }
            }
        }
    }
}
