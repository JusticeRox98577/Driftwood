package org.oceanlive.nova.ui

import java.io.File
import app.cash.paparazzi.Paparazzi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.BuildConfig
import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.Platform
import org.oceanlive.nova.cluster.Telltale
import org.oceanlive.nova.icc.CarWifi
import org.oceanlive.nova.icc.DrivingCameras
import org.oceanlive.nova.icc.TurnCamera
import org.oceanlive.nova.media.SoundRules

class SettingsSearchTest {
    /** Tab and its icons need Android's graphics: this loads them, whichever test runs first. */
    @get:Rule val paparazzi = Paparazzi()

    private fun here(hardware: Boolean = false, icc: Boolean = true, dev: Boolean = false, obd: Boolean = false, box: Boolean = false, coastPlay: Boolean = false) =
        SettingsHere(hardware, icc, DockTabs.platformTabs(hardware, if (icc) Platform.ICC else Platform.AI_BOX), display = false, dev = dev, box = box, obd = obd, coastPlay = coastPlay)

    /** The Ocean's own screen with everything there can be on it, in OV Oops: its pages, or its one [list]. */
    private fun oops(list: Boolean = false, dev: Boolean = false) = here(dev = dev, coastPlay = true).copy(oops = true, list = list, sound = true, cameras = true, fisker = true)

    private fun titles(q: String, h: SettingsHere = here()) = SettingsSearch.find(q, h).map { it.title }
    private fun places(q: String, h: SettingsHere) = SettingsSearch.find(q, h).map { it.place + " / " + it.title }

    @Test fun findsTitlesOtherWordsAndTexts() {
        for (q in listOf("wifi", "Wi-Fi", "wi fi", "WIFI", "wi-f")) assertEquals(q, "Wi-Fi", titles(q).first())
        for (q in listOf("Wi-Fi", "wi fi")) assertEquals(titles("wifi", here(dev = true)), titles(q, here(dev = true)))
        assertEquals("Turn-by-turn", titles("turn-by-turn", here(hardware = true, icc = false)).first())
        assertEquals("Map", titles("tomtom").first())
        assertEquals("Install CoastPlay", titles("carplay").first())
        assertEquals("Look up cover art online", titles("album").first())
        assertEquals("Reset tire pressures", titles("tpms reset").first())
        assertTrue("Show notifications" in titles("notifications"))
        assertTrue("12 V battery" in titles("12v") && "12 V battery" in titles("12 V"))
        assertTrue("Copilot" in titles("co-pilot"))
        // from the text under a row
        assertTrue("Dry mode" in titles("fogged"))
        assertTrue("Settings layout" in titles("layout", oops()) && "Settings layout" in titles("layout", oops(list = true)))
    }

    /** "A/C" is one word, however it is typed, and a climate setting comes first: not a longer word that begins with those two letters. */
    @Test fun theAirConditioningIsFound() {
        for (h in listOf(here(), oops(), oops(list = true))) for (q in listOf("A/C", "a/c", "ac", "AC", "a c", "A / C", "air conditioning")) {
            val hits = SettingsSearch.find(q, h).map { it.title }
            assertTrue("$q (${h.oops}, ${h.list}): $hits", listOf("climate", "dry mode").any { it in hits.first().lowercase() })
            for (t in listOf("Climate by voice", "Dry mode")) assertTrue("$q: $t", t in hits)
            // nor do those longer words come after it ("access", "account"); with the third letter they are there
            assertTrue("$q: $hits", "Accessibility key service" !in hits && "Copilot" !in hits)
        }
        assertTrue("Charging current" in titles("ac charging")); assertTrue("Charging current" in titles("charge rate")); assertEquals("ac", SettingsSearch.fold("A/C").lowercase())
    }

    @Test fun aWholeWordComesBeforeTheBeginningOfALongerOne() {
        assertEquals("Driver", titles("driver", oops()).first()); assertEquals("Map", titles("map", oops()).first()); assertEquals("Voice", titles("voice").first())
        assertTrue("Accessibility key service" in titles("acc") && "Copilot" in titles("acc")); assertTrue("Start with the car" in titles("ca"))
        // while a word is being typed its beginning is all there is
        for (q in listOf("heat", "heate", "heated")) assertEquals(q, "Automatic heated seats", titles(q, oops()).first())
        assertEquals("Wi-Fi", titles("wi", oops()).first()); assertEquals("Bluetooth", titles("bl", oops()).first())
    }

    @Test fun ignoresCaseAndAccents() {
        assertEquals(titles("camera"), titles("CÁMERA"))
        assertEquals(titles("theme"), titles("Thème"))
        assertEquals("Camara", SettingsSearch.fold("Cámara"))
        assertEquals("Їжак", SettingsSearch.fold("Їжак"))
        assertEquals("йцукен", SettingsSearch.fold("йцукен"))
    }

    /** Java's own script names ("IsLatin") are fine in these tests and on newer Android, but Android 8.1, the Ocean's own screen, refuses them: "script=Latin" is read by all. */
    @Test fun noPatternThatAndroid81Refuses() {
        val refused = Regex("""\\[pP]\{Is[A-Z]""")
        assertTrue(refused.containsMatchIn("\\\\p{IsLatin}") && !refused.containsMatchIn("\\\\p{script=Latin}"))
        for ((name, code) in sources) assertFalse(name, refused.containsMatchIn(code))
    }

    @Test fun everyWordCounts() {
        assertEquals("Beta updates (earlier, less tested)", titles("beta updates").first())
        assertTrue(titles("beta zebra").isEmpty())
        assertTrue(titles("").isEmpty())
        assertTrue(titles("  ?! ").isEmpty())
        assertTrue(titles("w").isEmpty())
    }

    @Test fun aSectionComesBeforeItsRowsAndDoesNotBringThemAll() {
        assertEquals("Camping mode", titles("camping").first())
        assertFalse("Quiet" in titles("camping"))
        assertEquals("Settings › Camping mode", SettingsSearch.find("quiet", here()).first().place)
    }

