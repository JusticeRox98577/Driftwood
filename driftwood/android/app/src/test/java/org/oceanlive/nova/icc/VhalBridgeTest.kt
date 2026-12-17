package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oceanlive.nova.icc.VhalBridge.Result
import org.oceanlive.nova.icc.VhalBridge.WriteRules
import org.oceanlive.nova.link.Gear
import java.net.ConnectException

class VhalBridgeTest {
    private val sent = mutableListOf<String>()
    private val logs = mutableListOf<String>()
    private var clock = 1_000_000L
    private var reply: (String) -> String? = { "OK 1" }
    private var up = true

    @Before fun setUp() {
        VhalBridge.resetForTest()
        VhalBridge.now = { clock }
        VhalBridge.sleep = { clock += it }
        VhalBridge.log = { logs += it }
        VhalBridge.transport = VhalBridge.Transport { line ->
            if (!up) throw ConnectException("refused")
            sent += line; reply(line)
        }
    }

    @After fun tearDown() = VhalBridge.resetForTest()

    private val sets get() = sent.filter { it.startsWith("SET") }
    private val nonProbe get() = sent.drop(1)       // the first line is the availability probe

    /** Forbidden properties (driving, brakes, steering, ADAS, powertrain), from the classified list. */
    private val forbidden: List<Pair<String, Int>> by lazy {
        javaClass.classLoader!!.getResource("vhal_forbidden.csv")!!.readText().lines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { it.split(',').let { (n, id) -> n to id.toInt() } }
    }

    // ---- reply parsing ----

    @Test fun parsesReplies() {
        assertEquals(Result.Ok("42"), VhalBridge.parse("OK 42"))
        assertEquals(Result.Ok("21.5"), VhalBridge.parse("OK 21.5\r"))
        assertEquals(Result.Ok("1 2 3"), VhalBridge.parse("OK 1 2 3"))
        assertEquals(Result.Ok(null), VhalBridge.parse("OK"))
        assertEquals(Result.Err("no such property"), VhalBridge.parse("ERR no such property"))
        assertEquals(Result.Err("error"), VhalBridge.parse("ERR"))
        assertEquals(Result.Err("no response"), VhalBridge.parse(null))
        assertEquals(Result.Err("no response"), VhalBridge.parse(""))
        assertTrue((VhalBridge.parse("HELLO") as Result.Err).message.startsWith("unexpected"))
        assertFalse(VhalBridge.parse("OKAY").isOk)
        assertEquals("ERR x", Result.Err("x").text())
        assertEquals("OK", Result.Ok(null).text())
    }

    @Test fun unsupportedCommandDetection() {
        assertTrue(VhalBridge.unsupportedCommand("unknown command GETG"))
        assertTrue(VhalBridge.unsupportedCommand("Usage: GETI <prop> <area>"))
        assertFalse(VhalBridge.unsupportedCommand("property not available"))
        // property-level wording never switches GETG off
        assertFalse(VhalBridge.unsupportedCommand("unsupported property"))
        assertFalse(VhalBridge.unsupportedCommand("bad area, see usage"))
    }

    // ---- reads ----

    @Test fun noForbiddenPropertyIsReadable() {
        assertEquals(958, forbidden.size)
        for ((name, id) in forbidden) {
            assertFalse(name, VhalBridge.readable(id))
            assertNull(name, VhalProps.byName[name])
            assertTrue(VhalBridge.read(name) is Result.Err)
        }
        assertTrue(VhalProps.ALL.none { it.category == "forbidden" })
        assertTrue(sent.isEmpty())                   // refused before even the probe
    }

    @Test fun madeUpPropIsRefused() {
        val real = VhalProps.byName.getValue("FISKER_POWER_MODE")
        val fake = real.copy(id = 0x2140019a, name = "FISKER_POWER_MODE")       // VCU_GEARSIG's id
        assertTrue(VhalBridge.read(fake) is Result.Err)
        assertNull(VhalBridge.readCommand(fake, 0))
        assertTrue(sent.isEmpty())
    }

