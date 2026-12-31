package org.oceanlive.nova

import org.junit.Assert.assertEquals
import org.junit.Test

class ServiceStartTest {
    private fun started(sdk: Int, plain: () -> Boolean): String {
        val said = ArrayList<String>()
        ServiceStart.start(sdk, plain = { said += "plain"; plain() }, promised = { said += "promised" })
        return said.joinToString()
    }

    @Test fun theOneWithoutATimeLimitComesFirst() {
        assertEquals("plain", started(27) { true })
        // in the background Android refuses it (8 and newer throw), or finds nothing to start
        assertEquals("plain, promised", started(27) { throw IllegalStateException("app is in background") })
        assertEquals("plain, promised", started(27) { false })
        assertEquals("promised", started(35) { true })
    }
}
