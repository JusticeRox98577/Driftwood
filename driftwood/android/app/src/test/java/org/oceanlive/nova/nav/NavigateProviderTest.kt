package org.oceanlive.nova.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.icc.CoastPlaySwap
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.Vehicle
import java.io.File

class NavigateProviderTest {
    /** An activity or a broadcast doesn't say who sent it: the only way in is call(), checked first. */
    @Test fun onlyTheCheckedCallTakesADestination() {
        val main = File("src/main")
        val manifest = File(main, "AndroidManifest.xml").readText()
        assertFalse(manifest.contains("NavigateActivity") || manifest.contains("action.NAVIGATE"))
        val call = File(main, "java/org/oceanlive/nova/nav/NavigateProvider.kt").readText().substringAfter("override fun call(")
        val check = call.indexOf("callerPackage(ctx.packageManager, Binder.getCallingUid())")
        assertTrue(check in 0 until call.indexOf("extras?."))
    }

    /** What is open or being planned stays, and the driver is told how to get on. */
    @Test fun nothingTheDriverHasOpenIsReplaced() {
        assertEquals("End this trip", NavHandoff.inTheWay(NavUi(phase = NavPhase.GUIDING)))
        // the preview's button says Cancel
        assertEquals("a route on the preview", "Cancel this route", NavHandoff.inTheWay(NavUi(phase = NavPhase.PREVIEW)))
        assertEquals("one still being planned", "Cancel this route", NavHandoff.inTheWay(NavUi(phase = NavPhase.PLANNING)))
        assertTrue(source("nav/ui/NavigateScreen.kt").substringAfter("private fun Preview(").substringBefore("@Composable").contains("NavButton(\"Cancel\""))
        assertNull(NavHandoff.inTheWay(NavUi(phase = NavPhase.IDLE)))
        assertNull(NavHandoff.inTheWay(NavUi(phase = NavPhase.ARRIVED)))
    }

    private fun source(file: String) = File("src/main/java/org/oceanlive/nova", file).readText()

    /** The notice put up while a route was planned is still there on its preview; the last trip's own notices aren't. */
    @Test fun theNoticeOutlastsThePlanning() {
        val line = "Cancel this route first to go to Pier 39."
        assertEquals(line, NavHandoff.noticeKept(NavUi(phase = NavPhase.PLANNING, notice = line)))
        assertNull(NavHandoff.noticeKept(NavUi(phase = NavPhase.PLANNING)))
        for (p in NavPhase.entries - NavPhase.PLANNING) assertNull(p.name, NavHandoff.noticeKept(NavUi(phase = p, notice = "Rerouting…")))
        val plan = source("nav/NavSession.kt").substringAfter("private fun planLocked(").substringBefore("private fun fail(")
        assertTrue(plan.substringAfter("phase = NavPhase.PREVIEW").substringBefore("if (finding)").contains("NavHandoff.noticeKept(it)"))
    }

    /** Without the floating buttons' service (it waits for the end of Reverse by itself): as an app in every gear but Reverse. */
    @Test fun neverOverTheReversingCamera() {
        for (g in Gear.entries) {
            val reversing = Driving.reversing(Vehicle(g, 0, true))
            assertEquals("$g", g != Gear.R, NavHandoff.opensAsApp(taken = false, reversing = reversing))
            assertFalse("$g", NavHandoff.opensAsApp(taken = true, reversing = reversing))
        }
        val code = source("nav/NavHandoff.kt")
        val show = code.substringAfter("fun show(c: Context) {").substringBefore("\n    }\n")
        // Driving.reversing, not the gear itself: with Demo on that is the sample car's P
        assertTrue(show.indexOf("opensAsApp(org.oceanlive.nova.icc.BackButtonService.backToNova(), Driving.reversing(Hub.state.value.vehicle))") in 0 until show.indexOf("openTab("))
        assertFalse(Regex("""\bGear\.R\b""").containsMatchIn(code))
    }

