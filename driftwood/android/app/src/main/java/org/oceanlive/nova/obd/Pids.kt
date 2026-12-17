// Ported from Fisker-Ocean-Apps: android/app/src/main/java/com/justicemw/oceanlive/obd/Pids.kt (at 3a41b91).
// Keep the two in sync. Changes here: package; only the two modules Nova reads (BMS, BCM) and none of the
// restart flags or the fault-scan module list, because the launcher never clears codes or restarts anything.
package org.oceanlive.nova.obd

/** A diagnostic module on the car's CAN bus: the 11-bit ID we send to and the one it answers on (request + 8). */
data class Ecu(val code: String, val name: String, val request: String, val response: String)

/**
 * One UDS ReadDataByIdentifier (service 0x22) value.
 *
 * value = raw * scale + offset, then negated if [negate]. Readings outside
 * [min]..[max] are thrown away so a garbled frame never shows up as a number.
 */
data class Did(
    val key: String,
    val ecu: Ecu,
    val did: String,
    val bytes: Int = 2,
    val scale: Double = 1.0,
    val offset: Double = 0.0,
    val negate: Boolean = false,
    val min: Double = Double.NEGATIVE_INFINITY,
    val max: Double = Double.POSITIVE_INFINITY,
    /** Some cars send a wider field (e.g. pack current as 4 bytes): accepted, and the value is then its LAST [bytes] bytes. */
    val wideBytes: Int? = null,
) {
    /** ReadDataByIdentifier: the only kind of request Nova sends to the car. */
    val command: String get() = "22$did"

    /** Decodes the bytes that follow the "62 HH LL" positive response. */
    fun decode(data: List<Int>): Double? {
        if (data.size < bytes) return null
        // a wide answer carries the value in its last word (pack current 2004: "may answer 4 bytes, use last word")
        val start = if (wideBytes != null && data.size >= wideBytes) wideBytes - bytes else 0
        var raw = 0L
        for (i in start until start + bytes) raw = (raw shl 8) or (data[i].toLong() and 0xFF)
        var value = raw * scale + offset
        if (negate) value = -value
        return value.takeIf { it.isFinite() && it >= min && it <= max }
    }
}

/** Module addresses on the Fisker Ocean (Magna BE21 platform). */
object Ecus {
    val BMS = Ecu("BMS", "HV battery", "7E1", "7E9")
    val BCM = Ecu("BCM", "Body control", "7C1", "7C9")

    /** Vehicle control unit. Source: Strait docs/fisker-ocean/README.md section 4 (https://github.com/MstrDialUp/Strait). */
    val VCU = Ecu("VCU", "Vehicle control", "7C2", "7CA")
}

/**
 * What Ocean Live reads. The BMS values were confirmed against the car's own
 * screen on a real Ocean (BMS at 7E1/7E9); the 12V reading comes from the
 * OEM data (KL30 terminal at the BMS) and falls back to the adapter's ATRV.
 */
object Pids {
    // Read every cycle.
    val soc = Did("soc", Ecus.BMS, "2050", scale = 0.1, min = 0.0, max = 100.5)
    val packV = Did("packV", Ecus.BMS, "2003", scale = 0.1, min = 60.0, max = 600.0)

    /** Pack current. Raw is offset by 2000 A; negated so charging and regen are positive. */
    val packA = Did("packA", Ecus.BMS, "2004", scale = 0.1, offset = -2000.0, negate = true, min = -1500.0, max = 1500.0, wideBytes = 4)
    val tempAvg = Did("tempAvg", Ecus.BMS, "2038", scale = 0.5, offset = -50.0, min = -40.0, max = 100.0)
    val cellMax = Did("cellMax", Ecus.BMS, "2137", min = 1000.0, max = 5000.0)
    val cellMin = Did("cellMin", Ecus.BMS, "2138", min = 1000.0, max = 5000.0)

    // Read every few cycles; these move slowly.
    val cellAvg = Did("cellAvg", Ecus.BMS, "2136", min = 1000.0, max = 5000.0)
    val tempMax = Did("tempMax", Ecus.BMS, "2039", scale = 0.5, offset = -50.0, min = -40.0, max = 100.0)
    val tempMin = Did("tempMin", Ecus.BMS, "2040", scale = 0.5, offset = -50.0, min = -40.0, max = 100.0)
    val coolantIn = Did("coolantIn", Ecus.BMS, "2026", scale = 0.5, offset = -50.0, min = -40.0, max = 100.0)
    val coolantOut = Did("coolantOut", Ecus.BMS, "2027", scale = 0.5, offset = -50.0, min = -40.0, max = 100.0)
    val isolation = Did("isolation", Ecus.BMS, "2069", min = 0.0, max = 65535.0)
    val aux12v = Did("aux12v", Ecus.BMS, "2130", scale = 0.001, min = 8.0, max = 18.0)

    /** Odometer from the body controller, hundredths of a km. */
    val odometer = Did("odometer", Ecus.BCM, "3409", bytes = 4, scale = 0.01, min = 0.0, max = 2_000_000.0)

