package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.update.InstallJob
import org.oceanlive.nova.update.InstallKind
import org.oceanlive.nova.update.InstallPhase
import java.io.File

/** Settings on Stock: the first view of each name (ui/StockFirst.kt), and the option that says which Driftwood this is. */
class StockFirstTest {
    private val src = File("src/main/java/org/oceanlive/nova")
    private val sections = StockName.entries.flatMap { it.groups.toList() }

    @Test fun enoughOnEveryPageAndEachFromASection() {
        for (n in StockName.entries) {
            val o = StockFirst.of(n, icc = true, tabs = Tab.entries) { true }
            // the owner's own car has one more on Display until its sleep time is confirmed; then one of them has to go behind "More".
            // Driving has ten with "Driver warnings" at the top (ui/StockFirst.kt, WARN); the page scrolls.
            val usual = o.filter { it != StockFirst.SLEEP || org.oceanlive.nova.icc.ScreenSleep.CONFIRMED }
            assertTrue("${n.label}: ${usual.size}", usual.size in 6..12)
            assertEquals("$n: a name twice", o.size, o.map { it.title }.toSet().size)
        }
        for (o in StockFirst.entries) o.group?.let { g -> assertTrue("${o.name}: no section $g", sections.any { it.equals(g, ignoreCase = true) }) }
        // and one without a section says where it goes by itself, never through "More"
        val code = File(src, "ui/StockFirst.kt").readText()
        for (o in StockFirst.entries.filter { it.group == null }) {
            val at = code.indexOf("        StockFirst.${o.name} ->"); assertTrue(o.name, at > 0)
            assertFalse("${o.name} has no section to open", Regex(""", more\)""").containsMatchIn(code.substring(at, code.indexOf("\n        StockFirst.", at + 20).let { if (it < 0) code.length else it })))
        }
    }

    /** Nothing is lost: a section is either all on the first view, or behind the "More" of its name. */
    @Test fun everySectionIsOnThePageOrBehindMore() {
        for (n in StockName.entries) for (g in n.groups) assertTrue(g, StockFirst.covers(g) || StockFirst.more(n, listOf(g)))
        // the car's own sound is there only on a car where it can be set (ui/SoundPage.kt)
        assertFalse("Audio has nothing left for a More", StockFirst.more(StockName.AUDIO, sections - "Sound")); assertTrue(StockFirst.more(StockName.AUDIO, sections))
        assertTrue(StockFirst.more(StockName.GENERAL, sections))
        // what isn't on this device leaves no option behind, and no "More" with nothing in it
        assertEquals(emptyList<StockFirst>(), StockFirst.of(StockName.VEHICLE, icc = false, tabs = Tab.entries) { false })
        assertFalse(StockFirst.more(StockName.SOFTWARE, listOf("Help")))
        for (o in StockFirst.of(StockName.DISPLAY, icc = false, tabs = Tab.entries) { true }) assertFalse(o.name, o in setOf(StockFirst.STRIP, StockFirst.ADJUST_PAGE, StockFirst.AMBIENT, StockFirst.SCREEN))
    }

    /** The part of the file that draws [o]. */
    private fun branch(o: StockFirst): String = File(src, "ui/StockFirst.kt").readText().let { code ->
        val at = Regex("""StockFirst\.${o.name}\b[^\n]*->""").find(code, code.indexOf("private fun FirstOption("))!!.range.first
        code.substring(at, code.indexOf("\n        StockFirst.", at + 20).let { if (it < 0) code.indexOf("\n}\n", at) else it })
    }

    /** No dead buttons: with a page hidden, no option that opens it is there. */
    @Test fun nothingOpensAHiddenPage() {
        val opens = mapOf(StockFirst.HISTORY to Tab.BATTERY, StockFirst.PLAYING to Tab.MEDIA, StockFirst.BLUETOOTH to Tab.MEDIA,
            StockFirst.MY_CLIMATE to Tab.CLIMATE, StockFirst.PLACES to Tab.ROUTE)
        assertEquals(opens, StockFirst.entries.filter { it.tab != null }.associateWith { it.tab })
        // every page an option's own code names is its [tab] (Settings can't be hidden)
        for (o in StockFirst.entries) for (m in Regex("""Tab\.([A-Z]+)\b""").findAll(branch(o)).map { Tab.valueOf(it.groupValues[1]) }) if (m != Tab.SETTINGS) assertEquals(o.name, m, o.tab)
        for (hidden in Tab.entries) for (n in StockName.entries)
            assertTrue("$hidden, $n", StockFirst.of(n, icc = true, tabs = Tab.entries - hidden) { true }.none { it.tab == hidden })
    }