    @Test fun developerItemsOnlyWithDeveloperOptions() {
        assertTrue(titles("adb").none { it == "ADB on this car" })
        assertTrue("ADB on this car" in titles("adb", here(dev = true)))
        assertTrue(SettingsSearch.find("adb", here()).none { it.dev })
        assertTrue(titles("dashcam").isEmpty())
        assertEquals("Dashcam (test)", titles("dashcam", here(dev = true)).first())
        // without the car's own head unit there is no developer page, whatever was saved
        assertTrue(SettingsIndex.entries.filter { it.offered(here(icc = false, dev = true)) }.none { it.dev })
        assertEquals("Developer tools › Memory", SettingsSearch.find("free memory", here(dev = true)).first { it.dev && it.row != null }.place)
        // the same in OV Oops, whose Developer tools is the same page
        assertTrue(SettingsSearch.find("adb", oops()).none { it.dev })
        assertTrue("Developer tools / ADB on this car" in places("adb", oops(dev = true)))
    }

    @Test fun theBridgeIsFoundWithTheUpdates() {
        for (h in listOf(here(), oops(), oops(list = true))) for (q in listOf("bridge", "car data bridge", "bridge update", "injector")) assertTrue("$q: ${titles(q, h)}", "Car data bridge" in titles(q, h))
        assertEquals("Settings › Updates", SettingsSearch.find("car data bridge", here()).first().place)
        assertTrue("Car data bridge" !in titles("bridge", here(icc = false)))
    }

    @Test fun onlyWhatThisCarOffers() {
        assertTrue("Camping mode" in titles("camping") && titles("camping", here(icc = false)).isEmpty())
        assertTrue(titles("demo mode").isEmpty())
        assertEquals("Demo mode", titles("demo mode", here(hardware = true, icc = false)).first())
        assertTrue("Adapter" !in titles("adapter") && "Adapter" in titles("adapter", here(obd = true)))
        assertTrue("Show on the car's screen" !in titles("cast") && "Show on the car's screen" in titles("cast", here(icc = false, box = true)))
        assertTrue(titles("share trips").isEmpty() && titles("share trips", here(coastPlay = true)).size == 1)
        // Home map with its three choices, where CoastPlay is and this build has it
        for (q in listOf("home map", "openstreetmap", "coastplay window", "map automatic"))
            assertTrue(q, "Home map" in SettingsSearch.find(q, here(coastPlay = true), SettingsIndex.entries).map { it.title })
        assertEquals(CoastPlayWindowSetting.offered(true), "Home map" in titles("home map", here(coastPlay = true)))
        assertTrue("Home map" !in titles("home map") && "Home map" !in titles("home map", here(icc = false, coastPlay = true)))
        // the owner's own build has no Library ID: it has a channel of its own
        assertTrue("Library ID" !in titles("library id")); assertEquals(!BuildConfig.NOVA_ICC_TEST, "Library ID" in titles("library id", here().copy(beta = true)))
        val link = here(hardware = true, icc = false)
        assertTrue("Pair a phone" !in titles("pair", link) && "Pair a phone" in titles("pair", link.copy(product = "supernova")))
        assertTrue("Which screen is the driver display" !in titles("which screen", link) && "Which screen is the driver display" in titles("which screen", link.copy(displays = true)))
        assertTrue("Warning lights" !in titles("warning lights") && "Warning lights" in titles("warning lights", here(hardware = true, icc = false)))
        // a page the driver hid isn't offered, in either look
        assertTrue("Your apps first" in titles("favourite apps") && "Your apps first" !in titles("favourite apps", here().copy(pages = Tab.entries - Tab.APPS)))
        assertTrue("My climate" in titles("my climate", oops()) && "My climate" !in titles("my climate", oops().copy(pages = Tab.entries - Tab.CLIMATE)))
    }

    /** What only the owner's own car has, or only the test builds, is found there and nowhere else: the entry asks what the page asks. */
    @Test fun whatIsBeingTriedIsFoundOnlyWhereItIs() {
        val all = SettingsIndex.entries
        for (h in listOf(here(dev = true).copy(sound = true), oops(dev = true))) {
            fun offered(title: String) = SettingsIndex.of(h).any { it.title == title }
            for (t in listOf("Charge in the cheap hours", "Turn signal camera", "Screen sleep time")) assertTrue(t, offered(t))
            assertEquals(DrivingCameras.offeredHere, offered("Side cameras while driving")); assertEquals(OwnerPreview.untriedCommands, offered("Keep it on"))
            for (t in listOf("Car health", "Tell me what's open", if (h.oops) "Floating mini radar" else "Floating mini radar (Beta)")) assertTrue(t, offered(t))
            assertEquals(CarWifi.offered, offered("Car's internet")); assertFalse(offered("New car controls (untested)")); assertEquals(OwnerPreview.untriedCommands, offered("Driver display test"))
            assertTrue(offered("Sound"))
        }
        assertTrue("without the car's sound library there is no Sound", titles("bass").isEmpty() && titles("bass", oops().copy(sound = false)).isEmpty())
        assertTrue("no bridge: no cameras", "Cameras" !in titles("cameras") && "Cameras" in titles("cameras", oops()))
        // and it says so with the page's own words, not with a build's name written down again
        val index = File(main, "ui/SettingsIndex.kt").readText()
        for (ask in listOf("DrivingCameras.offeredHere", "OwnerPreview.untriedCommands")) assertTrue(ask, "only = { $ask }" in index)
        assertTrue(all.isNotEmpty())
    }