    /** A Driftwood that comes up only later (after a long Reverse, in Park) opens on the route: VoiceNav's request is stale then. */
    @Test fun theRouteWaitsOnTheTab() {
        val show = source("nav/NavHandoff.kt").substringAfter("fun show(c: Context) {").substringBefore("\n    }\n")
        assertTrue(show.indexOf("OpenTab.flow.value = Tab.NAVIGATE") in 0 until show.indexOf("backToNova()"))
    }

    /** In Park with Dog mode on, its message for people looking in stays on screen: the route waits on the tab. */
    @Test fun dogModesMessageIsNotCovered() {
        val show = source("nav/NavHandoff.kt").substringAfter("fun show(c: Context) {").substringBefore("\n    }\n")
        val dog = show.indexOf("if (org.oceanlive.nova.icc.DogMode.busy) return")
        assertTrue("the tab is set all the same", dog > show.indexOf("OpenTab.flow.value = Tab.NAVIGATE"))
        assertTrue("and nothing is raised", dog in 0 until minOf(show.indexOf("backToNova()"), show.indexOf("openTab(")))
    }

    /** A trip sent from the phone comes with nobody tapping in the car: the same two rules, and else as an app, as ever. */
    @Test fun aTripFromThePhoneCoversNeitherTheCameraNorDogMode() {
        val trip = source("nav/NavHandoff.kt").substringAfter("fun showTrip(c: Context) {", "").substringBefore("\n    }\n")
        val tab = trip.indexOf("OpenTab.flow.value = Tab.NAVIGATE")
        val dog = trip.indexOf("if (org.oceanlive.nova.icc.DogMode.busy) return")
        val reverse = trip.indexOf("if (Driving.reversing(Hub.state.value.vehicle)) { org.oceanlive.nova.icc.BackButtonService.backToNova(); return }")
        val open = trip.indexOf("VoiceActions.openTab(c, Tab.NAVIGATE)")
        assertTrue("the trip waits on the tab", tab in 0 until dog)
        assertTrue("Dog mode, then Reverse, then the screen", dog < reverse && reverse < open)
        val start = source("nav/NavSession.kt").substringAfter("private fun startPhoneTripLocked(").substringBefore("\n    }\n")
        assertTrue("NavHandoff.showTrip(c)" in start)
    }

    /** A plain openTab is for a tap or a voice command (VoiceActions.act asks for Reverse): a new caller belongs in this list, or in showTrip. */
    @Test fun nothingElseOpensATabByItself() {
        val src = File("src/main/java/org/oceanlive/nova")
        val callers = src.walkTopDown().filter { it.extension == "kt" && "VoiceActions.openTab(" in it.readText() }.map { it.relativeTo(src).invariantSeparatorsPath }.toSet()
        assertEquals(setOf("bb/BbDashboard.kt", "ui/VoiceOverlay.kt", "ui/RouteScreen.kt", "icc/BackButtonService.kt", "nav/NavHandoff.kt"), callers)
        // the copilot's place search takes a while: Reverse is asked again right before its route or maps app opens
        val open = source("copilot/CopilotCarAndroid.kt").substringAfter("private fun open(label: String").substringBefore("\n    }\n")
        val check = open.indexOf("Driving.reversing(v)) return inReverse()")
        assertTrue(check in 0 until open.indexOf("NavHandoff.offer("))
        assertTrue(check < open.indexOf("startActivity("))
    }

    /** With "Use Driftwood while driving" off or in a safe start, CoastPlay's window isn't taken away for nothing but the car's lock. */
    @Test fun coastPlayStaysWhereDriftwoodCantShow() {
        for (on in listOf(true, false)) for (safe in listOf(true, false))
            assertTrue("as an app: always", CoastPlaySwap.novaCanShow(windowsOnly = false, overlayOn = on, safeStart = safe))
        assertTrue(CoastPlaySwap.novaCanShow(windowsOnly = true, overlayOn = true, safeStart = false))
        assertFalse(CoastPlaySwap.novaCanShow(windowsOnly = true, overlayOn = false, safeStart = false))
        assertFalse(CoastPlaySwap.novaCanShow(windowsOnly = true, overlayOn = true, safeStart = true))
        val back = source("icc/BackButtonService.kt").substringAfter("fun backToNova()", "").substringBefore("/**")
        assertTrue(back.indexOf("CoastPlaySwap.novaCanShow(s.onlyWindowsShow(), DriveOverlay.enabled(s), org.oceanlive.nova.SafeStart.paused)") in 0 until back.indexOf("s.novaFromCoast()"))
    }