    /**
     * No setting is drawn on both: what a first view sets itself is either all there is in its section ([StockFirst.whole]),
     * or its part of the section stands in OnFirst, which leaves it out behind "More".
     */
    @Test fun noSettingIsOnBothViews() {
        val all = src.walkTopDown().filter { it.extension == "kt" && it.name != "StockFirst.kt" }.joinToString("\n") { it.readText() }
        // these are in no section of Settings at all, only on Media's own page
        val nowhereElse = setOf(StockFirst.FROM, StockFirst.KARAOKE,
            // which of the two bars shows: what is behind More is another thing, whether Driftwood has a strip at all
            StockFirst.STRIP, StockFirst.ADJUST_PAGE,
            // how this very page is laid out
            StockFirst.LAYOUT)
        for (o in StockFirst.entries) {
            val sets = Regex("""\bSwitch\(o,|\bStockSwitch\(|StockChoices\(|StockStepper\(|StockChargeLimit\(""").containsMatchIn(branch(o))
            val out = "OnFirst(StockFirst.${o.name}" in all || "leftOut(StockFirst.${o.name})" in all
            if (o.whole) assertTrue("${o.name}: all of ${o.group} is on the first view, nothing to leave out", !out)
            else if (sets) assertEquals("${o.name}: its part of ${o.group} has to stand in OnFirst", o !in nowhereElse, out)
        }
        // and the rule itself: left out behind "More", there again when a link opened that very section
        val st = StockSettingsState(StockName.VOICE, more = true)
        assertFalse("not on a first view here", st.leaves(StockFirst.REPLIES, "Voice"))
        st.firsts = setOf(StockFirst.REPLIES)
        assertTrue(st.leaves(StockFirst.REPLIES, "Voice")); assertFalse(st.leaves(StockFirst.WAKE, "Voice"))
        st.whole = "voice"
        assertFalse(st.leaves(StockFirst.REPLIES, "Voice")); assertTrue(st.leaves(StockFirst.REPLIES, "Copilot"))
        st.show(StockName.VOICE, more = true)
        assertTrue("the More key again", st.more && st.leaves(StockFirst.REPLIES, "Voice"))
    }

    /** The one list has it all too: an option is in its section, or it is one of those the list adds to the sections. */
    @Test fun nothingIsMissingInTheOneList() {
        val all = src.walkTopDown().filter { it.extension == "kt" && it.name != "StockFirst.kt" }.joinToString("\n") { it.readText() }
        assertTrue((StockFirst.TOP intersect StockFirst.END).isEmpty())
        for (o in StockFirst.entries) {
            val inItsSection = o.group != null && (o.whole || "OnFirst(StockFirst.${o.name}" in all || "leftOut(StockFirst.${o.name}" in all || Regex(""", more\)""").containsMatchIn(branch(o)) || "SettingsFocus.request(\"${o.group}\"" in branch(o))
            assertTrue("${o.name} is nowhere in the one list", inItsSection || o in StockFirst.TOP || o in StockFirst.END)
        }
        // and what the list adds isn't there a second time in the section
        // (but a picture: each driver's row there has its own behind a tap, and this is the one of who drives)
        for (o in StockFirst.TOP + StockFirst.END) if (o.group != null) assertTrue(o.name, "OnFirst(StockFirst.${o.name}" in all || o in setOf(StockFirst.FROM, StockFirst.KARAOKE, StockFirst.STRIP, StockFirst.PLAYING, StockFirst.HISTORY, StockFirst.PICTURE))
    }

