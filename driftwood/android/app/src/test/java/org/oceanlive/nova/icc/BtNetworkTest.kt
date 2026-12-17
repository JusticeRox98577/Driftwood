package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BtNetworkTest {
    private val routes = """
        Iface	Destination	Gateway 	Flags	RefCnt	Use	Metric	Mask		MTU	Window	IRTT
        wlan0	0000A8C0	00000000	0001	0	0	0	00FFFFFF	0	0	0
        bnep0	00000000	0102A8C0	0003	0	0	0	00000000	0	0	0
        bnep0	0002A8C0	00000000	0001	0	0	0	00FFFFFF	0	0	0
    """.trimIndent()

    @Test fun panInterfaceNames() {
        assertTrue(BtNetwork.isPanInterface("bnep0"))
        assertTrue(BtNetwork.isPanInterface("bnep12"))
        assertTrue(BtNetwork.isPanInterface("bt-pan"))
        assertFalse(BtNetwork.isPanInterface("wlan0"))
        assertFalse(BtNetwork.isPanInterface("bnep"))
        assertFalse(BtNetwork.isPanInterface("tbox0"))
    }

    @Test fun hexToIp() {
        assertEquals("192.168.2.1", BtNetwork.hexToIp("0102A8C0"))
        assertEquals("192.168.44.1", BtNetwork.hexToIp("012CA8C0"))
        assertNull(BtNetwork.hexToIp("12"))
        assertNull(BtNetwork.hexToIp("zzzzzzzz"))
    }

    @Test fun gatewayFromRoutes() {
        assertEquals("192.168.2.1", BtNetwork.gatewayFor(routes, "bnep0"))
        assertNull(BtNetwork.gatewayFor(routes, "wlan0"))
        assertNull(BtNetwork.gatewayFor(routes, "bnep1"))
        assertNull(BtNetwork.gatewayFor("", "bnep0"))
    }

    @Test fun guessGateway() {
        assertEquals("192.168.2.1", BtNetwork.guessGateway("192.168.2.3"))
        assertEquals("192.168.44.1", BtNetwork.guessGateway("192.168.44.207"))
    }
}
