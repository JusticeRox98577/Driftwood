package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.StockClimate.Vent
import org.oceanlive.nova.icc.StockClimate.VentAt

/** What the car's answers mean on the stock climate page, and that an old or missing one means nothing. */
class StockReadingsTest {
    private fun one(name: String, raw: String?) = StockClimateReader.decode { if (it == "FISKER_BUS1_$name") raw else null }

    @Test fun everyNameIsReadableAndABatchFits() {
        for (n in StockClimateReader.FAST + StockClimateReader.SLOW + StockClimateReader.AIRBAG) {
            val p = VhalProps.byName[n]
            assertTrue(n, p != null && VhalBridge.readable(p) && p.global)
        }
        assertEquals(16, StockClimateReader.FAST.toSet().size)
        assertEquals(9, StockClimateReader.SLOW.toSet().size)
        assertEquals(16, VhalBridge.batchCommands(StockClimateReader.FAST.map { VhalProps.byName.getValue(it) })!!.size)
        assertEquals(557847233, VhalProps.byName.getValue(StockClimateReader.AIRBAG).id)
        assertFalse(VhalBridge.WriteRules.writable(VhalProps.byName.getValue(StockClimateReader.AIRBAG)))
    }

    @Test fun nothingReadIsNothingKnown() = assertEquals(StockClimate.Readings(), StockClimateReader.decode { null })

    @Test fun onAndOff() {
        val power = { r: String? -> one("ECC_ICCSYSSWTCMDFB", r).power }
        val sync = { r: String? -> one("ECC_SYNCSTS", r).sync }
        for (f in listOf(power, sync)) {
            assertEquals(true, f("1")); assertEquals(false, f("0")); assertEquals(false, f("2")); assertEquals(false, f("7"))
            assertNull(f(null)); assertNull(f("")); assertNull(f("on"))
        }
        val bits = mapOf<String, (StockClimate.Readings) -> Boolean?>("ECC_ACSTS" to { it.ac }, "ECC_AUTOSTS" to { it.auto },
            "ECC_MAXFRNTDEFRST" to { it.frontDefrost }, "BCM_REDEFRSTHEATGCMD" to { it.rearDefrost }, "BCM_HEATEDSTEERWHLST" to { it.wheel })
        for ((n, get) in bits) {
            assertEquals(n, true, get(one(n, "1"))); assertEquals(n, false, get(one(n, "0")))
            assertNull(n, get(one(n, "3"))); assertNull(n, get(one(n, null)))
        }
        // recirculation: 0 is recirculating, 1 outside air
        assertEquals(listOf(true, false, null, null), listOf("0", "1", "3", null).map { one("ECC_CIRCSTS", it).recirc })
    }

    @Test fun numbers() {
        for (m in 0..5) assertEquals(m, one("ECC_DRVRAIROUTLMOD", "$m").airflow)
        assertNull(one("ECC_DRVRAIROUTLMOD", "6").airflow); assertNull(one("ECC_DRVRAIROUTLMOD", "-1").airflow)
        for (f in 0..7) assertEquals(f, one("ECC_WINDSPDSTS", "$f").fan)
        assertNull(one("ECC_WINDSPDSTS", "15").fan)
        assertEquals(17.5, one("ECC_DRVRTSETSTS", "17.5").driverC!!, 0.0)
        assertEquals(32.5, one("ECC_PASSTSETSTS", "32.5").passengerC!!, 0.0)
        assertNull(one("ECC_PASSTSETSTS", "127.5").passengerC); assertNull(one("ECC_DRVRTSETSTS", "NaN").driverC)
    }

    @Test fun seatsAreLevelsFromTheCarsCodes() {
        val seats = mapOf<String, (StockClimate.Readings) -> Int?>("DSMC_DRVRSEATHEATGSTS" to { it.driverSeat }, "PSM_PASSSEATHEATGSTS" to { it.passengerSeat },
            "DSMC_REARLESEATHEATGSTS" to { it.rearLeftSeat }, "DSMC_REARRISEATHEATGSTS" to { it.rearRightSeat })
        for ((n, get) in seats)
            assertEquals(n, listOf(null, 3, 2, 1, 0, null, null, null), (0..7).map { get(one(n, "$it")) })
    }

