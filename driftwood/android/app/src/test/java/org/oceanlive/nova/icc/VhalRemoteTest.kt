package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VhalRemoteTest {
    @Test fun parsesGetAndSet() {
        assertEquals("get" to listOf<Pair<String, String?>>("BUS1_ICC_AIRVOLSET" to null),
            VhalRemote.parse("nova-vhal get BUS1_ICC_AIRVOLSET"))
        assertEquals("set" to listOf<Pair<String, String?>>("A" to "1", "B" to "2"), VhalRemote.parse("nova-vhal set A=1, B=2"))
        assertNull(VhalRemote.parse("nova-vhal set A"))
        assertNull(VhalRemote.parse("nova-vhal rm x"))
        assertNull(VhalRemote.parse("nova-vhal get"))
    }

    @Test fun namesWithOrWithoutPrefix() {
        assertEquals("FISKER_BUS1_ICC_AIRVOLSET", VhalRemote.prop("bus1_icc_airvolset")!!.name)
        assertEquals("FISKER_BUS1_ICC_AIRVOLSET", VhalRemote.prop("FISKER_BUS1_ICC_AIRVOLSET")!!.name)
        assertNull(VhalRemote.prop("NOPE"))
    }

    @Test fun setsInOrderAndStopsAtARefusal() {
        val sent = mutableListOf<String>()
        val out = VhalRemote.run("nova-vhal set BUS1_ICC_ECCSYSSWTCMD=1,BUS1_ICC_MAXFRNTDEFRSTSET=1,BUS1_ICC_AIRVOLSET=3",
            write = { p, v -> sent += "${p.name}=$v"; if (p.name.endsWith("MAXFRNTDEFRSTSET")) VhalBridge.Result.Err("refused: only in Park") else VhalBridge.Result.Ok(null) },
            maySet = true)
        assertEquals(listOf("FISKER_BUS1_ICC_ECCSYSSWTCMD=1", "FISKER_BUS1_ICC_MAXFRNTDEFRSTSET=1"), sent)
        assertTrue(out.contains("ERR refused: only in Park"))
    }

    @Test fun getsEach() {
        val out = VhalRemote.run("nova-vhal get BUS1_BCM_LEFRNTWINSTS,NOPE", read = { VhalBridge.Result.Ok("0") })
        assertTrue(out.contains("FISKER_BUS1_BCM_LEFRNTWINSTS = 0"))
        assertTrue(out.contains("NOPE: not in VhalProps"))
    }

    @Test fun chainsStepsWithWaitAndLog() {
        val sent = mutableListOf<String>(); var slept = 0L; var logged = ""
        val out = VhalRemote.run("nova-vhal set BUS1_ICC_ECCSYSSWTCMD=1,BUS1_ICC_MAXFRNTDEFRSTSET=1; wait 1500; get BUS1_ECC_ACSTS; log",
            read = { VhalBridge.Result.Ok("1") }, write = { p, v -> sent += "${p.name}=$v"; VhalBridge.Result.Ok(null) },
            log = { logged = it; "FSR: setGlobalProperty: Int: X = 1" }, sleep = { slept += it }, now = { 1_000_000L }, maySet = true)
        assertEquals(2, sent.size)
        assertEquals(1500L, slept)
        assertTrue(out.contains("FISKER_BUS1_ECC_ACSTS = 1"))
        assertTrue(out.contains("setGlobalProperty"))
        assertTrue(logged.startsWith("logcat -d -T '") && "grep" in logged)
    }

    @Test fun changesNothingUnlessTheOwnerAllowsIt() {
        val sent = mutableListOf<String>()
        val out = VhalRemote.run("nova-vhal get BUS1_ECC_ACSTS; set BUS1_ICC_ECCSYSSWTCMD=1; get BUS1_ECC_ACSTS",
            read = { VhalBridge.Result.Ok("1") }, write = { p, v -> sent += "${p.name}=$v"; VhalBridge.Result.Ok(null) })
        assertTrue(sent.isEmpty())
        assertTrue(out.contains(VhalRemote.READ_ONLY))
        assertEquals(1, Regex("FISKER_BUS1_ECC_ACSTS = 1").findAll(out).count())         // and the chain ends there
    }

    @Test fun anUnknownNameEndsASetChain() {
        val sent = mutableListOf<String>()
        VhalRemote.run("nova-vhal set NOPE=1,BUS1_ICC_ECCSYSSWTCMD=1; set BUS1_ICC_ECCSYSSWTCMD=1",
            write = { p, v -> sent += "${p.name}=$v"; VhalBridge.Result.Ok(null) }, maySet = true)
        assertTrue(sent.isEmpty())
    }

    @Test fun privateValuesAreNeverSentBack() {
        val p = VhalProps.ALL.first { VhalPrivate.hidden(it.name) }
        var asked = 0
        val out = VhalRemote.run("nova-vhal get ${p.name}", read = { asked++; VhalBridge.Result.Ok("5512345") })
        assertEquals(0, asked)
        assertTrue(out.contains("${p.name} = ${VhalPrivate.HIDDEN}"))
    }

    @Test fun waitIsCapped() {
        var slept = 0L
        VhalRemote.run("nova-vhal wait 99999", sleep = { slept += it })
        assertEquals(10_000L, slept)
    }
}
