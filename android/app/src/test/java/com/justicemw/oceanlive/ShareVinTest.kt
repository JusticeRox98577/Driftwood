package com.justicemw.oceanlive

import com.justicemw.oceanlive.car.CarState
import com.justicemw.oceanlive.car.FaultScan
import com.justicemw.oceanlive.car.Settings
import com.justicemw.oceanlive.car.Snapshot
import com.justicemw.oceanlive.ui.faultReport
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The full VIN goes into a shared report only when the owner chose to include it. */
class ShareVinTest {
    private val vin = "VCF1ZBU20PG000123"

    @Test fun faultReportLeavesTheVinOutUnlessAsked() {
        val state = CarState(vin = vin)
        val without = faultReport(EnStrings, state, FaultScan())
        assertFalse(without, without.contains(vin))
        assertTrue(without, without.contains("VIN: …0123"))
        assertTrue(faultReport(EnStrings, state, FaultScan(), includeVin = true).contains("VIN: $vin"))
        assertFalse(faultReport(EnStrings, CarState(), FaultScan()).contains("VIN"))
    }

    @Test fun batteryReportLeavesTheVinOutUnlessAsked() {
        fun text(include: Boolean) = BatteryReports.build(
            EnStrings, 1_700_000_000_000L, vin, Snapshot(), Settings(), emptyList(), emptyList(), emptyList(), { "D" }, include, { "" },
        ).toString()
        assertFalse(text(false).contains(vin))
        assertTrue(text(false).contains("VIN …0123"))
        assertTrue(text(true).contains("VIN $vin"))
    }
}
