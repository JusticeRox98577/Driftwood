package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveOverlayTest {
    @Test fun aPauseForCoastPlaysWindowEndsWithTheWindowOrAfterAWait() {
        // from Park: as before, over when the car leaves Park, never on an unread gear
        assertFalse(DriveOverlay.pauseEnds(true, true, true, false, 60_000))
        assertFalse(DriveOverlay.pauseEnds(true, false, false, false, 60_000))
        assertTrue(DriveOverlay.pauseEnds(true, false, true, false, 0))
        // while driving: until the window is there, and never for good if it doesn't come
        assertFalse(DriveOverlay.pauseEnds(false, false, true, false, 3_000))
        assertTrue(DriveOverlay.pauseEnds(false, false, true, true, 500))
        assertTrue(DriveOverlay.pauseEnds(false, false, true, false, DriveOverlay.PANEL_WAIT_MS))
    }

    @Test fun coastPlaysWindowComesBackAfterTheLock() {
        fun back(covered: Boolean = true, trying: Boolean = false, lock: Boolean = false, usable: Boolean = true, own: Boolean = true) =
            DriveOverlay.panelReturns(covered, trying, lock, usable, own)
        assertTrue(back())
        assertFalse("there was none", back(covered = false)); assertFalse("asked for already", back(trying = true))
        assertFalse(back(lock = true)); assertFalse("Reverse, a camera, no gear", back(usable = false))
        assertFalse("a video stays covered", back(own = false))
        // the screen under it may take its time: the floating one doesn't come back before that
        assertTrue(org.oceanlive.nova.ui.OreoPanel.HANDOFF_MS + 2_000 <= DriveOverlay.PANEL_WAIT_MS)
    }

    @Test fun aLockThatKeepsComingEndsTheReturnsUntilPark() {
        val returns = DriveOverlay.PanelReturns()
        for (t in listOf(0L, 10_000L, 20_000L)) { assertTrue(returns.may(t)); returns.came(t) }
        assertFalse("the fourth within a minute", returns.may(30_000)); assertFalse("also later in the same drive", returns.may(600_000))
        returns.parked()
        // locks far apart never add up
        for (i in 1L..10L) { val t = 700_000 + i * 30_000; assertTrue(returns.may(t)); returns.came(t) }
    }

    @org.junit.Test fun startupRecoveryOnlyForConfirmedOwnDriveHome() {
        fun recover(ms: Long = 3000L, gear: org.oceanlive.nova.link.Gear? = org.oceanlive.nova.link.Gear.D,
                    home: Boolean = true, front: Boolean = true, busy: Boolean = false) =
            DriveOverlay.recoverHome(ms, gear, home, front, busy)
        org.junit.Assert.assertTrue(recover())
        for (gear in org.oceanlive.nova.link.Gear.entries) {
            if (gear != org.oceanlive.nova.link.Gear.D) org.junit.Assert.assertFalse(recover(gear = gear))
        }
        org.junit.Assert.assertFalse(recover(gear = null))
        org.junit.Assert.assertFalse(recover(front = false))
        org.junit.Assert.assertFalse(recover(home = false))
        org.junit.Assert.assertFalse(recover(busy = true))
        org.junit.Assert.assertFalse(recover(ms = 61000))
    }

    @Test fun recognisesTheCarsDrivingLocks() {
        assertTrue(DriveOverlay.isDrivingLock("com.tomtom.ivi.fisker.product.fiskerapp.SafetyLockBlockingActivity"))
        assertTrue(DriveOverlay.isDrivingLock("com.android.car.pm.ActivityBlockingActivity"))
        assertFalse(DriveOverlay.isDrivingLock("org.oceanlive.nova.ui.MainActivity"))
    }

    @Test fun onlyRealAppWindowsEndTheOverlay() {
        assertTrue(DriveOverlay.endsOverlay("com.tomtom.ivi.fisker.product.fiskerapp", "com.tomtom.ivi.fisker.product.fiskerapp.FiskerActivity"))
        assertTrue(DriveOverlay.endsOverlay("org.oceanlive.nova", "org.oceanlive.nova.ui.MainActivity"))
        assertFalse(DriveOverlay.endsOverlay("org.oceanlive.nova", "androidx.compose.ui.platform.ComposeView"))
        assertFalse(DriveOverlay.endsOverlay("com.android.systemui", "com.android.systemui.SomeActivity"))
        assertFalse(DriveOverlay.endsOverlay("com.google.android.inputmethod.latin", "android.inputmethodservice.SoftInputWindow"))
        assertFalse(DriveOverlay.endsOverlay("com.tomtom.ivi.fisker.product.fiskerapp", "com.tomtom.ivi.fisker.product.fiskerapp.SafetyLockBlockingActivity"))
    }

    /** What the car's own app opens by itself while driving must not take Nova's window off the driving lock. */
    @Test fun theCarsOwnSmallScreensDontEndTheOverlay() {
        val f = "com.tomtom.ivi.fisker.product.fiskerapp"
        assertFalse(DriveOverlay.endsOverlay(f, "$f.buttonbar.ButtonBarActivity"))
        assertFalse(DriveOverlay.endsOverlay(f, "com.tomtom.ivi.platform.framework.api.product.debugpermissions.SetupActivity"))
        assertTrue(DriveOverlay.endsOverlay("com.example", "com.example.SetupActivity"))            // another app's own set-up screen
    }

    @Test fun spotsFiskersHomeComingUpByItself() {
        val f = "com.tomtom.ivi.fisker.product.fiskerapp"
        assertTrue(DriveOverlay.fiskerHomeUnasked(f, "$f.FiskerActivity", fiskerChosen = false))
        assertFalse(DriveOverlay.fiskerHomeUnasked(f, "$f.FiskerActivity", fiskerChosen = true))      // owner long-pressed
        assertFalse(DriveOverlay.fiskerHomeUnasked(f, "$f.buttonbar.ButtonBarActivity", fiskerChosen = false))
        assertFalse(DriveOverlay.fiskerHomeUnasked(f, "$f.SafetyLockBlockingActivity", fiskerChosen = false))
        assertFalse(DriveOverlay.fiskerHomeUnasked("com.android.settings", "com.android.settings.Settings", fiskerChosen = false))
    }

    @Test fun novaGivesWayToFiskerUntilTheOwnerOpensNova() {
        assertTrue(DriveOverlay.novaBouncedBack(fiskerChosen = true, novaAsked = false, sinceLastBounceMs = 60_000))
        assertTrue(DriveOverlay.novaBouncedBack(fiskerChosen = true, novaAsked = false, sinceLastBounceMs = 1_500))
        assertFalse(DriveOverlay.novaBouncedBack(fiskerChosen = true, novaAsked = false, sinceLastBounceMs = 400))  // no flicker
        assertFalse(DriveOverlay.novaBouncedBack(fiskerChosen = true, novaAsked = true, sinceLastBounceMs = 60_000))  // Home button
        assertFalse(DriveOverlay.novaBouncedBack(fiskerChosen = false, novaAsked = false, sinceLastBounceMs = 60_000))
    }

    @Test fun homePressWaitsForTheRotationThenComesBack() {
        assertFalse(DriveOverlay.homeWaitDone(2_000, rotated = false, sinceChangeMs = 2_000))   // still holding
        assertTrue(DriveOverlay.homeWaitDone(5_000, rotated = false, sinceChangeMs = 5_000))    // no rotation: back to Nova
        assertFalse(DriveOverlay.homeWaitDone(9_000, rotated = true, sinceChangeMs = 600))      // still turning
        assertTrue(DriveOverlay.homeWaitDone(9_000, rotated = true, sinceChangeMs = 1_500))     // turned and settled
        assertTrue(DriveOverlay.homeWaitDone(25_000, rotated = true, sinceChangeMs = 100))      // never longer than 25 s
    }

    @Test fun alwaysOnTopStepsAsideInReverse() {
        assertTrue(DriveOverlay.alwaysWanted(enabled = true, novaInFront = true, reverse = false, paused = false))
        assertFalse(DriveOverlay.alwaysWanted(enabled = true, novaInFront = true, reverse = true, paused = false))
        assertFalse(DriveOverlay.alwaysWanted(enabled = true, novaInFront = false, reverse = false, paused = false))
        assertFalse(DriveOverlay.alwaysWanted(enabled = true, novaInFront = true, reverse = false, paused = true))
        assertFalse(DriveOverlay.alwaysWanted(enabled = false, novaInFront = true, reverse = false, paused = false))
    }

    @Test fun floatingNovaStepsAsideForEveryOtherScreen() {
        val n = "org.oceanlive.nova"
        val f = "com.tomtom.ivi.fisker.product.fiskerapp"
        assertEquals(true, DriveOverlay.alwaysFront(n, "$n.ui.MainActivity", n))
        assertEquals(true, DriveOverlay.alwaysFront(f, "$f.FiskerActivity", n))
        assertEquals(false, DriveOverlay.alwaysFront(n, "$n.box.BoxMirrorActivity", n))           // Park-only video
        assertEquals(false, DriveOverlay.alwaysFront(n, "$n.cast.CastStartActivity", n))
        assertEquals(false, DriveOverlay.alwaysFront("com.android.settings", "com.android.settings.SubSettings", n))
        assertEquals(false, DriveOverlay.alwaysFront("android", "com.android.internal.app.ChooserActivity", n))
        assertEquals(false, DriveOverlay.alwaysFront("com.google.android.apps.maps", "com.google.android.maps.MapsActivity", n))
        assertNull(DriveOverlay.alwaysFront(n, "androidx.compose.ui.platform.ComposeView", n))   // the overlay itself
        assertNull(DriveOverlay.alwaysFront(n, "android.app.AlertDialog", n))
        assertNull(DriveOverlay.alwaysFront(f, "$f.SafetyLockBlockingActivity", n))
        assertNull(DriveOverlay.alwaysFront("com.android.systemui", "com.android.systemui.SomeActivity", n))
        assertNull(DriveOverlay.alwaysFront("com.google.android.inputmethod.latin", "android.inputmethodservice.SoftInputWindow", n))
        assertNull(DriveOverlay.alwaysFront("android", "android.app.Dialog", n))
        assertNull(DriveOverlay.alwaysFront(null, null, n))
    }

    /** "Call HD" and its like lie over what is there: the floating Driftwood stayed away for them, and what was under it came up. */
    @Test fun aNoticeOfCoastPlaysIsNoScreenOfIt() {
        val n = "org.oceanlive.nova"; val app = android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION; val system = android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM
        for (c in CoastPlaySwap.PACKAGES) {
            for (type in listOf(null, system)) for (cls in listOf("android.widget.TextView", "android.widget.LinearLayout", "android.view.View")) assertNull("$c $cls $type", DriveOverlay.alwaysFront(c, cls, n, windowType = type))
            for (type in listOf(null, system, app)) assertEquals(false, DriveOverlay.alwaysFront(c, "com.shilapi.xcertplay.CarPlayHostActivity", n, windowType = type))
            assertEquals("a view of its screen", false, DriveOverlay.alwaysFront(c, "android.view.SurfaceView", n, windowType = app))
        }
        assertEquals("other apps as before", false, DriveOverlay.alwaysFront("com.google.android.apps.maps", "android.widget.FrameLayout", n))
    }

    @Test fun onlyFiskersHomeKeepsTheFloatingNova() {
        val n = "org.oceanlive.nova"
        val f = "com.tomtom.ivi.fisker.product.fiskerapp"
        assertEquals(true, DriveOverlay.alwaysFront(f, "$f.FiskerActivity", n))
        // the climate strip, Fisker's panels and popups, the framework's SetupActivity: they say nothing, so a video
        // app in front in Park is never covered by the floating Nova when the owner touches the strip
        assertNull(DriveOverlay.alwaysFront(f, "$f.buttonbar.ButtonBarActivity", n))
        assertNull(DriveOverlay.alwaysFront(f, "com.tomtom.ivi.platform.framework.api.product.debugpermissions.SetupActivity", n))
        assertNull(DriveOverlay.alwaysFront(f, "android.widget.FrameLayout", n))
        assertNull(DriveOverlay.alwaysFront(f, "android.app.Dialog", n))
        assertFalse(DriveOverlay.fiskerHomeUnasked(f, "com.tomtom.ivi.platform.framework.api.product.debugpermissions.SetupActivity", false))
        assertFalse(DriveOverlay.isFiskerHome(null))
        assertTrue(DriveOverlay.isFiskerHome("$f.FiskerActivity"))
    }

    @Test fun fiskersHomeUnaskedFloatsNovaOnlyWhenDrivingIsKnown() {
        val r = DriveOverlay.HomeReaction.entries
        // unknown gear (not driving known), not floating: no longer a window stuck over the next app in Park
        assertEquals(DriveOverlay.HomeReaction.OPEN_NOVA, DriveOverlay.fiskerHomeReaction(false, false, replacesHome = true, novaWasInFront = false))
        assertEquals(DriveOverlay.HomeReaction.WAIT_ROTATION, DriveOverlay.fiskerHomeReaction(false, false, replacesHome = true, novaWasInFront = true))
        assertEquals(DriveOverlay.HomeReaction.NONE, DriveOverlay.fiskerHomeReaction(false, false, replacesHome = false, novaWasInFront = false))
        // known driving: Nova's window, whatever else
        assertEquals(DriveOverlay.HomeReaction.OVERLAY, DriveOverlay.fiskerHomeReaction(true, false, replacesHome = false, novaWasInFront = false))
        assertEquals(DriveOverlay.HomeReaction.OVERLAY, DriveOverlay.fiskerHomeReaction(true, false, replacesHome = true, novaWasInFront = true))
        // always on top: as before
        assertEquals(DriveOverlay.HomeReaction.OVERLAY, DriveOverlay.fiskerHomeReaction(false, true, replacesHome = true, novaWasInFront = false))
        // Reverse: never the real Nova over the camera (the overlay path refuses in R and comes back after it)
        assertEquals(DriveOverlay.HomeReaction.OVERLAY, DriveOverlay.fiskerHomeReaction(false, false, replacesHome = true, novaWasInFront = false, reverse = true))
        assertEquals(DriveOverlay.HomeReaction.OVERLAY, DriveOverlay.fiskerHomeReaction(false, false, replacesHome = true, novaWasInFront = true, reverse = true))
        assertEquals(4, r.size)
    }

    @Test fun anyKeyboardIsAKeyboard() {
        assertTrue(DriveOverlay.isKeyboard("com.tomtom.ivi.keyboard", "android.inputmethodservice.SoftInputWindow", null, emptySet()))
        assertTrue(DriveOverlay.isKeyboard("com.touchtype.swiftkey", "android.widget.PopupWindow\$PopupDecorView", null, setOf("com.touchtype.swiftkey")))
        assertTrue(DriveOverlay.isKeyboard("com.whatever", "android.widget.FrameLayout", DriveOverlay.WINDOW_TYPE_KEYBOARD, emptySet()))
        assertTrue(DriveOverlay.isKeyboard("com.google.android.inputmethod.latin", "android.widget.FrameLayout", null, emptySet()))
        val f = "com.tomtom.ivi.fisker.product.fiskerapp"
        assertFalse(DriveOverlay.isKeyboard(f, "$f.FiskerActivity", null, emptySet()))
        assertFalse(DriveOverlay.isKeyboard("org.oceanlive.nova", "org.oceanlive.nova.ui.MainActivity", null, emptySet()))
        assertFalse(DriveOverlay.isKeyboard("com.android.settings", "com.android.settings.SubSettings", null, emptySet()))
        assertFalse(DriveOverlay.isKeyboard(f, "$f.SafetyLockBlockingActivity", null, emptySet()))
        // a keyboard inside a bigger app: that app's screens still count
        assertFalse(DriveOverlay.isKeyboard(f, "$f.FiskerActivity", null, setOf(f)))
        assertFalse(DriveOverlay.isKeyboard("com.touchtype.swiftkey", "com.touchtype.SettingsActivity", null, setOf("com.touchtype.swiftkey")))
    }

    @Test fun theDefaultKeyboardsPackage() {
        assertEquals("a.b", DriveOverlay.imePackageOf("a.b/.C"))
        assertEquals("com.touchtype.swiftkey", DriveOverlay.imePackageOf("com.touchtype.swiftkey/com.touchtype.KeyboardService"))
        assertNull(DriveOverlay.imePackageOf(null))
        assertNull(DriveOverlay.imePackageOf(""))
    }

    @Test fun theKeyboardNeverTakesTheFloatingNovaAway() {
        val n = "org.oceanlive.nova"
        val kb = setOf("com.tomtom.ivi.keyboard")
        assertNull(DriveOverlay.alwaysFront("com.tomtom.ivi.keyboard", "android.widget.PopupWindow\$PopupDecorView", n, kb))
        assertNull(DriveOverlay.alwaysFront("com.tomtom.ivi.keyboard", "android.inputmethodservice.SoftInputWindow", n))
        assertFalse(DriveOverlay.endsOverlay("com.tomtom.ivi.keyboard", "android.inputmethodservice.SoftInputWindow", kb))
        // a keyboard named like any other app (no "inputmethod") used to count as "another app in front"
        assertEquals(false, DriveOverlay.alwaysFront("com.tomtom.ivi.keyboard", "com.tomtom.ivi.keyboard.KeyboardView", n))
        assertNull(DriveOverlay.alwaysFront("com.tomtom.ivi.keyboard", "com.tomtom.ivi.keyboard.KeyboardView", n, kb))
    }

    @Test fun aKnownWindowTypeWinsOverTheKeyboardPackage() {
        val n = "org.oceanlive.nova"
        val g = "com.google.android.googlequicksearchbox"            // the Google app is a keyboard too (voice typing)
        val app = 1                                                  // AccessibilityWindowInfo.TYPE_APPLICATION
        assertFalse(DriveOverlay.isKeyboard(g, "com.google.android.apps.gsa.AssistantPanel", app, setOf(g)))
        assertEquals(false, DriveOverlay.alwaysFront(g, "com.google.android.apps.gsa.AssistantPanel", n, setOf(g), app))
        // unknown type: the package rule as before
        assertTrue(DriveOverlay.isKeyboard(g, "com.google.android.apps.gsa.AssistantPanel", null, setOf(g)))
        // a keyboard's popup (a key preview) is listed as an app window: still the keyboard
        assertTrue(DriveOverlay.isKeyboard("com.touchtype.swiftkey", "android.widget.PopupWindow\$PopupDecorView", app, setOf("com.touchtype.swiftkey")))
        assertTrue(DriveOverlay.isKeyboard("com.whatever", "android.inputmethodservice.SoftInputWindow", app, emptySet()))
    }

    @Test fun aKeyboardsSettingsScreenIsARealApp() {
        val kb = "com.google.android.inputmethod.latin"
        assertEquals(false, DriveOverlay.alwaysFront(kb, "$kb.SettingsActivity", "org.oceanlive.nova"))
        assertTrue(DriveOverlay.endsOverlay(kb, "$kb.SettingsActivity"))
    }

    @Test fun oldOverlayStateIsNotRestored() {
        assertTrue(DriveOverlay.restoreAge(0))
        assertTrue(DriveOverlay.restoreAge(60_000))
        assertFalse(DriveOverlay.restoreAge(DriveOverlay.RESTORE_MS + 1))
        assertFalse(DriveOverlay.restoreAge(-1))                     // never kept
    }

    /** Which app has the screen, asked from Android's windows when the service starts (nobody switched apps since). */
    @Test fun theAppInFrontFromTheWindows() {
        fun w(type: Int, layer: Int, pkg: String?) = Triple(type, layer, pkg)
        val music = "com.apple.android.music"
        assertEquals(music, DriveOverlay.frontOf(listOf(w(4, 9, "org.oceanlive.nova"), w(3, 8, "android"), w(1, 3, music), w(1, 1, "org.oceanlive.nova"))))
        assertEquals("com.coastplay", DriveOverlay.frontOf(listOf(w(1, 1, music), w(1, 5, "com.coastplay"))))
        // the driving lock and Android's own say nothing about the app under them; a window whose owner isn't told either
        assertEquals(music, DriveOverlay.frontOf(listOf(w(1, 7, "com.android.car"), w(1, 6, "com.android.systemui"), w(1, 5, null), w(1, 2, music))))
        for (none in listOf(emptyList(), listOf(w(2, 3, "com.android.inputmethod.latin")), listOf(w(1, 7, "com.android.car")), listOf(w(1, 1, "")))) assertNull(DriveOverlay.frontOf(none))
        val s = java.io.File("src/main/java/org/oceanlive/nova/icc/BackButtonService.kt").readText()
        assertTrue(s.substringAfter("override fun onServiceConnected()").substringBefore("addButton(").contains("lookForFront()"))
        assertTrue(s.substringAfter("private fun lookForFront(").substringBefore("val found").contains("lastPkg != null"))
    }
}