    @Test fun readCommands() {
        val i = VhalProps.byName.getValue("FISKER_POWER_MODE")
        val f = VhalProps.byName.getValue("FISKER_BUS1_AMP_INTVOLT")
        val by = VhalProps.byName.getValue("FISKER_BUS2_VCU_VINCOD1")
        val zone = VhalProps.byName.getValue("INFO_THERMAL_DATA")
        assertEquals("GETI ${i.id}", VhalBridge.readCommand(i, 5))          // global: never an area
        assertEquals("GETF ${f.id}", VhalBridge.readCommand(f, 0))
        assertNull(VhalBridge.readCommand(by, 0))
        assertEquals("GETF ${zone.id} 7", VhalBridge.readCommand(zone, 7))
    }

    @Test fun usesTheBridgesOwnFormat() {
        VhalBridge.gear = { Gear.P }
        reply = { "OK 1" }
        val soc = VhalProps.byName.getValue("FISKER_BUS1_BMS_BAT_SOC_USABLE")
        assertEquals(Result.Ok("1"), VhalBridge.read(soc))
        assertTrue(VhalBridge.write("ICC_VIEWREQ", 2).isOk)
        val probe = "GETI ${VhalProps.byName.getValue("FISKER_POWER_MODE").id}"
        assertEquals(listOf(probe, "GETI ${soc.id}", "SETI ${0x21400794} 2"), sent)
        assertTrue(sent.none { "GETG" in it || "SETG" in it })
    }




    @Test fun refusedOnMainThread() {
        VhalBridge.onMainThread = { true }
        assertEquals(Result.Err("not on the main thread"), VhalBridge.read("FISKER_POWER_MODE"))
        assertTrue(sent.isEmpty())
    }

    // ---- availability ----

    @Test fun noBridgeMeansQuietErrors() {
        up = false
        repeat(5) { assertEquals(Result.Err(VhalBridge.NOT_AVAILABLE), VhalBridge.read("FISKER_POWER_MODE")) }
        assertFalse(VhalBridge.available())
        assertEquals(1, logs.size)                    // "no VHAL bridge" once, nothing else
    }

    @Test fun probeIsCachedFor30s() {
        var asks = 0
        val p = VhalBridge.Probe(30_000, { clock }) { asks++; true }
        assertNull(p.cached())
        assertTrue(p.available()); assertTrue(p.available())
        clock += 29_999; assertTrue(p.available())
        assertEquals(1, asks)
        clock += 1; p.available()
        assertEquals(2, asks)
        p.down(); assertEquals(false, p.cached()); assertFalse(p.available()); assertEquals(2, asks)
        p.forget(); p.available(); assertEquals(3, asks)
    }

    @Test fun cachedNeverWaitsForAProbeInFlight() {
        val inProbe = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val p = VhalBridge.Probe(30_000, { clock }) { inProbe.countDown(); release.await(); true }
        val t = Thread { p.available() }.apply { start() }
        assertTrue(inProbe.await(2, java.util.concurrent.TimeUnit.SECONDS))
        val start = System.nanoTime()
        assertNull(p.cached())                                             // answers at once, while the probe hangs
        assertTrue(System.nanoTime() - start < 500_000_000L)
        release.countDown(); t.join(2000)
        assertEquals(true, p.cached())
    }

    @Test fun probeIsPaced() {
        VhalBridge.recheck()
        val start = clock
        VhalBridge.read("FISKER_POWER_MODE")       // probe, then the read: 50 ms apart
        VhalBridge.recheck()
        VhalBridge.available()                      // the probe waits its turn too
        assertTrue(clock - start >= 100)
    }

    @Test fun bridgeProbedOncePer30s() {
        val probe = "GETI ${VhalProps.byName.getValue("FISKER_POWER_MODE").id}"
        repeat(10) { VhalBridge.read("FISKER_THERMAL_STATUS") }
        assertEquals(1, sent.count { it == probe })
        clock += 30_000
        VhalBridge.read("FISKER_THERMAL_STATUS")
        assertEquals(2, sent.count { it == probe })
        assertEquals(11, sent.count { it != probe })
    }

