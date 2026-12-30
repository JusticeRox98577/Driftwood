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

    @Test fun damagedLegacyFileCannotBeRetired() {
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
}
