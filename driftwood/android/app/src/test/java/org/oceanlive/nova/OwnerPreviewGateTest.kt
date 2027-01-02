package org.oceanlive.nova

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.ClimateControl
import org.oceanlive.nova.icc.DriverDisplaySettings
import org.oceanlive.nova.icc.DrivingCameras
import org.oceanlive.nova.icc.OffPeak
import org.oceanlive.nova.icc.RemoteDiag
import org.oceanlive.nova.icc.RemoteRead
import org.oceanlive.nova.icc.ScreenSleep
import org.oceanlive.nova.icc.TurnCamera
import org.oceanlive.nova.icc.VhalBridge
import org.oceanlive.nova.icc.VhalBridge.WriteRules
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.media.SoundRules
import org.oceanlive.nova.ui.HelpContent
import org.oceanlive.nova.ui.SettingsSections
import java.io.File

/**
 * What not every build has: the public one, the testers' and the owner's. The climate's own key, SYNC, the rear seats, the rear panel's
 * lock, the airbag mark, the sound, the screen's sleep time, the cheap hours and the side camera with the turn signal are in all
 * three, without a developer switch. The amplifier's mute, the driver display's brightness, the side cameras above parking speed and
 * a few tools stay on the owner's own car, where they need no switch either.
 */
class OwnerPreviewGateTest {
    private val gradle: String by lazy { listOf(File("build.gradle.kts"), File("app/build.gradle.kts")).first { it.exists() }.readText() }
    private val base = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
    private fun code(f: String) = File(base, "org/oceanlive/nova/$f").readText()
    private val everything by lazy { base.walkTopDown().filter { it.extension == "kt" }.associate { it.name to it.readText() } }
    private fun asset(f: String) = File(base.path.replace("java", "assets"), "help/$f").readText()

    private fun block(name: String): String {
        val start = gradle.indexOf(name)
        assertTrue("$name in build.gradle.kts", start >= 0)
        var depth = 0
        var i = gradle.indexOf('{', start)
        val from = i
        while (i < gradle.length) {
            if (gradle[i] == '{') depth++
            if (gradle[i] == '}') { depth--; if (depth == 0) return gradle.substring(from, i + 1) }
            i++
        }
        error("unclosed $name")
    }
    private fun flag(b: String, name: String): String? = Regex("""buildConfigField\("boolean", "$name", "([^"]+)"\)""").find(b)?.groupValues?.get(1)

    // ---- the three builds ----

    /** The two flags that make them: a tester's build has the first alone, and only the owner's has both. */
    @Test fun theThreeBuilds() {
        assertEquals("false" to "false", block("defaultConfig").let { flag(it, "OWNER_PREVIEW_FEATURES") to flag(it, "NOVA_ICC_TEST") })
        assertEquals("true" to "true", block("create(\"iccFast\")").let { flag(it, "OWNER_PREVIEW_FEATURES") to flag(it, "NOVA_ICC_TEST") })
        // the public one copies the owner's, so it says both again
        val public = block("create(\"iccPublic\")"); assertTrue("initWith(getByName(\"iccFast\"))" in public)
        assertEquals("false" to "false", flag(public, "OWNER_PREVIEW_FEATURES") to flag(public, "NOVA_ICC_TEST"))
        // and the testers' the public one: nothing of the owner's comes with it, neither the key, nor the device id, nor the update target
        val testers = block("create(\"iccTester\")"); assertTrue("initWith(getByName(\"iccPublic\"))" in testers); assertEquals("true", flag(testers, "OWNER_PREVIEW_FEATURES"))
        for (own in listOf("NOVA_OWNER_KEY", "NOVA_ICC_TEST", "OWN_SWITCHES", "signingConfig", "update_app_target")) assertTrue(own, own !in testers)
        assertTrue("NOVA_ICC_TEST" !in block("release"))
        assertEquals(BuildConfig.OWNER_PREVIEW_FEATURES && BuildConfig.NOVA_ICC_TEST, OwnerPreview.untriedCommands); assertEquals(BuildConfig.OWNER_PREVIEW_FEATURES, OwnerPreview.enabled)
        assertTrue("val untriedCommands: Boolean get() = BuildConfig.OWNER_PREVIEW_FEATURES && BuildConfig.NOVA_ICC_TEST" in code("OwnerPreview.kt"))
    }

    // ---- open to every build ----