    @Test fun pacerKeeps20PerSecond() {
        val pacer = VhalBridge.Pacer(50) { clock }
        assertEquals(0, pacer.reserve())
        assertEquals(50, pacer.reserve())
        assertEquals(100, pacer.reserve())
        clock += 1000
        assertEquals(0, pacer.reserve())
        // through the bridge: 21 reads take at least a second
        val start = clock
        repeat(21) { VhalBridge.read("FISKER_POWER_MODE") }
        assertTrue(clock - start >= 1000)
    }

    // ---- writes ----

    @Test fun writeAllowlistRules() {
        assertNull(WriteRules.check("ICC_VIEWREQ", 2, Gear.P, false))
        assertNull(WriteRules.check("ICC_VIEWREQ", 3, Gear.P, false))
        assertNull(WriteRules.check("FISKER_BUS2_ICC_VIEWREQ", 0, Gear.P, false))
        assertNotNull(WriteRules.check("ICC_VIEWREQ", 1, Gear.P, false))
        assertNotNull(WriteRules.check("ICC_VIEWREQ", 4, Gear.P, false))
        assertNotNull(WriteRules.check("ICC_VIEWREQ", -1, Gear.P, false))
        assertNull(WriteRules.check("ICC_SVS_CAMVWCNCLREQ", 1, Gear.P, false))
        assertNotNull(WriteRules.check("ICC_SVS_CAMVWCNCLREQ", 0, Gear.P, false))   // 0 only after 1
        assertNull(WriteRules.check("ICC_SVS_CAMVWCNCLREQ", 0, Gear.P, true))
        assertNotNull(WriteRules.check("ICC_SVS_CAMVWCNCLREQ", 2, Gear.P, true))
        for (g in listOf(null, Gear.UNKNOWN, Gear.R, Gear.N, Gear.D))
            assertNotNull("$g", WriteRules.check("ICC_VIEWREQ", 2, g, false))
        assertNotNull(WriteRules.check("ICC_SHOWSTS", 1, Gear.P, false))
        assertEquals("SETI ${0x21400794} 2", WriteRules.command(WriteRules.VIEW_REQ, 2))
        assertEquals("SETI ${0x21401091} 1", WriteRules.command(WriteRules.CAM_CANCEL, 1))
    }

    @Test fun writeGearIgnoresDemoStaleAndMoving() {
        val parked = org.oceanlive.nova.link.Vehicle(Gear.P, 0, true)
        assertEquals(Gear.P, VhalBridge.writeGear(parked, 500, demo = false))
        assertNull(VhalBridge.writeGear(parked, 500, demo = true))                     // Demo's sample state says P
        assertNull(VhalBridge.writeGear(parked, VhalBridge.GEAR_FRESH_MS + 1, demo = false))   // stale
        assertNull(VhalBridge.writeGear(parked, -5, demo = false))
        assertNull(VhalBridge.writeGear(parked, null, demo = false))
        assertNull(VhalBridge.writeGear(null, 0, demo = false))
        assertNull(VhalBridge.writeGear(org.oceanlive.nova.link.Vehicle(Gear.P, 120, true), 0, demo = false))  // moving
        assertEquals(Gear.D, VhalBridge.writeGear(org.oceanlive.nova.link.Vehicle(Gear.D, 0, true), 0, demo = false))
        for (g in listOf<Gear?>(null, Gear.D)) assertNotNull(WriteRules.check("ICC_VIEWREQ", 2, g, false))
    }

    // ---- head-unit commands ----

    private fun prop(name: String) = VhalProps.ALL.first { it.name == name }

