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
}