    /** CoastPlay's screen isn't taken for nothing: Navigate hidden from the dock, or signed out while driving. */
    @Test fun refusedWhereTheRouteCantShow() {
        for (signedIn in listOf(true, false)) for (driving in listOf(true, false))
            assertEquals("Navigate isn't in Driftwood's dock", NavigateProvider.refusal(inDock = false, signedIn = signedIn, driving = driving))
        assertEquals("Sign in to Ocean Live in Driftwood", NavigateProvider.refusal(inDock = true, signedIn = false, driving = true))
        assertNull("not driving: the tab says so", NavigateProvider.refusal(inDock = true, signedIn = false, driving = false))
        for (driving in listOf(true, false)) assertNull(NavigateProvider.refusal(inDock = true, signedIn = true, driving = driving))
        val call = source("nav/NavigateProvider.kt").substringAfter("override fun call(").substringBefore("return answer(\"ok\")")
        assertTrue("before the screen changes", call.indexOf("refusal(NavHandoff.inDock(") in 0 until call.indexOf(".post {"))
        assertTrue("after the caller is checked", call.indexOf("callerPackage(") in 0 until call.indexOf("refusal("))
    }

    @Test fun aPositionOrASearch() {
        assertEquals(Destination("Ferry Building", 37.7955, -122.3937, null), Destination.of("Ferry Building", "1 Ferry Plaza", 37.7955, -122.3937))
        assertEquals(Destination("Home", null, null, "1 Main St"), Destination.of("Home", "1 Main St", null, null))
        assertEquals(Destination("Pier 39", null, null, "Pier 39"), Destination.of("Pier 39", null, null, null))
        assertEquals(Destination("Destination", 42.29, -85.58, null), Destination.of(null, "", 42.29, -85.58))
        // half a position, one off the globe and 0,0 are none
        assertEquals("1 Main St", Destination.of(null, "1 Main St", 42.0, null)!!.query)
        assertEquals("1 Main St", Destination.of(null, "1 Main St", 95.0, 200.0)!!.query)
        assertEquals("1 Main St", Destination.of(null, "1 Main St", Double.NaN, 1.0)!!.query)
        assertEquals("1 Main St", Destination.of(null, "1 Main St", 0.0, 0.0)!!.query)
        assertNull(Destination.of(null, null, null, null))
        assertNull(Destination.of(" \n", "\u0000", 0.0, 0.0))
    }

    @Test fun onlyAWholeCoordinatePairIsOne() {
        val d = Destination.of(null, "12, 34 Main St", null, null)!!
        assertNull(d.lat); assertEquals("12, 34 Main St", d.query)
        assertNull(Destination.of(null, "12, 34, 56", null, null)!!.lat)
        assertEquals(12.5, Destination.of(null, " 12.5, -34.25 ", null, null)!!.lat!!, 0.0)
        assertNull("off the globe: a search", Destination.of(null, "120, 34", null, null)!!.lat)
    }

    @Test fun textIsCleanedAndCut() {
        val long = Destination.of("n".repeat(100_000), "a".repeat(100_000), null, null)!!
        assertEquals(Destination.MAX_NAME, long.label.length)
        assertEquals(Destination.MAX_ADDRESS, long.query!!.length)
        assertEquals("an address alone is cut for the label too", Destination.MAX_NAME, Destination.of(null, "a".repeat(500), null, null)!!.label.length)
        assertEquals("Joe's Diner", Destination.clean("  Joe's\r\n\tDiner\u0007 ", 80))
        assertEquals("no hidden direction marks", "abc", Destination.clean("a\u202Eb\u200Bc\uFEFF", 80))
        assertEquals("never half a character", "a", Destination.clean("a\uD83D\uDE97", 2))
        assertEquals("Caf\u00E9 \u6771\u4EAC", Destination.clean("Caf\u00E9 \u6771\u4EAC", 80))
    }
}
