package org.oceanlive.nova.icc

import org.junit.Assert.assertFalse

/** Waits until the climate strip's reader is done: it works on a thread of its own, and starts no second reading meanwhile. */
internal fun stripHasRead() {
    val reading = ClimateOverlay::class.java.getDeclaredField("reading").apply { isAccessible = true }
    repeat(2_500) { if (!reading.getBoolean(ClimateOverlay)) return; Thread.sleep(2) }
    assertFalse("the strip still reads", reading.getBoolean(ClimateOverlay))
}