    @Test fun onlyHeadUnitCommandsAreSettable() {
        val w = WriteRules.WRITABLE
        assertTrue(w.size > 150)
        for (p in w) {
            assertTrue(p.name, p.name.startsWith("FISKER_BUS1_ICC_") || p.name.startsWith("FISKER_BUS2_ICC_"))
            assertTrue(p.name, p.t == "I" || p.t == "F")
            assertTrue(p.name, WriteRules.DENY.none { it in p.name })
        }
        val ids = w.map { it.id }.toSet()
        for ((name, id) in forbidden) assertFalse(name, id in ids)
        assertTrue(WriteRules.writable(prop("FISKER_BUS1_ICC_DRVRSEATHEATGREQ")))
        assertTrue(WriteRules.writable(prop("FISKER_BUS1_ICC_DRVRTSET")))
        assertTrue(WriteRules.writable(prop("FISKER_BUS1_ICC_SETCHRGENDSOC")))
        for (n in listOf("FISKER_BUS1_ECC_AUTOSTS", "BJEVN60_POWER_MODE", "FISKER_BUS1_VCU_VCUWAKEUPSIG",
                "FISKER_BUS2_ECC_VCU_PWRREQ", "FISKER_BUS2_ICC_0X252_RESERVED", "FISKER_BUS2_ICC_VEHFLAMEOUTTI",
                "FISKER_BUS1_ICC_REQCALIFMODHMIBTN", "FISKER_BUS1_ICC_VSPCTRLCMD", "FISKER_BUS1_ICC_5B5",
                "FISKER_BUS1_FLOATINGBUTTONS_HOMECTRL"))
            assertFalse(n, WriteRules.writable(prop(n)))
        // a made-up entry with a writable name but another id is refused
        assertFalse(WriteRules.writable(prop("FISKER_BUS1_ICC_DRVRTSET").copy(id = 0x21409999)))
    }

    @Test fun headUnitCommandValues() {
        val i = prop("FISKER_BUS1_ICC_DRVRSEATHEATGREQ"); val f = prop("FISKER_BUS1_ICC_DRVRTSET")
        assertEquals("3", WriteRules.value(i, " 3 "))
        assertNull(WriteRules.value(i, "-1")); assertNull(WriteRules.value(i, "70000")); assertNull(WriteRules.value(i, "2.5"))
        assertEquals("21.5", WriteRules.value(f, "21.5"))
        assertNull(WriteRules.value(f, "NaN")); assertNull(WriteRules.value(f, "5000")); assertNull(WriteRules.value(f, "x"))
        assertNull(WriteRules.checkProp(i, "1", Gear.P))
        for (g in listOf(null, Gear.UNKNOWN, Gear.R, Gear.N, Gear.D)) assertNotNull("$g", WriteRules.checkProp(i, "1", g))
        assertNotNull(WriteRules.checkProp(i, "abc", Gear.P))
        assertEquals("SETI ${i.id} 1", WriteRules.propCommand(i, "1"))
        assertEquals("SETF ${f.id} 21.5", WriteRules.propCommand(f, "21.5"))
    }

    @Test fun headUnitCommandWrites() {
        val i = prop("FISKER_BUS1_ICC_DRVRSEATHEATGREQ"); val f = prop("FISKER_BUS1_ICC_DRVRTSET")
        VhalBridge.gear = { Gear.D }
        assertTrue(VhalBridge.writeProp(i, "1") is Result.Err)
        VhalBridge.gear = { null }
        assertTrue(VhalBridge.writeProp(i, "1") is Result.Err)
        VhalBridge.gear = { Gear.P }
        assertTrue(VhalBridge.writeProp(prop("BJEVN60_POWER_MODE"), "1") is Result.Err)
        assertTrue(sent.isEmpty())
        reply = { "OK" }
        assertTrue(VhalBridge.writeProp(i, "2").isOk)
        assertTrue(VhalBridge.writeProp(f, "22").isOk)
        assertEquals(listOf("SETI ${i.id} 2", "SETF ${f.id} 22.0"), sets)
        VhalBridge.onMainThread = { true }
        assertTrue(VhalBridge.writeProp(i, "1") is Result.Err)
    }