    // ── Added from published research (service 0x22 reads only, like everything above) ──
    // Sources: Strait (https://github.com/MstrDialUp/Strait, docs/fisker-ocean/README.md and
    // packages/ocean_obd/assets/signals/ocean.json, values seen on a real Ocean) and Battery-Emulator PR 3310
    // (https://github.com/dalathegreat/Battery-Emulator/pull/3310, FISKER-OCEAN-DID-DECODE.h, BMS firmware names).
    // "Confirmed" = checked against the car in the source; "likely, unconfirmed" = named by the firmware and/or
    // seen moving sensibly, but not checked against a reference. The min/max limits throw away anything else.

    /** BMS 2107 BatteryToG0Voltage, HV pack voltage, 0.1 V. Confirmed (Strait README s.4: 391-413 V, sags under load). 0xFFFF = invalid, out of range. */
    val packVIso = Did("packVIso", Ecus.BMS, "2107", scale = 0.1, min = 60.0, max = 600.0)

    /** BMS 2047 MaxVoltageCellSOC, first u16 of three, 0.1 %. Likely, unconfirmed (BE PR 3310 name; Strait: 1-2 points under 2050). */
    val socMaxCell = Did("socMaxCell", Ecus.BMS, "2047", scale = 0.1, min = 0.0, max = 100.5)
    /** BMS 2048 MinVoltageCellSOC, first u16, 0.1 %. Likely, unconfirmed (BE PR 3310; Strait did-catalog). */
    val socMinCell = Did("socMinCell", Ecus.BMS, "2048", scale = 0.1, min = 0.0, max = 100.5)
    /** BMS 2049 AverageCellSOC, first u16, 0.1 %: the cells' real charge next to the displayed 2050. Likely, unconfirmed (BE PR 3310; Strait: 73.3 at dash 74 %). */
    val socAvgCell = Did("socAvgCell", Ecus.BMS, "2049", scale = 0.1, min = 0.0, max = 100.5)

    /** BMS 2008 DischargeCurrentLimitBranches, first u16, 0.1 A. Likely, unconfirmed (BE PR 3310). */
    val dischargeLimitA = Did("dischargeLimitA", Ecus.BMS, "2008", scale = 0.1, min = 0.0, max = 3000.0)
    /** BMS 2009 RechargeCurrentLimitBranches (charge / regen limit), first u16, 0.1 A. Likely, unconfirmed (BE PR 3310; Strait saw 524-599 A). */
    val chargeLimitA = Did("chargeLimitA", Ecus.BMS, "2009", scale = 0.1, min = 0.0, max = 3000.0)

    /** BMS 2031 balancing circuit temperature: 2 bytes x0.5 - 50 C (confirmed in a shared owner DID list; earlier sources guessed 0.1 C). */
    val balanceTempMax = Did("balanceTempMax", Ecus.BMS, "2031", scale = 0.5, offset = -50.0, min = -40.0, max = 150.0)
    /** BMS 2033 BMS chip temperature: 2 bytes x0.5 - 50 C (confirmed in a shared owner DID list). */
    val chipTempMax = Did("chipTempMax", Ecus.BMS, "2033", scale = 0.5, offset = -50.0, min = -40.0, max = 150.0)

    /** BMS 2070 NegativeIsolationResistance, kOhm (the pair of 2069). Likely, unconfirmed (BE PR 3310; Strait saw 2600-2870). */
    val isolationNeg = Did("isolationNeg", Ecus.BMS, "2070", min = 0.0, max = 65534.0)

    /** VCU EFF7 vehicle speed, 0.1 km/h (about 3 % under GPS). Confirmed (Strait README s.4, r = 0.999 against GPS). Not the BMS copy. */
    val speed = Did("speed", Ecus.VCU, "EFF7", scale = 0.1, min = 0.0, max = 300.0)
    /** VCU EFF9 the module's 12 V supply, 0.001 V. Confirmed (Strait ocean.json aux_voltage, verified). Used only when BMS 2130 doesn't answer. */
    val aux12vVcu = Did("aux12vVcu", Ecus.VCU, "EFF9", scale = 0.001, min = 8.0, max = 18.0)

    /** Every cycle. BMS first, then the VCU, so a cycle changes module once. */
    val fast = listOf(soc, packV, packA, tempAvg, cellMax, cellMin, speed)
    /** Every fifth cycle (all BMS). */
    val slow = listOf(
        cellAvg, tempMax, tempMin, coolantIn, coolantOut, isolation, aux12v,
        packVIso, socMaxCell, socMinCell, socAvgCell, dischargeLimitA, chargeLimitA, balanceTempMax, chipTempMax, isolationNeg,
    )

    /** One poll cycle's reads, grouped by module so each module is selected once (ATSH/ATCRA cost a round trip each). */
    fun cycle(slowCycle: Boolean): List<Did> {
        if (!slowCycle) return fast
        val bmsFast = fast.filter { it.ecu == Ecus.BMS }
        return bmsFast + slow + odometer + (fast - bmsFast.toSet())
    }
}
