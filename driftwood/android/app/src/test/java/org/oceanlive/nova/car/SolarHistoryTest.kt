package org.oceanlive.nova.car

import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test
import org.oceanlive.nova.ui.solarBins

class SolarHistoryTest {
    private val date = LocalDate.of(2026,12,28)
    private var ledger = SolarLedger()
    private fun sample(minutes: Long, power: Int?, wh: Int?) {
        val at = date.atStartOfDay().plusMinutes(minutes)
        val wall = at.toInstant(ZoneOffset.UTC).toEpochMilli()
        ledger.add(at,wall,SolarBridge.parse(wall,power,wh))
    }
    private fun report(day: LocalDate=date) = ledger.snapshot(day,SolarReport())

    @Test fun sleepAndRestartRecoverCounterButLeaveMissingHoursBlank() {
        sample(480,140,12000)
        assertTrue(report().days.isEmpty())
        ledger = SolarLedger.load(ledger.encode())
        sample(720,220,12600)
        assertEquals(.6,report().days.getValue(date),1e-8)
        assertEquals(setOf(8,12),report().hours.keys)
        assertEquals(720 to 220.0,report().peak)
        sample(721,0,12600)
        assertEquals(110.0,report().hours.getValue(12),0.0)
        assertNull(report().watts)
        assertEquals(12.6,report().lifetimeKwh!!,0.0)
    }

    @Test fun midnightAndResetNeverAssignAnUnknownInterval() {
        sample(840,200,1000)
        sample(850,150,1010)
        sample(860,10,3)
        sample(870,0,3)
        sample(1920,50,123)
        assertNull(report(date.plusDays(1)).days[date.plusDays(1)])
        sample(1930,60,133)
        val next = report(date.plusDays(1))
        assertEquals(.01,next.days.getValue(date),1e-7)
        assertEquals(.01,next.days.getValue(date.plusDays(1)),1e-7)
        assertEquals(200.0,next.recordW!!,0.0)
        assertEquals(60.0,next.peak!!.second,0.0)
    }

    @Test fun typicalIsMeanOfObservedDayAveragesExcludingToday() {
        sample(-4320,0,100)
        sample(-2880,60,140)
        assertTrue(report().typical.isEmpty())
        sample(-1440,120,150)
        sample(-1439,240,153)
        sample(0,600,900)
        ledger = SolarLedger.load(ledger.encode())
        assertEquals(80.0,report().typical.getValue(0),1e-8)
        assertNull(report().typical[1])
        assertTrue(report(date.plusDays(32)).typical.isEmpty())
    }

    @Test fun savesSeldomAndLessInTheDark() {
        fun hour(power: Int): Int {
            ledger = SolarLedger()
            return (0..119).count { i ->
                sample(i/2L,power,1000+if (power>0) i else 0)
                ledger.checkpoint(i*30000L)!=null
            }
        }
        assertEquals(6,hour(120))
        assertEquals(1,hour(0))
        assertNull(ledger.checkpoint(99999999L).let { ledger.checkpoint(999999999L) })   // nothing new
    }

    @Test fun aWrongClockAfterABootErasesNothingAndAddsNoDays() {
        for (day in 10L downTo 1) for (h in 9L..12) sample(-day*1440+h*60,120,(100000+(10-day)*500+h*50).toInt())
        val before = report()
        ledger = SolarLedger.load(ledger.encode())
        val old = LocalDate.of(2018,1,1).atStartOfDay()
        for (i in 0L..2) ledger.add(old.plusMinutes(i),old.plusMinutes(i).toInstant(ZoneOffset.UTC).toEpochMilli(),SolarBridge.parse(1,90,200000))
        sample(-5*1440L,90,200001)      // days behind
        assertEquals(before.days,report().days)
        assertEquals(before.typical,report().typical)
        sample(90*1440L,90,200002)      // ahead for one reading
        assertEquals(before.days,report().days)
        assertEquals(before.typical.keys,report().typical.keys)
        for (i in 0L..70) sample(600+i,100,(200100+i).toInt())    // right again, for over an hour
        assertTrue(report().days.getValue(date)>0)
    }

    @Test fun recordedZeroAndMissingAreDifferent() {
        sample(0,0,52)
        sample(1,0,52)
        val bins = solarBins(report().days,date,7)
        assertEquals(7,bins.size)
        assertNull(bins[5].second)
        assertEquals(0.0,bins.last().second!!,0.0)
        assertTrue(SolarLedger.load("damaged").snapshot(date,SolarReport()).empty)
    }

    @Test fun clearRemovesRecordedSolarFromScreenAndStorage() {
        val context = org.oceanlive.nova.ui.KeptSettings(android.content.ContextWrapper(null))
        val store = context.getSharedPreferences("solar-history", 0)
        sample(480, 120, 1000)
        sample(490, 140, 1020)
        store.edit().putString("v1", ledger.encode()).apply()
        SolarHistory.latest.value = report()
        assertTrue(SolarHistory.latest.value.days.isNotEmpty())

        SolarHistory.clear(context)

        assertFalse(store.contains("v1"))
        assertEquals(SolarReport(), SolarHistory.latest.value)
        val restarted = SolarLedger.load(store.getString("v1", null))
        val fresh = restarted.snapshot(date, SolarBridge.parse(1000L, 150, 1040))
        assertTrue(fresh.days.isEmpty())
        assertTrue(fresh.hours.isEmpty())
        assertEquals(1.04, fresh.lifetimeKwh!!, 1e-8)
    }
}
