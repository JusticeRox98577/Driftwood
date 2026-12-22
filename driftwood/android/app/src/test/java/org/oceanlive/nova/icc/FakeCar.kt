package org.oceanlive.nova.icc

import org.oceanlive.nova.link.Gear

/**
 * A pretend car behind the VHAL bridge for the gated-write tests: answers GETI/GETF from [values] (by property name;
 * missing: an ERR), takes every SET (and remembers it, so a read-back sees it), one shared clock for the bridge and
 * GatedWrites. Defaults: parked (head unit P, gear signal P valid, speed 0.0 valid, parking brake on), no update being
 * flashed, workshop mode available and (unlike the real build) unlocked: its bench test done, [BRAKE_ON] known.
 */
internal class FakeCar {
    val sent = mutableListOf<String>()
    val sets: List<String> get() = sent.filter { it.startsWith("SET") }
    var clock = 1_000_000L
    val values = HashMap<String, String>()
    /** Called after each SET with the property's name and value (e.g. the feedback turning Active). */
    var onSet: (String, String) -> Unit = { _, _ -> }

    init {
        values[GatedWrites.FLASH_FLAG] = "0"
        values[GatedWrites.GEAR_SIG] = "1"
        values[GatedWrites.GEAR_SIG_VLD] = "1"
        values[GatedWrites.PARKING_BRAKE] = "$BRAKE_ON"
        values[GatedWrites.SPEED] = "0.0"
        values[GatedWrites.SPEED_VLD] = "1"
        values[GatedWrites.WORKSHOP_AVAILABLE] = "2"
        values[GatedWrites.WORKSHOP_FEEDBACK] = "1"
        values["FISKER_BUS1_ICC_VEHIMOD"] = "12"
        values["FISKER_BUS1_ICC_DISPVEHSPDUNIT"] = "0"
        values[GatedWrites.SPEED_UNIT_PAIR] = "0"
        values["FISKER_POWER_MODE"] = "2"
    }

    private fun name(id: Int): String? = VhalProps.byId[id]?.name

    fun reply(line: String): String {
        val p = line.trim().split(' ')
        return when (p[0]) {
            "GETI", "GETF" -> name(p[1].toInt())?.let { values[it] }?.let { "OK $it" } ?: "ERR not available"
            "SETI", "SETF" -> {
                val n = name(p[1].toInt())
                if (n != null) { values[n] = p[2]; onSet(n, p[2]) }
                "OK"
            }
            else -> "ERR unknown command"
        }
    }

    fun install(): FakeCar {
        VhalBridge.resetForTest()
        GatedWrites.resetForTest()
        VhalBridge.transport = VhalBridge.Transport { l -> sent += l; reply(l) }
        VhalBridge.now = { clock }
        VhalBridge.sleep = { clock += it }
        VhalBridge.gear = { Gear.P }
        GatedWrites.now = { clock }
        GatedWrites.wallClock = { clock }
        GatedWrites.sleep = { clock += it }
        GatedWrites.ownerBuild = { true }
        GatedWrites.benchTested = true
        GatedWrites.epbApplied = BRAKE_ON
        return this
    }

    fun uninstall() {
        VhalBridge.resetForTest()
        GatedWrites.resetForTest()
    }

    companion object {
        /** This pretend car's code for "parking brake on" (the real car's isn't known yet). */
        const val BRAKE_ON = 2
    }
}
