package org.oceanlive.nova.ui

import org.junit.Assert.*
import org.junit.Test
import org.oceanlive.nova.link.Gear

class OreoPanelTest {
    @Test fun panelAdoptionIncludesWindowOriginAndOnlyAllowsRounding() {
        val slot = requireNotNull(portraitPanel(1350f, 2320f))
        val top = 19 + (slot.y * .8f).toInt()
        val bottom = top + (slot.h * .8f).toInt()
        assertEquals(83, top)
        assertEquals(883, bottom)
        assertTrue(fitsPlayer(0, 83 - top, 0, 883 - bottom))
        assertTrue(fitsPlayer(0, 1, 0, -1))
        assertFalse(fitsPlayer(0, -top, 0, 1920 - bottom))
        assertFalse(fitsPlayer(250, 351, -250, 100))
    }

    @org.junit.Test fun parkedHandoffExpiresAndNeverReplaysInDriveOrOverCamera() {
        for (state in OreoPanel.Entry.entries) {
            org.junit.Assert.assertEquals(state == OreoPanel.Entry.PANEL, OreoPanel.acceptHandoff(400, state))
            org.junit.Assert.assertFalse(OreoPanel.acceptHandoff(OreoPanel.HANDOFF_MS + 1, state))
        }
    }

    @org.junit.Test fun retriesOnlyTheResizeOnce() {
        val attempts = OreoPanel.FitAttempts()
        val resize = "am task resize 9 0 64 1080 840"
        val move = "am stack move-task 9 2 true"
        org.junit.Assert.assertTrue(attempts.allow(move))
        org.junit.Assert.assertFalse(attempts.allow(move))
        org.junit.Assert.assertTrue(attempts.allow(resize))
        org.junit.Assert.assertTrue(attempts.allow(resize))
        org.junit.Assert.assertFalse(attempts.allow(resize))
    }

    @Test fun aLaterTryRepeatsResizesButNeverAStackMove() {
        val attempts = OreoPanel.FitAttempts()
        val resize = "am task resize 9 0 64 1080 840"
        val moves = listOf("am stack move-task 9 2 true", "am stack move-task 8 2 false && am task resize 8 0 0 1080 1920")
        for (move in moves) assertTrue(attempts.allow(move))
        repeat(2) { assertTrue(attempts.allow(resize)) }
        attempts.resume()
        for (move in moves) assertFalse(attempts.allow(move))
        repeat(2) { assertTrue(attempts.allow(resize)) }
        assertFalse(attempts.allow(resize))
    }

    @Test fun neverPullsBackAWindowMovedByHand() {
        val stray = "[270,451][810,1353]"
        val launched = "[0,64][1080,863]"
        val slot = "[0,64][1080,864]"
        val hand = "[100,300][900,1100]"
        val attempts = OreoPanel.FitAttempts(launched)
        assertTrue(attempts.mayPlace(hand))                 // where an older launch left it
        attempts.placing(launched, slot)
        for (own in listOf(stray, launched, slot)) assertTrue(own, attempts.mayPlace(own))
        assertFalse(attempts.mayPlace(hand))
        val later = OreoPanel.FitAttempts(launched).apply { resume() }
        assertTrue(later.mayPlace(stray))
        assertTrue(later.mayPlace(launched))
        assertFalse(later.mayPlace(hand))
        assertFalse(later.mayPlace("[0,0][1080,1920]"))
    }

    @Test fun aWindowInTheDefaultRectangleAlwaysGetsAResizeThatCounts() {
        val stray = OreoPanel.Task(2, 9, "[270,451][810,1353]")
        assertEquals("am task resize 9 0 64 1080 863 && am task resize 9 0 64 1080 864",
            OreoPanel.sizeCommand(stray, 0, 64, 1080, 864))
        assertEquals("am task resize 9 0 64 1080 864",
            OreoPanel.sizeCommand(stray.copy(area = "[0,64][1080,863]"), 0, 64, 1080, 864))
    }

    @Test fun findsOnlyTheRunningPlayerInTheDefaultWindow() {
        val state = list.replace("[0,133][1080,926]", "[270,451][810,1353]") +
            "\n * Hist #0: ActivityRecord{165f89e u0 $name t9}"
        assertTrue(OreoPanel.leftInDefault(state))
        for (other in listOf(state.replace("[270,451][810,1353]", "[0,64][1080,864]"),
            state.replace("[270,451]", "[240,451]"), state.replace("id=2", "id=1"),
            state.replace("displayId=0", "displayId=1"), state.replace("t9}", "t10}"), "", list))
            assertFalse(other, OreoPanel.leftInDefault(other))
    }