    /**
     * An AI box, or any screen without Nova's own hardware that isn't the car's: Driftwood updates itself there too, so both of
     * the updater's buttons are on the first view (behind More they are left out).
     */
    @Test fun aBoxHasTheUpdatersButtons() {
        val box = DockTabs.platformTabs(false, org.oceanlive.nova.Platform.AI_BOX)
        fun shows(group: String) = SettingsSections.shown(group, hardware = false, icc = false, platformTabs = box)
        assertTrue(StockFirst.VERSION in StockFirst.of(StockName.SOFTWARE, icc = false, tabs = box, ::shows))
        assertTrue(StockFirst.COASTPLAY in StockFirst.of(StockName.CONNECTIVITY, icc = false, tabs = box, ::shows))
        val coast = branch(StockFirst.COASTPLAY)
        assertTrue(coast.contains("if (!LocalHardware.current) StockButton(if (there == null) \"Install\" else \"Update now\"")); assertFalse("LocalPlatform" in coast)
        val version = File(src, "ui/StockFirst.kt").readText().substringAfter("private fun StockVersionOption(").substringBefore("\n}\n")
        assertTrue(version.contains("!hardware -> AppUpdates.checkNow(context)")); assertFalse("LocalPlatform" in version)
        // the same condition as the two buttons they stand for (ui/SettingsScreen.kt)
        val settings = File(src, "ui/SettingsScreen.kt").readText()
        assertTrue("if (!hardware) OnFirst(StockFirst.VERSION) {" in settings)
        assertTrue(settings.substringAfter("if (!hardware) {\n            var coast").substringBefore("\n        }\n").contains("OnFirst(StockFirst.COASTPLAY)"))
    }

    /** The switch for all of the car's buttons says so, and follows a change made in CoastPlay, wherever it is drawn. */
    @Test fun theCarsButtonsAllOfThem() {
        for (w in listOf("Volume", "temperature", "fan", "Home")) assertTrue(w, w in branch(StockFirst.KEYS))
        for (f in listOf("ui/StockFirst.kt", "ui/CarButtonsSettings.kt")) assertTrue(f, "var on by rememberCarButtonsOn()" in File(src, f).readText())
        val one = File(src, "ui/CarButtonsSettings.kt").readText().substringAfter("internal fun rememberCarButtonsOn()").substringBefore("\n}\n")
        assertTrue("registerOnSharedPreferenceChangeListener" in one && "CarButtons.ENABLED_KEY" in one)
    }

    /** What "Install from file" has to say shows over an empty list too. */
    @Test fun theStoreSaysItWithNothingInTheList() {
        val store = File(src, "ui/StoreScreen.kt").readText()
        val empty = store.substringAfter("if (Stock.on && rows.isEmpty()) {").substringBefore("return@Column")
        assertTrue(empty.indexOf("said()") in 0 until empty.indexOf("StockNoStore("))
    }

    /** The line over the choice of a source goes with what there is to choose, and names the one in use when it isn't. */
    @Test fun whereTheCarDataComesFrom() {
        val ocean = org.oceanlive.nova.CarSource.choices(hardware = false, headUnit = true); val other = org.oceanlive.nova.CarSource.choices(hardware = false)
        for (s in ocean) assertEquals("The car itself, an adapter, or both", StockCarSource.line(ocean, s))
        for (s in other) assertFalse("nothing that isn't offered", "The car itself" in StockCarSource.line(other, s))
        assertTrue(StockCarSource.line(other, org.oceanlive.nova.Source.HEAD_UNIT).startsWith("Now Car's own data. "))
    }

    /** The card of an install is left out only while the list of installs is really on screen. */
    @Test fun anInstallIsAlwaysSomewhereOnScreen() {
        val was = Themes.current
        try {
            val here = InstallJobsShown()
            Themes.setForPreview(NovaLooks.Stock, night = true)
            assertFalse("Settings, but not its Updates", here.hidesCard(onSettings = true))
            here.count = 1; assertTrue(here.hidesCard(onSettings = true)); assertFalse(here.hidesCard(onSettings = false))
            Themes.setForPreview(NovaLooks.Ocean, night = false); here.count = 0
            assertTrue("the other looks' Settings always lists them", here.hidesCard(onSettings = true))
        } finally { Themes.setForPreview(was, night = false) }
    }

