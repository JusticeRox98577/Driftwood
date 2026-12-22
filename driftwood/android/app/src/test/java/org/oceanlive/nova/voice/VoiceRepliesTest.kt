package org.oceanlive.nova.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.car.V12Health
import org.oceanlive.nova.charge.Charger
import org.oceanlive.nova.charge.ChargersState
import org.oceanlive.nova.charge.NearCharger
import org.oceanlive.nova.cluster.Units

class VoiceRepliesTest {
    @Test fun battery() {
        assertEquals("The battery is at 72 percent.", VoiceReplies.battery(71.6, false))
        assertEquals("The battery is at 100 percent and charging.", VoiceReplies.battery(100.4, true))
        assertEquals("I don't have the battery level right now.", VoiceReplies.battery(null, false))
    }

    @Test fun range() {
        assertEquals("You have 186 miles of range.", VoiceReplies.range(300.0, Units.MI, false))
        assertEquals("You have about 300 kilometers of range.", VoiceReplies.range(300.0, Units.KM, true))
        assertEquals("You have 1 kilometer of range.", VoiceReplies.range(1.0, Units.KM, false))
        assertEquals("I don't have the range right now.", VoiceReplies.range(null, Units.MI, false))
    }

    @Test fun twelveVolt() {
        assertEquals("Your 12 volt battery looks good, 12.6 volts.", VoiceReplies.battery12V(V12Health.Ok, 12.61))
        assertTrue(VoiceReplies.battery12V(V12Health.Critical, 11.6).contains("critical"))
        assertEquals("I don't have a 12 volt reading yet.", VoiceReplies.battery12V(V12Health.Unknown, null))
        assertTrue(VoiceReplies.battery12V(V12Health.Unknown, 12.4).contains("12.4 volts"))
    }

    @Test fun outside() {
        assertEquals("It's 68 degrees outside.", VoiceReplies.outside(20.0, Units.MI))
        assertEquals("It's 20 degrees outside.", VoiceReplies.outside(20.0, Units.KM))
        assertEquals("It's -1 degree outside.", VoiceReplies.outside(-1.2, Units.KM))
        assertEquals("I don't have the outside temperature right now.", VoiceReplies.outside(null, Units.KM))
    }

    @Test fun chargers() {
        val c = NearCharger(Charger("1", 35.0, -78.0, "Ionna Cary"), km = 5.15, bearing = 0.0)
        assertEquals("The nearest fast charger is Ionna Cary, 3.2 miles away. Starting directions.", VoiceReplies.navigating(c, true, Units.MI, true))
        assertEquals("The nearest charger is Ionna Cary, 5.2 kilometers away. Starting directions.", VoiceReplies.navigating(c, false, Units.KM, true))
        assertEquals("The nearest charger is Ionna Cary, 1 kilometer away. Starting directions.",
            VoiceReplies.navigating(c.copy(km = 1.0), false, Units.KM, true))
        assertEquals("The nearest charger is Ionna Cary, 25 kilometers away. Starting directions.",
            VoiceReplies.navigating(c.copy(km = 25.2), false, Units.KM, true))
        assertTrue(VoiceReplies.navigating(c, false, Units.KM, false).contains("charger map"))
        assertTrue(VoiceReplies.navigating(c.copy(km = 0.05), false, Units.KM, true).contains("right here"))
        assertTrue(VoiceReplies.chargersNotReady(ChargersState.Status.LOADING).contains("looking"))
        assertTrue(VoiceReplies.chargersNotReady(ChargersState.Status.NO_LOCATION).contains("where the car is"))
        assertTrue(VoiceReplies.noFastChargers().contains("no fast charger"))
        assertFalse(VoiceReplies.noChargers(onMap = true).contains("fast"))
        assertTrue(VoiceReplies.noChargers(onMap = true).contains("charger map"))
        // the Charge tab is hidden, so no map opened
        assertFalse(VoiceReplies.noChargers(onMap = false).contains("map"))
        assertTrue(VoiceReplies.noChargers(onMap = false).endsWith(VoiceReplies.tabHiddenName("Charge")))
    }

    @Test fun tabsAndApps() {
        assertEquals("Opening Settings.", VoiceReplies.openTab(VoiceIntent.OpenTab(VoiceTab.SETTINGS)))
        assertEquals("Here's your trip history.", VoiceReplies.openTab(VoiceIntent.OpenTab(VoiceTab.BATTERY, "trips")))
        assertEquals("I couldn't find an app called plex.", VoiceReplies.noApp("plex"))
        assertEquals("Video, games and browsers open in Park.", VoiceReplies.IN_PARK)
        assertEquals("Car controls aren't available by voice yet.", VoiceReplies.CAR_CONTROLS)
    }

    @Test fun repliesAreShort() {
        for (a in MediaAction.entries) assertTrue(VoiceReplies.media(a).length <= 12)
        assertTrue(VoiceCommands.HELP_SPOKEN.length < 60)          // the panel lists the phrases; this is only spoken
        assertTrue(VoiceReplies.tabHidden(VoiceIntent.OpenTab(VoiceTab.CLIMATE)).startsWith("Climate is hidden"))
        assertEquals("Status isn't available on this screen.", VoiceReplies.tabNotHere(VoiceIntent.OpenTab(VoiceTab.STATUS)))
    }

    /** "Open the map" on an AI box, which has no Navigate tab: its maps app is found by that name (VoiceActions.act). */
    @Test fun anAiBoxOpensItsMapsApp() {
        assertFalse(org.oceanlive.nova.ui.Tab.NAVIGATE in org.oceanlive.nova.ui.DockTabs.platformTabs(false, org.oceanlive.nova.Platform.AI_BOX))
        assertTrue(org.oceanlive.nova.ui.Tab.NAVIGATE in org.oceanlive.nova.ui.DockTabs.platformTabs(false, org.oceanlive.nova.Platform.ICC))
        assertEquals("Maps", VoiceCommands.matchApp("maps", listOf("Spotify", "Maps")))
        assertEquals("Google Maps", VoiceCommands.matchApp("maps", listOf("Spotify", "Google Maps")))
    }

    @Test fun onlyOfflineVoices() {
        val espeak = "com.reecedunn.espeak"
        assertEquals(espeak, VoiceTts.engineFor("com.aws.pollyttsengine", setOf(espeak)))
        assertNull(VoiceTts.engineFor("com.aws.pollyttsengine", emptySet()))        // Fisker's cloud voice: never
        assertNull(VoiceTts.engineFor("com.google.android.tts", emptySet()))
        assertEquals(espeak, VoiceTts.engineFor(espeak, setOf(espeak)))
    }

    @Test fun reverseHoldsScreens() {
        assertTrue(VoiceActions.opensScreen(VoiceIntent.OpenTab(VoiceTab.MEDIA)))
        assertTrue(VoiceActions.opensScreen(VoiceIntent.OpenApp("spotify", "Spotify")))
        assertTrue(VoiceActions.opensScreen(VoiceIntent.NavigateToCharger(true)))
        assertFalse(VoiceActions.opensScreen(VoiceIntent.Media(MediaAction.PAUSE)))
        assertFalse(VoiceActions.opensScreen(VoiceIntent.Help))
    }
}
