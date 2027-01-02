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

    @Test fun rotationKeepsTheRunningTask() {
        assertTrue(HomeProjection.upright(1080, 1920)); assertFalse(HomeProjection.upright(1920, 1080))
        val cp = "com.coastplay/com.shilapi.xcertplay.CarPlayHostActivity"
        val home = "org.oceanlive.nova/org.oceanlive.nova.ui.MainActivity"
        val list = """
            Stack id=2 bounds=[0,0][1080,1920] displayId=0 userId=0
            taskId=11: $home bounds=[0,0][1080,1920] userId=0
            taskId=77: $cp bounds=[0,0][1080,1750] userId=0 visible=true
            Hist #0: ActivityRecord{abc u0 $cp t77}
            mCurrentFocus=Window{abc u0 $cp}
        """.trimIndent()
        assertEquals(77, OreoPanel.rotationPair(list, 11)?.second?.id)
        for (bad in listOf(list.replace("visible=true", "visible=false"), list.replace("id=2", "id=1"),
                list.replace("Window{abc u0 $cp", "Window{abc u0 camera"), list.replace("t77}", "t78}")))
            assertTrue(OreoPanel.rotationPair(bad, 11) == null)
        for (host in listOf(true, false)) for (target in listOf(true, false)) assertEquals(CoastPlayKeyWay.APP, CoastPlayKeyWay.of(true, host, target, local = false))
        for (local in listOf(true, false)) {
            for (target in listOf(true, false)) assertEquals(CoastPlayKeyWay.TALL, CoastPlayKeyWay.of(false, true, target, local))
            assertEquals(CoastPlayKeyWay.PANEL, CoastPlayKeyWay.of(false, false, true, local)); assertEquals(CoastPlayKeyWay.APP, CoastPlayKeyWay.of(false, false, false, local))
        }
        // turned, with Driftwood's own window for it: that one, also from the floating Driftwood
        for (target in listOf(true, false)) { assertEquals(CoastPlayKeyWay.TALL, CoastPlayKeyWay.of(true, true, target, true)); assertEquals(CoastPlayKeyWay.PANEL, CoastPlayKeyWay.of(true, false, target, true)) }
        for (f in listOf("ui/StockFrame.kt", "ui/MainActivity.kt")) src(f).let {
            assertTrue(f, "expanded && host != null" in it && "turned = turned" in it)
            assertFalse(f, "CoastPlayKey.turned" in it)
        }
        assertTrue("CoastPlayKeyWay.of(turned, host != null, target != null, HomeProjection.localPanel())" in src("ui/StockFrame.kt"))
        assertFalse("turned too", "projection.upright(w, h)" in src("icc/BackButtonService.kt").substringAfter("private fun tallPanel()").substringBefore("hostComes("))
    }

    /** Full screen on a screen on its side, step by step, from wherever the two windows were. */
    @Test fun turnedFullScreenTakesBothWindowsToTheirPlace() {
        val cp = "com.coastplay/com.shilapi.xcertplay.CarPlayHostActivity"; val home = "org.oceanlive.nova/org.oceanlive.nova.ui.MainActivity"
        fun list(homeStack: Int, homeArea: String, cpStack: Int, cpArea: String): String {
            fun tasks(n: Int) = listOfNotNull("taskId=11: $home bounds=$homeArea userId=0 visible=true".takeIf { homeStack == n }, "taskId=77: $cp bounds=$cpArea userId=0 visible=true".takeIf { cpStack == n })
            return listOf(2, 1).joinToString("\n") { n -> "Stack id=$n bounds=[0,0][1920,1080] displayId=0 userId=0\n" + tasks(n).joinToString("\n") } + "\nHist #0: ActivityRecord{abc u0 $cp t77}"
        }
        val wide = "[0,0][1920,1080]"; val place = OreoPanel.Area(0, 0, 1920, 1080)
        fun step(l: String) = OreoPanel.wideStep(l, 11, place)
        assertEquals("am stack move-task 11 2 false && am task resize 11 0 0 1920 1080", step(list(1, "[0,0][1080,1920]", 1, wide)).command)
        assertEquals("am task resize 11 0 0 1920 1080", step(list(2, "[0,0][1080,1920]", 1, wide)).command)
        assertEquals("am stack move-task 77 2 true", step(list(2, wide, 1, wide)).command)
        assertTrue(step(list(2, wide, 2, "[0,64][1080,864]")).command!!.endsWith("am task resize 77 0 0 1920 1080"))
        assertTrue(step(list(2, wide, 2, wide)).done)
        for (bad in listOf(OreoPanel.Area(0, 0, 1080, 1920), OreoPanel.Area(0, 0, 900, 600))) OreoPanel.wideStep(list(2, wide, 2, "[0,64][1080,864]"), 11, bad).let { assertFalse(it.done); assertEquals(null, it.command) }
        assertEquals("nobody to size", null, step(list(2, wide, 0, wide)).command)
    }

    private fun src(f: String) = java.io.File("src/main/java/org/oceanlive/nova/$f").readText()

    /** The car's Home button leaves the tall view first, and in Drive it puts no floating Driftwood over a CoastPlay in its place. */
    @Test fun theCarsHomeButtonLeavesTheTallView() {
        val open = src("ui/DockStrip.kt").substringAfter("internal fun openDriftwoodAt(").substringBefore("\n}")
        assertTrue(open.indexOf("PanelShortcut.current.tap(returnOnly = true) && placed) return") in 0 until open.indexOf("OpenTab.flow.value = tab"))
        assertTrue("if (s.reversing()) { if (!s.panelKeeps()) s.showOverlay() } else if (s.drivingKnown() && !s.panelHolds()) s.showOverlay() else s.openNova(reason)" in src("icc/BackButtonService.kt"))
    }

    /** After a start Driftwood stands in the full screen stack: it is brought over in front, and only then. */
    @Test fun driftwoodGetsReadyBesideCoastPlay() {
        fun list(stack: Int, size: String = "[1080,1920]") = "Stack id=$stack bounds=[0,0]$size displayId=0 userId=0\n  taskId=2821: org.oceanlive.nova/org.oceanlive.nova.ui.MainActivity bounds=[0,0]$size userId=0 visible=true"
        assertEquals("on its side", "am stack move-task 2821 2 true && am task resize 2821 0 0 1920 1080", OreoPanel.besideCommand(list(1, "[1920,1080]"), 2821))
        assertEquals("am stack move-task 2821 2 true && am task resize 2821 0 0 1080 1920", OreoPanel.besideCommand(list(1), 2821))
        assertEquals("as the default home", OreoPanel.besideCommand(list(1), 2821), OreoPanel.besideCommand(list(0), 2821))
        assertNull("there already", OreoPanel.besideCommand(list(2), 2821)); assertNull(OreoPanel.besideCommand(list(1), 1)); assertNull(OreoPanel.besideCommand("", 2821))
    }

    /** The window is Driftwood's as soon as CoastPlay is asked for, not once the page is drawn again: it may sleep by then. */
    @Test fun thePlaceIsHeldAtOnce() {
        val src = java.io.File("src/main/java/org/oceanlive/nova/ui/PanelWindow.kt").readText()
        assertTrue("HeldPanel.take(this)" in src.substringAfter("var slot: Rect?").substringBefore("private fun asleep"))
        val placing = java.io.File("src/main/java/org/oceanlive/nova/ui/HomeProjection.kt").readText()
        assertEquals("as it gets its place, and at the end", 2, Regex("host\\.wake\\(").findAll(placing).count())
    }

    /** From the Road view back to Home: CoastPlay stands there again if it did before, else the map. */
    @Test fun homeComesBackAsItWas() {
        assertTrue(HomeProjection.comesBack(Tab.ROAD, Tab.HOME, kept = true)); assertFalse("the map was there", HomeProjection.comesBack(Tab.ROAD, Tab.HOME, kept = false))
        assertFalse("only just made", HomeProjection.comesBack(null, Tab.HOME, kept = true)); assertFalse(HomeProjection.comesBack(Tab.ROAD, Tab.ROAD, kept = true))
        assertFalse("it stood beside that page too", HomeProjection.comesBack(Tab.MEDIA, Tab.HOME, kept = true))
    }

    /** What was asked for and had to wait isn't done any more once the driver is elsewhere; what the car's lock holds up is done after it. */
    @Test fun whatWaitedLooksAgain() {
        fun ui(n: String) = java.io.File("src/main/java/org/oceanlive/nova/ui/$n.kt").readText()
        assertTrue("if (HomeProjection.takeOpen(asked) && here()) openNow()" in ui("HomeProjection"))
        val back = ui("MainActivity").substringAfter("HomeProjection.comesBack(").substringBefore("HomeMapFollowsSession(")
        assertTrue(back.indexOf("while (HomeProjection.kept && (org.oceanlive.nova.icc.BackButtonService.lockShowing() || !OreoPanel.reachable(null)))") in 1 until back.indexOf("if (HomeProjection.kept) HomeProjection.requestHost"))
    }
}
