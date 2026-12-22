package org.oceanlive.nova

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneKeyTest {
    private val hex = (0..31).joinToString("") { "%02x".format(it) }

    /** The same key and words as the Ocean Live app's test (NovaTest.kt there): both screens must show the same check. */
    @Test fun theCheckIsTheSameOnBothScreens() {
        assertEquals("630D CD29 66C4", PhoneKey.check(PhoneKey.parse(hex)!!))
    }

    @Test fun onlyA32ByteKeyIsAKey() {
        assertNull(PhoneKey.parse(null)); assertNull(PhoneKey.parse("")); assertNull(PhoneKey.parse(hex.drop(1)))
        assertNull(PhoneKey.parse("zz" + hex.drop(2)))
        assertNull(PhoneKey.parse("+1" + hex.drop(2)))                       // toInt(16) alone would take a sign
        assertEquals(32, PhoneKey.parse(hex.uppercase())!!.size)
    }

    private val pairing = BoxApi.Pairing("ID", "SECRET")
    private fun request(status: String) = BoxApi.Request(status, null, null)

    @Test fun finishIsTriedAgainUntilTheServerHasIt() {
        var tries = 0; val waits = ArrayList<Long>()
        assertNull(BoxApi.pairFinishSurely(pairing, 1, finish = { _, _ -> if (++tries < 3) throw java.io.IOException("offline") },
            poll = { throw java.io.IOException("offline") }, wait = { waits.add(it) }))
        assertEquals(3, tries); assertEquals(listOf(1500L, 3000L), waits)
        // an answer that got lost: the server already has it
        tries = 0
        assertNull(BoxApi.pairFinishSurely(pairing, 1, finish = { _, _ -> tries++; throw java.io.IOException("reset") }, poll = { request("paired") }, wait = {}))
        assertEquals(1, tries)
    }

    @Test fun aRefusalIsNotTriedAgain() {
        var tries = 0
        assertEquals("expired", BoxApi.pairFinishSurely(pairing, 1, finish = { _, _ -> tries++; throw BoxApi.Refused(410, "expired") },
            poll = { request("waiting") }, wait = {}))
        assertEquals(1, tries)
        assertTrue(BoxApi.isFinal(BoxApi.Refused(404, "")))
        assertFalse(BoxApi.isFinal(BoxApi.Refused(429, ""))); assertFalse(BoxApi.isFinal(BoxApi.Refused(503, "")))
        assertFalse(BoxApi.isFinal(java.io.IOException()))
    }
}
