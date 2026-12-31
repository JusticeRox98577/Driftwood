package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.Source
import org.oceanlive.nova.media.NowPlaying
import org.oceanlive.nova.nav.NavPhase
import org.oceanlive.nova.nav.NavPlace
import org.oceanlive.nova.nav.NavUi
import org.oceanlive.nova.nav.Turn
import org.oceanlive.nova.nav.guide.GuidanceState
import org.oceanlive.nova.nav.guide.NavRoute
import org.oceanlive.nova.nav.guide.NavStep

/** The words of the Stock look's status bar, map card and media bar. */
class StockFrameTextTest {
    @Test fun theClockAndWhatTheBarNeverHides() {
        val t = java.util.Calendar.getInstance().apply { clear(); set(2026, java.util.Calendar.NOVEMBER, 28, 16, 59) }.time
        assertEquals("16:59", StockStatus.clock(t, hours24 = true))
        assertEquals("4:59", StockStatus.clock(t, hours24 = false))
        assertEquals("Demo", StockStatus.word(Source.DEMO, linkUp = true))
        assertEquals("No car data", StockStatus.word(Source.HEAD_UNIT_OBD, linkUp = false))
        assertNull(StockStatus.word(Source.HEAD_UNIT_OBD, linkUp = true))
    }

    @Test fun themeNameRemainsCompatible() {
        assertEquals("saved under its first name", "Stock", NovaLooks.Stock.name); assertEquals("OV Oops", NovaLooks.Stock.title)
        for (l in NovaLooks.all) if (l !== NovaLooks.Stock) assertEquals(l.name, l.title)
    }

    /** Away from Wi-Fi the bar still showed the Wi-Fi sign instead of the bars. */
    @Test fun withoutWifiTheCarsOwnSignalShows() {
        // the car's reading: 1 weak, 2 good, 3 full
        assertEquals(listOf(0, 2, 3, 4, 0), listOf("0", "1", "2", "3", "9").map { StockStatus.bars(it) })
        assertNull(StockStatus.bars(null)); assertNull(StockStatus.bars("-"))
        assertEquals(listOf("3G", "4G", "5G", "5G", "5G", null, null), listOf("1", "2", "5", "6", "7", "0", null).map { StockStatus.network(it) })
        // Wi-Fi alone, beside a mobile signal, and never beside "no signal"
        for (wifi in 1..4) for (bars in listOf(null, 0)) assertEquals(null to StockStatus.wifi(wifi), StockStatus.net(wifi, bars))
        for (wifi in 1..4) assertEquals(StockPic.SIGNAL_3 to StockStatus.wifi(wifi), StockStatus.net(wifi, 3))
        // the modem's own Wi-Fi, while the screen has none (CarPlay's hotspot); the screen's own first
        for (wifi in listOf(null, 0)) assertEquals(null to StockPic.WIFI_2, StockStatus.net(wifi, 0, carWifi = 2))
        assertEquals(StockPic.SIGNAL_4 to StockPic.WIFI_1, StockStatus.net(1, 4, carWifi = 3))
        assertEquals(listOf(null, null, null, 2, 4, 4), listOf(null to null, "0" to "3", "2" to "3", "1" to "2", "1" to "0", "1" to null).map { StockStatus.carWifi(it.first, it.second) })
        for (wifi in listOf(null, 0)) assertEquals(listOf(StockPic.SIGNAL_0, StockPic.SIGNAL_2, StockPic.SIGNAL_3, StockPic.SIGNAL_4), listOf(0, 2, 3, 4).map { StockStatus.net(wifi, it).first })
        // without the bridge the car's signal isn't known: as before
        assertEquals(null to StockPic.WIFI_0, StockStatus.net(0, null)); assertEquals(null to null, StockStatus.net(null, null))
        assertEquals("Mobile signal, 3 of 4, 4G", StockStatus.mobileWords(3, "4G")); assertEquals("No mobile signal", StockStatus.mobileWords(0, "4G"))
        assertEquals("both are read", 2, listOf("FISKER_BUS1_TBOX_4GSIGIND", "FISKER_BUS1_TBOX_CONN_TYP").count { org.oceanlive.nova.icc.VhalProps.byName.containsKey(it) })
    }

