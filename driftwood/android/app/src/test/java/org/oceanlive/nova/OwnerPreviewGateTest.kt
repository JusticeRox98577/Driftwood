package org.oceanlive.nova

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * What not every build has. The test builds' flag is off by default, on in iccFast, and explicitly off again in iccPublic
 * (which copies iccFast with initWith); nothing that is shown waits behind it today. What no car has tried stays locked in
 * the public build and in the testers', for the owner's own car alone.
 */
class OwnerPreviewGateTest {
    private val gradle: String by lazy { listOf(File("build.gradle.kts"), File("app/build.gradle.kts")).first { it.exists() }.readText() }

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

    private fun flag(b: String): String? =
        Regex("""buildConfigField\("boolean", "OWNER_PREVIEW_FEATURES", "(true|false)"\)""").find(b)?.groupValues?.get(1)

    @Test fun onlyTheOwnerBuildHasThem() {
        assertEquals("false", flag(block("defaultConfig")))
        assertEquals("true", flag(block("create(\"iccFast\")")))
        assertEquals("false", flag(block("create(\"iccPublic\")")))
        assertTrue(block("create(\"iccPublic\")").contains("initWith(getByName(\"iccFast\"))"))
    }

    @Test fun theTestersBuildIsThePublicOneWithThePreviewFeatures() {
        val b = block("create(\"iccTester\")")
        assertTrue(b.contains("initWith(getByName(\"iccPublic\"))"))
        assertEquals("true", flag(b))
        // nothing of the owner's: the key, the device id and the update target stay the public build's
        for (own in listOf("NOVA_OWNER_KEY", "NOVA_ICC_TEST", "signingConfig", "update_app_target")) assertTrue(own, !b.contains(own))
    }

    @Test fun untriedCarCommandsNeedTheOwnersOwnBuild() {
        assertEquals(BuildConfig.OWNER_PREVIEW_FEATURES && BuildConfig.NOVA_ICC_TEST, OwnerPreview.untriedCommands)
        val base = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
        val gated = File(base, "org/oceanlive/nova/icc/GatedWrites.kt").readText()
        assertEquals(2, Regex("ownerBuild(: \\(\\) -> Boolean)? = \\{ org\\.oceanlive\\.nova\\.OwnerPreview\\.untriedCommands }").findAll(gated).count())
    }

    /**
     * Everything nobody has seen in a car: none of it is there in the public build, nor in the testers', which are the same but
     * for a flag that opens nothing that is sent; and each place asks the one gate, by its own name for it.
     */
    @Test fun whatNoCarHasTriedIsLockedForEverybodyElse() {
        for (b in listOf("defaultConfig", "create(\"iccPublic\")")) assertTrue(b, "buildConfigField(\"boolean\", \"NOVA_ICC_TEST\", \"false\")" in block(b))
        assertTrue("NOVA_ICC_TEST" !in block("create(\"iccTester\")")); assertTrue("NOVA_ICC_TEST" !in block("release"))
        val base = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
        fun code(f: String) = File(base, "org/oceanlive/nova/$f").readText()
        assertTrue("val untriedCommands: Boolean get() = BuildConfig.OWNER_PREVIEW_FEATURES && BuildConfig.NOVA_ICC_TEST" in code("OwnerPreview.kt"))
        // side cameras with the turn signal and while driving, the screen's sleep time, the cheap hours, the driver display test, the sound
        val here = OwnerPreview.untriedCommands
        for ((what, there) in listOf("turn signal" to org.oceanlive.nova.icc.TurnCamera.offeredHere, "while driving" to org.oceanlive.nova.icc.DrivingCameras.offeredHere,
            "sleep time" to org.oceanlive.nova.icc.ScreenSleep.offeredHere, "cheap hours" to org.oceanlive.nova.icc.OffPeakRunner.here)) assertEquals(what, here, there)
        for ((f, ask) in listOf("icc/InlayTest.kt" to "OwnerPreview.untriedCommands && Platform.get(context) == Platform.ICC", "media/CarSound.kt" to "if (!OwnerPreview.untriedCommands || loaded) return",
            "icc/RemoteDiag.kt" to "RemoteRead.refusal(cmd, parked, org.oceanlive.nova.OwnerPreview.untriedCommands", "icc/StockClimate.kt" to "offers(OwnerPreview.untriedCommands)")) assertTrue(f, ask in code(f))
        // the climate page draws none of them, and a remote command outside Park doesn't run
        assertEquals(org.oceanlive.nova.icc.StockClimate.Offers(power = false, sync = false, vents = true, rearSeats = false, rearLock = false, airbag = false), org.oceanlive.nova.icc.StockClimate.offers(owner = false))
        assertTrue(org.oceanlive.nova.icc.RemoteRead.refusal("dumpsys display", parked = false, owners = false, gear = "D")!!.startsWith("(refused"))
        // nor does Help or the settings search tell of them
        val help = File(base.path.replace("java", "assets"), "help/nova_help.json").readText()
        fun titles(owners: Boolean) = org.oceanlive.nova.ui.HelpContent.parse(help, preview = true, owners = owners).sections.flatMap { s -> s.entries.map { it.title } }
        val locked = titles(true) - titles(false).toSet()
        assertEquals(setOf("Side camera with the turn signal", "Screen sleep time", "Sound: equalizer, and where it plays", "Charge in the cheap hours"), locked.toSet())
        val news = File(base.path.replace("java", "assets"), "help/whats_new.txt").readText()
        for (w in listOf("equalizer", "Side cameras while driving", "how long the center screen", "cheap hours", "SYNC")) assertTrue(w, w !in news)
    }