    /** The words people have for what the owner's version adds. */
    @Test fun otherWordsForTheNewThings() {
        for (h in listOf(here().copy(sound = true, cameras = true), oops(), oops(list = true))) for ((q, t) in listOf(
            "home and work" to "Home and Work", "go home" to "Home and Work", "address" to "Home and Work", "climate by voice" to "Climate by voice", "defrost by voice" to "Climate by voice",
            "cameras" to "Cameras", "side camera" to "Turn signal camera", "blinker" to "Turn signal camera", "side cameras while driving" to "Side cameras while driving",
            "sound" to "Sound", "equalizer" to "Sound", "equalizer" to "Equalizer", "eq" to "Equalizer", "bass boost" to "Equalizer", "bass" to "Bass", "deep bass" to "Deep bass", "treble" to "Treble",
            "high treble" to "High treble", "fade" to "Where it plays", "balance" to "Where it plays", "surround" to "Surround", "driver display" to "Driver display", "instrument cluster" to "Driver display",
            "what's open" to "Tell me what's open", "trunk" to "Tell me what's open", "car health" to "Car health", "brake pads" to "Car health", "service" to "Car health",
            "screen sleep time" to "Screen sleep time", "standby" to "Screen sleep time", "favourite apps" to "Your apps first", "hide apps" to "Your apps first", "sleep timer" to "Sleep timer",
            "phone key" to "Knows you by your phone", "night rate" to "Charge in the cheap hours", "upside down" to "Picture upside down in landscape?", "keypad" to "Accessibility key service",
        )) assertEquals("$q (${h.oops}, ${h.list}): ${titles(q, h)}", ONLY_IN[t] ?: true, t in titles(q, h))
        for (h in listOf(oops(), oops(list = true))) for ((q, t) in listOf("dark" to "Appearance", "dark mode" to "Appearance", "karaoke" to "Karaoke", "lyrics" to "Karaoke", "one list" to "Settings layout",
            "my climate" to "My climate", "home and work" to "Favorite places", "pages" to "Dock tabs", "factory settings" to "Fisker's own settings", "guide" to "Help")) assertTrue("$q (${h.list}): ${titles(q, h)}", t in titles(q, h))
        assertEquals("Appearance", titles("dark mode", oops()).first()); assertEquals("Sleep timer", titles("sleep timer", oops()).first())
        // the guide, and the two places: each look has them on a page of its own
        for (q in listOf("help", "guide")) for (h in listOf(here(), oops(), oops(list = true))) assertEquals("$q (${h.oops})", "Help", titles(q, h).first())
        assertEquals("Navigate / Home and Work", places("work", here()).first()); assertEquals("Home › More / Home and Work", places("work", oops()).first())
        assertTrue("no Navigate page: nowhere to save them", "Home and Work" !in titles("work", here().copy(pages = Tab.entries - Tab.NAVIGATE)))
    }

    /** Settings that got a shorter name, by the main words of the old one. */
    @Test fun theOldNamesStillFind() {
        for ((q, t) in listOf("side camera turn signal" to "Turn signal camera", "arrive with" to "Battery at arrival", "reach charging stop" to "Battery at charging stops", "chargers plan" to "Minimum charger power",
            "price" to "Electricity price", "playing" to "Now playing", "play music" to "Music source", "install updates" to "Automatic updates", "update by itself" to "Automatic updates",
            "car data comes" to "Car data source", "settings page" to "Settings layout", "live data abrp" to "ABRP live data", "yours in order" to "Your shortcuts", "add one" to "Add a shortcut", "climate bar lower screen" to "Climate bar",
            "screen when the car starts" to "Screen orientation", "how your screen looks" to "Theme", "who is driving now" to "Driver", "left and right swapped" to "Swap left and right")) assertTrue("$q: ${titles(q, oops())}", t in titles(q, oops()))
    }

    /** Two results of one name must say what each of them is, and the switch of the first view comes before the rest of its section. */
    @Test fun noTwoResultsLookTheSame() {
        for (h in listOf(here(dev = true, obd = true), oops(dev = true), oops(dev = true, list = true))) {
            val all = SettingsIndex.of(h).filter { !it.dev }
            // the one list's two "Units" are one setting in two places, and the grey line says which
            for (l in all.groupBy { it.title.lowercase() }.values) if (l.size > 1 && l[0].title != "Units") assertEquals(l[0].title, l.size, l.map { it.about }.filter { it.isNotEmpty() }.distinct().size)
        }
        for (t in listOf("Automatic heated seats", "Copilot", "Quick settings", "Driving side")) {
            val two = SettingsSearch.find(t, oops()).filter { it.title == t }
            assertEquals(t, listOf(true, false), two.map { it.first != null })
        }
        assertEquals("Vehicle and Service / Automatic heated seats", places("heat", oops()).first())
        // in the one list the section has the switch in it too, and says what it is
        assertEquals("Warms your seat when it is cold outside", SettingsSearch.find("heat", oops(list = true)).first().about)
    }

    @Test fun aResultIsForItsOwnRowAndExpires() {
        val t = SettingsFound.Target("Updates", "Install CoastPlay", 1_000)
        assertTrue(SettingsFound.isFor(t, "Updates", "Install CoastPlay", 2_000))
        assertFalse(SettingsFound.isFor(t, "Media", "Install CoastPlay", 2_000))
        assertFalse(SettingsFound.isFor(t, "Updates", null, 2_000))
        assertFalse(SettingsFound.isFor(t, null, "Install CoastPlay", 2_000))
        assertFalse(SettingsFound.isFor(t, "Updates", "Install CoastPlay", 1_000 + SettingsFocus.FRESH_MS + 1))
        val r = SettingsFocus.request("Adapter", now = 1_000, outer = "Car data")
        assertTrue(SettingsFocus.isInside(r, "Car data", 2_000) && !SettingsFocus.isInside(r, "Media", 2_000))
        SettingsFocus.done(r)
    }

    /**
     * Two names stand on a first view and behind "More" of the same section. The first view stays under the open search, so
     * its option must not take what was meant for the other one, nor the other way round.
     */
    @Test fun theSameNameBehindMoreIsNotTheFirstViews() {
        for (o in listOf(StockFirst.AUTO_CLIMATE, StockFirst.AMBIENT)) {
            val (first, more) = SettingsIndex.of(oops()).filter { it.title == o.title && it.section == o.group }.also { assertEquals(o.name, 2, it.size) }.partition { it.first != null }.let { it.first.single() to it.second.single() }
            SettingsFound.open(more, now = 5_000)
            assertFalse("${o.name}: the first view's option is lit", SettingsFound.isFor(SettingsFound.target, o.group, o.title, 5_100, o))
            assertTrue("${o.name}: behind More", SettingsFound.isFor(SettingsFound.target, o.group, o.title, 5_100)); assertTrue(SettingsFound.waits(o.group!!, o.title))
            SettingsFound.open(first, now = 5_000)
            assertTrue(o.name, SettingsFound.isFor(SettingsFound.target, o.group, o.title, 5_100, o)); assertFalse(o.name, SettingsFound.isFor(SettingsFound.target, o.group, o.title, 5_100))
            SettingsFound.done(SettingsFound.target!!); SettingsFocus.flow.value?.let { SettingsFocus.done(it) }
        }
    }

