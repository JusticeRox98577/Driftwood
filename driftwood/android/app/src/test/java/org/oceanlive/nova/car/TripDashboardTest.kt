package org.oceanlive.nova.car

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class TripDashboardTest {
    val zone = ZoneId.of("America/New_York")
    val today = LocalDate.of(2026,3,11)
    fun drive(age:Long, km:Double = 20.0, kwh:Double = 4.0):Trip {
        val t=today.minusDays(age).atStartOfDay(zone).toInstant().toEpochMilli()
        return Trip(t,t+1800000,km,true,kwh,if(kwh>0)1.0 else 0.0)
    }
    @Test fun calendarDaysIncludeZerosAcrossDst() {
        val w=tripWindow(listOf(drive(0),drive(6),drive(7)),today,zone,"7 days")
        assertEquals(7,w.buckets.size)
        assertEquals(5,w.buckets.count { it.km==0.0 })
        assertEquals(40.0,w.stats.km,.001)
        assertEquals(.15,w.stats.efficiency!!,.001)
        assertEquals(25.0,w.stats.recovery!!,.001)
    }
    @Test fun longPeriodsKeepAllDistance() {
        val w=tripWindow((0..400).map {drive(it.toLong())},today,zone,"365 days")
        assertTrue(w.monthly)
        assertEquals(365*20.0,w.buckets.sumOf { it.km },.001)
        assertEquals(7300.0,annualKm(w.stats.drives,today,zone)!!,.001)
        assertNull(annualKm(listOf(drive(1)),today,zone))
    }
    @Test fun aFullHistoryStartsWhereItsRecordsDo() {
        val all=(0 until 500).map { drive((it/5).toLong()) }
        val kept=keptSince(all.map { it.start },TripStore.MAX_TRIPS,zone)
        assertEquals(today.minusDays(99),kept)
        assertNull(keptSince(all.drop(1).map { it.start },TripStore.MAX_TRIPS,zone))
        val year=tripWindow(all,today,zone,"365 days",keptSince=kept)
        assertEquals(kept,year.from)
        assertEquals(100L,year.days)
        assertEquals(500,year.stats.drives.size)
        assertEquals(7L,tripWindow(all,today,zone,"7 days",keptSince=kept).days)
        assertEquals(kept,chargeDays(emptyList(),"365 days",today,zone,kept).first)
        assertEquals(today.minusDays(6),chargeDays(emptyList(),"7 days",today,zone,kept).first)
    }
    @Test fun independentMetersAndInclusiveEnd() {
        val start=drive(3).start+1
        val m=TripMeter("1","Road trip",start,today.minusDays(1))
        assertEquals(m,readMeters(saveMeters(listOf(m)),0,0).single())
        assertEquals(start,readMeters(null,start,0)[0].start)
        val w=tripWindow((0..5).map { drive(it.toLong()) },today,zone,"1",meter=m)
        assertEquals(2,w.stats.drives.size)
        assertEquals(3L,w.days)
        assertTrue(tripWindow(w.stats.drives,today,zone,"Since charge").stats.drives.isEmpty())
    }
    @Test fun missingPowerCannotCreateFalseSavings() {
        val s=DriveStats(listOf(drive(1),drive(2,kwh=0.0)))
        // the energy of the measured drive, over its own distance only
        assertEquals(3.0,s.net!!,.001)
        assertEquals(.15,s.efficiency!!,.001)
        assertEquals(40.0,s.km,.01)
        assertEquals(20.0,s.measuredKm,.01)
        assertEquals(1,s.measured.size)
        assertNull(DriveStats(listOf(drive(2,kwh=0.0))).net)
        assertEquals(4.0,FuelComparison(30.0,4.0).cost(30*1.609344),.001)
    }
}
