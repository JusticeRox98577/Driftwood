package org.oceanlive.nova.ui

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsKeptTest {
    @After fun clean() { SettingsKept.forget(); EnergyKept.forget(); Tab.entries.take(2).forEach(PageKept::shown) }

    /** CoastPlay closed on the Charging tab: the floating Driftwood shows Charging, not Now. */
    @Test fun energyGoesOnWithItsTab() {
        EnergyKept.note(1, "Charging") { copy(detail = null) }; EnergyKept.note(1, "Charging") { copy(charge = ChargeView.entries.last()) }
        assertEquals(EnergyKept.At("Charging", charge = ChargeView.entries.last()), EnergyKept.from(2)); assertNull("its own", EnergyKept.from(1))
        EnergyKept.note(1, "Battery") { copy(section = BatterySection.Thermal) }
        assertEquals("another tab starts at its own beginning", EnergyKept.At("Battery", section = BatterySection.Thermal), EnergyKept.from(2))
        EnergyKept.forget(); assertNull(EnergyKept.from(2))
    }

    /** CoastPlay hidden: the floating Driftwood takes over, and Settings stays behind "More", as far down as it was. */
    @Test fun theOtherScreenGoesOnWhereThisOneStood() {
        SettingsKept.note(1) { copy(more = true, down = 400) }; SettingsKept.fold("Updates", true)
        assertEquals(SettingsKept.At(more = true, down = 400), SettingsKept.from(2)); assertEquals(true, SettingsKept.section(2, "Updates"))
        assertNull("its key tapped again: from the start", SettingsKept.from(1)); assertNull(SettingsKept.section(1, "Updates"))
        SettingsKept.forget(); assertNull("another page was opened meanwhile", SettingsKept.from(2)); assertNull(SettingsKept.section(2, "Updates"))
    }

    /** Every other page goes on in the other screen as well, until another page is opened. */
    @Test fun aPageGoesOnInTheOtherScreen() {
        PageKept.note(1, Tab.PHONE, "tab", 2); PageKept.note(1, Tab.PHONE, "which", null)
        assertEquals(2, PageKept.from(2, Tab.PHONE, "tab")!!.value); assertNull(PageKept.from(2, Tab.PHONE, "which")!!.value)
        assertNull("its key tapped again", PageKept.from(1, Tab.PHONE, "tab")); assertNull("a picture", PageKept.from(0, Tab.PHONE, "tab")); assertNull(PageKept.from(2, Tab.MEDIA, "tab"))
        PageKept.shown(Tab.PHONE); assertEquals(2, PageKept.from(2, Tab.PHONE, "tab")!!.value)
        PageKept.shown(Tab.HOME); assertNull(PageKept.from(2, Tab.PHONE, "tab"))
    }

    /** The small road view says where it never lies, on the page and in the search. */
    @Test fun theSmallRoadViewSaysWhereItNeverLies() {
        fun ui(name: String) = java.io.File("src/main/java/org/oceanlive/nova/ui/$name.kt").readText()
        assertTrue("Never over Driftwood or CoastPlay." in ui("SettingsScreen") && "Never over Driftwood or CoastPlay." in ui("SettingsIndex"))
    }
}