    /** Each of them goes out in this build, whichever it is, by nothing but its own rules; and nobody asks for the owner's car on the way. */
    @Test fun openToEveryBuild() {
        for (c in ClimateControl.StockControl.entries) for (v in c.values) assertNull("$c $v", ClimateControl.checkStock(c, v, demo = false))
        for (v in WriteRules.SLEEP_VALUES) assertNull("$v", WriteRules.checkSleep(v, Gear.P, demo = false))
        for (l in WriteRules.TONE_LEVELS) for (n in listOf(WriteRules.SUB_BASS_SET, WriteRules.HIGH_TREBLE_SET)) assertNull("$n $l", WriteRules.checkTone(n, l, demo = false))
        assertNull(WriteRules.checkOffPeak(OffPeak.commands(OffPeak.Settings(on = true)), Gear.P))
        assertNull(SoundRules.why(org.oceanlive.nova.icc.FiskerLauncher.State.REMOVED, demo = false))
        for (f in listOf("icc/StockClimate.kt", "icc/StockClimateReader.kt", "icc/ClimateControl.kt", "icc/StockStripPages.kt", "icc/StockStripFace.kt", "icc/ClimateOverlay.kt", "icc/ScreenSleep.kt", "icc/OffPeak.kt", "icc/TurnCamera.kt",
            "media/CarSound.kt", "media/SoundRules.kt", "voice/ClimateByVoice.kt")) assertTrue(f, "OwnerPreview" !in code(f) && "ownerBuild" !in code(f))
        // the bridge asks it for the mute, and GatedWrites for Workshop Mode
        assertEquals(2, Regex("ownerBuild(: \\(\\) -> Boolean)? = \\{ org\\.oceanlive\\.nova\\.OwnerPreview\\.untriedCommands }").findAll(code("icc/VhalBridge.kt")).count())
        assertEquals("the mute's two questions, and the car's own Wi-Fi", 3, Regex("ownerBuild\\(\\)").findAll(code("icc/VhalBridge.kt")).count())
        assertTrue("if (!ownerBuild())" !in code("icc/GatedWrites.kt").substringAfter("fun cameraTurn("))
    }

    /** They stand in Settings, and the search and Help know them, in every build. */
    @Test fun foundInEveryBuild() {
        for (t in listOf("Screen sleep time", TurnCamera.TITLE, "Sound", "Charging")) assertTrue(t, SettingsSections.shown(t, hardware = false, icc = true, platformTabs = emptyList()))
        // what the search asks of a build (SettingsSearchTest has what it finds): the driver display test, "Keep it on", the Spotify test, and the side cameras while driving
        val index = code("ui/SettingsIndex.kt")
        assertEquals(3, Regex("only = \\{ OwnerPreview\\.untriedCommands }").findAll(index).count()); assertEquals(1, Regex("only = \\{ DrivingCameras\\.offeredHere }").findAll(index).count())
        for (gone in listOf("ScreenSleep.", "TurnCamera.offered", "OffPeakRunner", "OwnerPreview.enabled")) assertTrue(gone, gone !in index)
        fun titles(owners: Boolean) = HelpContent.parse(asset("nova_help.json"), preview = false, owners = owners).sections.flatMap { s -> s.entries.map { it.title } }
        for (t in listOf("Turn signal camera", "Screen sleep time", "Sound: equalizer, and where it plays", "Charge in the cheap hours", "Climate power, SYNC and the rear seats")) assertTrue(t, t in titles(owners = false))
        assertEquals("only the owner's car has these", listOf("Side cameras while driving"), titles(true) - titles(false).toSet())
        val news = asset("whats_new.txt").substringAfter("2.8.0\n").substringBefore("\n\n")
        for (w in listOf("SYNC", "rear", "equalizer", "Screen sleep time", "Charge in the cheap hours", "Side camera with the turn signal")) assertTrue(w, w in news)
        for (w in listOf("while driving above", "mute", "driver display's")) assertTrue(w, w !in news)
    }

    /** No switch for them anywhere, nor a word that leads to one. */
    @Test fun theDeveloperSwitchIsGone() {
        val gone = listOf("newControls", "NewControl", "NEW_CONTROLS", "New car controls", "newCarControls")
        for ((name, t) in everything) for (w in gone) assertTrue("$name: $w", w !in t)
        for (f in listOf("nova_help.json", "whats_new.txt")) assertTrue(f, "New car controls" !in asset(f))
        assertTrue("the once-given setting is remote diagnostics' alone", everything.filter { "BuildConfig.OWN_SWITCHES" in it.value }.keys == setOf("RemoteDiag.kt"))
    }

