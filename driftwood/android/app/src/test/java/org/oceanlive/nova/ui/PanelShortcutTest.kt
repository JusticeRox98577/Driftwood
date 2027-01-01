package org.oceanlive.nova.ui

import org.junit.Assert.*
import org.junit.Test

class PanelShortcutTest {
    @Test fun swapExpandsAndBothReturnActionsShareTheSameHandler() {
        val shortcut = PanelShortcut()
        var opens = 0
        var returns = 0
        val panel = PanelShortcut.Action(false, { true }) { opens++ }
        val full = PanelShortcut.Action(true, { true }) { returns++ }
        assertFalse(shortcut.tap(false))
        shortcut.attach(panel)
        assertEquals(false, shortcut.expanded())
        assertFalse(shortcut.tap(true))
        assertTrue(shortcut.tap(false))
        shortcut.attach(full)
        shortcut.detach(panel)
        assertEquals(true, shortcut.expanded())
        assertTrue(shortcut.tap(false))
        assertTrue(shortcut.tap(true))
        shortcut.detach(full)
        assertNull(shortcut.expanded())
        assertFalse(shortcut.tap(false))
        assertEquals(1, opens)
        assertEquals(2, returns)
    }

    @Test fun coveredOrInactiveActivityDoesNotInterceptTheService() {
        val shortcut = PanelShortcut()
        shortcut.attach(PanelShortcut.Action(true, { false }) { fail() })
        assertNull(shortcut.expanded())
        assertFalse(shortcut.tap(false))
        assertFalse(shortcut.tap(true))
    }

    /** In the tall view CoastPlay has the focus, but Android never said that it came up: Driftwood is still the last screen it named. */
    @Test fun theTallViewIsDriftwoodsWhicheverHasTheFocus() {
        val nova = "org.oceanlive.nova"
        for (front in listOf(nova, "com.coastplay")) assertTrue(front, PanelShortcut.ours(true, front, nova))
        for (front in listOf("com.google.android.apps.maps", "com.android.settings")) assertFalse("$front", PanelShortcut.ours(true, front, nova))
        assertFalse("no window of CoastPlay's", PanelShortcut.ours(false, nova, nova))
        assertTrue("without the buttons service", PanelShortcut.ours(true, null, nova)); assertFalse(PanelShortcut.ours(false, null, nova))
    }

    /** The tall view ends where the page it stands in place of ends (the car: 1350 x 2400 dp), not a little lower, behind the climate bar. */
    @Test fun theTallViewEndsWithThePage() {
        for (lift in listOf(0f, 44f, 79f, 240f)) for (slot in StockSizes.Slot.entries) {
            val z = StockSizes.of(1350f, 2400f, 9, slot, lift)
            assertEquals("$slot $lift", 2400f - lift - 18.5f, z.menu.bottom, .01f)
            z.media?.let { assertEquals(z.menu.bottom, it.bottom, .01f) }
        }
        assertTrue("foot = (maxHeight.value - base.menu.bottom)" in java.io.File("src/main/java/org/oceanlive/nova/ui/StockFrame.kt").readText())
    }

    /** The car's Home button leaves the tall view first, and in Drive it puts no floating Driftwood over a CoastPlay in its place. */
    @Test fun theCarsHomeButtonLeavesTheTallView() {
        fun src(f: String) = java.io.File("src/main/java/org/oceanlive/nova/$f").readText()
        val open = src("ui/DockStrip.kt").substringAfter("internal fun openDriftwoodAt(").substringBefore("\n}")
        assertTrue(open.indexOf("PanelShortcut.current.tap(returnOnly = true) && placed) return") in 0 until open.indexOf("OpenTab.flow.value = tab"))
        assertTrue("if (s.drivingKnown() && (s.reversing() || !s.panelHolds())) s.showOverlay() else s.openNova(reason)" in src("icc/BackButtonService.kt"))
    }
}
