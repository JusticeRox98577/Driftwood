package org.oceanlive.novaswitch.logic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.novaswitch.logic.CallerCheck.Read

class CallerCheckTest {
    private val pub = listOf(Pins.PUBLIC_CERT)
    private val test = "11".repeat(32)

    @Test fun publicNovaMayRead() = assertEquals(Read.OK, CallerCheck.mayRead(listOf(Pins.NOVA), pub, Step.INSTALLED))

    @Test fun othersMayNot() {
        assertEquals(Read.NOT_NOVA, CallerCheck.mayRead(null, pub, Step.INSTALLED))
        assertEquals(Read.NOT_NOVA, CallerCheck.mayRead(emptyList(), pub, Step.INSTALLED))
        assertEquals(Read.NOT_NOVA, CallerCheck.mayRead(listOf("com.evil"), pub, Step.INSTALLED))
        assertEquals(Read.SHARED_UID, CallerCheck.mayRead(listOf(Pins.NOVA, "com.evil"), pub, Step.INSTALLED))
        assertEquals(Read.WRONG_SIGNER, CallerCheck.mayRead(listOf(Pins.NOVA), listOf(test), Step.INSTALLED))
        assertEquals(Read.WRONG_SIGNER, CallerCheck.mayRead(listOf(Pins.NOVA), null, Step.INSTALLED))
    }

    @Test fun onlyOnceAndOnlyAtTheRightStep() {
        for (s in Step.values()) if (s != Step.INSTALLED) assertEquals(s.name, Read.NOT_NOW, CallerCheck.mayRead(listOf(Pins.NOVA), pub, s))
    }

    @Test fun settingsSourcePinned() {
        val pins = setOf(test)
        assertTrue(CallerCheck.isTestNova(Pins.NOVA, listOf(test), false, pins, lenient = false))
        assertFalse(CallerCheck.isTestNova(Pins.NOVA, listOf("22".repeat(32)), false, pins, lenient = true))
        assertFalse(CallerCheck.isTestNova("com.evil", listOf(test), false, pins, lenient = true))
        assertFalse(CallerCheck.isTestNova(null, listOf(test), false, pins, lenient = true))
        assertFalse(CallerCheck.isTestNova(Pins.NOVA, listOf(test), true, pins, lenient = true))
        assertFalse(CallerCheck.isTestNova(Pins.NOVA, null, false, pins, lenient = true))
        assertFalse(CallerCheck.isTestNova(Pins.NOVA, listOf(test, test), false, pins, lenient = true))
        assertFalse(CallerCheck.isTestNova(Pins.NOVA, pub, false, setOf(Pins.PUBLIC_CERT), lenient = true))
    }

    @Test fun settingsSourceUnpinned() {
        assertTrue(CallerCheck.isTestNova(Pins.NOVA, listOf(test), false, emptySet(), lenient = true))
        assertFalse(CallerCheck.isTestNova(Pins.NOVA, listOf(test), false, emptySet(), lenient = false))
        assertFalse(CallerCheck.isTestNova(Pins.NOVA, pub, false, emptySet(), lenient = true))
    }

    @Test fun handOverUriMustBeTestNovasFileProvider() {
        val pins = setOf(test)
        assertTrue(CallerCheck.uriOk("content", Pins.NOVA_FILES))
        // file:// ignores the authority and opens the path: refused whatever it names
        assertFalse(CallerCheck.uriOk("file", Pins.NOVA_FILES))
        assertFalse(CallerCheck.uriOk("file", "org.oceanlive.nova.update"))
        assertFalse(CallerCheck.uriOk(null, Pins.NOVA_FILES))
        // Nova's other (exported) providers are not the hand-over provider
        assertFalse(CallerCheck.uriOk("content", "org.oceanlive.nova.update"))
        assertFalse(CallerCheck.uriOk("content", "org.oceanlive.nova.cardata"))
        assertFalse(CallerCheck.uriOk("content", null))
        assertTrue(CallerCheck.sourceOk("content", Pins.NOVA_FILES, Pins.NOVA, listOf(test), false, pins, lenient = false))
        assertFalse(CallerCheck.sourceOk("file", Pins.NOVA_FILES, Pins.NOVA, listOf(test), false, pins, lenient = true))
        assertFalse(CallerCheck.sourceOk("content", Pins.NOVA_FILES, "com.evil", listOf(test), false, pins, lenient = true))
        assertFalse(CallerCheck.sourceOk("content", Pins.NOVA_FILES, Pins.NOVA, listOf("22".repeat(32)), false, pins, lenient = true))
    }

    @Test fun parseCerts() {
        assertEquals(setOf(test, "aa".repeat(32)), Pins.parseCerts(" $test ,AA${"aa".repeat(31)},nothex,"))
        assertTrue(Pins.parseCerts("").isEmpty())
    }
}