    @Test fun fullScreenOnlyMovesThePanelsOwnRunningPlayer() {
        val state = list + "\n * Hist #0: ActivityRecord{165f89e u0 $name t9}"
        assertEquals("am stack move-task 9 1 true", OreoPanel.fullCommand(state))
        for (other in listOf(state.replace("id=2", "id=1"), state.replace("t9}", "t10}"),
            state.replace("displayId=0", "displayId=1"), list, "")) assertNull(other, OreoPanel.fullCommand(other))
    }

    @Test fun waitsForAnUnreadGearButNotForAKnownOneOrACamera() {
        for (gear in listOf(null, Gear.UNKNOWN)) {
            assertTrue(OreoPanel.parkUnread(OreoPanel.entry(gear, false), gear))
            assertFalse(OreoPanel.parkUnread(OreoPanel.entry(gear, true), gear))
        }
        for (gear in listOf(Gear.D, Gear.N, Gear.R, Gear.P))
            assertFalse(OreoPanel.parkUnread(OreoPanel.entry(gear, false), gear))
    }

    private val name = "com.coastplay/com.shilapi.xcertplay.CarPlayHostActivity"
    private val list = """Stack id=2 bounds=[0,0][1080,1920] displayId=0 userId=0
        taskId=9: $name bounds=[0,133][1080,926] displayId=0 userId=0 visible=true"""

    @Test fun thePanelAlsoOpensWhileDrivingButNeverInReverseOrOverACamera() {
        for (gear in listOf(Gear.UNKNOWN, null))
            assertEquals(OreoPanel.Entry.STANDARD, OreoPanel.entry(gear, false))
        for (gear in listOf(Gear.P, Gear.D, Gear.N))
            assertEquals(OreoPanel.Entry.PANEL, OreoPanel.entry(gear, false))
        assertEquals(OreoPanel.Entry.BLOCKED, OreoPanel.entry(Gear.R, false))
        for (gear in Gear.entries) assertEquals(OreoPanel.Entry.BLOCKED, OreoPanel.entry(gear, true))
    }

    @Test fun aReplacedScreenDoesNotReleaseItsSuccessorsWindow() {
        val old = Any(); val new = Any()
        HeldPanel.take(old); assertTrue(HeldPanel.held)
        HeldPanel.take(new); HeldPanel.release(old); assertTrue(HeldPanel.held)
        HeldPanel.release(new); assertFalse(HeldPanel.held)
    }

    @Test fun restoreOnlyTheExistingMatchingWindow() {
        val state = list + "\n taskId=8: org.oceanlive.nova/org.oceanlive.nova.ui.MainActivity bounds=[0,0][1080,1920] userId=0 visible=true" +
            "\n * Hist #0: ActivityRecord{165f89e u0 $name t9}"
        assertTrue(OreoPanel.matches(state, 8, "[0,133][1080,926]"))
        assertFalse(OreoPanel.matches(state, 8, "[0,0][1080,1920]"))
        assertFalse(OreoPanel.matches(state, 7, "[0,133][1080,926]"))
        assertFalse(OreoPanel.matches(list, 8, "[0,133][1080,926]"))
    }

    @Test fun adoptOnlyTheVisibleRunningPanelAfterLauncherReplacement() {
        val area = "[19,80][1061,873]"
        val state = """Stack id=1 bounds=[0,0][1080,1920] displayId=0 userId=0
            taskId=460: org.oceanlive.nova/org.oceanlive.nova.ui.MainActivity bounds=[0,0][1080,1920] userId=0 visible=true
            Stack id=2 bounds=[0,0][1080,1920] displayId=0 userId=0
            taskId=429: $name bounds=$area userId=0 visible=true
            * Hist #0: ActivityRecord{50f9dc7 u0 $name t429}"""
        fun accepts(s: String) = OreoPanel.canAdopt(s, 460, area, false)
        assertTrue(accepts(state))
        assertFalse(OreoPanel.matches(state, 460, area))
        assertFalse(accepts(state.replace("visible=true", "visible=false")))
        assertFalse(accepts(state.replace("t429}", "t444}")))
        assertFalse(accepts(state.replace(area, "[0,0][1080,1920]")))
        assertFalse(accepts(state.replace("Stack id=2", "Stack id=1")))
        assertFalse(OreoPanel.canAdopt(state, 460, area, true))
        assertTrue(OreoPanel.canAdopt(state + "\nmCurrentFocus=Window{123 u0 $name}", 460, area, true))
    }

