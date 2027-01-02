package org.oceanlive.nova.car

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDate

class ArchiveFormatTest {
    private val start = 1800000000000L
    private val trip = Trip(start,start+5000,1.25,true,0.45,0.05)
    private val charge = ChargeSession(start,start+90000,32.0,false,20.0,52.0,40.0,List(120){5.1f},8.55)
    private val driveRow = ArchiveFormat.Row("drive",start,TripStore.encode(TripStore.Data(listOf(trip))))
    private val chargeRow = ArchiveFormat.Row("charge",start,TripStore.encode(TripStore.Data(charges=listOf(charge))))

    private fun backup(rows: List<ArchiveFormat.Row>): ByteArray {
        val output = ByteArrayOutputStream()
        ArchiveFormat.save(output,JSONObject().put("meters","Ç ☀\nSecond line")) { send -> rows.forEach(send) }
        return output.toByteArray()
    }

    @Test fun streamExceedsBothOldLimitsAndKeepsCurves() {
        val rows = List(701) { driveRow } + List(230) { chargeRow }
        val decoded = mutableListOf<ArchiveFormat.Row>()
        val prefs = ArchiveFormat.read(backup(rows).inputStream()) { decoded.add(it) }
        assertEquals(rows, decoded)
        assertEquals("Ç ☀\nSecond line",prefs.getString("meters"))
        assertEquals(charge,ArchiveFormat.legacy(decoded.last().payload).charges.single())
    }

    @Test fun truncatedAndDamagedGzipAreRejected() {
        val bytes = backup(listOf(driveRow,chargeRow))
        for (missing in listOf(1,8,bytes.size/2)) {
            assertTrue(runCatching { ArchiveFormat.read(bytes.copyOf(bytes.size-missing).inputStream()) {} }.isFailure)
        }
        bytes[bytes.size-8] = (bytes[bytes.size-8].toInt() xor 1).toByte()
        assertTrue(runCatching { ArchiveFormat.read(bytes.inputStream()) {} }.isFailure)
    }

    private fun importOld(text: String): ArchiveFormat.Legacy {
        val file = kotlin.io.path.createTempFile().toFile()
        return try {
            file.writeText(text)
            ArchiveFormat.readLegacy(file)
        } finally { file.delete() }
    }

    @Test fun damagedRowKeepsTheOtherDrivesAndCharges() {
        val other = trip.copy(distanceKm = 2.0)
        val json = JSONObject(TripStore.encode(TripStore.Data(listOf(trip, other), listOf(charge))))
        json.getJSONArray("trips").put(JSONObject())
        json.getJSONArray("charges").put(JSONObject().put("s", start + 1).put("e", start + 2).put("kwh", "NaN"))
        val result = importOld(json.toString())
        assertTrue(result.partial)
        assertEquals(listOf(trip, other), result.data.trips)
        assertEquals(listOf(charge), result.data.charges)
    }

    @Test fun aBrokenEmbeddedCheckpointCannotStopStartup() {
        val open = JSONObject().put("trip", JSONObject().put("s", start).put("ps", "bad"))
        val result = importOld(TripStore.encode(TripStore.Data(trips = listOf(trip), open = open)))
        assertTrue(result.partial)
        assertNull(result.data.open)
        assertEquals(listOf(trip), result.data.trips)
    }

    @Test fun unreadableFileGivesAnEmptyStartingPoint() {
        val result = importOld("incomplete")
        assertTrue(result.partial)
        assertEquals(TripStore.Data(), result.data)
        val directory = kotlin.io.path.createTempDirectory().toFile()
        try {
            assertEquals(result, ArchiveFormat.readLegacy(directory))
        } finally { directory.delete() }
    }

    @Test fun chargesWithTheSameStartKeepTheFirstEntryAndFlagTheSourceForRecovery() {
        val other = charge.copy(start = start - 100000)
        val data = TripStore.Data(charges = listOf(charge, charge.copy(cost = 1.0), other))
        val result = importOld(TripStore.encode(data))
        assertTrue(result.partial)
        assertEquals(listOf(charge, other), result.data.charges)
    }

