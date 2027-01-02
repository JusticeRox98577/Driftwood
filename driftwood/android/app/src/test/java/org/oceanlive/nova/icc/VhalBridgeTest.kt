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

    /**
     * Every reviewed property, with the tier of the owner-approved review: name, id, tier.
     */
    private val reviewed: List<Triple<String, Int, String>> by lazy {
        javaClass.classLoader!!.getResource("vhal_forbidden.csv")!!.readText().lines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { it.split(',').let { (n, id, tier) -> Triple(n, id.toInt(), tier) } }
    }
    private val forbidden: List<Pair<String, Int>> by lazy { reviewed.map { it.first to it.second } }
    /** Stay-off and unknown: still never read, never written. */
    private val blocked: List<Pair<String, Int>> by lazy {
        reviewed.filter { it.third == "stay-off" || it.third == "unknown" }.map { it.first to it.second }
    }
    private fun tier(t: String) = reviewed.filter { it.third == t }.map { it.first to it.second }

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

    @Test fun theReviewCoversEveryFormerlyForbiddenProperty() {
        assertEquals(958, reviewed.size)
        assertEquals(958, reviewed.map { it.second }.toSet().size)
        assertEquals(setOf("read-only", "gated-write", "stay-off", "unknown", "driver-warning"), reviewed.map { it.third }.toSet())
        assertEquals(760, tier("read-only").size)
        assertEquals(12, tier("gated-write").size)
        assertEquals(82, tier("stay-off").size)
        assertEquals(99, tier("unknown").size)
        assertEquals(5, tier("driver-warning").size)
        // the generated lists match the review exactly
        val road = VhalProps.ADAS_VIEW.map { it.id }.toSet()
        assertEquals(tier("read-only").map { it.second }.toSet(), VhalProps.READ_ONLY_IDS)
        assertEquals(tier("read-only").map { it.second }.toSet() - road, VhalProps.READ_ONLY.map { it.id }.toSet())
        assertEquals(tier("gated-write").map { it.second }.toSet(), VhalProps.GATED_IDS)
        assertEquals(VhalProps.GATED_IDS, GatedWrites.Target.GATED.map { it.id }.toSet())
        assertEquals(12, GatedWrites.Target.GATED.size)
        // the driver-warning tier: its own list, readable, and kept off the read-only and gated lists
        assertEquals(tier("driver-warning").map { it.second }.toSet(), VhalProps.DRIVER_WARNING_IDS)
        assertEquals(tier("driver-warning").map { it.second }.toSet(), VhalProps.DRIVER_WARNING.map { it.id }.toSet())
        assertTrue(VhalProps.DRIVER_WARNING_IDS.none { it in VhalProps.READ_ONLY_IDS || it in VhalProps.GATED_IDS })
        for (p in VhalProps.READ_ONLY + VhalProps.GATED + VhalProps.DRIVER_WARNING) assertEquals(p.name, reviewed.first { it.first == p.name }.second, p.id)
        // no id is on two lists
        assertEquals(VhalProps.ALL.size, VhalProps.ALL.map { it.id }.toSet().size)
        assertEquals(VhalProps.ALL.size, VhalProps.ALL.map { it.name }.toSet().size)
    }

    @Test fun noStayOffOrUnknownPropertyIsReadable() {
        assertEquals(181, blocked.size)
        val adasView = VhalProps.ADAS_VIEW.map { it.id }.toSet()
        VhalBridge.gear = { Gear.P }
        for ((name, id) in blocked) {
            assertFalse(name, VhalBridge.readable(id))
            assertNull(name, VhalProps.byName[name])
            assertNull(name, VhalProps.byId[id])
            assertFalse(name, id in VhalProps.READ_ONLY_IDS)
            assertFalse(name, id in adasView)
            assertNull(name, VhalRemote.prop(name))
            assertTrue(VhalBridge.read(name) is Result.Err)
            // and never written: not a head-unit command, not a gated target, refused by the gated writer's channel
            assertTrue(WriteRules.WRITABLE.none { it.id == id })
            assertNull(name, GatedWrites.Target.byId(id))
            for (v in listOf(0, 1, 2)) assertTrue(name, VhalBridge.sendGated(id, v) is Result.Err)
        }
        assertTrue(VhalProps.ALL.none { it.category == "forbidden" })
        assertTrue(VhalProps.GENERATED.none { it.id in adasView })
        assertTrue(VhalProps.ALL.none { it.id in adasView })
        assertTrue(sent.isEmpty())                   // refused before even the probe
    }

    /** The read-only tier: readable through the normal paths (the Road view's entries through theirs), never written. */
    @Test fun readOnlyTierIsReadableButNeverWritten() {
        val road = VhalProps.ADAS_VIEW.map { it.id }.toSet()
        VhalBridge.gear = { Gear.P }
        reply = { "OK 0" }
        var readable = 0
        for ((name, id) in tier("read-only")) {
            if (id in road) {
                assertTrue(name, VhalBridge.adasViewReadable(VhalProps.adasViewById.getValue(id)))
                assertFalse(name, VhalBridge.readable(id))
            } else {
                val p = VhalProps.byName.getValue(name)
                assertEquals(name, id, p.id)
                assertTrue(name, VhalBridge.readable(p))
                assertEquals("read-only", p.category)
                readable++
            }
            assertTrue(name, id in VhalProps.READ_ONLY_IDS)
            // the writer refuses every one, on every path
            VhalProps.byId[id]?.let { p ->
                assertFalse(name, WriteRules.writable(p))
                assertNotNull(name, WriteRules.checkProp(p, "0", Gear.P))
                assertTrue(name, VhalBridge.writeProp(p, "0") is Result.Err)
                assertTrue(name, VhalBridge.writeProp(p, "1") is Result.Err)
            }
            assertNull(name, GatedWrites.Target.byId(id))
            assertTrue(name, VhalBridge.sendGated(id, 0) is Result.Err)
        }
        assertEquals(636, readable)
        assertTrue(sets.isEmpty())
        // and a read goes out as a plain GET
        val gear = VhalProps.byName.getValue("FISKER_BUS1_VCU_GEARSIG")
        assertEquals(Result.Ok("0"), VhalBridge.read(gear))
        assertEquals("GETI ${gear.id}", sent.last())
        assertEquals("GETF ${VhalProps.byName.getValue("FISKER_BUS1_ESP_VEHSPD").id}",
            VhalBridge.readCommand(VhalProps.byName.getValue("FISKER_BUS1_ESP_VEHSPD"), 0))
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
            assertNull(p.name, GatedWrites.Target.byId(p.id))
            assertTrue(p.name, VhalBridge.sendGated(p.id, 0) is Result.Err)
        }
        assertTrue(sets.isEmpty())
        // a forbidden property outside the Road view's list is still refused
        val other = blocked.first { (n, _) -> n.startsWith("FISKER_BUS2_ADAS_") && VhalProps.adasViewByName[n] == null }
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
        assertTrue(VhalBridge.sendGated(0x21400794, 2).isOk)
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
        assertTrue(sent.none { it.startsWith("SET") })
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
        // except what Driftwood has to give back: exactly the armed value
        VhalBridge.armRestore(WriteRules.CHARGE_LIMIT_SET, "80")
        assertTrue(VhalBridge.writeProp(limit, "85") is Result.Err)
        assertTrue(VhalBridge.writeProp(limit, "80").isOk)
        VhalBridge.armRestore(WriteRules.CHARGE_LIMIT_SET, null)
        VhalBridge.ambientRestore = 7
        assertTrue(VhalBridge.writeAmbient(8) is Result.Err); assertTrue(VhalBridge.writeAmbient(7).isOk)
        VhalBridge.ambientRestore = null
        assertTrue(VhalBridge.writeAmbient(7) is Result.Err)
    }

    @Test fun theRegenLevelIsWrittenInParkOnlyAndByItsOwnPathOnly() {
        reply = { "OK" }
        val regen = VhalProps.byName.getValue(RegenLevel.SET)
        assertEquals(557843914, regen.id)
        VhalBridge.gear = { Gear.P }
        // every other path refuses it
        assertFalse(WriteRules.writable(regen))
        assertTrue(VhalBridge.writeProp(regen, "0") is Result.Err)
        assertTrue(VhalBridge.sendGated(regen.id, 0) is Result.Err)
        assertTrue(VhalBridge.writeWarning(regen.id, 0) is Result.Err)
        assertEquals(emptyList<String>(), sets)
        for (v in 0..2) assertTrue(VhalBridge.writeRegen(v).isOk)
        val sent = (0..2).map { "SETI ${regen.id} $it" }
        assertEquals(sent, sets)
        for (v in listOf(-1, 3, 255)) assertTrue(VhalBridge.writeRegen(v) is Result.Err)
        for (g in listOf(Gear.D, Gear.R, Gear.N, null)) { VhalBridge.gear = { g }; assertTrue(VhalBridge.writeRegen(1) is Result.Err) }
        VhalBridge.gear = { Gear.P }
        VhalBridge.demo = { true }; assertTrue(VhalBridge.writeRegen(1) is Result.Err); VhalBridge.demo = { false }
        VhalBridge.onMainThread = { true }; assertTrue(VhalBridge.writeRegen(1) is Result.Err); VhalBridge.onMainThread = { false }
        assertEquals(sent, sets)
    }

    @Test fun driverWarningWritesAreNarrowWarningOnlyAndParkOnly() {
        reply = { "OK" }
        val isa = VhalProps.byName.getValue("FISKER_BUS2_ICC_ISASETTING")
        assertEquals("driver-warning", isa.category)
        VhalBridge.gear = { Gear.P }
        // readable like any reviewed property, but never a generic head-unit command
        assertTrue(VhalBridge.readable(isa))
        assertFalse(WriteRules.writable(isa))
        assertTrue(WriteRules.WRITABLE.none { it.id == isa.id })
        assertNotNull(WriteRules.checkProp(isa, "0", Gear.P))
        assertTrue(VhalBridge.writeProp(isa, "0") is Result.Err)       // the generic write path refuses it
        assertNull(GatedWrites.Target.byId(isa.id))
        assertTrue(VhalBridge.sendGated(isa.id, 0) is Result.Err)      // the gated channel too
        // checkWarning: these ids, 0 or 1 only, Park only, not Demo
        for (id in VhalProps.DRIVER_WARNING_IDS) {
            for (v in listOf(0, 1)) assertNull(WriteRules.checkWarning(id, v, Gear.P, false))
            for (v in listOf(-1, 2, 5)) assertNotNull(WriteRules.checkWarning(id, v, Gear.P, false))
            assertNotNull(WriteRules.checkWarning(id, 0, Gear.D, false))
            assertNotNull(WriteRules.checkWarning(id, 0, Gear.P, true))
        }
        // writeWarning sends exactly SETI id value, in Park
        assertTrue(VhalBridge.writeWarning(isa.id, 0).isOk)
        assertTrue(VhalBridge.writeWarning(isa.id, 1).isOk)
        assertEquals(listOf("SETI ${isa.id} 0", "SETI ${isa.id} 1"), sets)
        // Park only, never Demo, never the main thread, nothing sent when refused
        VhalBridge.gear = { Gear.D }; assertTrue(VhalBridge.writeWarning(isa.id, 0) is Result.Err)
        VhalBridge.gear = { null }; assertTrue(VhalBridge.writeWarning(isa.id, 0) is Result.Err)
        VhalBridge.gear = { Gear.P }
        assertTrue(VhalBridge.writeWarning(isa.id, 2) is Result.Err)   // only 0 or 1
        VhalBridge.demo = { true }; assertTrue(VhalBridge.writeWarning(isa.id, 0) is Result.Err)
        VhalBridge.demo = { false }; VhalBridge.onMainThread = { true }
        assertTrue(VhalBridge.writeWarning(isa.id, 0) is Result.Err)
        VhalBridge.onMainThread = { false }
        assertEquals(2, sets.size)                                     // only the two Park writes went out
        // never braking or steering: AEB sensitivity, lane-keep, emergency-lane-keep steering, adaptive cruise switch
        for (id in listOf(557844374, 557844378, 557844380, 557847348, 557847554)) {   // and front cross-traffic, which can brake
            assertFalse(id in VhalProps.DRIVER_WARNING_IDS)
            assertNotNull(WriteRules.checkWarning(id, 0, Gear.P, false))
            assertTrue(VhalBridge.writeWarning(id, 0) is Result.Err)
        }
        assertEquals(2, sets.size)
    }

    @Test fun nothingElseIsEverWritten() {
        VhalBridge.gear = { Gear.P }
        for (p in VhalProps.ALL) if (!WriteRules.writable(p)) assertTrue(VhalBridge.writeProp(p, "0") is Result.Err)
        // the gated channel takes only GatedWrites' targets and their values
        for (p in VhalProps.ALL) if (GatedWrites.Target.byId(p.id) == null) assertTrue(p.name, VhalBridge.sendGated(p.id, 0) is Result.Err)
        for ((name, id) in forbidden) if (GatedWrites.Target.byId(id) == null) assertTrue(name, VhalBridge.sendGated(id, 0) is Result.Err)
        for (t in GatedWrites.Target.entries) for (v in listOf(-1, 16, 99, 70000)) if (!t.allows(v))
            assertTrue("$t $v", VhalBridge.sendGated(t.id, v) is Result.Err)
        // never the centre screen rotator's calibration and speed, on any path
        for (id in WriteRules.NEVER_WRITE) {
            assertTrue(WriteRules.WRITABLE.none { it.id == id })
            assertTrue(VhalBridge.sendGated(id, 0) is Result.Err)
            VhalProps.byId[id]?.let { assertTrue(VhalBridge.writeProp(it, "0") is Result.Err) }
        }
        assertEquals(setOf(557843920, 557843923), WriteRules.NEVER_WRITE)
        // the speed unit's companion only goes out with it (GatedWrites.setSpeedUnit)
        assertFalse(WriteRules.writable(prop("FISKER_BUS1_ICC_DISPUNIT")))
        assertTrue(sets.isEmpty())
        assertTrue(sent.isEmpty())
    }

    /** The 0 waits for no answer: a direction the car took, whose reply hangs, is stopped all the same. And one is asked about once more on the way out. */
    @Test fun theSteeringStopPassesAHangingMove() {
        VhalBridge.gear = { Gear.P }
        val out = java.util.Collections.synchronizedList(mutableListOf<String>())
        val moves = java.util.concurrent.CountDownLatch(1); val answer = java.util.concurrent.CountDownLatch(1)
        VhalBridge.transport = VhalBridge.Transport { l -> if (l.startsWith("SETI")) out += l
            if (l.startsWith("SETI") && l.endsWith(" 1")) { moves.countDown(); answer.await(5, java.util.concurrent.TimeUnit.SECONDS) }; "OK" }
        var how: VhalBridge.Steer? = null
        val t = Thread { how = VhalBridge.steer(1) }.apply { start() }
        try {
            assertTrue(moves.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val stop = java.util.concurrent.FutureTask { VhalBridge.steer(0) }; Thread(stop).start()
            assertEquals(VhalBridge.Steer.SENT, stop.get(2, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(listOf("1", "0"), out.map { it.substringAfterLast(' ') })
        } finally { answer.countDown(); t.join(5_000) }
        assertEquals(VhalBridge.Steer.SENT, how)
        out.clear(); var asked = 0
        assertEquals("let go while it connected", VhalBridge.Steer.CANCELLED, VhalBridge.steer(2) { ++asked < 2 }); assertEquals(2, asked); assertTrue(out.isEmpty())
    }

    /** The steering column's 0 must reach the car whatever else is going on; a direction only while all is well. */
    @Test fun theColumnsStopIsNeverHeldBackAndAMoveIsAskedForTwice() {
        val stop = "SETI 557843749 0"; val up = "SETI 557843749 1"
        VhalBridge.gear = { Gear.P }
        reply = { "OK" }
        assertEquals(VhalBridge.Steer.SENT, VhalBridge.steer(1))
        assertEquals(listOf(up), sets)
        // one connection fails: everything else counts the bridge as away for 2 s, the 0 doesn't
        reply = { throw java.net.ConnectException("refused") }
        assertEquals(VhalBridge.Steer.FAILED, VhalBridge.steer(0))
        reply = { "OK" }
        assertFalse(VhalBridge.available())
        assertEquals(VhalBridge.Steer.FAILED, VhalBridge.steer(1))
        assertEquals(VhalBridge.Steer.SENT, VhalBridge.steer(0))
        assertEquals(stop, sets.last())
        // out of Park, in Demo, during an update: the 0 goes out, a direction doesn't
        for (set in listOf<() -> Unit>({ VhalBridge.gear = { Gear.D } }, { VhalBridge.gear = { null } }, { VhalBridge.demo = { true } }, { VhalBridge.flashing = { true } })) {
            VhalBridge.gear = { Gear.P }; VhalBridge.demo = { false }; VhalBridge.flashing = { false }
            set()
            val n = sets.size
            assertEquals(VhalBridge.Steer.FAILED, VhalBridge.steer(2)); assertEquals(n, sets.size)
            assertEquals(VhalBridge.Steer.SENT, VhalBridge.steer(0)); assertEquals(n + 1, sets.size)
        }
        VhalBridge.gear = { Gear.P }; VhalBridge.demo = { false }; VhalBridge.flashing = { false }
        val n = sets.size
        assertEquals(VhalBridge.Steer.CANCELLED, VhalBridge.steer(3) { false })
        // the gear leaves Park while the bridge is asked
        var asked = 0
        VhalBridge.gear = { if (asked++ == 0) Gear.P else Gear.R }
        assertEquals(VhalBridge.Steer.FAILED, VhalBridge.steer(3))
        for (bad in listOf(5, -1, 255)) { VhalBridge.gear = { Gear.P }; assertEquals(VhalBridge.Steer.FAILED, VhalBridge.steer(bad)) }
        assertEquals(n, sets.size)
        // sent, but no clear answer: it may still arrive; the bridge's own refusal is one
        reply = { if (it == up) null else "OK 0" }
        assertEquals(VhalBridge.Steer.UNANSWERED, VhalBridge.steer(1))
        reply = { if (it == up) "ERR refused" else "OK 0" }
        clock += 60_000
        assertEquals(VhalBridge.Steer.FAILED, VhalBridge.steer(1))
    }

    /** The developer page and the remote command have nothing that stops the column again: only the 0 from there. */
    @Test fun theRawWriteSendsOnlyTheColumnsStop() {
        VhalBridge.gear = { Gear.P }
        val p = VhalProps.byName.getValue(VhalBridge.WriteRules.STEER_ADJUST)
        for (v in listOf("1", "2", "3", "4", " 1 ", "01")) assertTrue(v, VhalBridge.writeProp(p, v) is Result.Err)
        assertTrue(sets.isEmpty())
        assertTrue(VhalBridge.writeProp(p, "0").isOk)
        assertEquals(listOf("SETI 557843749 0"), sets)
    }

    @Test fun theColumnsStopWaitsForNoOtherWriteAndNoPacing() {
        val i = VhalProps.byName.getValue(VhalBridge.WriteRules.TPMS_RESET)
        VhalBridge.gear = { Gear.P }
        val stuck = java.util.concurrent.CountDownLatch(1); val go = java.util.concurrent.CountDownLatch(1)
        reply = { if (it.startsWith("SETI ${i.id} ")) { stuck.countDown(); go.await(5, java.util.concurrent.TimeUnit.SECONDS) }; "OK" }
        val other = Thread { VhalBridge.writeProp(i, "1") }.apply { start() }
        assertTrue(stuck.await(5, java.util.concurrent.TimeUnit.SECONDS))
        val t = clock
        val stop = java.util.concurrent.FutureTask { VhalBridge.steer(0) }
        Thread(stop).start()
        try { assertEquals(VhalBridge.Steer.SENT, stop.get(3, java.util.concurrent.TimeUnit.SECONDS)) } finally { go.countDown() }
        assertTrue(other.isAlive || sets.size == 2)
        other.join(5000)
        repeat(5) { assertEquals(VhalBridge.Steer.SENT, VhalBridge.steer(0)) }
        assertEquals("no pacing", t, clock)
    }

    @Test fun everyWriteStopsWhileTheCarIsFlashed() {
        VhalBridge.gear = { Gear.P }
        reply = { "OK" }
        VhalBridge.flashing = { true }
        assertTrue(VhalBridge.writeProp(prop("FISKER_BUS1_ICC_DRVRSEATHEATGREQ"), "1") is Result.Err)
        assertTrue(VhalBridge.writeVolume(10) is Result.Err)
        assertTrue(VhalBridge.writeMute(false) is Result.Err)
        assertTrue(VhalBridge.writeBacklight(1) is Result.Err)
        assertTrue(VhalBridge.writeAmbient(50) is Result.Err)
        assertTrue(VhalBridge.writeClimate(ClimateControl.Control.AUTO, 1) is Result.Err)
        assertTrue(sets.isEmpty())
        // the real check: a non-zero TBOX_FLSFLG, read at most every 5 s
        VhalBridge.resetForTest()
        setUp()
        val flag = VhalProps.byName.getValue(VhalBridge.FLASH_FLAG)
        var flash = "OK 1"
        reply = { l -> if (l == "GETI ${flag.id}") flash else "OK" }
        VhalBridge.gear = { Gear.P }
        VhalBridge.useCarFlashFlag()
        assertTrue(VhalBridge.writeProp(prop("FISKER_BUS1_ICC_DRVRSEATHEATGREQ"), "1") is Result.Err)
        flash = "OK 0"
        assertTrue(VhalBridge.writeProp(prop("FISKER_BUS1_ICC_DRVRSEATHEATGREQ"), "1") is Result.Err)   // still cached
        clock += VhalBridge.FLASH_TTL_MS
        assertTrue(VhalBridge.writeProp(prop("FISKER_BUS1_ICC_DRVRSEATHEATGREQ"), "1").isOk)
    }

    /** What the flag reads when idle isn't known: failed reads don't clear it, and a value seen while driving never counts. */
    @Test fun theFlashFlagKeepsItsLastAnswerAndLearnsItsIdleValue() {
        val flag = VhalProps.byName.getValue(VhalBridge.FLASH_FLAG)
        var flash = "OK 1"; var driving = false
        reply = { l -> if (l == "GETI ${flag.id}") flash else "OK" }
        fun climate(): Boolean { clock += VhalBridge.FLASH_TTL_MS; return VhalBridge.writeClimate(ClimateControl.Control.AUTO, 1).isOk }
        VhalBridge.driven = { driving }
        VhalBridge.useCarFlashFlag()
        assertFalse(climate())
        flash = "ERR no"; assertFalse("a failed read isn't an answer", climate())
        flash = "OK 0"; assertTrue(climate())
        flash = "ERR no"; assertTrue(climate())
        // the main thread is told so first: the flag isn't even read there
        clock += VhalBridge.FLASH_TTL_MS; sent.clear(); VhalBridge.onMainThread = { true }
        assertEquals("not on the main thread", (VhalBridge.writeClimate(ClimateControl.Control.AUTO, 1) as Result.Err).message)
        assertTrue(sent.isEmpty()); VhalBridge.onMainThread = { false }
        // it reads 3 all the time, also on the road: that is its idle value; another value still stops everything
        flash = "OK 3"; assertFalse(climate())
        driving = true; assertTrue(climate())
        driving = false; assertTrue(climate())
        flash = "OK 1"; assertFalse(climate())
    }

    /** The idle value is kept over a restart of Driftwood, so Park works again at once; GatedWrites' own rule isn't touched. */
    @Test fun theFlagsIdleValueSurvivesARestart() {
        val flag = VhalProps.byName.getValue(VhalBridge.FLASH_FLAG)
        var flash = "OK 3"; var driving = false; var saved: Double? = null
        reply = { l -> if (l == "GETI ${flag.id}") flash else "OK" }
        fun climate(): Boolean { clock += VhalBridge.FLASH_TTL_MS; return VhalBridge.writeClimate(ClimateControl.Control.AUTO, 1).isOk }
        fun restart() { VhalBridge.useCarFlashFlag(); VhalBridge.keepFlashIdle(saved) { saved = it } }
        VhalBridge.driven = { driving }
        restart(); assertFalse(climate()); assertNull(saved)
        driving = true; assertTrue(climate()); assertEquals(3.0, saved!!, 0.0)
        driving = false; restart(); assertTrue(climate())
        flash = "OK 1"; assertFalse("another value is still an update", climate())
        assertNotNull(GatedWrites.flashReason(GatedWrites.Readings(3, 1, 1, 0.0, 1, Gear.P, false)))
        // it reads 0 on the road: the saved value wasn't its idle one
        flash = "OK 0"; driving = true; assertTrue(climate()); assertNull(saved)
        driving = false; flash = "OK 3"; assertFalse(climate())
    }

    @Test fun refusedWriteLogsOnce() {
        VhalBridge.gear = { Gear.P }
        repeat(5) { VhalBridge.writeProp(prop("FISKER_BUS1_ECC_AUTOSTS"), "1") }
        assertEquals(1, logs.size)
        assertTrue(sent.isEmpty())
    }


    // ---- the Developer tools list ----

    @Test fun catalogFilterAndSnapshot() {
        assertEquals(listOf("audio", "charging/energy", "climate", "comfort/body", "driver-warning", "gated", "info/other", "read-only"), VhalCatalog.categories)
        val road = VhalProps.ADAS_VIEW.map { it.id }.toSet()
        assertTrue(VhalCatalog.filter("", null).none { it.id in road })   // the Road view's entries: not in the Car data list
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