    @Test fun ignoreStaleTasksWithoutGuessingBetweenActiveMatches() {
        val both = list + "\n" + list.replace("id=2", "id=1").replace("taskId=9", "taskId=10")
        assertEquals(9, OreoPanel.task(both, name, stackId = 2)?.id)
        assertEquals(10, OreoPanel.task(both, name, taskId = 10)?.id)
        assertNull(OreoPanel.task(both, name, taskId = -1))
        assertNull(OreoPanel.task(both + "\n" + list, name, stackId = 2))
    }

    @Test fun reconnectChoosesOnlyTheVisiblePlayerAcrossStacks() {
        val dump = """
            Stack id=1 bounds=[0,0][1080,1920] displayId=0 userId=0
            taskId=2713: $name bounds=[0,0][1080,1920] userId=0 visible=true
            Stack id=2 bounds=[0,0][1080,1920] displayId=0 userId=0
            taskId=2687: $name bounds=[0,64][1080,864] userId=0 visible=false
            * Hist #0: ActivityRecord{abc u0 $name t2687}
            * Hist #0: ActivityRecord{def u0 $name t2713}
        """.trimIndent()
        assertEquals(2713, OreoPanel.runningPlayer(dump, dump)?.id)
        assertEquals(2713, OreoPanel.runningPlayer(dump, dump.lines().reversed().joinToString("\n"))?.id)
        for (bad in listOf(dump.replace("visible=false","visible=true"), dump.replace("visible=true","visible=false"),
            dump.replace("visible=false",""), dump.replace("displayId=0","displayId=1"))) {
            assertNull(OreoPanel.runningPlayer(bad, bad))
        }
    }

    @Test fun matchRunningPlayerAfterRestart() {
        val history = "    * Hist #0: ActivityRecord{165f89e u0 $name t10}"
        val stale = list + "\n" + list.replace("id=2", "id=1").replace("taskId=9", "taskId=10")
        assertEquals(10, OreoPanel.runningPlayer(stale, history)?.id)
        assertNull(OreoPanel.runningPlayer(stale, history.replace("u0", "u1")))
        assertNull(OreoPanel.runningPlayer(stale, history.replace("t10", "t99")))
        assertNull(OreoPanel.runningPlayer(stale, history + "\n" + history.replace("t10", "t9")))
        assertNull(OreoPanel.runningPlayer(stale.replace("displayId=0", "displayId=1"), history))
    }

    @Test fun iccReportsDisplayOnlyOnStackHeader() {
        val home = "org.oceanlive.nova/org.oceanlive.nova.ui.MainActivity"
        val dump = """Stack id=1 bounds=[0,0][1080,1920] displayId=0 userId=0
          taskId=383: $home bounds=[0,0][1080,1920] userId=0 visible=true topActivity=ComponentInfo{$home}
          taskId=382: $name bounds=[0,0][1080,1920] userId=0 visible=true topActivity=ComponentInfo{$home}
          taskId=334: $name bounds=[0,0][1080,1920] userId=0 visible=true topActivity=ComponentInfo{$home}
          taskId=392: $home bounds=[0,0][1080,1920] userId=0 visible=true topActivity=ComponentInfo{$home}
          Stack id=2 bounds=[0,0][1080,1920] displayId=0 userId=0
          * Hist #0: ActivityRecord{165f89e u0 $name t382}"""
        assertEquals(392, OreoPanel.task(dump, home, taskId = 392)?.id)
        assertEquals(OreoPanel.Task(1,382,"[0,0][1080,1920]"), OreoPanel.runningPlayer(dump,dump))
        for (bad in listOf(dump.replace("displayId=0","displayId=1"), dump.replace("displayId=0 ",""),
            dump.replace("userId=0 visible","displayId=1 userId=0 visible"),
            dump.replace("userId=0 visible","userId=1 visible"), dump.replace("userId=0\n","userId=1\n"))) {
            assertNull(OreoPanel.runningPlayer(bad, bad))
            assertNull(OreoPanel.task(bad, home, taskId = 392))
        }
    }