    @Test fun chargingPlaceNameSurvivesBackupButStaysOutOfCsv() {
        val entry = charge.copy(detail = ChargeDetail(location = "Example garage"))
        val row = chargeRow.copy(payload = TripStore.encode(TripStore.Data(charges = listOf(entry))))
        val rows = mutableListOf<ArchiveFormat.Row>()
        ArchiveFormat.read(backup(listOf(row)).inputStream()) { rows.add(it) }
        assertEquals(entry, ArchiveFormat.legacy(rows.single().payload).charges.single())
        assertFalse(ArchiveFormat.csv(row).contains("Example garage"))
    }

    @Test fun portableRestoreStillRejectsDamagedPayloads() {
        val json = JSONObject(driveRow.payload)
        json.getJSONArray("trips").put(JSONObject())
        assertTrue(runCatching { ArchiveFormat.legacy(json.toString()) }.isFailure)
        assertTrue(runCatching { ArchiveFormat.legacy("{}") }.isFailure)
    }

    @Test fun noUnknownRecordTypesOrLocationPreferences() {
        val unknown = backup(listOf(driveRow.copy(kind="route")))
        assertTrue(runCatching { ArchiveFormat.read(unknown.inputStream()) {} }.isFailure)
        assertEquals(setOf("nova_trips","energyTrips","energyAux","solar-history","chargePricing"), ArchiveFormat.settings.keys)
    }

    @Test fun consistentCsvAndMissingPower() {
        val blank = driveRow.copy(payload=TripStore.encode(TripStore.Data(listOf(trip.copy(usedKwh=0.0,regenKwh=0.0)))))
        val rows = listOf(driveRow,chargeRow,blank,
            ArchiveFormat.Row("wake",start,"[[1800000000,1230,1170]]"),
            ArchiveFormat.Row("voltage",start,"1800000000000,1200,"),
            ArchiveFormat.Row("park",start,"1800000100000,100000,0.02"),
            ArchiveFormat.Row("solar",start,"[100,2]"))
        for (r in rows) assertEquals(ArchiveFormat.CSV.split(',').size,ArchiveFormat.csv(r).split(',').size)
        assertEquals("",ArchiveFormat.csv(blank).split(',')[4])
        assertEquals("8.55",ArchiveFormat.csv(chargeRow).split(',')[8])
        assertEquals("50.0",ArchiveFormat.csv(rows.last()).split(',')[13])
    }

    @Test fun mergeSolarDaysWithoutDoubleCountingOrAdoptingAStaleBaseline() {
        fun ledger(days: String) = SolarLedger.load("""{"at":0,"days":{$days},"hours":{}}""")
        val live = ledger(""""2026-12-27":0.8""")
        val backup = ledger(""""2026-12-26":1.2,"2026-12-27":0.4""")
        repeat(2) { live.mergeMissing(backup) }
        val result = live.snapshot(LocalDate.of(2026,12,27), SolarReport())
        assertEquals(2.0,result.days.values.sum(),0.001)
    }

    @Test fun weightedEfficiencyAndCapacity() {
        val month = EnergyPeriod("2026-01",250.0,150.0,30.0,45.0,null,1,0,null)
        assertEquals(0.2,month.efficiency!!,0.0001)
        assertNull(month.copy(measured=0.0).efficiency)
        assertNull(measuredCapacity(charge.copy(estimated=true)))
        assertNull(measuredCapacity(charge.copy(gapMs=5000)))
        assertEquals(100.0,measuredCapacity(charge)!!,0.001)
    }

    /** Where a charge was, what its kWh cost and how it was fed are in the stored row, and so in a backup. */
    @Test fun aChargeKeepsItsPlaceAndPrice() {
        val c = ChargeSession(1_000, 2_000, 5.0, takenKwh = 6.0, cost = 1.5,
            detail = ChargeDetail(source = ChargeSource.Public.name, input = ChargeInput.AC, home = false, homeSaid = true, rate = .25))
        val back = ArchiveFormat.legacy(TripStore.encode(TripStore.Data(charges = listOf(c)))).charges.single()
        assertEquals(listOf(ChargeSource.Public.name, ChargeInput.AC, false, true, .25), back.detail.run { listOf(source, input, home, homeSaid, rate) })
        assertEquals(c.cost!!, back.cost!!, 1e-9)
    }