    @Test fun aRowThatIsNotOnThePageLightsUpItsSection() {
        SettingsFound.open(SettingsIndex.entries.first { it.row == "Survey values" })
        SettingsFound.rowMissing("Media")
        assertEquals("Survey values", SettingsFound.target?.row)
        assertTrue(SettingsFound.waits("Adapter") && !SettingsFound.waits("Media"))
        SettingsFound.rowMissing("Adapter")
        assertTrue(SettingsFound.isFor(SettingsFound.target, "Adapter", null))
        // a row that is there keeps its light
        SettingsFound.open(SettingsIndex.entries.first { it.row == "Clear history" })
        SettingsFound.target!!.taken = true
        SettingsFound.rowMissing("Trips")
        assertEquals("Clear history", SettingsFound.target?.row); assertFalse(SettingsFound.waits("Trips"))
        // on a first view of OV Oops the option it is in lights up
        SettingsFound.open(SettingsIndex.of(oops()).first { it.title == "Galaxy theme" })
        assertTrue(SettingsFound.waits("Theme", "Galaxy theme"))
        SettingsFound.rowMissing("Theme", "Theme")
        assertTrue(SettingsFound.isFor(SettingsFound.target, "Theme", "Theme", option = StockFirst.THEME))
        SettingsFound.done(SettingsFound.target!!)
        SettingsFocus.done(SettingsFocus.request("Trips"))
    }

    // ---------------------------------------------------------------- OV Oops: nine names, first views, "More", one list

    /** Each thing once, where it really stands: an option of a first view, or a section and its rows behind "More", or in the one list. */
    @Test fun oopsHasEachThingOnceAndWhereItIs() {
        val names = StockName.entries.map { it.label }
        for (h in listOf(oops(), oops(dev = true), oops(list = true), oops().copy(icc = false, tabs = DockTabs.platformTabs(false, Platform.AI_BOX), display = true, sound = false),
                oops(list = true).copy(obd = true, beta = true))) {
            val all = SettingsIndex.of(h)
            val firsts = StockFound.options(h)
            for ((what, n) in all.groupingBy { it.place + " / " + it.title }.eachCount()) assertEquals("found twice: $what", 1, n)
            for (e in all) if (!e.dev && e.page == null) {
                val place = e.place.split(" › ")
                assertTrue("${e.title}: ${e.place}", place[0] in names)
                assertTrue("${e.title}: only the first views' options and what is behind More", e.first != null || h.list || place.getOrNull(1) == "More")
                assertFalse("the one list has no More: ${e.place}", h.list && "More" in place)
                e.first?.let { o ->
                    assertTrue("${e.title}: not on a first view here", o in firsts); assertEquals(o.under.label, place[0])
                    // the option itself, or a row that stands in it under its own name
                    assertEquals(e.title, if (e.row == o.title) 1 else 2, place.size)
                } ?: assertEquals(e.title, StockName.of(e.outer ?: e.section).label, place[0])
            }
            // no setting of a first view is offered behind "More" as well
            for (e in SettingsIndex.entries) if (e.oops?.first != null && e.oops!!.first in firsts && e.oops!!.rest == null)
                assertTrue("${e.section}: ${e.row}", all.none { it.first == null && it.section == e.section && it.row != null && it.row == (e.oops!!.title ?: e.row) && it.row != e.oops!!.first!!.title })
            // every option is there, or it is one more name for the section it leads to
            for (o in firsts) if (!StockFound.OPTIONS.getValue(o).door) assertTrue(o.name, all.any { it.first == o && it.row == o.title })
            else assertTrue("${o.name} leads to nothing", all.any { it.first == null && it.section == o.group && it.row == StockFound.OPTIONS.getValue(o).to })
        }
        // the owner's names and places, as the page has them
        assertTrue("Display / Appearance" in places("night", oops())); assertTrue("Display / Appearance" in places("night", oops(list = true)))
        assertTrue("Driving › More › Trips / Clear history" in places("clear history", oops())); assertTrue("Driving › Trips / Clear history" in places("clear history", oops(list = true)))
        assertTrue("Voice Assistant › More › Voice / Climate by voice" in places("climate by voice", oops()))
        assertTrue("Vehicle and Service › More › Car data › Adapter / Choose an adapter" in places("find adapter", oops().copy(obd = true)))
        assertTrue("Driving / Stay on screen while driving" in places("overlay", oops())); assertTrue("Driving › Driftwood while driving / Keep Driftwood on screen in Drive" in places("overlay", oops(list = true)))
        // the switch on the first view, and how bright it is in its section
        assertEquals(setOf("General / Ambient lighting", "General › More › Car buttons / Ambient lighting"), places("ambient lighting", oops()).filter { it.endsWith("/ Ambient lighting") }.toSet())
        // nothing found by its page's name alone
        assertTrue(titles("connectivity", oops()).isEmpty())
    }