    @Test fun wifiHasAPictureForEveryLevelAndNoneWhenOff() {
        assertNull(StockStatus.wifi(null))
        assertEquals(listOf(StockPic.WIFI_0, StockPic.WIFI_1, StockPic.WIFI_2, StockPic.WIFI_3, StockPic.WIFI_FULL), (0..4).map { StockStatus.wifi(it) })
        assertEquals("Wi-Fi on, not connected", StockStatus.wifiWords(0))
        assertEquals("Wi-Fi, 3 of 4", StockStatus.wifiWords(3))
    }

    @Test fun theSongOrWhyThereIsNone() {
        fun song(title: String, artist: String, app: String) = NowPlaying(title, artist, app, "a.b", true, 0, 0, 1f, 0, null)
        assertEquals("Midnight Coastline" to "Harbor Lights", song("Midnight Coastline", "Harbor Lights", "Spotify").let { StockSong.title(it, true) to StockSong.line(it, true) })
        // a player that says nothing about its song (as the stock bar puts it)
        assertEquals("Playing from AutoKit", StockSong.title(song("", "", "AutoKit"), true))
        assertEquals("", StockSong.line(song("", "", "AutoKit"), true))
        // Bluetooth is the chosen source and nothing plays: its name, not "Playing from"
        assertEquals("Bluetooth", StockSong.title(song("", "", "Bluetooth").copy(playing = false), true))
        assertEquals("Nothing is playing", StockSong.title(null, allowed = true))
        assertTrue("access" in StockSong.line(null, allowed = false))
    }

    private fun trip(phase: NavPhase = NavPhase.GUIDING, next: Int = 1, off: Boolean = false): NavUi {
        fun step(type: String, text: String, street: String, exit: String? = null) =
            NavStep(type, text, null, null, null, street, 1.0, 1.0, 0, 0, emptyList(), exit, null, null)
        val steps = listOf(step("start", "Head south", "Bayside Dr"), step("right", "Turn right", "Pacific Coast Hwy"),
            step("exit_right", "Take the exit", "", exit = "12A"), step("destination", "Arrive at Crystal Cove", ""))
        val route = NavRoute(doubleArrayOf(33.60, 33.57), doubleArrayOf(-117.88, -117.84), doubleArrayOf(0.0, 3000.0), steps, doubleArrayOf(0.0, 1000.0, 2000.0, 3000.0),
            emptyList(), 3.0, 5.0, "Crystal Cove", "", "")
        return NavUi(phase = phase, destination = NavPlace("Crystal Cove", "", 33.57, -117.84), route = route,
            guidance = GuidanceState(true, 33.6, -117.88, 180.0, 0.0, 3000.0, 300.0, next, 640.0, off, false, null, 0.0))
    }

    /** While a trip guides, the card's map is the navigation's, with the route; else, or where that one can't start, the plain one. */
    @Test fun theMapCardShowsTheTrip() {
        assertTrue(StockTurn.onTrip(trip())); assertTrue(StockTurn.onTrip(trip(NavPhase.ARRIVED)))
        assertFalse(StockTurn.onTrip(NavUi())); assertFalse(StockTurn.onTrip(trip(NavPhase.PREVIEW))); assertFalse("no route", StockTurn.onTrip(trip().copy(route = null)))
        val card = java.io.File("src/main/java/org/oceanlive/nova/ui/StockMapCard.kt").readText().substringAfter("internal fun StockMapCard(").substringBefore("\n}\n")
        assertTrue("NavMapGate.blocked(context)" in card && "NavTripMap(trip, { failed = true }" in card && "} else StockMapView(" in card)
        assertTrue("touches never reach the map", card.indexOf("NavTripMap(") in 0 until card.indexOf(".stockTap {"))
        // never two of them: the pages with a map of their own have no card
        assertEquals(StockSizes.Slot.WIDE, StockSizes.slot(Tab.NAVIGATE))
    }

    @Test fun theNextTurnOnTheMapCard() {
        assertNull(StockTurn.next(NavUi(), imperial = true))
        assertNull(StockTurn.next(trip(NavPhase.PREVIEW), imperial = true))
        assertEquals(StockTurn.Next(Turn.RIGHT, "0.4 mi", "Pacific Coast Hwy"), StockTurn.next(trip(), imperial = true))
        assertEquals("Exit 12A · Take the exit", StockTurn.next(trip(next = 2), imperial = false)!!.street)
        assertEquals("Off route", StockTurn.next(trip(off = true), imperial = false)!!.street)
        assertEquals(Turn.ARRIVE, StockTurn.next(trip(NavPhase.ARRIVED), imperial = false)!!.turn)
    }
}