    /** A restored rate becomes the home plan, rates written by the restore are read anew, and what is said of a finished charge is stored. */
    @Test fun restoreAndEditsReachTheArchive() {
        fun src(n: String) = java.io.File("src/main/java/org/oceanlive/nova/car/$n.kt").readText()
        val log = src("TripLog")
        assertTrue("adoptRate()" in log.substringAfter("restored.getAndSet(false)").substringBefore("if (clearAsked)"))
        assertTrue("sessions[c.start] = c" in log.substringAfter("ChargeRates.read(app).said(old").substringBefore("said.addAll(later)"))
        src("EnergyBackup").let { assertTrue(it.indexOf("ChargeRates.reread()") in 1 until it.indexOf("TripLog.restored.set(true)")) }
    }

    /** What the archive takes, a backup holds and a restore accepts is the same: one bad row would undo a whole restore. */
    @Test fun oneRuleForARecord() {
        fun row(t: Trip) = ArchiveFormat.Row("drive", t.start, TripStore.encode(TripStore.Data(listOf(t))))
        val bad = trip.copy(end = trip.start - 1)
        assertTrue(ArchiveFormat.sound(row(trip))); assertFalse(ArchiveFormat.sound(row(bad))); assertFalse("another start", ArchiveFormat.sound(row(trip).copy(stamp = 5)))
        assertFalse(ArchiveFormat.sound(ArchiveFormat.Row("park", 5, "x"))); assertTrue(ArchiveFormat.sound(ArchiveFormat.Row("park", 5, "65000,60000,0.1,5000")))
        val old = importOld(TripStore.encode(TripStore.Data(trips = listOf(trip, bad))))
        assertTrue("the old file is kept", old.partial); assertEquals(listOf(trip), old.data.trips)
    }

    /** Costs are bare numbers: two currencies never become one history. */
    @Test fun oneCurrency() {
        assertNotNull(ArchiveFormat.otherCurrency("USD", "CAD", true)); assertNotNull(ArchiveFormat.otherCurrency(null, "CAD", true)); assertNotNull(ArchiveFormat.otherCurrency(null, null, true))
        for ((theirs, mine, priced) in listOf(Triple("USD", "USD", true), Triple("USD", null, true), Triple(null, "CAD", false), Triple("USD", "CAD", false)))
            assertNull(ArchiveFormat.otherCurrency(theirs, mine, priced))
    }

    /** A park in the archive goes by its first start, whatever the clock does later; rows from before have none of their own. */
    @Test fun aParkKeepsItsStart() {
        val log = ParkLog(); log.update(100_000, 60_000, .1); log.update(165_000, 120_000, .2)
        assertEquals(listOf(40_000L), log.observations().map { it.start })
        val again = ParkLog().apply { restore(log.checkpoint()) }; assertEquals(log.observations(), again.observations())
        assertEquals(40_000L, ParkLog().apply { restore("100000,60000,0.1") }.observations().single().start)
    }

    /** No route goes before the history was read, and only a charge that ended here is told of. */
    @Test fun aHistoryThatIsntReadOrIsRestored() {
        fun src(n: String) = java.io.File("src/main/java/org/oceanlive/nova/$n.kt").readText()
        val log = src("car/TripLog")
        assertTrue("the trips are out first", log.indexOf("_trips.value = data.trips") in 1 until log.indexOf("complete = wasRead") && log.indexOf("restoreOpen(TripStore.withoutFinished") < log.indexOf("complete = wasRead"))
        assertTrue(log.indexOf("_trips.value = (drives.toList() + merged.trips)") in 1 until log.indexOf("if (!complete) { complete = true"))
        assertTrue("the drive that goes on is known first", log.indexOf("resumed = det.live()") in log.indexOf("restoreOpen(TripStore.withoutFinished") until log.indexOf("complete = wasRead"))
        assertEquals("both cleanups", 2, src("car/TripRoutes").split("current ?: TripLog.resumed").size - 1); assertTrue("if (live?.trip != true) resumed = null" in log)
        assertTrue("while (!TripLog.complete) delay" in src("car/TripRoutes")); assertFalse("TripLog.charges" in src("network/OceanNetwork"))
    }

