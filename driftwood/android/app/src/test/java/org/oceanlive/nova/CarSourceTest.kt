package org.oceanlive.nova

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.obd.Battery
import org.oceanlive.nova.obd.Mode
import org.oceanlive.nova.obd.ObdMapping
import org.oceanlive.nova.obd.ObdState
import org.oceanlive.nova.obd.ObdStatus
import org.oceanlive.nova.obd.Snapshot

class CarSourceTest {
    @Test fun hardwareKeepsTheNovaLink() {
        assertEquals(Source.NOVA, CarSource.resolve(hardware = true, saved = null, demo = null))
        assertEquals(Source.NOVA, CarSource.resolve(hardware = true, saved = null, demo = false))
        assertEquals(Source.DEMO, CarSource.resolve(hardware = true, saved = null, demo = true))
        // An OBD choice saved earlier (say, the app was on a head unit before) never applies on Nova hardware.
        assertEquals(Source.NOVA, CarSource.resolve(hardware = true, saved = "obd", demo = false))
    }

    @Test fun withoutHardwareDemoUntilChosen() {
        assertEquals(Source.DEMO, CarSource.resolve(hardware = false, saved = null, demo = null))
        assertEquals(Source.OBD, CarSource.resolve(hardware = false, saved = "obd", demo = false))
        assertEquals(Source.DEMO, CarSource.resolve(hardware = false, saved = "demo", demo = true))
        // The choice wins over the older demo switch.
        assertEquals(Source.OBD, CarSource.resolve(hardware = false, saved = "obd", demo = true))
        // Demo switched off before there was a choice: real data, i.e. the adapter.
        assertEquals(Source.OBD, CarSource.resolve(hardware = false, saved = null, demo = false))
    }

    @Test fun choicesDependOnHardware() {
        assertEquals(listOf(Source.DEMO, Source.OBD), CarSource.choices(hardware = false))
        assertFalse(Source.OBD in CarSource.choices(hardware = true))
        assertFalse(Source.NOVA in CarSource.choices(hardware = false))
    }

    @Test fun savedChoicesKeepTheirMeaningOnTheIcc() {
        // Choices saved before "Both" existed mean the same as before.
        assertEquals(Source.HEAD_UNIT, CarSource.resolve(false, "headunit", false, headUnit = true))
        assertEquals(Source.HEAD_UNIT, CarSource.resolve(false, "headunit", false, headUnit = true, obdSaved = true))
        assertEquals(Source.OBD, CarSource.resolve(false, "obd", false, headUnit = true, obdSaved = true))
        assertEquals(Source.DEMO, CarSource.resolve(false, "demo", true, headUnit = true, obdSaved = true))
        assertEquals(Source.OBD, CarSource.resolve(false, null, false, headUnit = true, obdSaved = true))   // demo switched off long ago
        // Nothing chosen yet: the car's own data, and both when an adapter is remembered.
        assertEquals(Source.HEAD_UNIT, CarSource.resolve(false, null, null, headUnit = true))
        assertEquals(Source.HEAD_UNIT_OBD, CarSource.resolve(false, null, null, headUnit = true, obdSaved = true))
        // "Both" saved: both on the ICC; the adapter alone where the Car API isn't there.
        assertEquals(Source.HEAD_UNIT_OBD, CarSource.resolve(false, "both", false, headUnit = true))
        assertEquals(Source.OBD, CarSource.resolve(false, "both", false, headUnit = false))
        // Never on Nova hardware, never on a box (the box rule comes first, as before).
        assertEquals(Source.NOVA, CarSource.resolve(true, "both", false, headUnit = true, obdSaved = true))
        assertEquals(Source.OBD, CarSource.resolve(false, null, null, box = true, obdSaved = true))
        // Every choice saves a value that reads back as itself.
        for (src in CarSource.choices(hardware = false, headUnit = true)) {
            assertEquals(src, CarSource.resolve(false, CarSource.savedValue(src), src == Source.DEMO, headUnit = true))
        }
        assertNull(CarSource.savedValue(Source.NOVA))
        assertEquals("both", CarSource.savedValue(Source.HEAD_UNIT_OBD))
    }