    @Test fun theRearPanel() {
        assertEquals(true, one("RAC_REOPERPANLOCKSTS", "0").rearLocked)
        assertEquals(false, one("RAC_REOPERPANLOCKSTS", "1").rearLocked)
        for (r in listOf("2", "3", null)) assertNull(one("RAC_REOPERPANLOCKSTS", r).rearLocked)
    }

    @Test fun vents() {
        fun at(y: String?, x: String?) = StockClimateReader.ventOf(y, x)
        assertEquals(VentAt(-95, 95, false), at("11", "1"))
        assertEquals(VentAt(0, 0, false), at("6", "6"))
        assertEquals(VentAt(null, 0, true), at("6", "12"))
        assertEquals(VentAt(20, null, false), at(null, "7"))
        assertEquals(VentAt(null, -20, null), at("5", "0"))                     // left-right not a code: not known, so not "open" either
        assertNull(at(null, null)); assertNull(at("0", "13"))
        // each vent from its own two readings
        for (v in Vent.entries) {
            val r = StockClimateReader.decode { n -> when (n) { v.control.upDownStatus -> "1"; v.control.leftRightStatus -> "11"; else -> null } }
            assertEquals(mapOf(v to VentAt(95, -95, false)), r.vents)
        }
    }

    /** 1 and 2 only: a wrong airbag mark is worse than none. */
    @Test fun theAirbagsEightValues() {
        assertEquals(listOf(null, false, true, null, null, null, null, null), (0..7).map { StockClimateReader.airbagOf("$it") })
        for (r in listOf(null, "", "1.5", "-1", "255", "OK")) assertNull("$r", StockClimateReader.airbagOf(r))
    }

    // ---- the loop ----

    private var now = 100_000L
    private val asked = mutableListOf<List<String>>()
    private val car = HashMap<String, String>()
    private var up = true
    private val told = mutableListOf<Map<String, String?>>()
    private fun reader() = StockClimateReader(
        readBatch = { ps ->
            asked += ps.map { it.name }
            ps.map { p -> if (!up) VhalBridge.Result.Err(VhalBridge.NOT_AVAILABLE) else car[p.name]?.let { VhalBridge.Result.Ok(it) } ?: VhalBridge.Result.Err("no") }
        },
        now = { now }, launch = { }, sleep = { }, heard = { told += it },
    )
    private val power = ClimateControl.StockControl.POWER.status
    private val lock = ClimateControl.StockControl.REAR_LOCK.status

    @Test fun thePageEveryTwoSecondsTheVentsEveryFour() {
        val r = reader()
        r.page()
        val seen = mutableListOf<String>()
        repeat(4) {
            asked.clear(); assertEquals(2_000L, r.look()); now += 2_000
            seen += asked.joinToString("+") { if (it == StockClimateReader.FAST) "fast" else if (it == StockClimateReader.SLOW) "slow" else "?" }
        }
        assertEquals(listOf("fast+slow", "fast", "fast+slow", "fast"), seen)
        asked.clear(); r.look(); r.look()
        assertEquals("not twice at one time", 2, asked.size)
    }

    /** What each request brought is told by name, also what didn't come: that decides which controls the car has. */
    @Test fun whatCameIsTold() {
        val r = reader(); car[power] = "1"; r.page(); r.look()
        assertEquals(listOf(StockClimateReader.FAST.toSet(), StockClimateReader.SLOW.toSet()), told.map { it.keys }); assertEquals("1", told[0][power]); assertNull(told[1][lock])
        up = false; now += 2_000; r.look(); assertTrue(told.last().values.all { it == null })
    }