    /** As long as no car has confirmed one it says so, once, where a driver meets it: a line on its page, in every build. */
    @Test fun whatIsNewSaysSo() {
        assertEquals(setOf("POWER", "SYNC"), ClimateControl.StockControl.entries.filter { it.confirmed }.map { it.name }.toSet())
        for ((what, c) in listOf("airbag" to ClimateControl.AIRBAG_CONFIRMED, "sleep" to ScreenSleep.CONFIRMED, "cheap hours" to OffPeak.CONFIRMED, "turn signal" to TurnCamera.CONFIRMED, "sound" to SoundRules.CONFIRMED, "mute" to WriteRules.MUTE_CONFIRMED)) assertFalse(what, c)
        assertEquals("New, not tried in every car yet", OwnerPreview.NEW)
        assertEquals(mapOf("OffPeakPage.kt" to 1, "StockClimateLogic.kt" to 1, "ScreenSleepSettings.kt" to 1, "TurnCameraSettings.kt" to 1, "SoundPage.kt" to 1),
            everything.filter { it.key != "OwnerPreview.kt" }.mapValues { Regex("OwnerPreview\\.NEW\\b").findAll(it.value).count() }.filter { it.value > 0 })
        val climate = code("ui/StockClimateScreen.kt")
        assertFalse("No generic footer on the full climate page", climate.contains("StockClimateLogic.news("))
        assertFalse("No delayed notice on the compact climate page", climate.contains("StockClimateNews.take("))
        for (f in listOf("ui/StockHomeClimateCard.kt", "icc/ClimateOverlay.kt")) assertEquals(f, 1, Regex("StockClimateNews\\.take\\(").findAll(code(f)).count())
        // what is only read may be a guess, and then says so, but for the owner's car, where it is being compared
        assertTrue(OwnerPreview.tellsGuess(confirmed = false, owners = false)); assertTrue(!OwnerPreview.tellsGuess(confirmed = false, owners = true)); assertTrue(!OwnerPreview.tellsGuess(confirmed = true, owners = false))
        assertEquals(!OwnerPreview.untriedCommands, OwnerPreview.tellsGuess(confirmed = false))
    }

    // ---- the owner's car alone ----

    /** There without a switch of any kind, and everywhere else not there at all: not drawn, not found, not sent. */
    @Test fun whatStaysOnTheOwnersCar() {
        val here = OwnerPreview.untriedCommands
        // the amplifier's own mute: the speaker's key is the level 0 everywhere else, and the sound may always come back
        assertEquals(here, VhalBridge.mayMute()); assertEquals(here, WriteRules.checkMute(true, demo = false, owner = here) == null)
        assertNotNull(WriteRules.checkMute(true, demo = false, owner = false)); assertNull(WriteRules.checkMute(true, demo = false, owner = true)); for (o in listOf(true, false)) assertNull(WriteRules.checkMute(false, demo = false, owner = o))
        // the driver display's brightness, never below the fifth step, and its day or night look
        assertEquals(here, DriverDisplaySettings.owner()); assertEquals(1, DriverDisplaySettings.Setting.BRIGHTNESS.values.first)
        for (s in DriverDisplaySettings.Setting.entries) { val v = s.values.first
            assertNotNull(DriverDisplaySettings.check(s, v, owner = false, demo = false, launcherGone = true)); assertNull(DriverDisplaySettings.check(s, v, owner = true, demo = false, launcherGone = true)) }
        // the side cameras above parking speed, whose own setting stays off until it is turned on in Park
        assertEquals(here, DrivingCameras.offeredHere); assertFalse(DrivingCameras.allowed)
        assertEquals(1, Regex("ownerBuild: \\(\\) -> Boolean = \\{ org\\.oceanlive\\.nova\\.OwnerPreview\\.untriedCommands }").findAll(code("icc/GatedWrites.kt")).count())
        assertTrue("if (!DrivingCameras.offeredHere) return" in code("ui/TurnCameraSettings.kt"))
        // the driver display test, and what goes over the net
        assertTrue("fun here(context: Context): Boolean = OwnerPreview.untriedCommands && Platform.get(context) == Platform.ICC" in code("icc/InlayTest.kt"))
        assertTrue("RemoteRead.refusal(cmd, parked, org.oceanlive.nova.OwnerPreview.untriedCommands" in code("icc/RemoteDiag.kt"))
        assertTrue(RemoteRead.refusal("dumpsys display", parked = false, owners = false, gear = "D")!!.startsWith("(refused"))
        assertTrue("if (on && org.oceanlive.nova.OwnerPreview.untriedCommands) SettingSwitch(\"Keep it on\"" in code("ui/AdbScreen.kt"))
        // nobody else asks for the owner's car: each of these has the one question of its own
        val asks = everything.filter { (n, t) -> n != "OwnerPreview.kt" && "OwnerPreview.untriedCommands" in t }.keys
        assertEquals(setOf("HelpContent.kt", "AdbScreen.kt", "SettingsIndex.kt", "VhalBridge.kt", "GatedWrites.kt", "RemoteDiag.kt", "InlayTest.kt", "DriverDisplaySettings.kt", "DrivingCameras.kt", "OpenParts.kt", "Calls.kt", "CarWifi.kt", "CarProbeScreen.kt"), asks)
        // the steering wheel moves by itself only where the build says so
        assertEquals(setOf("SteeringAdjust.kt"), everything.filter { "BuildConfig.WHEEL_RECALL &&" in it.value }.keys)
    }