    /** What a result asks Settings for is the option, or the section, that the page then opens. */
    @Test fun aResultOpensItsPlace() {
        fun meant(q: String, title: String, h: SettingsHere = oops()): StockFirst? {
            SettingsFound.open(SettingsSearch.find(q, h).first { it.title == title }, now = 5_000)
            val r = SettingsFocus.flow.value!!
            assertTrue(SettingsFocus.isFor(r, r.group, 5_100)); assertEquals(SettingsFound.target!!.section, r.group)
            return StockFirst.meant(r).also { SettingsFocus.done(r); SettingsFound.done(SettingsFound.target!!) }
        }
        assertEquals(StockFirst.UNITS, meant("miles", "Units")); assertEquals(StockFirst.BLUETOOTH, meant("bluetooth", "Bluetooth"))
        if (DrivingCameras.offeredHere) assertEquals(StockFirst.TURN, meant("side cameras while driving", "Side cameras while driving"))
        assertEquals(StockFirst.TURN, meant("side camera", StockFirst.TURN.title))
        assertNull("behind More", meant("clear history", "Clear history")); assertNull(meant("miles", "Units", oops(list = true)))
        assertEquals(StockFirst.LAYOUT, meant("one list", "Settings layout", oops(list = true)))
        for (list in listOf(false, true)) {
            assertEquals(StockFirst.ADJUST_PAGE, meant("climate bar", StockFirst.ADJUST_PAGE.title, oops(list = list)))
        }
        // a plain link means the option only when that is all there is in the section
        assertEquals(StockFirst.THEME, StockFirst.meant(SettingsFocus.Request("Theme", 1, 0))); assertNull(StockFirst.meant(SettingsFocus.Request("Voice", 1, 0)))
        // every option can be asked for by its name, and none of them by another one's
        assertEquals(StockFirst.entries.size, StockFirst.entries.map { it.name }.toSet().size)
    }

    // ---------------------------------------------------------------- the index against the settings' sources

    private val main = File("src/main/java/org/oceanlive/nova")
    private val sources = main.walk().filter { it.name.endsWith(".kt") && it.name != "SettingsIndex.kt" }.associate { it.name to it.readText().replace("\r\n", "\n") }

    /** Without comments and without the brackets inside texts (a text's own "${...}" stays), so the code's can be counted. */
    private fun bare(code: String): String = buildString {
        val templates = ArrayDeque<Int>()        // the open brackets inside each "${...}" being read
        var text = false
        var i = 0
        while (i < code.length) {
            val c = code[i]
            if (text) when {
                c == '\\' -> { append(code.substring(i, i + 2).filter { it != '{' && it != '}' }); i++ }
                c == '"' -> { append(c); text = false }
                code.startsWith("\${", i) -> { append("\${"); templates.addLast(0); text = false; i++ }
                c != '{' && c != '}' -> append(c)
            } else when {
                code.startsWith("//", i) -> { i = code.indexOf('\n', i).let { if (it < 0) code.length else it }; continue }
                code.startsWith("/*", i) -> { i = code.indexOf("*/", i).let { if (it < 0) code.length else it + 2 }; continue }
                c == '\'' -> { i = code.indexOf('\'', if (code[i + 1] == '\\') i + 3 else i + 2) + 1; continue }
                c == '"' -> { append(c); text = true }
                c == '{' -> { append(c); if (templates.isNotEmpty()) templates.addLast(templates.removeLast() + 1) }
                c == '}' && templates.lastOrNull() == 0 -> { append(c); templates.removeLast(); text = true }
                c == '}' -> { append(c); if (templates.isNotEmpty()) templates.addLast(templates.removeLast() - 1) }
                else -> append(c)
            }
            i++
        }
    }

    private class Fn(val file: String, val name: String, val code: String, val hidden: Boolean)

    /** The files' top-level functions, by name. */
    private val functions: Map<String, List<Fn>> = sources.flatMap { (file, text) ->
        text.split(Regex("\n(?=(?:private |internal )?(?:@|fun |object |class |data class |val |const |/\\*\\*))"))
            .mapNotNull { part -> FUN.find(part)?.let { Fn(file, it.groupValues[1], bare(part), "private" in it.value) } }
    }.groupBy { it.name }

    /** What a call of [name] in [file] runs: its own function first (several files have a private Choice or SwitchRow). */
    private fun called(name: String, file: String): List<Fn> {
        val all = functions[name].orEmpty()
        return all.filter { it.file == file }.ifEmpty { all.filter { !it.hidden } }
    }

    /** The end of the text that begins at [i], a quote. */
    private fun textEnd(s: String, i: Int): Int { var k = i + 1; while (s[k] != '"') k += if (s[k] == '\\') 2 else 1; return k }

    /** The text between the brackets that open at the first [open] from [from]. */
    private fun block(s: String, from: Int, open: Char = '{', close: Char = '}'): IntRange {
        val a = s.indexOf(open, from)
        var depth = 0; var i = a
        while (i < s.length) { when (s[i]) { '"' -> i = textEnd(s, i); open -> depth++; close -> if (--depth == 0) return a..i }; i++ }
        error("no end: " + s.substring(from).take(80))
    }

    /** Where the one statement that begins at [from] ends: a block, or everything up to its line's end or its "else" (exclusive). */
    private fun statementEnd(s: String, from: Int): Int {
        var i = from
        while (s[i].isWhitespace()) i++
        if (s[i] == '{') return block(s, i).last + 1
        var depth = 0
        while (i < s.length) {
            when (s[i]) {
                '"' -> i = textEnd(s, i)
                '(', '{', '[' -> depth++
                ')', '}', ']' -> if (--depth < 0) return i
                '\n' -> if (depth == 0 && !s.substring(i).trimStart().startsWith(".") && !s.substring(0, i).trimEnd().endsWith("||")) return i
                'e' -> if (depth == 0 && s.startsWith("else ", i) && s[i - 1].isWhitespace()) return i
            }
            i++
        }
        return i
    }

