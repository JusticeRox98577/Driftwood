package org.oceanlive.nova.car

import org.junit.Test
import org.junit.Assert.*
import org.oceanlive.nova.icc.VhalProps
import java.time.*

class EnergyChargingTest {
    @Test fun chargingCodesOverridePowerAndPersistWithoutChangingManualPrices() {
        assertEquals(ChargeInput.AC, ChargeInput.reported(2,4))
        assertEquals(ChargeInput.DC, ChargeInput.reported(3,1))
        assertEquals(ChargeInput.AC, ChargeInput.reported(null,4))
        assertNull(ChargeInput.reported(2,1))
        assertNull(ChargeInput.reported(null,2))
        val recorder = ChargeRecorder()
        recorder.add(TripSample(0,chargeStatus=3))
        recorder.add(TripSample(1000))
        val restored = ChargeRecorder().apply { restore(recorder.checkpoint()) }
        val dc = ChargeSession(0,3600000,5.0,peakKw=6.0,detail=restored.snapshot())
        val saved = TripStore.decode(TripStore.encode(TripStore.Data(charges=listOf(dc)))).charges.single()
        assertTrue(saved.dc)
        val ac = saved.copy(peakKw=14.0,detail=ChargeDetail(input=ChargeInput.AC))
        assertFalse(ac.dc)
        val rates=ChargeRates(publicAc=.2,fast=.5,ac=ChargeSource.Public)
        assertEquals(2.5,rates.recorded(saved).cost)
        assertEquals(1.0,rates.recorded(ac).cost)
        val paid=dc.copy(cost=7.0,detail=dc.detail.copy(paid=true))
        assertEquals(paid,rates.recorded(paid))
        assertTrue(ac.copy(detail=ChargeDetail()).dc)
    }
    @Test fun savedPricingAndCorrectionsSurviveReload() {
        val charge=ChargeSession(0L,3600000L,9.0,takenKwh=10.0,peakKw=7.5)
        val rates=ChargeRates(.3,.15,.4,.5,ac=ChargeSource.Public)
        val priced=rates.priced(charge)
        assertEquals(4.0,priced.cost)
        val free=priced.copy(cost=0.0,detail=priced.detail.copy(location="Library",paid=true))
        val loaded=TripStore.decode(TripStore.encode(TripStore.Data(charges=listOf(free)))).charges.single()
        assertEquals(free,loaded)
        assertEquals("Public",loaded.detail.source)
        assertEquals(5.0,rates.priced(charge.copy(peakKw=75.0)).cost)
        assertNull(ChargeRates().priced(charge).cost)
    }
    @Test fun feedProperties() {
        assertEquals(listOf(559940007,559940009,559940010,559940008,559940011),
            ChargeUse.entries.map { VhalProps.byName.getValue(it.property).id })
        assertTrue(ChargeFeed.parse(ChargeUse.entries.associate { it.property to "NaN" }).isEmpty())
    }
    @Test fun recorderAndHistory() {
        var d = TripDetector(100.0)
        fun feed(i: Int, count: Double) {
            d.feed(TripSample(100000L+i*5000L,charging=true,powerKw=36.0,soc=50.0+i,
                chargeReadings=mapOf("Climate" to count, "Conditioning" to count*2, "temp" to 20.0+i)))
        }
        feed(0,20.0)
        feed(1,20.1)
        val j=d.openToJson()
        d=TripDetector(100.0)
        d.restoreOpen(j,106000)
        feed(2,0.0)
        feed(3,.1)
        feed(4,.2)
        val c=d.live()!!.session!!
        assertEquals(.3,c.detail.deltas.getValue("Climate"),.00001)
        assertEquals(.6,c.detail.deltas.getValue("Conditioning"),.00001)
        assertEquals(5,c.detail.powerBySoc.size)
        assertEquals(20.0,c.detail.firstC)
        assertEquals(24.0,c.detail.lastC)
        var completed: ChargeSession? = null
        d.onCharge={completed=it}
        d.closeAll(130000)
        val saved=TripStore.decode(TripStore.encode(TripStore.Data(charges=listOf(completed!!))))
        assertEquals(c.detail,saved.charges.single().detail)
    }
    @Test fun aPriceTheDriverSetSurvivesTheChargeGoingOn() {
        val h=3600000L
        val rates=ChargeRates(.30,.10,.40,.50,ac=ChargeSource.Home)
        val first=ChargeSession(0,h,10.0,peakKw=7.0,takenKwh=11.0,cost=2.0,detail=ChargeDetail(source="Public",paid=true,manual=true,location="Library"))
        val more=ChargeSession(h,3*h,11.0,estimated=true,unseen=true,cost=9.0)
        val paid=rates.recorded(TripDetector.joined(first,more,.2))
        assertEquals(2.0,paid.cost!!,0.0)
        assertEquals(first.detail,paid.detail)
        assertEquals(21.0,paid.addedKwh,0.0)
        // a rate goes on for what was added; twice, as a charge may be cut off more than once
        val rated=first.copy(detail=first.detail.copy(paid=false))
        val twice=rates.recorded(TripDetector.joined(TripDetector.joined(rated,more,.2),more,.2))
        assertEquals("Public",twice.detail.source)
        assertTrue(twice.cost!!>4.0)
        assertEquals(4.0,TripDetector.joined(rated,more,.2).cost!!,1e-9)
        // never touched: priced again as a whole
        val auto=rates.recorded(TripDetector.joined(rates.priced(first.copy(detail=ChargeDetail())),more,.2))
        assertEquals("Home",auto.detail.source)
        val saved=TripStore.decode(TripStore.encode(TripStore.Data(charges=listOf(first)))).charges.single()
        assertTrue(saved.detail.paid && saved.detail.manual)
    }
    @Test fun anEditMadeBeforeTheSessionGrewStillCounts() {
        val opened=ChargeSession(0,100,10.0,cost=1.0,detail=ChargeDetail(mapOf("Climate" to .1)))
        val grown=opened.copy(end=900,addedKwh=20.0,cost=3.0,detail=ChargeDetail(mapOf("Climate" to .5)))
        val place=grown.withEdit(opened.copy(detail=opened.detail.copy(location="Home")))
        assertEquals(grown.copy(detail=grown.detail.copy(location="Home")),place)
        val rate=grown.withEdit(opened.copy(cost=2.5,detail=opened.detail.copy(manual=true)))
        assertEquals(5.0,rate.cost!!,1e-9)
        assertEquals(.5,rate.detail.deltas.getValue("Climate"),0.0)
        assertEquals(2.5,grown.withEdit(opened.copy(cost=2.5,detail=opened.detail.copy(paid=true,manual=true))).cost!!,0.0)
    }
    @Test fun estimatedSessionsCountInTotalsButNotInEfficiency() {
        val measured=ChargeSession(10,100,8.0,takenKwh=10.0,cost=3.0)
        val s=ChargingStats(listOf(measured,ChargeSession(200,300,30.0,estimated=true,unseen=true)))
        assertEquals(38.0,s.added,0.0)
        assertEquals(1,s.estimated)
        assertEquals(80.0,s.efficiency!!,1e-9)
        // the cost and the rate cover the priced one, and it says so
        assertEquals(3.0,s.cost!!,0.0)
        assertEquals(.3,s.meanRate!!,1e-9)
        assertFalse(s.allPriced)
    }
    @Test fun timeWithoutPowerReadingsKeepsAChargeOutOfHealthAndEfficiency() {
        fun charge(gapS: Int, restart: Boolean=false): ChargeSession {
            var out: ChargeSession?=null
            var d=TripDetector(100.0)
            for (t in 0..1440 step 2) {
                if (t in 300 until 300+gapS) continue
                if (restart && t==600) { val j=d.openToJson(); d=TripDetector(100.0); d.restoreOpen(j,1000000L+t*1000L+40000) }
                if (restart && t in 600..640) continue
                d.onCharge={ out=it }
                d.feed(TripSample(1000000L+t*1000L,charging=true,powerKw=100.0,soc=20+t/36.0))
            }
            d.closeAll(3000000L)
            return TripStore.decode(TripStore.encode(TripStore.Data(charges=listOf(out!!)))).charges.single()
        }
        val whole=charge(0)
        assertEquals(0L,whole.gapMs)
        assertEquals(100.0,capacityEstimate(listOf(whole,whole),100.0)!!.percent,.5)
        for (c in listOf(charge(300),charge(0,restart=true))) {
            assertTrue(c.gapMs>=30000)
            assertNull(capacityEstimate(listOf(c,c),100.0))
            assertNull(c.copy(takenKwh=50.0).supplied)
        }
    }
    @Test fun midnightPricing() {
        val r=ChargeRates(.30,.10,.40,.50,1380,360,ChargeSource.Home)
        assertEquals(r,ChargeRates.decode(r.json()))
        val h=3600000L
        assertEquals(.20,r.rate(ChargeSource.Home,22*h,24*h,ZoneOffset.UTC)!!,.0001)
        assertEquals(.10,r.rate(ChargeSource.Home,23*h,28*h,ZoneOffset.UTC)!!,.0001)
        assertEquals(.40,r.rate(ChargeSource.Public,0,h))
        assertNull(r.rate(null,0,h))
    }
    @Test fun excludeUnmatchedAndImpossiblePairs() {
        val base=ChargeSession(10,100,8.0,takenKwh=10.0)
        val stats=ChargingStats(listOf(base,base.copy(takenKwh=null),base.copy(takenKwh=4.0),base.copy(estimated=true)))
        assertEquals(80.0,stats.efficiency)
        assertEquals(1,stats.matched.size)
        assertNull(stats.cost)
    }
    /** The mode comes with some samples only: a status that contradicts it doesn't win on the next one, which has none. */
    @Test fun anOlderStatusDoesNotOutweighTheModeReadAfterIt() {
        val r = ChargeRecorder()
        r.add(TripSample(at=0, chargeStatus=3, chargeReadings=mapOf("mode" to 4.0)))
        r.add(TripSample(at=1000, chargeStatus=3))
        assertNull(r.snapshot().input)
        r.add(TripSample(at=2000, chargeStatus=2))
        assertEquals(ChargeInput.AC, r.snapshot().input)
    }
    /** What the car said about a session without a peak power: in one column of the chart, not in two. */
    @Test fun everySessionIsInOneColumn() {
        val day=java.time.LocalDate.of(2027,1,1); val at=day.atTime(12,0).toInstant(ZoneOffset.UTC).toEpochMilli()
        fun one(input: ChargeInput?, kw: Double = 0.0)=org.oceanlive.nova.ui.chargingBins(day,day,ZoneOffset.UTC,
            listOf(ChargeSession(at,at+3600000,5.0,peakKw=kw,cost=3.0,detail=ChargeDetail(input=input))),false,"Energy").single()
        one(ChargeInput.DC).let { assertEquals(listOf(0.0,5.0,0.0),listOf(it.ac,it.dc,it.unknown)); assertEquals(5.0,it.value!!,.0) }
        one(ChargeInput.AC).let { assertEquals(listOf(5.0,0.0,0.0),listOf(it.ac,it.dc,it.unknown)) }
        one(null).let { assertEquals(listOf(0.0,0.0,5.0),listOf(it.ac,it.dc,it.unknown)) }
        one(null,50.0).let { assertEquals(listOf(0.0,5.0,0.0),listOf(it.ac,it.dc,it.unknown)) }
    }

