package org.oceanlive.nova

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoxApiTest {
    @Test fun theApproveQuestionShowsAShortCheckOfThePhonesKey() {
        fun check(hex: String?) = PhoneKey.parse(hex)?.let { PhoneKey.check(it) }
        assertEquals("6668 7AAD F862", check("00".repeat(32)))           // SHA-256 of 32 zero bytes: 66687aadf862...
        assertEquals(check("ab".repeat(32)), check("AB".repeat(32)))
        assertNull(check(null))
        assertNull(check("00"))
        assertNull(check("zz".repeat(32)))
    }

    @Test fun aRefusedPairingSaysWhatItMeans() {
        assertTrue(BoxApi.startProblem(BoxApi.Refused(403, "not signed")).startsWith("Pairing from the car's screen isn't available yet"))
        assertEquals("Couldn't get a pairing code: timeout", BoxApi.startProblem(java.io.IOException("timeout")))
    }
}