    /** Nothing that is only shown waits for anybody: no place asks for the test builds but the version's own line, Help and the Road view's detection details. */
    @Test fun nothingThatIsShownWaits() {
        val base = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
        val ask = base.walkTopDown().filter { it.extension == "kt" && it.name != "OwnerPreview.kt" && "OwnerPreview.enabled" in it.readText() }.map { it.name }.toSet()
        assertEquals(setOf("StockFirst.kt", "HelpContent.kt", "RadarScreen.kt", "CarSound.kt"), ask)
        assertTrue(base.walkTopDown().filter { it.extension == "kt" }.none { "fun offered(preview: Boolean" in it.readText() })
        assertTrue("\"preview\": true" !in File(base.path.replace("java", "assets"), "help/nova_help.json").readText())
        // what they read may be a guess, and then says so, but for the owner's car, where it is being compared
        assertTrue(OwnerPreview.tellsGuess(confirmed = false, owners = false)); assertTrue(!OwnerPreview.tellsGuess(confirmed = false, owners = true)); assertTrue(!OwnerPreview.tellsGuess(confirmed = true, owners = false))
        assertEquals(!OwnerPreview.untriedCommands, OwnerPreview.tellsGuess(confirmed = false))
    }

    /** A new car control in all four states: the public build, the testers', and the owner's with its switch off and on. */
    @Test fun theNewControlsInAllFourStates() {
        for (on in listOf(false, true)) {
            assertEquals("public", OwnerPreview.NewControl.NOT_HERE, OwnerPreview.newControl(preview = false, owners = false, on = on))
            assertEquals("testers", OwnerPreview.NewControl.NOT_HERE, OwnerPreview.newControl(preview = true, owners = false, on = on))
            assertEquals("no preview features", OwnerPreview.NewControl.NOT_HERE, OwnerPreview.newControl(preview = false, owners = true, on = on))
        }
        assertEquals("the owner's, off", OwnerPreview.NewControl.SWITCHED_OFF, OwnerPreview.newControl(preview = true, owners = true, on = false))
        assertEquals("the owner's, on", OwnerPreview.NewControl.ON, OwnerPreview.newControl(preview = true, owners = true, on = true))
        // this build: off until somebody switches it on, and the looks don't change with it
        try {
            assertEquals(false, OwnerPreview.newControls); assertEquals(false, OwnerPreview.newControlsSwitch.value)
            OwnerPreview.setNewControlsForTest(true)
            assertEquals(OwnerPreview.untriedCommands, OwnerPreview.newControls); assertEquals(BuildConfig.OWNER_PREVIEW_FEATURES, OwnerPreview.enabled)
        } finally { OwnerPreview.setNewControlsForTest(false) }
    }

