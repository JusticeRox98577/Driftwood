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
        val adasView = VhalProps.ADAS_VIEW.map { it.id }.toSet()
        for ((name, id) in forbidden) {
            // the Road view's exception is not readable here either: only through readAdasView (adasViewIsNarrowAndReadOnly)
            assertFalse(name, VhalBridge.readable(id))
            assertNull(name, VhalProps.byName[name])
            assertTrue(VhalBridge.read(name) is Result.Err)
        }
        assertTrue(VhalProps.ALL.none { it.category == "forbidden" })
        assertTrue(VhalProps.GENERATED.none { it.id in adasView })
        assertTrue(VhalProps.ALL.none { it.id in adasView })
        assertTrue(sent.isEmpty())                   // refused before even the probe
    }

    @Test fun adasViewIsNarrowAndReadOnly() {
        val view = VhalProps.ADAS_VIEW
        // exactly the Road view's set: 8 object slots x 13 signals, plus 20 scene signals
        assertEquals(124, view.size)
        assertEquals(124, view.map { it.id }.toSet().size)
        val expected = HashSet<String>()
        for (n in 1..8) {
            for (s in listOf("LONGDIST", "LATDIST", "LONGDISTSIGN", "LATDISTSIGN", "WIDTH", "LENGTH", "HEIGHT", "ID",
                    "CONF", "CLASSCONF", "CLASSIFICATION")) expected += "FISKER_BUS2_ADAS_OBJ${n}_$s"
            expected += "FISKER_BUS2_ADAS_VVP_ICC_OBJ${n}BRKLGHT"
            expected += "FISKER_BUS2_ADAS_VVP_ICC_OBJ${n}HDNG"
        }
        for (s in listOf("OBJNR", "LEFTLANETYPE", "RIGHTLANETYPE", "LANEMARKINGDISTANCE", "LANEMARKINGTYPE",
                "CONSTRUCTIONOBJECTTYPE", "CONSTRUCTIONOBJECTDST", "LEFTLANEWIDTH", "RIGHTLANEWIDTH", "REALLANEWIDTH",
                "LANECRVT", "TIGAPSET_ACC", "TLR_EGOLANETYP", "TLR_EGOLANESTS", "TLR_EGOLANECOLOR", "EGODECELLANE",
                "EGOCARPOOLLANE", "ACCPRIMTGTID", "ACCSCNDTGTID", "STS_ACC_ICC")) expected += "FISKER_BUS2_ADAS_$s"
        assertEquals(expected, view.map { it.name }.toSet())
        val forbiddenIds = forbidden.toMap()
        VhalBridge.gear = { Gear.P }
        for (p in view) {
            assertTrue(p.name, p.name.startsWith("FISKER_BUS2_ADAS_"))
            assertTrue(p.name, p.global)
            assertTrue(p.name, p.t == "I" || p.t == "F")
            assertEquals(p.name, "adas-view", p.category)
            assertEquals(p.name, forbiddenIds[p.name], p.id)          // the same id as the classified list
            assertTrue(p.name, VhalBridge.adasViewReadable(p))
            // only the Road view's path reads them: not the general read, byName/byId, the Car data list or remote diag
            assertFalse(p.name, VhalBridge.readable(p))
            assertFalse(p.name, VhalBridge.readable(p.id))
            assertNull(p.name, VhalProps.byName[p.name])
            assertNull(p.name, VhalProps.byId[p.id])
            assertNull(p.name, VhalRemote.prop(p.name))
            assertNull(p.name, VhalBridge.readCommand(p, 0))
            assertTrue(p.name, VhalBridge.read(p) is Result.Err)
            assertTrue(p.name, VhalBridge.read(p.name) is Result.Err)
            assertFalse(p.name, WriteRules.writable(p))
            assertFalse(p.name, p in WriteRules.WRITABLE)
            assertNotNull(p.name, WriteRules.checkProp(p, "0", Gear.P))
            assertTrue(p.name, VhalBridge.writeProp(p, "0") is Result.Err)
            assertTrue(p.name, VhalBridge.write(p.name, 0) is Result.Err)
        }
        assertTrue(sets.isEmpty())
        // a forbidden property outside the Road view's list is still refused
        val other = forbidden.first { (n, _) -> n.startsWith("FISKER_BUS2_ADAS_") && VhalProps.adasViewByName[n] == null }
        assertFalse(other.first, VhalBridge.readable(other.second))
        assertTrue(VhalBridge.read(other.first) is Result.Err)
        assertTrue(sent.isEmpty())
        // the Road view's path refuses anything outside ADAS_VIEW, even an ordinary readable property
        assertTrue(VhalBridge.readAdasView(VhalProps.byName.getValue("FISKER_POWER_MODE")) is Result.Err)
        assertTrue(VhalBridge.readAdasView(view[0].copy(id = other.second)) is Result.Err)
        assertNull(VhalBridge.adasViewCommand(VhalProps.byName.getValue("FISKER_POWER_MODE")))
        assertTrue(sent.isEmpty())
        // and it reads an ADAS_VIEW entry with a plain global GET
        assertEquals("GETF ${view[0].id}", VhalBridge.adasViewCommand(view[0]))
    }

    @Test fun remoteDiagCantReachTheRoadViewsProps() {
        assertNull(VhalRemote.prop("BUS2_ADAS_OBJ1_LONGDIST"))
        assertNull(VhalRemote.prop("FISKER_BUS2_ADAS_OBJ1_LONGDIST"))
        assertNull(VhalRemote.prop("BUS2_ADAS_OBJNR"))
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

    /** One property that doesn't answer isn't the bridge gone: it says so, and only the bridge's own answer decides. */
    @Test fun aMissingReplyIsNotTheBridgeGone() {
        val probe = "GETI ${VhalProps.byName.getValue("FISKER_POWER_MODE").id}"
        assertTrue(VhalBridge.read("FISKER_THERMAL_STATUS").isOk)
        reply = { if (it == probe) "OK 2" else throw VhalBridge.NoReplyException() }
        assertEquals(Result.Err(VhalBridge.NO_REPLY), VhalBridge.read("FISKER_THERMAL_STATUS"))
        assertEquals(true, VhalBridge.availableCached())
        reply = { "OK 1" }
        val asked = sent.count { it == probe }
        assertTrue(VhalBridge.read("FISKER_THERMAL_STATUS").isOk)
        assertEquals(asked + 1, sent.count { it == probe })                 // the bridge itself was asked first
        // the whole bridge hangs: the next look finds out
        reply = { throw VhalBridge.NoReplyException() }
        assertEquals(Result.Err(VhalBridge.NO_REPLY), VhalBridge.read("FISKER_THERMAL_STATUS"))
        assertEquals(Result.Err(VhalBridge.NOT_AVAILABLE), VhalBridge.read("FISKER_THERMAL_STATUS"))
        assertEquals(false, VhalBridge.availableCached())
        // a batch the same way
        VhalBridge.recheck(); reply = { if (it == probe) "OK 2" else throw VhalBridge.NoReplyException() }
        val two = listOf("FISKER_POWER_MODE", "FISKER_THERMAL_STATUS").map { VhalProps.byName.getValue(it) }
        assertEquals(List(2) { Result.Err(VhalBridge.NO_REPLY) }, VhalBridge.readBatch(two))
        assertEquals(true, VhalBridge.availableCached())
    }

    @Test fun anInterruptedProbeSaysNothingAboutTheBridge() {
        var stop = true
        val p = VhalBridge.Probe(30_000, { clock }) { if (stop) throw InterruptedException(); true }
        assertFalse(p.available())
        assertTrue(Thread.interrupted())                                    // the caller still sees it (cleared here)
        assertNull(p.cached())
        stop = false
        assertTrue(p.available())
        val broken = VhalBridge.Probe(30_000, { clock }) { throw IllegalStateException("x") }
        assertFalse(broken.available())
        assertEquals(false, broken.cached())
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

    /** Asking the bridge can take seconds: a gear that left Park meanwhile refuses the write, the same way as before it. */
    @Test fun theGearIsCheckedAgainRightBeforeSending() {
        val i = prop("FISKER_BUS1_ICC_DRVRSEATHEATGREQ")
        var gear: Gear? = Gear.P
        VhalBridge.gear = { gear }
        reply = { gear = Gear.D; "OK" }                                     // shifted while the bridge was asked
        val r = VhalBridge.writeProp(i, "1")
        assertEquals(Result.Err("refused: only in Park (gear D)"), r)
        assertTrue(sets.isEmpty())
        // unknown is not Park either
        VhalBridge.recheck(); gear = Gear.P; reply = { gear = null; "OK" }
        assertTrue(VhalBridge.writeProp(i, "1") is Result.Err)
        assertEquals(FiskerLauncher.Outcome.Refused("Only in Park"),
            run { VhalBridge.recheck(); gear = Gear.P; VhalBridge.fiskerLauncher(FiskerLauncher.Command.REMOVE) })
        assertTrue(sent.none { it.startsWith("SET") || it.startsWith("SH") })
    }

    @Test fun outOfParkOnlyTheTireReleaseAndAnArmedChargeWriteBackGoOut() {
        val tpms = prop(WriteRules.TPMS_RESET); val limit = prop(WriteRules.CHARGE_LIMIT_SET)
        reply = { "OK" }
        VhalBridge.gear = { Gear.D }
        assertTrue(VhalBridge.writeProp(tpms, "1") is Result.Err)
        assertTrue(VhalBridge.writeProp(tpms, "0").isOk)
        assertTrue(VhalBridge.writeProp(limit, "80") is Result.Err)        // not armed
        VhalBridge.armRestore(WriteRules.CHARGE_LIMIT_SET, "80")
        assertTrue(VhalBridge.writeProp(limit, "85") is Result.Err)        // only the armed value
        assertTrue(VhalBridge.writeProp(limit, "80").isOk)
        VhalBridge.armRestore(WriteRules.CHARGE_LIMIT_SET, null)
        assertTrue(VhalBridge.writeProp(limit, "80") is Result.Err)        // cleared after the check
        // arming anything else is ignored
        VhalBridge.armRestore("FISKER_BUS1_ICC_DRVRSEATHEATGREQ", "1")
        assertTrue(VhalBridge.writeProp(prop("FISKER_BUS1_ICC_DRVRSEATHEATGREQ"), "1") is Result.Err)
        assertEquals(listOf("SETI ${tpms.id} 0", "SETI ${limit.id} 80"), sets)
        // never in Demo
        VhalBridge.gear = { null }; VhalBridge.demo = { true }
        assertTrue(VhalBridge.writeProp(tpms, "0") is Result.Err)
        assertEquals(2, sets.size)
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
        assertTrue(VhalCatalog.filter("", null).none { it.name.startsWith("FISKER_BUS2_ADAS_") })   // not in the Car data list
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

    /** What identifies the car, its keys or the owner's phones never gets into a copied list. */
    @Test fun copiedListsLeaveOutWhatIdentifiesTheCar() {
        val hidden = VhalProps.ALL.filter { VhalPrivate.hidden(it.name) }
        // everything in the list that is named like it
        val suspicious = Regex("VIN(_|COD|BYTE|$)|SERIAL|KEYID|WIFI_(PW|SSID)|MACWIFI|MACADD|IMEI|ICCID|PHONEADVNAME|PASSW|PAIRQR")
        val missed = VhalProps.ALL.filter { suspicious.containsMatchIn(it.name) && it !in hidden }.map { it.name }
        assertEquals(emptyList<String>(), missed)
        assertTrue(hidden.isNotEmpty())
        val text = VhalCatalog.snapshot(hidden, hidden.associate { it.name to "5512345" }, "h")
        assertFalse(text.contains("5512345"))
        assertTrue(text.contains(VhalPrivate.HIDDEN))
        // ordinary values stay
        for (n in listOf("FISKER_POWER_MODE", "FISKER_BUS1_BMS_BAT_SOC_USABLE", "FISKER_BUS1_ECC_AUTOSTS")) assertFalse(n, VhalPrivate.hidden(n))
    }
}