    @Test fun homeResizeIsSubmittedBeforeThePanelCanDisappear() {
        val home = OreoPanel.Task(1, 392, "[0,0][1080,1920]")
        assertEquals("am stack move-task 392 2 false && am task resize 392 0 0 1080 1920",
            OreoPanel.homeCommand(home))
        assertEquals("am task resize 392 0 0 1080 1920",
            OreoPanel.homeCommand(home.copy(stack = 2, area = "[270,960][810,1440]")))
        assertNull(OreoPanel.homeCommand(home.copy(stack = 2)))
    }

    @Test fun recoverOnlyANewHomeInTheDefaultFreeformRectangle() {
        val home = "org.oceanlive.nova/org.oceanlive.nova.ui.MainActivity"
        val listing = """Stack id=2 bounds=[0,0][1080,1920] displayId=0 userId=0
            taskId=393: $home bounds=[0,0][1080,1920] userId=0 visible=true
            taskId=382: $name bounds=[0,114][1080,1920] userId=0 visible=true
            taskId=394: $home bounds=[270,451][810,1353] userId=0 visible=true"""
        assertEquals("am task resize 394 0 0 1080 1920", OreoPanel.defaultHomeCommand(listing,394))
        for (id in listOf(393,382,395)) assertNull(OreoPanel.defaultHomeCommand(listing,id))
        for (other in listOf(listing.replace("displayId=0","displayId=1"), listing.replace("id=2","id=1"),
            listing.replace("270,451","240,451"), listing.replace("810,1353","810,1224")))
            assertNull(OreoPanel.defaultHomeCommand(other,394))
    }

    @Test fun onlyAnUnambiguousTaskOnPrimaryDisplay() {
        assertEquals(OreoPanel.Task(2, 9, "[0,133][1080,926]"), OreoPanel.task(list, name))
        assertNull(OreoPanel.task(list.replace("displayId=0", "displayId=1"), name))
        assertNull(OreoPanel.task(list.replace("userId=0", "userId=1"), name))
        assertNull(OreoPanel.task(list.replace("id=2", "id=3"), name))
        assertNull(OreoPanel.task(list.replace("taskId=9", "taskId=0"), name))
        assertNull(OreoPanel.task(list, name + "Extra"))
        assertNull(OreoPanel.task(list + "\n" + list.replace("taskId=9", "taskId=10"), name))
    }

    private val player = OreoPanel.Task(2, 429, "[0,80][1080,880]")
    private val captionDump = """
        Stack id=2 bounds=[0,0][1080,1920] displayId=0 userId=0
          taskId=440: org.oceanlive.nova/org.oceanlive.nova.ui.MainActivity bounds=[0,0][1080,1920] userId=0 visible=true
          taskId=429: $name bounds=[0,80][1080,880] userId=0 visible=true
          * Hist #0: ActivityRecord{50f9dc7 u0 $name t429}
        ACTIVITY $name 50f9dc7 pid=8101
          android.widget.FrameLayout{d8a8853 V.E...... ........ 0,0-1080,753 #1020002 android:id/content}
          android.widget.LinearLayout{31c651 V.E...... ........ 0,0-1080,47 #10201ed android:id/caption}
        mCurrentFocus=Window{5098df1 u0 $name}
    """.trimIndent()

    private val panelArea = "[0,64][1080,864]"
    private val overflow = captionDump.replace(player.area, panelArea).replace("1080,753", "1080,800")
        .substringBefore("android.widget.LinearLayout") + """
          android.view.SurfaceView{abc123 V.E...... ........ 0,0-1080,1856}
          Window #4 Window{7f66b29 u0 org.oceanlive.nova/org.oceanlive.nova.ui.MainActivity}:
            mAttrs=WM.LayoutParams{(0,0)(fillxfill) sim=#10 ty=1 surfaceInsets=Rect(32, 32 - 32, 32) (manual)
          Window #5 Window{5098df1 u0 $name}:
            mAttrs=WM.LayoutParams{(0,0)(fillxfill) sim=#30 ty=1 surfaceInsets=Rect(60, 60 - 60, 60) (manual)
        mCurrentFocus=Window{5098df1 u0 $name}
        TouchStates: <no displays touched>
        PendingEvent: <none>
        InboundQueue: <empty>
    """.trimIndent()