    /** Where the switch is, by the names on the screen: OV Oops' pages, its one list, and the other looks. */
    @Test fun whereTheSwitchIsInEachLook() {
        fun says(oops: Boolean, list: Boolean, dev: Boolean = true) = OwnerPreview.newControlsOff(dev, oops, list)
        assertEquals("switch on New car controls: Settings, Vehicle and Service, More, Developer tools", says(oops = true, list = false))
        assertEquals("the one list has no More", "switch on New car controls: Settings, Vehicle and Service, Developer tools", says(oops = true, list = true))
        for (list in listOf(false, true)) {
            assertEquals("switch on New car controls: Settings, Developer tools", says(oops = false, list = list))
            assertEquals("switch on Developer options first: Settings, About", says(oops = false, list = list, dev = false))
            assertEquals("switch on Developer options first: Settings, Software", says(oops = true, list = list, dev = false))
            for (oops in listOf(false, true)) for (dev in listOf(false, true)) {
                val w = says(oops, list, dev); assertTrue(w, OwnerPreview.saysNewControlsOff(w)); assertTrue(OwnerPreview.saysNewControlsOff(w.replaceFirstChar { it.uppercaseChar() }))
                assertTrue(org.oceanlive.nova.voice.ClimatePlan.failed(w).let { "First switch on" in it && it.endsWith(w.substringAfterLast(", ") + ".") })
            }
        }
        assertEquals(false, OwnerPreview.saysNewControlsOff("only in Park")); assertTrue(OwnerPreview.newControlsOffSaid.startsWith("Switch on "))
        // a page that shows it asks for the look's own words
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
        for (f in src.walkTopDown().filter { it.extension == "kt" && it.name != "OwnerPreview.kt" }) assertTrue(f.name, "NEW_CONTROLS_OFF" !in f.readText() && "NEW_CONTROLS_NO_TOOLS" !in f.readText())
    }

    /** A build that comes with its switches on: only the owner's kind, once, and only where the build says so. */
    @Test fun ownSwitchesOnce() {
        for (own in listOf(false, true)) for (untried in listOf(false, true)) for (given in listOf(false, true))
            assertEquals(own && untried && !given, OwnerPreview.givesOnce(own, untried, given))
        val g = listOf(File("build.gradle.kts"), File("app/build.gradle.kts")).first { it.exists() }.readText()
        val field = Regex("""buildConfigField\("boolean", "OWN_SWITCHES", "([^"]+)"\)""")
        assertEquals("everybody's, the owner's, and the public one again (it copies the owner's)", listOf("false", "\$ownSwitches", "false"), field.findAll(g).map { it.groupValues[1] }.toList())
        assertEquals(1, field.findAll(g.substringAfter("getByName(\"iccFast\"))").substringBefore("OWNER_PREVIEW_FEATURES\", \"true\"")).count())
        val base = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
        val diag = File(base, "org/oceanlive/nova/icc/RemoteDiag.kt").readText()
        assertTrue("no other car keeps it on", "fun stays(c: Context): Boolean = org.oceanlive.nova.OwnerPreview.untriedCommands &&" in diag)
        assertTrue("only with Developer options", diag.indexOf("DevMode.on(app)) return") in 1 until diag.indexOf("        giveOnce(app)"))
    }

    /** One place decides: the bridge asks it at the start and after a reset, the page draws by the build, and nobody goes by [OwnerPreview.enabled]. */
    @Test fun oneSwitchForTheNewControls() {
        val base = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
        fun code(f: String) = File(base, "org/oceanlive/nova/$f").readText()
        assertEquals(2, Regex("ownerBuild(: \\(\\) -> Boolean)? = \\{ org\\.oceanlive\\.nova\\.OwnerPreview\\.newControls }").findAll(code("icc/VhalBridge.kt")).count())
        assertTrue(code("icc/StockClimate.kt").contains("private val built = offers(OwnerPreview.untriedCommands)"))
        // the strip on the lower screen has SYNC and the climate's switch only while they may go out
        assertTrue(code("icc/ClimateOverlay.kt").let { "DriveSide.rhd, OwnerPreview.newControls)" in it && "untriedCommands" !in it && "OwnerPreview.enabled" !in it })
        for (f in listOf("icc/VhalBridge.kt", "icc/StockClimate.kt", "icc/ClimateControl.kt", "icc/GatedWrites.kt")) assertTrue(f, !code(f).contains("OwnerPreview.enabled"))
        // the switch: only on the owner's car, in Developer tools, off without a word from the owner, and off again with Developer options
        val settings = code("ui/SettingsScreen.kt")
        val tools = settings.substringAfter("Group(\"Developer tools\")").substringBefore("FiskerSettingsLink()")
        assertTrue(tools.substringAfter("if (OwnerPreview.untriedCommands) {").contains("SettingSwitch(OwnerPreview.NEW_CONTROLS_SWITCH"))
        assertTrue(settings.contains("if (!it) OwnerPreview.setNewControls(context, false)"))
        assertTrue(code("OwnerPreview.kt").contains("getBoolean(KEY, false)"))
        assertEquals("New car controls (untested)", OwnerPreview.NEW_CONTROLS_SWITCH)
    }
}
