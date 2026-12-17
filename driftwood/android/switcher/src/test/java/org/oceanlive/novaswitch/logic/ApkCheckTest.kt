package org.oceanlive.novaswitch.logic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApkCheckTest {
    private val sha = "ab".repeat(32)
    private val want = ApkExpected(sha, 1000)
    private val good = ApkFacts(sha, 1000, Pins.NOVA, listOf(Pins.PUBLIC_CERT), 10_000_000)

    private fun refused(f: ApkFacts, w: ApkExpected = want) = ApkCheck.verify(w, f) is ApkVerdict.Refused

    @Test fun acceptsThePublicNova() = assertEquals(ApkVerdict.Ok, ApkCheck.verify(want, good))
    @Test fun acceptsUpperCaseHashes() = assertEquals(ApkVerdict.Ok, ApkCheck.verify(ApkExpected(sha.uppercase(), 1000), good.copy(sha256 = sha.uppercase())))
    @Test fun acceptsLaterVersions() = assertEquals(ApkVerdict.Ok, ApkCheck.verify(want, good.copy(versionCode = 10_200_003)))

    @Test fun refusesWrongHash() = assertTrue(refused(good.copy(sha256 = "cd".repeat(32))))
    @Test fun refusesMissingOrMalformedExpectedHash() {
        assertTrue(refused(good, ApkExpected("", 1000)))
        assertTrue(refused(good, ApkExpected("abc", 1000)))
    }
    @Test fun refusesWrongSize() = assertTrue(refused(good.copy(size = 999)))
    @Test fun refusesNonsenseExpectedSize() {
        assertTrue(refused(good.copy(size = 0), ApkExpected(sha, 0)))
        assertTrue(refused(good.copy(size = -1), ApkExpected(sha, -1)))
        assertTrue(refused(good.copy(size = Pins.MAX_APK_BYTES + 1), ApkExpected(sha, Pins.MAX_APK_BYTES + 1)))
    }
    @Test fun refusesNotAnApp() = assertTrue(refused(good.copy(packageName = null)))
    @Test fun refusesOtherPackage() = assertTrue(refused(good.copy(packageName = "org.oceanlive.nova.evil")))
    @Test fun refusesTestKey() = assertTrue(refused(good.copy(signers = listOf("11".repeat(32)))))
    @Test fun refusesUnreadableOrMultipleSigners() {
        assertTrue(refused(good.copy(signers = null)))
        assertTrue(refused(good.copy(signers = emptyList())))
        assertTrue(refused(good.copy(signers = listOf(Pins.PUBLIC_CERT, "11".repeat(32)))))
    }
    @Test fun refusesTestVersions() {
        assertTrue(refused(good.copy(versionCode = 9_999_999)))
        assertTrue(refused(good.copy(versionCode = 1_005)))   // a 0.1.x code
    }

    @Test fun isPublic() {
        assertTrue(ApkCheck.isPublic(listOf(Pins.PUBLIC_CERT)))
        assertTrue(ApkCheck.isPublic(listOf(Pins.PUBLIC_CERT.uppercase())))
        assertFalse(ApkCheck.isPublic(null))
        assertFalse(ApkCheck.isPublic(listOf("11".repeat(32))))
        assertFalse(ApkCheck.isPublic(listOf(Pins.PUBLIC_CERT, Pins.PUBLIC_CERT)))
    }
}