    /** What is left of [code] in one of the looks: the branches of "if (Stock.on)" that are drawn there. A condition it can't tell keeps both. */
    private fun inLook(code: String, stock: Boolean): String {
        var s = code
        var from = 0
        while (true) {
            val m = Regex("""(?<!\w)if \((!?)(?:org\.oceanlive\.nova\.ui\.)?(?:Stock\.on|LocalNovaLook\.current\.stock)(?=[ )])""").find(s, from) ?: return s
            val cond = block(s, m.range.first, '(', ')')
            val rest = s.substring(m.range.last + 1, cond.last).trim()
            val yes = (m.groupValues[1] == "") == stock
            val is_ = when { rest.isEmpty() -> yes; rest.startsWith("&&") -> if (yes) null else false; rest.startsWith("||") -> if (yes) true else null; else -> null }
            if (is_ == null) { from = m.range.last; continue }
            val thenEnd = statementEnd(s, cond.last + 1)
            val then = s.substring(cond.last + 1, thenEnd)
            val els = Regex("""\s*else(?=[ {])""").matchAt(s, thenEnd)
            val elseEnd = if (els != null) statementEnd(s, els.range.last + 1) else thenEnd
            val other = if (els != null) s.substring(els.range.last + 1, elseEnd) else ""
            val keep = if (is_) then else other
            // "return" or "continue" at its end: what follows in the block around it isn't drawn
            val leaves = Regex("""(?:^|[;{\s])(?:return(?:@\w+)?|continue)\s*}?\s*$""").containsMatchIn(keep)
            val after = if (!leaves) elseEnd else { var depth = 0; var i = elseEnd; while (i < s.length && depth >= 0) { when (s[i]) { '"' -> i = textEnd(s, i); '{' -> depth++; '}' -> depth-- }; i++ }; if (depth < 0) i - 1 else s.length }
            s = s.substring(0, m.range.first) + " " + keep.trim().let { if (it.startsWith("{")) it.substring(1, it.lastIndexOf('}')) else it } + "\n" + s.substring(after)
        }
    }

    /** The arguments of the call whose bracket opens at [at]. */
    private fun args(s: String, at: Int): List<String> {
        val r = block(s, at, '(', ')')
        val out = ArrayList<String>(); var depth = 0; var a = r.first + 1; var i = a
        while (i < r.last) { when (s[i]) { '"' -> i = textEnd(s, i); '(', '{', '[' -> depth++; ')', '}', ']' -> depth--; ',' -> if (depth == 0) { out += s.substring(a, i).trim(); a = i + 1 } }; i++ }
        return out + s.substring(a, r.last).trim()
    }

    /** A title as the code has it, put into words: a text, one of the names kept elsewhere, or null (a list's, a driver's own). */
    private fun words(arg: String): List<String> = when {
        Regex("\"(?:[^\"\\\\$]|\\\\.)*\"").matches(arg) -> listOf(arg.substring(1, arg.length - 1).replace("\\\"", "\""))
        arg in NAMED -> listOf(NAMED.getValue(arg))
        else -> emptyList()
    }

    private class Row(val title: String, val line: String?, val first: String?)
    private class Drawn(val section: String, val outer: String?, val rows: MutableList<Row> = mutableListOf(), val code: MutableList<String> = mutableListOf())

    /** What Settings draws in a look: every Group, with the rows of its own code and of the functions it calls, and the option of the first view each is left out for. */
    private fun read(stock: Boolean): List<Drawn> {
        val out = ArrayList<Drawn>()
        fun read(code: String, file: String, into: Drawn?, seen: Set<String>, first: String?) {
            var rest = inLook(code, stock)
            while (true) {
                val g = GROUP.find(rest) ?: break
                val body = block(rest, g.range.last)
                val d = Drawn(g.groupValues[1], into?.section)
                out += d
                read(rest.substring(body), file, d, seen, null)
                rest = rest.substring(0, g.range.first) + rest.substring(body.last + 1)
            }
            while (true) {
                val o = ON_FIRST.find(rest) ?: break
                val body = block(rest, o.range.last)
                read(rest.substring(body), file, into, seen, o.groupValues[1])
                rest = rest.substring(0, o.range.first) + rest.substring(body.last + 1)
            }
            into?.code?.add(rest)
            for (m in ROW.findAll(rest)) {
                val a = args(rest, m.range.last)
                val named = a.mapNotNull { Regex("""^(\w+) = (.*)$""", RegexOption.DOT_MATCHES_ALL).find(it) }.associate { it.groupValues[1] to it.groupValues[2].trim() }
                if (if (stock) named["stock"] == "false" else named["stockOnly"] == "true") continue           // a name only the other side says
                val title = named["stockTitle"].takeIf { stock } ?: a[0]
                for (t in words(title)) into?.rows?.add(Row(t, named["line"] ?: a.getOrNull(1).takeIf { m.groupValues[1].startsWith("StockSetting") }, first))
            }
            for (c in CALL.findAll(rest)) {
                val name = c.groupValues[1]
                if (name in seen || name in NOT_SETTINGS) continue
                for (f in called(name, file)) read(f.code.substringAfter("fun "), f.file, into, seen + name, first)
            }
        }
        for (f in functions.getValue("SettingsScreen")) read(f.code, f.file, null, setOf("SettingsScreen"), null)
        return out
    }
    private val drawn by lazy { read(stock = false) }
    private val oopsDrawn by lazy { read(stock = true) }

    /** Everything any car, box or build can have, as far as this build goes. */
    private fun everywhere(oops: Boolean): List<SettingsHere> = listOf(here(dev = true, obd = true, coastPlay = true), here(icc = false, box = true, obd = true).copy(display = true, displays = true),
        here(hardware = true, icc = false).copy(displays = true, product = "supernova")).flatMap { h -> listOf(false, true).map { l -> h.copy(oops = oops, list = l && oops, mine = true, holiday = true, beta = true, sound = h.icc, cameras = h.icc, fisker = h.icc) } }

    @Test fun everySectionAndRowIsInTheSearch() {
        for ((look, drawn) in listOf("" to drawn, "OV Oops: " to oopsDrawn)) {
            assertTrue("read ${drawn.size} sections", drawn.size > 55)
            val stock = look != ""
            // what no car has in this build is another build's: the sources are read with it all the same, so it counts too
            val offered = SettingsIndex.entries.filter { e -> everywhere(stock).any { e.offered(it) } || (everywhere(true) + everywhere(false)).none { e.offered(it) } }
            val index = offered.groupBy({ it.section }, { it.oops?.title?.takeIf { stock } ?: it.row })
            val missing = drawn.flatMap { d ->
                val rows = index[d.section] ?: return@flatMap listOf("section \"${d.section}\"")
                d.rows.map { it.title }.filter { it !in rows && it != d.section }.map { "\"$it\" in \"${d.section}\"" }
            }
            assertEquals("${look}add these to SettingsIndex", emptyList<String>(), missing.distinct())
            for (d in drawn) assertTrue(d.section, SettingsIndex.entries.any { it.section == d.section && it.outer == d.outer })
        }
    }