    /** The start in the CSV is the measured time before the end, also after the clock was set back. */
    @Test fun aParkInTheCsv() {
        assertEquals("park,5000,65000", ArchiveFormat.csv(ArchiveFormat.Row("park", 90_000, "65000,60000,0.1,90000")).split(',').take(3).joinToString(","))
    }

    /** Any amount is in the currency here, also when only the cheap hours have a price. */
    @Test fun whatCountsAsAPrice() {
        assertFalse(ChargeRates().anyPrice)
        assertTrue(ChargeRates(peak = null, off = .12).let { !it.home.priced && it.anyPrice })
        assertTrue(ChargeRates(publicAc = .4).anyPrice); assertTrue(ChargeRates(fast = .6).anyPrice)
        // each of them alone; what isn't a number is no price
        assertTrue(ArchiveFormat.amounts(ChargeRates(peak = null, off = .12), null, -1f))
        assertTrue(ArchiveFormat.amounts(ChargeRates(), "3.65", -1f)); assertTrue(ArchiveFormat.amounts(ChargeRates(), null, .2f))
        assertFalse(ChargeRates(publicAc = -1.0, fast = Double.NaN).anyPrice); assertFalse(ArchiveFormat.amounts(ChargeRates(), null, Float.NaN))
        assertFalse(ArchiveFormat.amounts(ChargeRates(), null, Float.POSITIVE_INFINITY))
        // and none is used to price a charge
        assertEquals(ChargeRates(publicAc = .4), ChargeRates.decode(ChargeRates(publicAc = .4, fast = -1.0).json()))
        assertFalse(ChargeRates.decode(ChargeRates(peak = -1.0, off = -2.0).json()).anyPrice)
        for (gal in listOf(null, "", "abc", "NaN", "-1")) assertFalse(ArchiveFormat.amounts(ChargeRates(), gal, -1f))
    }

    @Test fun aReadingFromBeforeAClearIsNone() {
        val at = 1_800_000_000_000L; val state = V12UiState().copy(lastAt = at, lastVolts = 12.6)
        val cleared = AuxHistory(at); cleared.observe(at + 2_000, org.oceanlive.nova.link.Gear.P, state); assertTrue(cleared.snapshot(at + 2_000).points.isEmpty())
        // the clock was set back an hour right after: the next reading counts at once
        val back = at - 3_600_000L
        cleared.observe(back + 1_000, org.oceanlive.nova.link.Gear.P, state.copy(lastAt = back)); assertEquals(1, cleared.snapshot(back + 1_000).points.size)
        val before = AuxHistory(); before.observe(at + 2_000, org.oceanlive.nova.link.Gear.P, state); assertEquals(1, before.snapshot(at + 2_000).points.size)
    }

    /** A steady 12 V battery after the clock was set back: the next reading comes out at once, not when the clock has caught up. */
    @Test fun theGuardAfterAClockSetBack() {
        val at = 1_800_000_000_000L
        assertTrue(Battery12VGuard.due(null, at)); assertFalse(Battery12VGuard.due(at, at + 2_000)); assertTrue(Battery12VGuard.due(at, at + 30_000))
        assertTrue(Battery12VGuard.due(at, at - 3_600_000))
    }

    /** What was there before a clear stays out of the archive by which it is, never by its time. */
    @Test fun aClearAndTheArchive() {
        fun src(n: String) = java.io.File("src/main/java/org/oceanlive/nova/$n.kt").readText()
        val b = src("car/EnergyBackup"); val capture = b.substringAfter("private fun capture(")
        assertTrue(capture.indexOf("clears.get()") in 1 until capture.indexOf("wakes(c)"))
        assertTrue("if (clears.get() != round) return@write" in capture); assertFalse("currentTimeMillis" in b.substringAfter("fun clearing(").substringBefore("fun tick("))
        val log = src("car/TripLog"); assertTrue(log.indexOf("auxPrefs.edit().remove(\"history\")") in 1 until log.indexOf("EnergyBackup.clearing(app)"))
    }
}
