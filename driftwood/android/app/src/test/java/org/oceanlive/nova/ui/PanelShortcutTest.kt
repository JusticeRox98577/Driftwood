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

    /** In the expanded view CoastPlay only got another size, so Driftwood still counts as the app in front. */
    @org.junit.Test fun driftwoodsScreenWithCoastPlayInItIsOurs() {
        val nova = "org.oceanlive.nova"
        org.junit.Assert.assertTrue(PanelShortcut.ours(true, nova, nova)); org.junit.Assert.assertTrue(PanelShortcut.ours(true, org.oceanlive.nova.icc.CoastPlaySwap.PACKAGES.first(), nova))
        org.junit.Assert.assertTrue("without the buttons service", PanelShortcut.ours(true, null, nova))
        for (other in listOf("com.google.android.apps.maps", "com.android.settings")) org.junit.Assert.assertFalse(other, PanelShortcut.ours(true, other, nova))
        org.junit.Assert.assertFalse("no window of CoastPlay's", PanelShortcut.ours(false, nova, nova))
    }

    /** The car's Home button leaves the expanded view before anything else. */
    @org.junit.Test fun theCarsHomeButtonLeavesTheExpandedView() {
        val open = java.io.File("src/main/java/org/oceanlive/nova/ui/DockStrip.kt").readText().substringAfter("internal fun openDriftwoodAt(").substringBefore("\n}")
        org.junit.Assert.assertTrue(open.indexOf("PanelShortcut.current.tap(returnOnly = true)) return") in 0 until open.indexOf("OpenTab.flow.value = tab"))
    }
}
