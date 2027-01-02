package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pages of the drivers and of their steering wheel, as they are written. */
class DriversAndWheelTest {
    @Test fun guestAndMotionHaveInertBackgroundsInBothHosts() {
        fun ui(name: String) = java.io.File("src/main/java/org/oceanlive/nova/ui/$name.kt").readText()
        assertFalse(".press { }" in ui("GuestSetup"))
        assertTrue("indication = null" in ui("GuestSetup"))
        val progress = ui("DriverPositionGuide")
        assertTrue("Button(onClick = stop" in progress && "fillMaxSize().overPanel()" in progress)
        assertFalse("awaitFirstDown" in progress || "awaitFirstDown" in ui("WheelBack"))
        assertTrue("Move to saved position" in ui("SteeringWheelCard") && "rests && parked && away" in ui("SteeringWheelCard"))
        assertFalse("the Car page has the keys themselves, as Settings", "\"Adjust\"" in ui("SteeringWheelCard") || "\"Adjust\"" in ui("StockPages"))
        assertTrue("SteeringWheelCard()" in ui("StockPages") && "SteeringWheelCard()" in ui("CarScreen"))
        assertTrue("Profiles.flushOnExit()" in ui("MainActivity"))
        assertTrue("Profiles.flushOnExit()" in java.io.File("src/main/java/org/oceanlive/nova/icc/DriveOverlay.kt").readText())
    }

    @Test fun theWheelIsOfferedOnlyAfterSomebodyElse() {
        assertTrue(WheelBack.another("guest", "a", guest = false)); assertTrue(WheelBack.another("b", "a", guest = false))
        val host = java.io.File("src/main/java/org/oceanlive/nova/ui/WheelBack.kt").readText()
        assertTrue("a guest is somebody else too, or the way back from one goes unseen", "val active = state.active" in host && "LaunchedEffect(active)" in host)
        assertTrue("another driver or screen ends it", listOf("going === target", "here()", "Profiles.state.value.driver?.id == active", "DriveOverlay.showing == floating", "cars.profiles.value === saved").all { it in host.substringAfter("recall(target) {").substringBefore("}") })
        assertFalse("who drives as Driftwood starts", WheelBack.another(null, "a", guest = false)); assertFalse(WheelBack.another("a", "a", guest = false))
        assertFalse(WheelBack.another("a", "guest", guest = true)); assertFalse(WheelBack.another("a", null, guest = false))
    }

    /** "Manage drivers" under "Who's driving?" leads to the drivers, in both looks, not to what was open last. */
    @Test fun manageDriversOpensTheDrivers() {
        assertTrue("SettingsFocus.request(\"Profiles\", option = StockFirst.DRIVER.name); openTab(Tab.SETTINGS)" in java.io.File("src/main/java/org/oceanlive/nova/ui/ProfileUi.kt").readText())
        val r = SettingsFocus.Request("Profiles", 1, 0, option = StockFirst.DRIVER.name)
        assertEquals(StockName.PROFILE, StockFirst.meant(r)!!.under); assertEquals(SettingsCategory.DRIVERS, SettingsCategory.of(SettingsCategory.asked(r)))
    }
}
