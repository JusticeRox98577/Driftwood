package org.oceanlive.nova.icc

/**
 * Test tools of the head unit's maker that are on every car with an icon of their own. Driftwood neither lists nor starts
 * them. "BridgeTester" is easily taken for Driftwood's own bridge, and its first choice, one tap away, is a factory reset of
 * the driver display.
 */
object WorkshopTools {
    private val PACKAGES = setOf("com.harman.bridgetester")
    fun isOne(pkg: String?): Boolean = pkg in PACKAGES
}
