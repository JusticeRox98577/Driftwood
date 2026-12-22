package org.oceanlive.nova

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoxApiTest {
    @Test fun theApproveQuestionShowsAShortCheckOfThePhonesKey() {
        assertEquals("6668 7AAD", BoxApi.keyCheck("00".repeat(32)))      // SHA-256 of 32 zero bytes: 66687aadf862...
        assertEquals(BoxApi.keyCheck("ab".repeat(32)), BoxApi.keyCheck("AB".repeat(32)))
        assertNull(BoxApi.keyCheck(null))
        assertNull(BoxApi.keyCheck("00"))
        assertNull(BoxApi.keyCheck("zz".repeat(32)))
    }

    @Test fun aRefusedPairingSaysWhatItMeans() {
        assertTrue(BoxApi.startProblem(BoxApi.Refused(403, "not signed")).startsWith("Pairing from the car's screen isn't available yet"))
        assertEquals("Couldn't get a pairing code: timeout", BoxApi.startProblem(java.io.IOException("timeout")))
    }
}
