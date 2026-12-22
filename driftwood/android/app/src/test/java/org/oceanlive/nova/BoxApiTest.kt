package org.oceanlive.nova

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BoxApiTest {
    private val pub = "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"

    @Test fun checkCodeIsTheOneThePhoneShows() {
        // the same example as the Ocean Live app's NovaTest.checkCodeIsTheOneTheCarShows
        assertEquals("6D9V-3TQR-2NEQ", BoxApi.checkCode("ABCDEFGH", pub))
        assertEquals("6D9V-3TQR-2NEQ", BoxApi.checkCode("ABCDEFGH", pub.uppercase()))
        // another phone's key (or a swapped one), or another pairing, gives another code
        assertNotEquals("6D9V-3TQR-2NEQ", BoxApi.checkCode("ABCDEFGH", pub.dropLast(1) + "b"))
        assertNotEquals("6D9V-3TQR-2NEQ", BoxApi.checkCode("ABCDEFGJ", pub))
    }

    @Test fun aRefusedPairingSaysWhatItMeans() {
        assertTrue(BoxApi.startProblem(BoxApi.Refused(403, "not signed")).startsWith("Pairing from the car's screen isn't available yet"))
        assertEquals("Couldn't get a pairing code: timeout", BoxApi.startProblem(java.io.IOException("timeout")))
    }
}
