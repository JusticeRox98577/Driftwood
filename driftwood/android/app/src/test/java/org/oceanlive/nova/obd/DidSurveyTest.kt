package org.oceanlive.nova.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DidSurveyTest {
    @Test fun withoutNovasGearTheSpeedIsTheParkedCheck() {
        assertTrue(DidSurvey.readSpeedAt(16, haveGear = false))
        assertFalse(DidSurvey.readSpeedAt(16, haveGear = true))
        assertTrue(DidSurvey.readSpeedAt(256, haveGear = true))
        assertNull(DidSurvey.notParkedBySpeed(0.0, haveGear = false))
        assertNull(DidSurvey.notParkedBySpeed(null, haveGear = true))          // Nova's gear still guards
        assertTrue(DidSurvey.notParkedBySpeed(null, haveGear = false) != null) // no answer, no gear: stop
        assertTrue(DidSurvey.notParkedBySpeed(30.0, haveGear = true) != null)
    }

    @Test fun defaultRangesExpand() {
        val dids = DidSurvey.expand(DidSurvey.parseRanges(DidSurvey.DEFAULT_RANGES)!!)!!
        // 0100-01FF, 0200-020F, 0400-040F, 0500-051F, 0600-060F, 0A00-0A0F, 2000-21FF, 3000-34FF, 4000-40FF,
        // D000-D1FF, DD00-DDFF, EFF6-EFF9, F180-F1FF, F300-F30F, F400-F40F, F880-F88F
        assertEquals(0x100 + 0x10 + 0x10 + 0x20 + 0x10 + 0x10 + 0x200 + 0x500 + 0x100 + 0x200 + 0x100 + 4 + 0x80 + 0x10 + 0x10 + 0x10, dids.size)
        assertEquals("0100", dids.first())
        assertEquals("F88F", dids.last())
        assertTrue("F190" in dids && "2051" in dids && "01B1" in dids && "0600" in dids && "F403" in dids)
        assertTrue("EFF5" !in dids)   // a key, never read
    }

    @Test fun singleDidsAndOverlapsCountOnce() {
        val dids = DidSurvey.expand(DidSurvey.parseRanges("2000-2002, 2001 f190")!!)!!
        assertEquals(listOf("2000", "2001", "2002", "F190"), dids)
    }

    @Test fun badRangesRefused() {
        assertNull(DidSurvey.parseRanges(""))
        assertNull(DidSurvey.parseRanges("21FF-2000"))
        assertNull(DidSurvey.parseRanges("200"))
        assertNull(DidSurvey.parseRanges("2000-21FG"))
        assertNull(DidSurvey.parseRanges("2000-2100-2200"))
        assertNull(DidSurvey.expand(DidSurvey.parseRanges("0000-FFFF")!!))
    }

    @Test fun everySurveyCommandIsARead() {
        val dids = DidSurvey.expand(DidSurvey.parseRanges(DidSurvey.DEFAULT_RANGES)!!)!!
        val modules = listOf(Ecus.BMS, Ecus.BCM, Ecus.VCU) + Obd.moduleScanAddresses().map {
            val r = Integer.toHexString(it).uppercase(); Ecu(r, r, r, Integer.toHexString(it + 8).uppercase())
        }
        for (m in modules) for (c in DidSurvey.commands(m, dids)) assertTrue(c, ReadOnly.allowed(c))
    }

    @Test fun positiveAnswer() {
        val a = DidSurvey.classify("62 20 47 02 E3 02 DD 02 E0\r\r>", "2047")
        assertEquals(DidSurvey.Answer.Value(listOf(0x02, 0xE3, 0x02, 0xDD, 0x02, 0xE0)), a)
    }

    @Test fun multiFrameAnswer() {
        val a = DidSurvey.classify("00B\r0:62F18C414243\r1:44454647484900\r", "F18C") as DidSurvey.Answer.Value
        assertEquals(8, a.data.size)
    }

    @Test fun refusalAndSilence() {
        assertEquals(DidSurvey.Answer.Refused(0x31), DidSurvey.classify("7F 22 31\r\r>", "2047"))
        assertEquals(DidSurvey.Answer.Silent, DidSurvey.classify("NO DATA\r\r>", "2047"))
        assertEquals(DidSurvey.Answer.Silent, DidSurvey.classify(null, "2047"))
        // a late answer to another DID is not this one's value
        assertEquals(DidSurvey.Answer.Silent, DidSurvey.classify("62204602E3", "2047"))
    }

    @Test fun reportFormat() {
        val hits = listOf(
            DidSurvey.Hit("7E1", "7E9", "BMS", "2047", listOf(0x02, 0xE3), listOf(0x02, 0xE4)),
            DidSurvey.Hit("7E1", "7E9", "BMS", "2050", listOf(0x02, 0xEF), listOf(0x02, 0xEF)),
            DidSurvey.Hit("7E1", "7E9", "BMS", "2061", listOf(0x01)),
            DidSurvey.Hit("7E1", "7E9", "BMS", "F190", emptyList(), redacted = true),
        )
        val mods = listOf(DidSurvey.ModuleResult("7E1", "7E9", "BMS", 100, 4, 90, false))
        val r = DidSurvey.report("2000-2063, F190", mods, hits, listOf("app: 1.0"))
        assertTrue(r.startsWith("Nova Car Probe report: did survey\n"))
        assertTrue("7E1\t2047\t02 E3\t02 E4\tyes" in r)
        assertTrue("7E1\t2050\t02 EF\t02 EF\tno" in r)
        assertTrue("7E1\t2061\t01\t-\t-" in r)
        assertTrue("(VIN, not recorded)" in r)
        assertTrue("7E1/7E9 BMS: asked 100, values 4, refused 90" in r)
        assertTrue("4 value(s), 1 changed" in r)
    }

    @Test fun vinBytesNeverInTheReport() {
        // even if bytes were somehow kept, a redacted hit prints none of them
        val vin = "1FSKR".map { it.code }
        val r = DidSurvey.report("F190", emptyList(), listOf(DidSurvey.Hit("7C1", "7C9", null, "F190", vin, vin, redacted = true)))
        assertFalse("31 46" in r)
        assertNull(DidSurvey.Hit("7C1", "7C9", null, "F190", vin, vin, redacted = true).changed)
    }

    @Test fun responsePendingIsNotARefusal() {
        assertEquals(DidSurvey.Answer.Pending, DidSurvey.classify("7F 22 78\r\r>", "2047"))
        // the ELM327 waits through 78 itself: pending then the real answer counts as the value
        assertEquals(DidSurvey.Answer.Value(listOf(0x01)), DidSurvey.classify("7F 22 78\r62 20 47 01\r\r>", "2047"))
        assertEquals(DidSurvey.Answer.Refused(0x31), DidSurvey.classify("7F 22 78\r7F 22 31\r\r>", "2047"))
    }

    @Test fun vinsAndSerialsAreRedacted() {
        val vin = "VCF1ZBU27PG001234".map { it.code }
        assertEquals("VIN", DidSurvey.redaction("F190", vin))
        assertEquals("serial", DidSurvey.redaction("F18C", listOf(0x41, 0x42)))
        // a VIN copy under another DID, alone or padded
        assertEquals("VIN", DidSurvey.redaction("DD12", listOf(0x00) + vin + listOf(0x00)))
        // the bytes of a VIN seen earlier, even when they don't look like one (lower case, I/O/Q)
        val odd = "vcf1zbu27pg001234".map { it.code }
        assertEquals("VIN", DidSurvey.redaction("F1A0", odd, listOf(odd)))
        assertNull(DidSurvey.redaction("2047", listOf(0x02, 0xE3, 0x02, 0xDD)))
        assertNull(DidSurvey.redaction("F187", "PN-1234".map { it.code }))
        val r = DidSurvey.report("F18C", emptyList(), listOf(DidSurvey.Hit("7E1", "7E9", null, "F18C", emptyList(), redacted = true, redactedAs = "serial")))
        assertTrue("(serial, not recorded)" in r)
    }

    @Test fun aKeyIsNeverReadWhateverTheRange() {
        for (r in listOf("EFF0-EFFF", "E000-FFFF")) {
            val dids = DidSurvey.expand(DidSurvey.parseRanges(r)!!)!!
            assertTrue(r, "EFF5" !in dids)
            assertTrue(r, "EFF4" in dids && "EFF6" in dids)
        }
        assertEquals(emptyList<String>(), DidSurvey.expand(DidSurvey.parseRanges("eff5")!!))
        assertEquals("key", DidSurvey.redaction("EFF5", listOf(1, 2, 3)))
    }

    @Test fun serialCopiesAreRedactedToo() {
        val serial = "SN12345678".map { it.code }
        val known = DidSurvey.serialBytes(listOf(0x00) + serial + listOf(0x20, 0xFF))!!
        assertEquals(serial, known)
        assertNull(DidSurvey.serialBytes(List(16) { 0 }))           // never programmed: nothing to look for
        assertNull(DidSurvey.serialBytes(List(16) { 0x30 }))
        assertEquals("serial", DidSurvey.redaction("DD20", listOf(0x01) + serial, knownSerials = listOf(known)))
        assertNull(DidSurvey.redaction("2047", listOf(0x02, 0xE3), knownSerials = listOf(known)))
        // a copy kept before its original was read loses its bytes once the original is known
        val hits = listOf(DidSurvey.Hit("7E1", "7E9", null, "0101", serial, serial), DidSurvey.Hit("7E1", "7E9", null, "2047", listOf(0x02, 0xE3)))
        val again = DidSurvey.recheck(hits, emptyList(), listOf(known))
        assertTrue(again[0].redacted && again[0].first.isEmpty() && again[0].second == null)
        assertEquals("serial", again[0].redactedAs)
        assertEquals(hits[1], again[1])
    }

    @Test fun surveyTimeoutsLeaveRoomForTheAdapter() {
        assertTrue(DidSurvey.TIMEOUT_MS >= 500)
        assertTrue(DidSurvey.PENDING_TIMEOUT_MS > DidSurvey.TIMEOUT_MS)
    }
}