    @Test fun iccChoicesInPlainWords() {
        assertEquals(listOf(Source.HEAD_UNIT, Source.OBD, Source.HEAD_UNIT_OBD, Source.DEMO), CarSource.choices(hardware = false, headUnit = true))
        assertFalse(Source.HEAD_UNIT_OBD in CarSource.choices(hardware = false))
        assertFalse(Source.HEAD_UNIT_OBD in CarSource.choices(hardware = true, headUnit = true))
        assertEquals(listOf("Car's own data", "OBD adapter", "Both (recommended)", "Demo car"),
            CarSource.choices(hardware = false, headUnit = true).map { CarSource.choiceName(it) })
        assertTrue(Source.HEAD_UNIT_OBD.readsObd && Source.HEAD_UNIT_OBD.readsHeadUnit)
        assertTrue(Source.OBD.readsObd && !Source.OBD.readsHeadUnit)
        assertTrue(!Source.HEAD_UNIT.readsObd && Source.HEAD_UNIT.readsHeadUnit)
        for (src in listOf(Source.NOVA, Source.DEMO)) assertTrue(!src.readsObd && !src.readsHeadUnit)
    }

    /** Records what CarSource switches, in order. */
    private class FakeReaders : CarSource.Readers {
        val calls = ArrayList<String>()
        override fun obdOn() { calls += "obd on" }
        override fun obdOff() { calls += "obd off" }
        override fun headUnitOn() { calls += "hu on" }
        override fun headUnitOff() { calls += "hu off" }
        override fun combined(on: Boolean) { calls += "combined $on" }
    }

    private fun switchTo(source: Source) = FakeReaders().also { CarSource.switchReaders(source, it); CarSource.startReaders(source, it) }.calls

    @Test fun readersPerSource() {
        // Both: neither reader is stopped, the merge goes on, then both start (the adapter by its own rules: no timer).
        assertEquals(listOf("combined true", "obd on", "hu on"), switchTo(Source.HEAD_UNIT_OBD))
        // One reader: the other is let go first (the adapter disconnects so the car can sleep), the merge goes off.
        assertEquals(listOf("hu off", "combined false", "obd on"), switchTo(Source.OBD))
        assertEquals(listOf("obd off", "combined false", "hu on"), switchTo(Source.HEAD_UNIT))
        // Nova hardware and the demo car: unchanged, neither reader.
        assertEquals(listOf("obd off", "hu off", "combined false"), switchTo(Source.NOVA))
        assertEquals(listOf("obd off", "hu off", "combined false"), switchTo(Source.DEMO))
    }

    @Test fun obdAutoConnectGateKeepsTheSleepRules() {
        val gate = org.oceanlive.nova.obd.AutoConnect
        // Coming on screen (or Obd.activate again when switching OBD <-> Both) never reconnects a running session:
        // the reconnect count, the idle timer and the user's Disconnect stay as they are.
        for (st in listOf(ObdStatus.Live, ObdStatus.Connecting, ObdStatus.Reconnecting, ObdStatus.Scanning)) {
            assertFalse(st.name, gate.allowed(st, hasAdapter = true, userStopped = false))
        }
        // Idle (resting included) and Error may try once more, as with the OBD source before
        assertTrue(gate.allowed(ObdStatus.Idle, hasAdapter = true, userStopped = false))
        assertTrue(gate.allowed(ObdStatus.Error, hasAdapter = true, userStopped = false))
        // never after the driver's Disconnect (resting or not), never without a saved adapter
        assertFalse(gate.allowed(ObdStatus.Idle, hasAdapter = true, userStopped = true))
        assertFalse(gate.allowed(ObdStatus.Error, hasAdapter = true, userStopped = true))
        assertFalse(gate.allowed(ObdStatus.Idle, hasAdapter = false, userStopped = false))
        // Both on the ICC: after an automatic try found no adapter, no more tries until Connect is tapped
        assertFalse(gate.allowed(ObdStatus.Error, hasAdapter = true, userStopped = false, quiet = true))
        assertFalse(gate.allowed(ObdStatus.Idle, hasAdapter = true, userStopped = false, quiet = true))
    }