    /** Remote diagnostics never goes on by itself on anybody else's car: only the owner's kind of build, once, and only where the build says so. */
    @Test fun remoteDiagnosticsStayOff() {
        for (own in listOf(false, true)) for (owners in listOf(false, true)) for (given in listOf(false, true)) assertEquals(own && owners && !given, RemoteDiag.givesOnce(own, owners, given))
        val field = Regex("""buildConfigField\("boolean", "OWN_SWITCHES", "([^"]+)"\)""")
        assertEquals("everybody's, the owner's, and the public one again (it copies the owner's)", listOf("false", "\$ownSwitches", "false"), field.findAll(gradle).map { it.groupValues[1] }.toList())
        assertEquals("false", flag(block("create(\"iccPublic\")"), "OWN_SWITCHES")); assertEquals("\$ownSwitches", flag(block("create(\"iccFast\")"), "OWN_SWITCHES"))
        val diag = code("icc/RemoteDiag.kt")
        assertTrue("if (!givesOnce(org.oceanlive.nova.BuildConfig.OWN_SWITCHES, org.oceanlive.nova.OwnerPreview.untriedCommands," in diag)
        assertTrue("no other car keeps it on", "fun stays(c: Context): Boolean = org.oceanlive.nova.OwnerPreview.untriedCommands &&" in diag)
        assertTrue("only with Developer options", diag.indexOf("DevMode.on(app)) return") in 1 until diag.indexOf("        giveOnce(app)"))
        assertTrue("fun enabled(c: Context) = prefs(c).getBoolean(\"remoteDiag\", false)" in diag)
    }

    /** The Ocean network waits in the test builds: in everybody's it isn't shown, found, switched on or started, so nothing is sent. */
    @Test fun theOceanNetworkWaits() {
        assertEquals(OwnerPreview.enabled, org.oceanlive.nova.network.OceanNetwork.available)
        val net = code("network/OceanNetwork.kt")
        assertTrue("val available: Boolean get() = OwnerPreview.enabled" in net)
        assertTrue("if (!available || started) return" in net)
        assertTrue("if (!available) return" in net.substringAfter("fun setOn("))
        assertTrue("if (!_on.value) return" in net.substringAfter("fun share("))
        assertTrue("if (org.oceanlive.nova.network.OceanNetwork.available) OceanNetworkSetting()" in code("ui/ChargersScreen.kt"))
        assertEquals(1, Regex("only = \\{ org\\.oceanlive\\.nova\\.network\\.OceanNetwork\\.available }").findAll(code("ui/SettingsIndex.kt")).count())
        assertFalse("off until the driver says so", org.oceanlive.nova.network.OceanNetwork.on.value)
    }

    /** Nothing else that is only shown waits for anybody: no place asks for the test builds but the version's own line, Help, the Road view's detection details and the network above. */
    @Test fun nothingThatIsShownWaits() {
        assertEquals(setOf("StockFirst.kt", "HelpContent.kt", "RadarScreen.kt", "OceanNetwork.kt"), everything.filter { (n, t) -> n != "OwnerPreview.kt" && "OwnerPreview.enabled" in t }.keys)
        assertTrue(everything.values.none { "fun offered(preview: Boolean" in it })
        assertTrue("\"preview\": true" !in asset("nova_help.json"))
    }
}
