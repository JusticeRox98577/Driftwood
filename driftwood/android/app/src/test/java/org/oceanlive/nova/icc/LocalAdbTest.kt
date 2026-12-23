package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Test

class LocalAdbTest {
    @After fun reset() { LocalAdb.yieldToBridge = { false }; LocalAdb.forgetAbsent() }

    /**
     * While Driftwood is yielding the car's adbd to the bridge, it must open no connection — and, crucially, it must not
     * remember adbd as "absent" from the instant refusal, or it would stay away even after the bridge is up. (With no
     * real adbd here, a non-yielded check would instead spend ~24 s failing to connect and then mark it absent.)
     */
    @Test fun yieldingOpensNothingAndDoesNotMarkAdbdAbsent() {
        LocalAdb.forgetAbsent()
        LocalAdb.yieldToBridge = { true }
        assertFalse(LocalAdb.available())
        assertFalse(LocalAdb.answersNow())
        assertFalse("yielding must not poison the no-adbd cache", LocalAdb.knownAbsent())
    }
}
