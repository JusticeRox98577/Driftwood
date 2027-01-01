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

    /** Full screen can be left with the gear unread, and the page comes in front of CoastPlay then; never in Reverse, over a camera or under the lock. */
    @Test fun theWayOutNeedsNoGear() {
        val unread = OreoPanel.entry(null, false)
        assertEquals(unread, OreoPanel.entry(org.oceanlive.nova.link.Gear.UNKNOWN, false))
        assertTrue(PanelShortcut.answers(expanded = true, unread)); assertTrue(OreoPanel.pageMayCome(unread, lock = false))
        assertFalse("not into it", PanelShortcut.answers(expanded = false, unread))
        assertFalse("under the lock", OreoPanel.pageMayCome(unread, lock = true))
        for (gear in listOf(org.oceanlive.nova.link.Gear.P, org.oceanlive.nova.link.Gear.D)) for (expanded in listOf(true, false))
            assertTrue(PanelShortcut.answers(expanded, OreoPanel.entry(gear, false)))
        for (blocked in listOf(OreoPanel.entry(org.oceanlive.nova.link.Gear.R, false), OreoPanel.entry(null, true))) {
            for (expanded in listOf(true, false)) assertFalse(PanelShortcut.answers(expanded, blocked))
            assertFalse(OreoPanel.pageMayCome(blocked, lock = false))
        }
        // the screen's own code asks them
        assertTrue("PanelShortcut.answers(expanded, OreoPanel.entry())" in src("ui/PanelShortcut.kt"))
        val leave = src("ui/HomeProjection.kt").substringAfter("!OreoPanel.usable() -> {").substringBefore("}")
        assertTrue("first of all: not over the car's own camera", src("ui/HomeProjection.kt").substringBefore("!OreoPanel.usable() -> {").trimEnd().endsWith("!OreoPanel.usable() && OreoPanel.carShowsCamera() -> Unit"))
        assertTrue(OreoPanel.showsCamera(1)); assertFalse(OreoPanel.showsCamera(0)); assertFalse("never read", OreoPanel.showsCamera(null))
        assertTrue(leave.indexOf("finish(false)") in 0 until leave.indexOf("OreoPanel.pageMayCome(") && "host.comeForward()" in leave)
    }

    /** Turned, CoastPlay opens as an app of its own, and a tall view that is up is left. */
    @Test fun aTurnedScreenHasNoTallView() {
        assertTrue(HomeProjection.upright(1080, 1920)); assertFalse(HomeProjection.upright(1920, 1080))
        assertTrue(HomeProjection.tallStands(expanded = true, turned = false)); assertFalse(HomeProjection.tallStands(expanded = true, turned = true))
        for (host in listOf(true, false)) for (target in listOf(true, false)) assertEquals(CoastPlayKeyWay.APP, CoastPlayKeyWay.of(true, host, target))
        assertEquals(CoastPlayKeyWay.TALL, CoastPlayKeyWay.of(false, true, true)); assertEquals(CoastPlayKeyWay.TALL, CoastPlayKeyWay.of(false, true, false))
        assertEquals(CoastPlayKeyWay.PANEL, CoastPlayKeyWay.of(false, false, true)); assertEquals(CoastPlayKeyWay.APP, CoastPlayKeyWay.of(false, false, false))
        for (f in listOf("ui/StockFrame.kt", "ui/MainActivity.kt")) src(f).let {
            assertTrue(f, "HomeProjection.tallStands(expanded, turned) && host != null" in it)
            assertTrue(f, Regex("if \\(expanded && turned\\) \\S*LaunchedEffect\\(Unit\\) \\{.*expanded = false").containsMatchIn(it))
        }
        assertTrue("CoastPlayKeyWay.of(turned, host != null, target != null)" in src("ui/StockFrame.kt"))
        assertTrue("projection.upright(w, h)" in src("icc/BackButtonService.kt").substringAfter("private fun tallPanel()").substringBefore("hostComes("))
    }

    private fun src(f: String) = java.io.File("src/main/java/org/oceanlive/nova/$f").readText()

    /** The car's Home button leaves the tall view first, and in Drive it puts no floating Driftwood over a CoastPlay in its place. */
    @Test fun theCarsHomeButtonLeavesTheTallView() {
        val open = src("ui/DockStrip.kt").substringAfter("internal fun openDriftwoodAt(").substringBefore("\n}")
        assertTrue(open.indexOf("PanelShortcut.current.tap(returnOnly = true) && placed) return") in 0 until open.indexOf("OpenTab.flow.value = tab"))
        assertTrue("if (s.reversing() || s.drivingKnown() && !s.panelHolds()) s.showOverlay() else s.openNova(reason)" in src("icc/BackButtonService.kt"))
    }
}
