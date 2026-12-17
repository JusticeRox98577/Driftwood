package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeatureCheckTest {
    @Test fun picksFeatureAndCodingStrings() {
        assertTrue(FeatureCheck.interesting("BLOCKED_FEATURES"))
        assertTrue(FeatureCheck.interesting("getBlockedFeatureList"))
        assertTrue(FeatureCheck.interesting("\"carCoding\": \"0A1F\""))
        assertTrue(FeatureCheck.interesting("isAdaptiveCruiseAvailable"))
        assertTrue(FeatureCheck.interesting("ACC_ENABLE"))
        assertTrue(FeatureCheck.interesting("featureFlag"))
        assertFalse(FeatureCheck.interesting("onAccelerationChanged"))
        assertFalse(FeatureCheck.interesting("AccessoryPower"))
        assertFalse(FeatureCheck.interesting("levelPercentage"))
    }

    @Test fun vinsAreCut() {
        assertEquals("[ro.vin]: […1234]", FeatureCheck.redactVin("[ro.vin]: [VCF1ABC12PG001234]"))
        assertEquals("ACC_ENABLE_FEATURE", FeatureCheck.redactVin("ACC_ENABLE_FEATURE"))
        assertEquals("ABCDEFGHJKLMNPRST", FeatureCheck.redactVin("ABCDEFGHJKLMNPRST")) // no digit: not a VIN
    }
}