    @Test fun shortPlainWords() {
        val code = File(src, "ui/StockFirst.kt").readText()
        val lines = Regex("""(?:Opens|Switch|Option)\(o, "([^"$]+)"""").findAll(code).map { it.groupValues[1] }.toList()
        assertTrue("${lines.size}", lines.size > 40)
        for (l in lines) { assertTrue(l, l.length in 6..70 && !l.endsWith(".")); for (w in listOf("VHAL", "ADB", "prefs", "(beta)")) assertFalse(l, w in l) }
    }

    @Test fun oneStepUpOrDown() {
        val all = listOf(5, 10, 15, 20)
        assertEquals(15, stockStep(all, 10, up = true)); assertEquals(5, stockStep(all, 10, up = false))
        assertEquals(20, stockStep(all, 20, up = true)); assertEquals(5, stockStep(all, 5, up = false))
        assertEquals("one that isn't in the list", 15, stockStep(all, 12, up = true)); assertEquals(10, stockStep(all, 12, up = false))
    }

    /** Few apps stand large, many small; nothing is ever wider than its place, and up to 7 abreast they fill it. */
    @Test fun appsAsLargeAsTheyFit() {
        assertEquals(3, StockTiles.of(1, 1051f, 560f).across); assertEquals(7, StockTiles.of(200, 1051f, 560f).across)
        for (n in 0..60) for ((w, h) in listOf(1051f to 560f, 664f to 300f)) {
            val l = StockTiles.of(n, w, h)
            assertTrue("$n", l.across in 3..7 && l.icon * l.across < w)
            if (l.across < 7) assertTrue("$n fit", kotlin.math.ceil(n / l.across.toFloat()) * l.row <= h)
            if (l.across > 3) assertTrue("$n could be larger", StockTiles.of(n - 1, w, h).across <= l.across)
        }
    }

    // ---- which Driftwood this is

    @Test fun theHeadingIsTheInstalledVersion() {
        assertEquals("Driftwood 2.4.0", StockVersion.title("2.4.0"))
        assertEquals("Driftwood", StockVersion.title("?"))
        assertEquals("the first option of Software", StockFirst.VERSION, StockFirst.of(StockName.SOFTWARE, icc = true, tabs = Tab.entries) { true }.first())
        // never typed in: the package's own versionName, and no version anywhere in the file
        val code = File(src, "ui/StockFirst.kt").readText().replace(Regex("""(?s)/\*.*?\*/|//[^\n]*"""), "")
        assertTrue(code.contains("StockVersion.title(version)") && code.contains("val version = remember { BuildConfigInfo.version(context) }"))
        assertFalse(Regex(""""[^"]*\d+\.\d+\.\d+[^"]*"""").containsMatchIn(code))
    }

    private fun job(p: InstallPhase) = InstallJob("nova", "Driftwood", InstallKind.NOVA_APP, p, startedAt = 0, updatedAt = 0)

    @Test fun whatTheUpdaterIsDoingInPlainWords() {
        assertEquals("Not checked yet", StockVersion.state(null, "Not checked yet"))
        assertEquals("Up to date", StockVersion.state(null, "Up to date (2.3.2)"))
        assertEquals("Checking", StockVersion.state(job(InstallPhase.Checking), "Up to date"))
        assertEquals("Downloading the new version", StockVersion.state(job(InstallPhase.Downloading(5, 10)), ""))
        assertEquals("A new version is ready to install", StockVersion.state(job(InstallPhase.ReadyToInstall), ""))
        assertEquals("Couldn't check: no internet", StockVersion.state(null, "Couldn't check: no internet"))
        // the updater's own words (update/Updater.kt afterCheckStatus), with CoastPlay's answer after them or without
        val up = org.oceanlive.nova.update.CheckResult.UpToDate
        val asked = org.oceanlive.nova.icc.CoastPlayUpdateAsk.statusLine("started")
        fun both(coast: String?) = org.oceanlive.nova.update.afterCheckStatus(up, null, 1_000, coast)
        assertEquals("Up to date", StockVersion.state(null, both(null))); assertNull(StockVersion.coastPlay(both(null)))
        assertEquals("Up to date", StockVersion.state(null, both(asked))); assertEquals(asked, StockVersion.coastPlay(both(asked)))
        // what is only about CoastPlay never stands under Driftwood's version, but beside CoastPlay's button
        for (s in listOf("CoastPlay is up to date", "Asking CoastPlay to update…", "CoastPlay didn't update: no space")) {
            assertNull(s, StockVersion.state(null, s)); assertEquals(s, StockVersion.coastPlay(s))
        }
        assertNull(StockVersion.coastPlay("Not checked yet"))
        // automatic updates off: how to get the new one, by the name this page has for that switch
        val out = org.oceanlive.nova.update.afterCheckStatus(org.oceanlive.nova.update.CheckResult.Available("2.6.0"), null, 1_000)
        assertEquals("2.6.0 is available. Switch on ${StockFirst.AUTO_UPDATE.title} to get it", StockVersion.state(null, out))
        // how another app's install went is on its own card, not under Driftwood's version
        fun result(pkg: String?, label: String?, ok: Boolean, why: String? = "the car left Park. Try again in Park") = org.oceanlive.nova.update.installResultText(pkg, "own", label, ok, why)
        for (app in listOf("Firefox", "Android Auto")) for (ok in listOf(true, false)) { val s = result("a.b", app, ok); assertNull(s, StockVersion.state(null, s)); assertNull(StockVersion.coastPlay(s)) }
        for (ok in listOf(true, false)) result("com.coastplay", null, ok).let { assertNull(it, StockVersion.state(null, it)); assertEquals(it, StockVersion.coastPlay(it)) }
        assertEquals("Driftwood app updated", StockVersion.state(null, result("own", null, ok = true)))
        assertEquals("Driftwood app update failed: the car left Park", StockVersion.state(null, result("own", null, ok = false)))
        assertEquals(StockVersion.Does.CHECK, StockVersion.does(null)); assertEquals(StockVersion.Does.CHECK, StockVersion.does(job(InstallPhase.Failed("x"))))
        assertEquals(StockVersion.Does.INSTALL, StockVersion.does(job(InstallPhase.WaitingForPark())))
        assertEquals(StockVersion.Does.NOTHING, StockVersion.does(job(InstallPhase.Installing)))
        assertEquals("Build 55", StockVersion.build(20400055, test = false)); assertEquals("Build 56, test build", StockVersion.build(101056, test = true)); assertNull(StockVersion.build(0, false))
        // both test builds, the testers' too (it isn't the owner's: NOVA_ICC_TEST is off there)
        assertTrue("StockVersion.build(BuildConfigInfo.versionCode(context), org.oceanlive.nova.OwnerPreview.enabled)" in File(src, "ui/StockFirst.kt").readText())
    }

    /** Every line the updater writes about Driftwood or a box's own parts has a place on this page: a new one must not fall through unseen. */
    @Test fun noLineOfTheUpdaterIsLost() {
        val updater = File(src, "update/Updater.kt").readText()
        val lines = Regex("""(?<![\w.])(?:status|setUpdateStatus)\("((?:[^"\\]|\\.)*)"""").findAll(updater).map { it.groupValues[1] }.toList()
        assertTrue("${lines.size}", lines.size > 20)
        val names = listOf("app", "supervisor", "card", "nrf-nova", "android", "coastplay-icc").map { org.oceanlive.nova.update.updateTargetName(it) }
        for (l in lines) for (n in if ("\${name(" in l) names else listOf("")) {
            val s = l.replace(Regex("""\$\{name\([^)]*\)\}"""), n).replace(Regex("""\$\{[^}]*\}"""), "1.0").replace(Regex("""\$\w+"""), "1.0")
            assertTrue(s, StockVersion.state(null, s) != null || StockVersion.coastPlay(s) != null)
        }
        val r = org.oceanlive.nova.update.CheckResult.Failed("no internet")
        for (s in listOf(org.oceanlive.nova.update.afterCheckStatus(r, null, 1_000), org.oceanlive.nova.update.afterCheckStatus(null, null, 1_000), org.oceanlive.nova.update.boxCheckStatus(listOf(r), 1_000)!!,
            org.oceanlive.nova.update.boxCheckStatus(listOf(org.oceanlive.nova.update.CheckResult.Cancelled), 1_000)!!, org.oceanlive.nova.handover.UPDATES_PAUSED)) assertTrue(s, StockVersion.state(null, s) != null)
    }

    /** "What's new" has the notes of the version this build is: raise the version in build.gradle.kts, write its notes. */
    @Test fun theNotesOfThisVersionAreThere() {
        val version = Regex("""val driftwoodVersion = "([^"]+)"""").find(File("build.gradle.kts").readText())!!.groupValues[1]
        val file = File("src/main/assets/help/whats_new.txt").readText()
        val notes = StockVersion.notes(file, version)
        assertNotNull("whats_new.txt has nothing for $version", notes)
        assertTrue(notes!!.lines().all { it.isBlank() || it.startsWith("• ") })
        assertNull(StockVersion.notes(file, "0.0.1"))
        assertEquals("• a\n• b", StockVersion.notes("2.0.0\n• a\n• b\n\n1.9.0\n• c", "2.0.0"))
    }
}
