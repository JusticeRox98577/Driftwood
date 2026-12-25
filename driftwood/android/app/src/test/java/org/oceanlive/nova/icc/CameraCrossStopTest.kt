package org.oceanlive.nova.icc

import android.content.Context
import app.cash.paparazzi.Paparazzi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Stopped with the service, the place over the X is gone and stays gone, also when a look at the car was still under way. */
class CameraCrossStopTest {
    @get:Rule val paparazzi = Paparazzi(theme = "android:Theme.Material.NoActionBar")
    private val put = CameraCrossRunner::class.java.getDeclaredMethod("put", Context::class.java, Integer::class.java, Int::class.javaPrimitiveType).apply { isAccessible = true }
    private fun field(name: String) = CameraCrossRunner::class.java.getDeclaredField(name).apply { isAccessible = true }.get(CameraCrossRunner)
    private fun put(view: Int?, run: Int) { put.invoke(CameraCrossRunner, paparazzi.context, view, run) }

    @After fun back() = CameraCrossRunner.stop()

    @Test fun aLookFromBeforeTheStopPutsNothingUp() {
        val run = field("generation") as Int
        put(2, run); assertEquals(2, field("view"))
        CameraCrossRunner.stop(); assertEquals(null, field("view"))
        put(2, run); assertEquals("its answer came after the stop", null, field("view"))
        // nor does it take away what the next run has up
        val next = field("generation") as Int
        put(3, next); put(null, run); assertEquals(3, field("view")); put(null, next); assertEquals(null, field("view"))
    }
}