    @Test fun nothingElseIsEverWritten() {
        VhalBridge.gear = { Gear.P }
        for (p in VhalProps.ALL) if (!WriteRules.writable(p)) assertTrue(VhalBridge.writeProp(p, "0") is Result.Err)
        for (p in VhalProps.ALL) assertTrue(VhalBridge.write(p.name, 0) is Result.Err)
        for ((name, _) in forbidden) if (WriteRules.ruleFor(name) == null) assertTrue(VhalBridge.write(name, 0) is Result.Err)
        assertTrue(sets.isEmpty())
        assertTrue(sent.isEmpty())
    }

    @Test fun writeOnlyInPark() {
        VhalBridge.gear = { Gear.D }
        assertTrue(VhalBridge.write("ICC_VIEWREQ", 2) is Result.Err)
        VhalBridge.gear = { null }
        assertTrue(VhalBridge.write("ICC_VIEWREQ", 2) is Result.Err)
        assertTrue(sets.isEmpty())
        VhalBridge.gear = { Gear.P }
        reply = { "OK" }
        assertEquals(Result.Ok(null), VhalBridge.write("ICC_VIEWREQ", 2))
        assertEquals(listOf("SETI ${0x21400794} 2"), sets)
    }

    @Test fun cancelPulseSequence() {
        VhalBridge.gear = { Gear.P }
        reply = { "OK" }
        assertTrue(VhalBridge.write("ICC_SVS_CAMVWCNCLREQ", 0) is Result.Err)   // no 1 yet
        assertTrue(VhalBridge.write("ICC_SVS_CAMVWCNCLREQ", 1).isOk)
        assertTrue(VhalBridge.write("ICC_SVS_CAMVWCNCLREQ", 0).isOk)
        assertTrue(VhalBridge.write("ICC_SVS_CAMVWCNCLREQ", 0) is Result.Err)   // the pulse is over
        assertTrue(VhalBridge.write("ICC_VIEWREQ", 0).isOk)
        assertEquals(listOf("SETI ${0x21401091} 1", "SETI ${0x21401091} 0", "SETI ${0x21400794} 0"), sets)
    }

    @Test fun refusedWriteLogsOnce() {
        VhalBridge.gear = { Gear.P }
        repeat(5) { VhalBridge.write("FISKER_BUS1_ECC_AUTOSTS", 1) }
        assertEquals(1, logs.size)
        assertTrue(sent.isEmpty())
    }


    // ---- the Developer tools list ----

    @Test fun catalogFilterAndSnapshot() {
        assertEquals(listOf("audio", "charging/energy", "climate", "comfort/body", "info/other"), VhalCatalog.categories)
        assertEquals(VhalProps.ALL.size, VhalCatalog.filter("", null).size)
        assertTrue(VhalCatalog.filter("soc_usable", null).any { it.name == "FISKER_BUS1_BMS_BAT_SOC_USABLE" })
        assertTrue(VhalCatalog.filter("", "climate").all { it.category == "climate" })
        assertEquals(listOf("FISKER_POWER_MODE"), VhalCatalog.filter("0x21400a07", null).map { it.name })
        val p = VhalCatalog.filter("FISKER_POWER_MODE", null)
        val s = VhalCatalog.snapshot(p, mapOf("FISKER_POWER_MODE" to "2"), "h")
        assertEquals("h (1 read)\nFISKER_POWER_MODE 0x21400a07 I info/other = 2\n", s)
        // a read in flight isn't copied, and values outside the shown rows don't count
        val two = listOf("FISKER_POWER_MODE", "FISKER_THERMAL_STATUS").map { VhalProps.byName.getValue(it) }
        val vals = mapOf("FISKER_POWER_MODE" to VhalCatalog.PENDING, "FISKER_THERMAL_STATUS" to "1", "FISKER_BUS1_ECC_AUTOSTS" to "0")
        assertEquals("h (1 read)\nFISKER_THERMAL_STATUS ${two[1].hex} ${two[1].t} ${two[1].category} = 1\n",
            VhalCatalog.snapshot(two, vals, "h"))
    }
}