    /** What is still to come, also where the car's own count of the energy left isn't to be trusted. */
    @Test fun theRestToTheLimit() {
        assertEquals(15.0, org.oceanlive.nova.ui.toLimitKwh(65.0, 80.0, null, 100.0)!!, 1e-9); assertEquals(15.0, org.oceanlive.nova.ui.toLimitKwh(60.0, 75.0, 60.0, 100.0)!!, 1e-9)
        assertEquals(0.0, org.oceanlive.nova.ui.toLimitKwh(80.0, 80.0, null, 100.0)!!, 1e-9); assertEquals("empty", 80.0, org.oceanlive.nova.ui.toLimitKwh(0.0, 80.0, 0.0, 100.0)!!, 1e-9)
        for ((level, limit) in listOf(null to 80.0, 65.0 to null, 85.0 to 80.0, -1.0 to 80.0)) assertNull(org.oceanlive.nova.ui.toLimitKwh(level, limit, null, 100.0))
    }

    /** What a charge still costs has the part that gets lost on the way in it: this charge's own, the earlier ones', or the usual one. */
    @Test fun whatIsPaidForAndDoesntArrive() {
        fun share(added: Double, taken: Double?, percent: Double? = null, fast: Boolean = false) = org.oceanlive.nova.ui.chargeShare(ChargeSession(0, 1, added, takenKwh = taken), percent, fast)
        assertEquals(.9, share(9.0, 10.0, 80.0), 1e-9); assertEquals("too little to tell yet", .8, share(.5, 1.0, 80.0), 1e-9)
        assertEquals(.9, share(5.0, null), 1e-9); assertEquals(.95, share(5.0, null, fast = true), 1e-9); assertEquals("no such reading", .9, share(10.0, 30.0), 1e-9)
        assertEquals(.9, org.oceanlive.nova.ui.chargeShare(null, null, false), 1e-9)
        assertEquals("no such reading, but earlier ones", .88, share(10.0, 30.0, 88.0), 1e-9)
        assertEquals("a part wasn't read", .88, org.oceanlive.nova.ui.chargeShare(ChargeSession(0, 1_000, 7.5, takenKwh = 10.0, gapMs = 200), 88.0, false), 1e-9)
    }

    /** The average goes on ahead of a charge that runs, to its limit at most; one that ended has nothing ahead. */
    @Test fun theCurveLooksAhead() {
        val now = listOf(65.0 to 4.6, 66.0 to 4.8, 67.0 to 5.3); val before = mapOf(64.0 to 5.0, 65.0 to 5.4, 66.0 to 5.3, 70.0 to 5.2, 80.0 to 5.0, 81.0 to 4.0)
        val all = org.oceanlive.nova.ui.curvePoints(now, before, 80.0)
        assertEquals(listOf(65.0, 66.0, 67.0, 70.0, 80.0), all.map { it.at }); assertEquals(listOf(4.6, 4.8, 5.3, null, null), all.map { it.now }); assertEquals(listOf(5.4, 5.3, null, 5.2, 5.0), all.map { it.usual })
        assertEquals(3, org.oceanlive.nova.ui.curvePoints(now, before, null).size); assertEquals("one alone, at the limit", 3, org.oceanlive.nova.ui.curvePoints(now, mapOf(80.0 to 5.0), 80.0).size); assertEquals("none before", 3, org.oceanlive.nova.ui.curvePoints(now, emptyMap(), 80.0).size)
    }
}