    @Test fun theSearchHasNothingThatIsGone() {
        val made = Telltale.entries.map { it.label } + SoundRules.Tone.entries.map { it.label } + "Charge limit"            // titles that come from a list, not from the drawing code
        for ((stock, drawn) in listOf(false to drawn, true to oopsDrawn)) {
            val bySection = drawn.groupBy({ it.section }, { d -> d.rows.map { it.title } }).mapValues { (_, r) -> r.flatten().toSet() }
            val gone = SettingsIndex.entries.filter { e -> e.page == null && everywhere(stock).any { e.offered(it) } }.filter { e ->
                val row = e.oops?.title?.takeIf { stock } ?: e.row
                e.section !in bySection || (row != null && row !in made && row !in bySection.getValue(e.section)) }
            assertEquals("OV Oops: $stock", emptyList<String>(), gone.map { it.place + " › " + it.title })
        }
        assertEquals(SettingsIndex.entries.size, SettingsIndex.entries.distinctBy { Triple(it.section, it.row, it.page?.tab) }.size)
    }

    /** The texts in the index are the ones on the page, word for word: under a row in every look, OV Oops' short lines, and those of its first views. */
    @Test fun theTextsAreTheOnesOnThePage() {
        val said = sources.filterKeys { it != "StockFound.kt" }.values.joinToString("\n") { it.replace(Regex("\"\\s*\\+\\s*\""), "").replace("\\\"", "\"") }
        // (what the other looks save on Navigate has no line there: the search's own says what for)
        assertEquals(emptyList<String>(), SettingsIndex.entries.filter { it.about !in said && it.page?.tab != Tab.NAVIGATE }.map { it.title })
        assertEquals(emptyList<String>(), SettingsIndex.entries.filter { (it.oops?.line ?: "") !in said || (it.oops?.rest ?: "") !in said }.map { it.title })
        val first = File(main, "ui/StockFirst.kt").readText() + sources.getValue("TurnCameraSettings.kt") + sources.getValue("ScreenSleepSettings.kt") + sources.getValue("VoiceSettings.kt") + sources.getValue("TripsScreen.kt") + sources.getValue("StockSettings.kt") + sources.getValue("StockPages.kt")
        assertEquals(emptyList<String>(), StockFound.OPTIONS.filter { (_, o) -> o.line !in first && !o.own }.map { it.key.name })
        // one whose line changes with the car, or that has none, has the search's own: none of them says nothing
        assertEquals(emptyList<String>(), StockFound.OPTIONS.filter { (_, o) -> o.line.isBlank() }.map { it.key.name })
        assertEquals(setOf("THEME", "DRIVER", "BRIGHTNESS", "PLAYING", "MY_CLIMATE", "PLACES", "VERSION", "CAR_DATA", "BRIDGE"), StockFound.OPTIONS.filter { it.value.own }.map { it.key.name }.toSet())
        // and it is the line of that very row: what the source has beside its name in OV Oops
        // ("Off now" is how it is and not what it does)
        val lines = oopsDrawn.flatMap { d -> d.rows.mapNotNull { r -> r.line?.let { l -> words(l) }?.firstOrNull()?.takeIf { it != "Off now" }?.let { (d.section to r.title) to it } } }.groupBy({ it.first }, { it.second })
        val wrong = SettingsIndex.entries.mapNotNull { e ->
            val o = e.oops ?: return@mapNotNull null
            val there = lines[e.section to (o.title ?: e.row ?: e.section)] ?: return@mapNotNull null
            val mine = o.line ?: stockLine(e.about)
            "${e.section}: ${e.row}: \"$mine\" and not \"$there\"".takeIf { mine !in there && !(e.row == null && mine.isEmpty()) }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    /** Every option of the first views is there with its line; the ones that only lead to a section are the ones whose button does nothing else. */
    @Test fun everyOptionOfTheFirstViewsIsThere() {
        assertEquals(StockFirst.entries.toList(), StockFound.OPTIONS.keys.toList())
        val code = File(main, "ui/StockFirst.kt").readText()
        fun branch(o: StockFirst): String {
            val at = Regex("""StockFirst\.${o.name}\b[^\n]*->""").find(code, code.indexOf("private fun FirstOption("))!!.range.first
            return code.substring(at, code.indexOf("\n        StockFirst.", at + 20).let { if (it < 0) code.indexOf("\n}\n", at) else it })
        }
        for (o in StockFirst.entries) {
            val b = branch(o)
            val leads = Regex(""", more\)""").containsMatchIn(b) || "SettingsFocus.request(\"${o.group}\"" in b
            val does = Regex("""(?<!\w)(?:Switch|Option)\(o,|StockVersionOption|StockChargeLimit|openTab\(|SendToCarActivity|OnFirst""").containsMatchIn(b)
            assertEquals("${o.name}: is it only a way to its section?", leads && !does, StockFound.OPTIONS.getValue(o).door)
        }
        // a row says which option it is where the page leaves it out for that option
        val by = oopsDrawn.flatMap { d -> d.rows.filter { it.first != null }.map { Triple(d.section, it.title, it.first!!) } }
        for (e in SettingsIndex.entries) {
            val title = e.oops?.title ?: e.row ?: continue
            val on = by.filter { it.first == e.section && it.second == title }.map { it.third }.toSet()
            val mine = (e.oops?.first ?: e.oops?.within)?.name
            if (on.isNotEmpty()) assertTrue("${e.section}: $title is $on on the first view, and not $mine", mine in on)
            // the row is drawn by a function that asks leftOut, or stands in a section that is whole on the first view
            else if (mine != null) assertTrue("${e.section}: $title isn't left out for $mine", StockFirst.valueOf(mine).let { it.whole || sources.values.any { s -> "leftOut(StockFirst.$mine)" in s || "OnFirst(StockFirst.$mine" in s } || it == StockFirst.UNITS })
        }
    }

    /** What stands on other pages has a page to open that takes the request. */
    @Test fun whatIsOnAnotherPageOpensThere() {
        val away = SettingsIndex.entries.filter { it.page != null }
        assertEquals(setOf("Home and Work", "Your apps first", "Sleep timer", "Cameras", "Help"), away.map { it.title }.toSet())
        assertTrue("""r.tab == Tab.SETTINGS && r.page == "${away.single { it.page!!.tab == Tab.SETTINGS }.page!!.part}"""" in sources.getValue("SettingsScreen.kt"))
        // Navigate saves the two places in every look but OV Oops, which has them behind Home's "More"
        assertTrue(Regex("""!org\.oceanlive\.nova\.ui\.Stock\.on\)\s+org\.oceanlive\.nova\.ui\.SaveHomeWork\(""").containsMatchIn(sources.getValue("NavigateScreen.kt")))
        val pages = mapOf(Tab.HOME to "StockHome.kt", Tab.MEDIA to "MediaScreen.kt", Tab.APPS to "AppsScreen.kt")
        for (e in away) if (e.page!!.part != null && e.page!!.tab != Tab.SETTINGS) assertTrue(e.title, Regex("""it\.tab == Tab\.${e.page!!.tab.name} && it\.page == StockMore\.\w+""").containsMatchIn(sources.getValue(pages.getValue(e.page!!.tab))))
        fun there(h: SettingsHere) = SettingsIndex.of(h).filter { it.page != null }.map { it.title }
        assertEquals(listOf("Home and Work", "Your apps first", "Sleep timer", "Cameras", "Help"), there(here().copy(cameras = true)))
        for (l in listOf(false, true)) assertEquals("Help is under Software there", listOf("Home and Work", "Your apps first", "Sleep timer", "Cameras"), there(oops(list = l)))
    }

    /** A switch or a title added the old way, with a plain Text, wouldn't be found: it has to be a RowTitle, or the kit's. */
    @Test fun everySwitchHasATitleTheSearchFinds() {
        val bad = ArrayList<String>()
        for (d in drawn) for (code in d.code) {
            val lines = code.lines()
            var last = -1        // the switch before: a title belongs to one switch only
            lines.forEachIndexed { i, l ->
                if ("NovaSwitch(" in l) {
                    if (lines.subList(maxOf(0, i - 24, last + 1), minOf(lines.size, i + 3)).none { "RowTitle(" in it || "settingsRow(" in it }) bad += "${d.section}: ${l.trim()}"
                    last = i
                }
                if (Regex("(?<!\\w)Text\\(\"[^\"$]+\", fontSize = 20\\.sp").containsMatchIn(l)) bad += "${d.section}: ${l.trim()}"
            }
        }
        // one switch for each app or tab, the network list's own switch, and the section's single switch; and a stepper's title, which the kit marks (SettingStepper)
        val fine = setOf("Start with the car", "Dock tabs", "Wi-Fi", "ADB to my computer")
        assertEquals(emptyList<String>(), bad.filter { b -> fine.none { b.startsWith("$it: ") } && STEPPERS.none { "\"$it\"" in b } })
        // OV Oops: every option and every row of a list says its name to the search, the page's and the one list's
        for ((file, f) in listOf("StockSettings.kt" to "StockSettingAs", "StockSettings.kt" to "StockListRow", "StockLook.kt" to "StockOption"))
            assertTrue(f, "settingsRow(" in functions.getValue(f).first { it.file == file }.code)
        for (f in listOf("StockGroup", "ListRow", "StockFirstView")) assertTrue("$f says which section it is", functions.getValue(f).any { "LocalSettingsSection provides" in it.code })
    }

    private companion object {
        val FUN = Regex("(?:^|\n)(?:private |internal )?fun (?:<[^>]+> )?(\\w+)\\(")
        val GROUP = Regex("(?<!\\w)Group\\(\"([^\"]+)\"")
        val ON_FIRST = Regex("(?<!\\w)OnFirst\\(StockFirst\\.(\\w+)(?=[,)])")
        val ROW = Regex("(?<!\\w)(?<!fun )(RowTitle|settingsRow|row|SwitchRow|SubTitle|Choice|NavAccessRow|SettingSwitch|SettingTitle|SettingPick|SettingDrop|OneLine|ColorLine|SlideLine|SettingStepper|StepRow|SoundTitle|StockSetting|StockSettingAs|StockListRow|StockOptionOr)\\(")
        val CALL = Regex("(?:(?<![\\w.])|org\\.oceanlive\\.nova\\.icc\\.)([A-Z]\\w+)\\(")
        /** Titles that have a name of their own in the code. */
        val NAMED = mapOf("DrivingCameras.TITLE" to DrivingCameras.TITLE, "TurnCamera.TITLE" to TurnCamera.TITLE, "StockMore.OFF_PEAK.title" to StockMore.OFF_PEAK.title)
        /** What only some builds have, by the question its page asks too: elsewhere the search must not find it. */
        val ONLY_IN = mapOf(DrivingCameras.TITLE to DrivingCameras.offeredHere)
        val STEPPERS = setOf("Turn off at battery", "Turn off after")
        /** Pages of their own, and building blocks. */
        val NOT_SETTINGS = setOf("HelpScreen", "DriveCheckPage", "Group", "RowTitle", "SettingsPage", "StockToolsPage", "SettingsFrame", "StockGroup", "HealthContent", "ProfilePictureDialog", "KnownChoice", "NovaDialog", "PairDialog", "CampingAgreement",
            "Text", "NovaSwitch", "SettingSwitch", "SettingTitle", "SettingPick", "SettingDrop", "OneLine", "ColorLine", "SlideLine", "DropButton", "SettingStepper", "StepRow", "SoundTitle", "StockSetting", "StockSettingAs", "StockListRow", "StockOptionOr", "StockOption", "StockButton", "StockPill", "OnFirst")
    }
}