    @Test fun anOldReadingIsGone() {
        val r = reader()
        r.page()
        car[power] = "1"; car[lock] = "0"
        r.look()
        assertEquals(true, r.readings.value.power); assertEquals(true, r.readings.value.rearLocked)
        up = false                                                              // the bridge stops answering
        now += 9_000; r.look(); assertEquals(true, r.readings.value.power)
        now += 1_500; r.look(); assertEquals(StockClimate.Readings(), r.readings.value)
        up = true; car[power] = "2"
        now += 2_000; r.look(); assertEquals(false, r.readings.value.power)
    }

    @Test fun backAfterAWhileNothingOldIsShown() {
        val r = reader()
        car[power] = "1"
        r.page().close()                                                        // (no loop runs here: looks are made by hand)
        val again = r.page(); r.look(); again.close()
        assertEquals(true, r.readings.value.power)
        now += 60_000
        r.page()
        assertNull(r.readings.value.power)
    }

    @Test fun theAirbagHasItsOwnPace() {
        val r = reader()
        car[StockClimateReader.AIRBAG] = "1"
        val mark = r.mark()
        r.look()
        assertEquals(listOf(listOf(StockClimateReader.AIRBAG)), asked)          // nothing of the climate page
        assertEquals(false, r.airbag.value)
        now += 2_000; r.look(); assertEquals(1, asked.size)
        up = false
        now += 8_000; r.look(); assertEquals(2, asked.size); assertEquals(false, r.airbag.value)
        now += 15_001; r.look(); assertNull(r.airbag.value)                    // 25 s without an answer
        up = true; car[StockClimateReader.AIRBAG] = "2"
        now += 10_000; r.look(); assertEquals(true, r.airbag.value)
        mark.close(); assertNull(r.airbag.value)                                // nobody would notice it getting old
    }

    @Test fun aPressIsReadBackSoon() {
        val r = reader()
        r.page(); r.look(); now += 700
        asked.clear(); r.look(); assertEquals(emptyList<List<String>>(), asked)
        r.soon(); r.look()
        assertEquals(listOf(StockClimateReader.FAST, StockClimateReader.SLOW), asked)
    }

    @Test fun nobodyWatchingNothingIsRead() {
        val r = reader()
        r.look()
        val p = r.page(); p.close(); p.close()                                  // closing twice counts once
        r.look()
        assertEquals(emptyList<List<String>>(), asked)
    }

    @Test fun theLoopEndsWithItsLastWatcher() {
        val jobs = ArrayDeque<Runnable>()
        var looks = 0
        lateinit var handle: AutoCloseable
        val r = StockClimateReader({ ps -> looks++; ps.map { VhalBridge.Result.Err("no") } }, { now }, { jobs += it }, { now += it; if (looks >= 3) handle.close() })
        handle = r.page()
        assertTrue(r.isRunning)
        jobs.removeFirst().run()
        assertFalse(r.isRunning)
        assertEquals(0, jobs.size)
        r.page()
        assertEquals("a new watcher starts it again", 1, jobs.size)
    }

    // ---- previews ----

    @Test fun aPreviewIsShownInsteadOfTheCar() {
        StockClimate.clock = { now }
        val shown = StockClimate.Readings(power = true, driverC = 21.0)
        val none = StockClimate.Offers(power = false, sync = false, rearLeft = false, rearRight = false, rearLock = false)
        StockClimate.setForPreview(shown, airbag = false, offers = none)
        assertTrue(StockClimate.previewing)
        assertEquals(shown, StockClimate.readings.value); assertEquals(false, StockClimate.airbag.value); assertEquals(none, StockClimate.offers.value)
        StockClimate.setForPreview(shown.copy(rearLeftSeat = 0)); assertEquals("what the readings say", StockClimate.Offers.FIRST.copy(rearLeft = true), StockClimate.offers.value)
        StockClimate.setForPreview(null)
        assertFalse(StockClimate.previewing); assertNull(StockClimate.readings.value.power); assertNull(StockClimate.airbag.value)
        assertEquals(StockClimate.Offers.FIRST, StockClimate.offers.value)
    }
}
