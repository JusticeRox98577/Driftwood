package org.oceanlive.nova.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What a typed or stored number becomes, and which are never called from this screen. */
class DialRulesTest {
    private val sos = { n: String -> n in setOf("911", "112", "08") }
    private fun check(raw: String, phone: String? = "A", calls: List<PhoneCall> = emptyList()) = DialRules.check(raw, phone, calls, sos)
    private fun go(n: String, rest: String? = null) = DialCheck.Go(n, rest)

    @Test fun cleaned() {
        assertEquals(go("5550100"), check("555-0100")); assertEquals(go("+15555550100"), check(" +1 (555) 555-0100 ")); assertEquals(go("5555550100"), check("555.555.0100"))
        assertEquals(go("5550100"), check("\u202A555\u00A0\u20110100\u202C")); assertEquals(go("5550100"), check("٥٥٥٠١٠٠")); assertEquals("letters as on the keys", go("5553569"), check("555-FLOW"))
        assertNull(DialRules.clean("555+0100")); for (bad in listOf("555+0100", "jo@example.org", "555_0100", "()", "5".repeat(33))) assertEquals(bad, DialCheck.No(DialRules.NOT_A_NUMBER), check(bad)); assertEquals(DialCheck.No(DialRules.EMPTY), check("  "))
    }

    /** An extension is for the keypad: its letters must not become digits of the number. */
    @Test fun onlyTheFirstPartIsCalled() {
        assertEquals(go("5550100", "123"), check("555-0100,,123")); assertEquals(go("5550100", "123"), check("555-0100;123")); assertEquals(go("5550100", null), check("555-0100,"))
        for (x in listOf("555-0100 ext. 12", "555-0100x12", "(555-0100) Extension 12")) assertEquals(x, go("5550100", "12"), check(x))
    }

    @Test fun codesNever() { for (c in listOf("*21*5550100#", "#31#5550100", "*67 555-0100", "##002#", "555-0100#", "555*0100", "555-0100,12#")) assertEquals(c, DialCheck.No(DialRules.CODES), check(c)) }

    @Test fun emergencyFirst() {
        val busy = listOf(PhoneCall("1", "A", "5550100", CallState.ACTIVE, false))
        for (n in listOf("911", "9 1 1", "9-1-1", "(911)", "911,1", "911#", "*911", "+911".drop(1), "112", "08")) for (phone in listOf("A", null)) for (calls in listOf(emptyList(), busy)) assertEquals(n, DialCheck.Emergency::class, check(n, phone, calls)::class)
        // exact numbers only: these are ordinary ones
        for (n in listOf("0800 555 0100", "9115", "1911", "1120", "5550911")) assertEquals(n, DialCheck.Go::class, check(n)::class)
    }

    @Test fun refused() {
        assertEquals(DialCheck.No(DialRules.NO_PHONE), check("555-0100", null))
        for (s in CallState.entries) assertEquals("$s", DialCheck.No(DialRules.CALL_ON), check("555-0100", calls = listOf(PhoneCall("1", "B", "", s, false))))
    }
}