    @Test fun topBarLabels() {
        val none = ObdState()
        assertEquals("Demo car", CarSource.label(Source.DEMO, linkUp = true, obd = none))
        assertEquals("Car connected", CarSource.label(Source.NOVA, linkUp = true, obd = none))
        assertEquals("Not connected", CarSource.label(Source.NOVA, linkUp = false, obd = none))
        val saved = ObdState(adapterName = "vLinker MC-IOS", adapterAddress = "AA:BB:CC:DD:EE:01")
        assertEquals("OBD adapter connected", CarSource.label(Source.OBD, true, saved.copy(status = ObdStatus.Live)))
        assertEquals("Looking for adapter", CarSource.label(Source.OBD, false, saved.copy(status = ObdStatus.Connecting)))
        assertEquals("Looking for adapter", CarSource.label(Source.OBD, false, saved.copy(status = ObdStatus.Reconnecting)))
        assertEquals("Looking for adapter", CarSource.label(Source.OBD, false, saved.copy(status = ObdStatus.Error)))
        assertEquals("Car asleep", CarSource.label(Source.OBD, false, saved.copy(resting = true)))
        assertEquals("Choose an adapter", CarSource.label(Source.OBD, false, none))
    }

    @Test fun obdReadingsUseTheScreensNames() {
        val snap = Snapshot(soc = 78.0, packV = 400.0, packA = -25.0, tempAvg = 21.5, aux12v = 12.62, odometerKm = 12345.6, time = 1)
        val sig = ObdMapping.signals(snap, Mode.Parked, Battery.BIG)
        assertEquals(78.0, sig[CarKeys.SOC]!!, 1e-9)
        // 78 % of 106.5 kWh at 210 Wh/km
        assertEquals(395.6, sig[CarKeys.RANGE_KM]!!, 0.1)
        assertEquals(1.0, sig[CarKeys.RANGE_ESTIMATED]!!, 0.0)
        assertEquals(21.5, sig[CarKeys.HV_TEMP]!!, 1e-9)
        assertEquals(-10.0, sig[CarKeys.POWER_KW]!!, 1e-9)
        assertEquals(0.0, sig[CarKeys.CHARGING]!!, 0.0)
        assertEquals(12345.6, sig[CarKeys.ODOMETER_KM]!!, 1e-9)
        // Not on the OBD path: left out, never guessed.
        for (k in listOf(CarKeys.TIRE_FL, CarKeys.TIRE_FR, CarKeys.TIRE_RL, CarKeys.TIRE_RR, CarKeys.LOCKED, CarKeys.OUTSIDE_C)) assertNull(sig[k])

        assertEquals(1.0, ObdMapping.signals(snap, Mode.Charging, Battery.BIG)[CarKeys.CHARGING]!!, 0.0)
        assertEquals(278.6, ObdMapping.signals(snap, Mode.Parked, Battery.SPORT)[CarKeys.RANGE_KM]!!, 0.1)
        assertTrue(ObdMapping.signals(Snapshot(), Mode.Parked, Battery.BIG).keys == setOf(CarKeys.DRIVE_STATE))
    }

    @Test fun obdStateCarriesOnlyThe12V() {
        val st = ObdMapping.novaState(true, Snapshot(aux12v = 12.62))
        assertTrue(st.linkUp)
        assertEquals(12620, st.status!!.v12mV)
        assertNull(st.vehicle)   // no gear on this path: the driving rules treat it as moving
        assertNull(ObdMapping.novaState(true, Snapshot()).status)
        assertFalse(ObdMapping.novaState(false, Snapshot()).linkUp)
    }

    @Test fun bluetoothPermissionsPerAndroidVersion() {
        assertEquals(listOf("android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_CONNECT"), ObdMapping.permissions(31))
        assertEquals(listOf("android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_CONNECT"), ObdMapping.permissions(35))
        assertEquals(listOf("android.permission.ACCESS_FINE_LOCATION"), ObdMapping.permissions(30))
    }

    @Test fun batteryChoice() {
        assertEquals(Battery.BIG, Battery.of(null))
        assertEquals(Battery.SPORT, Battery.of("sport"))
        assertEquals(Battery.BIG, Battery.of("nonsense"))
    }
}