    @Test fun onlyRecoverAnIdlePlayerWithTheFullHeightVideoInTheShortPanel() {
        assertTrue(OreoPanel.overhang(overflow, 440, panelArea))
        assertFalse(OreoPanel.overhang(overflow, 441, panelArea))
        assertFalse(OreoPanel.overhang(overflow, 440, player.area))
        val full = "[0,64][1080,1920]"
        assertFalse(OreoPanel.overhang(overflow.replace(panelArea, full).replace("1080,800", "1080,1856"), 440, full))
        for (other in listOf(
            "1080,1856" to "1080,800", "1080,1856" to "1080,810",
            "1080,800" to "1080,736", "1080,1856" to "900,1856",
            "V.E......" to "G.E......", "visible=true" to "visible=false",
            "ACTIVITY $name" to "ACTIVITY other/app", "u0 $name}" to "u0 other/app}",
            "t429}" to "t430}", "displayId=0" to "displayId=1", "userId=0" to "userId=1",
            "no displays touched" to "touch active", "PendingEvent: <none>" to "PendingEvent: touch",
            "InboundQueue: <empty>" to "InboundQueue: 1", "TouchStates:" to "unknown:"
        )) assertFalse(other.toString(), OreoPanel.overhang(overflow.replace(other.first, other.second), 440, panelArea))
        for (row in listOf("ACTIVITY ", "SurfaceView", "id/content", "mCurrentFocus", "TouchStates")) {
            val duplicate = overflow.lines().single { row in it }
            assertFalse(row, OreoPanel.overhang(overflow + "\n" + duplicate, 440, panelArea))
        }
    }

    @Test fun aPlayerWithoutAShadowKeepsTheFocusHoweverTallItsVideoIs() {
        val shadow = "surfaceInsets=Rect(60, 60 - 60, 60)"
        // still there on Driftwood's own window: only the player's counts
        for (gone in listOf("surfaceInsets=Rect(0, 0 - 0, 0)", "")) {
            val fixed = overflow.replace(shadow, gone)
            assertTrue("1080,1856" in fixed && "Rect(32, 32 - 32, 32)" in fixed)
            assertFalse(gone, OreoPanel.overhang(fixed, 440, panelArea))
        }
        assertFalse(OreoPanel.overhang(overflow.replace("Window #5 Window{5098df1", "Window #5 Window{0000001"), 440, panelArea))
        assertEquals(60, OreoPanel.shadowBelow(overflow.lines().map { it.trim() }))
    }

    @Test fun refreshOnlyOnReturnAndOnceAfterValidation() {
        val hidden = captionDump.replace("31c651 V", "31c651 G")
        val refresh = OreoPanel.ReturnRefresh(true)
        assertNull(OreoPanel.ReturnRefresh(false).command(hidden, 440, player))
        assertNull(refresh.command(hidden.replace("u0 $name}", "u0 camera/Camera}"), 440, player))
        assertNull(refresh.command(hidden.replace("t429}", "t430}"), 440, player))
        assertNull(refresh.command(hidden.replace("visible=true", "visible=false"), 440, player))
        assertNull(refresh.command(hidden, 441, player))
        val duplicate = hidden.replace("taskId=429:", "taskId=428: $name bounds=${player.area} userId=0 visible=true\n  taskId=429:")
        val resize = "am task resize 429 0 80 1080"
        assertEquals("trap '$resize 880' EXIT; $resize 872 && sleep 0.4; $resize 880 && trap - EXIT",
            refresh.command(duplicate, 440, player))
        assertNull(refresh.command(hidden, 440, player))
    }

    /** After a return the player is only moved again where the caption's height was really kept; the page doesn't wait for that. */
    @Test fun aReturnShowsThePageAtOnceAndMovesThePlayerOnce() {
        val whole = captionDump.replace("0,0-1080,753", "0,0-1080,800")
        assertFalse("fills its window", OreoPanel.insetKept(whole, player.area))
        assertTrue("shorter", OreoPanel.insetKept(captionDump, player.area))
        assertTrue("lower", OreoPanel.insetKept(captionDump.replace("0,0-1080,753", "0,47-1080,800"), player.area))
        assertFalse("unknown", OreoPanel.insetKept("", player.area)); assertFalse(OreoPanel.insetKept(captionDump, "null"))
        val src = java.io.File("src/main/java/org/oceanlive/nova/ui/HomeProjection.kt").readText()
        val tap = src.substringAfter("returning = true\n").substringBefore("BindPanelShortcut")
        assertTrue(tap.indexOf("HomeProjection.arrive(") in 0 until tap.indexOf("finish(true)"))
        val arrive = src.substringAfter("fun arrive(").substringBefore("/** The page to go to")
        assertTrue(arrive.indexOf("OreoPanel.fit(") in 0 until arrive.indexOf("OreoPanel.tidy("))
    }

    /** To the tall view the page stays until CoastPlay covers it, on both layouts. */
    @Test fun coastPlayGrowsOverThePage() {
        fun src(f: String) = java.io.File("src/main/java/org/oceanlive/nova/ui/$f").readText()
        val grow = src("HomeProjection.kt").substringAfter("internal fun rememberGrow(").substringBefore("internal fun ExpandedCoastPlay(")
        val at = listOf("OreoPanel.fit(", "host.slide(place, target)", "HomeProjection.grown = target", "HomeProjection.stopGrowing = {").map { grow.indexOf(it) }
        assertTrue(at.toString(), at.all { it >= 0 } && at == at.sorted())
        assertTrue("HomeProjection.stopGrowing?.invoke()" in src("DockStrip.kt").substringAfter("internal fun openDriftwoodAt("))
        for (f in listOf("StockFrame.kt", "MainActivity.kt")) {
            assertTrue(f, "BindPanelShortcut(host, expanded = false, onTap = grow)" in src(f))
        }
    }

    @Test fun clearVisibleCaptionAndRestoreExactTaskBounds() {
        val command = "am stack move-task 429 1 true && (sleep 0.25; am stack move-task 429 2 true && am task resize 429 0 80 1080 880)"
        for (height in listOf(34, 47, 64)) {
            val dump = captionDump.replace(",47 ", ",$height ").replace(",753 ", ",${800-height} ")
            assertEquals(command, OreoPanel.captionCommand(dump, 440, player))
            val offset = dump.replace("0,0-1080,${800-height}", "0,$height-1080,800")
            assertEquals(command, OreoPanel.captionCommand(offset, 440, player))
            assertNull(OreoPanel.captionCommand(offset.replace("0,$height-1080,800", "0,$height-1080,790"), 440, player))
        }
    }

    @Test fun leaveHiddenStaleAndAmbiguousPanelsAlone() {
        for (bad in listOf(
            captionDump.replace("31c651 V", "31c651 G"),
            captionDump.replace(",753 ", ",800 "),
            captionDump.replace(",47 ", ",64 "),
            captionDump.replace("visible=true", "visible=false"),
            captionDump.replace("t429}", "t430}"),
            captionDump.replace("u0 $name}", "u0 camera/Camera}"),
            captionDump.replace("android:id/caption", "missing"),
            captionDump.replace("displayId=0", "displayId=1"),
            captionDump.replace("userId=0", "userId=1"),
            captionDump + "\n" + captionDump
        )) assertNull(OreoPanel.captionCommand(bad, 440, player))
        assertNull(OreoPanel.captionCommand(captionDump, 440, player.copy(id=430)))
        assertNull(OreoPanel.captionCommand(captionDump, 441, player))
    }

    /** A place kept open for a CoastPlay that ended would be a hole in Driftwood: only a clear answer says so. */
    @Test fun aPlayerThatIsGone() {
        val name = "com.coastplay/com.shilapi.xcertplay.CarPlayHostActivity"
        fun list(stack: Int) = "Stack id=$stack bounds=[0,0][1080,1920] displayId=0 userId=0\n" +
            "  taskId=9: $name bounds=[0,64][1080,864] userId=0 visible=true\n * Hist #0: ActivityRecord{165f89e u0 $name t9}"
        org.junit.Assert.assertEquals(false, OreoPanel.gone(list(2)))
        org.junit.Assert.assertEquals("in the ordinary stack", true, OreoPanel.gone(list(1)))
        // Android keeps the old task's record, but nothing runs in it
        org.junit.Assert.assertEquals(true, OreoPanel.gone(list(2).substringBefore("\n * Hist")))
        org.junit.Assert.assertNull(OreoPanel.gone("")); org.junit.Assert.assertNull(OreoPanel.gone("error: closed"))
    }
}
