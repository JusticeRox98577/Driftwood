package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.DarkSettings.Part
import org.oceanlive.nova.icc.DarkSettings.Step

class DarkSettingsTest {
    private val settings = Part.SETTINGS.pkg
    private val car = Part.CAR.pkg
    private val dark = setOf(Part.SETTINGS, Part.CAR, Part.FILES, Part.INSTALLER_DARK)
    private val none = emptySet<Part>()

    /** As Android 8.1 prints it. */
    private fun list(settings: String?, car: String?) = listOfNotNull(
        "com.android.car.settings", car?.let { "$it ${Part.CAR.pkg}" }, "",
        "com.android.settings", settings?.let { "$it ${Part.SETTINGS.pkg}" }, "",
        "com.android.systemui", "[ ] com.android.systemui.theme.dark", "").joinToString("\r\n")

    @Test fun followsTheLook() {
        assertEquals("a dark look", dark, DarkSettings.wanted(match = true, light = false))
        assertEquals("a light look: Android's own, but Files has its keys higher and the installer is a popup", setOf(Part.FILES_LIGHT, Part.INSTALLER_LIGHT), DarkSettings.wanted(match = true, light = true))
        assertEquals("switched off, with a dark look", none, DarkSettings.wanted(match = false, light = false))
        assertEquals(none, DarkSettings.wanted(match = false, light = true))
    }

    @Test fun readsAndroidsList() {
        assertEquals(mapOf(car to true, settings to false, "com.android.systemui.theme.dark" to false), DarkSettings.listed(list("[ ]", "[x]")))
        assertEquals("one Android can't use isn't known", setOf(car, "com.android.systemui.theme.dark"), DarkSettings.listed(list("---", "[ ]")).keys)
        for (none in listOf("", "cmd: Can't find service: overlay", "Error: java.lang.SecurityException")) assertEquals(emptyMap<String, Boolean>(), DarkSettings.listed(none))
    }

    @Test fun switchesOnlyWhatDiffers() {
        fun changes(s: String?, c: String?, on: Boolean) = DarkSettings.changes(DarkSettings.listed(list(s, c)), if (on) dark else none)
        assertEquals(listOf(Part.SETTINGS, Part.CAR), changes("[ ]", "[ ]", true))
        assertEquals(listOf(Part.CAR), changes("[x]", "[ ]", true))
        assertEquals("as it should be: no command", emptyList<Part>(), changes("[x]", "[x]", true))
        assertEquals(emptyList<Part>(), changes("[ ]", "[ ]", false))
        assertEquals(listOf(Part.SETTINGS, Part.CAR), changes("[x]", "[x]", false))
        assertEquals("not known yet: nothing to switch", emptyList<Part>(), changes(null, null, true))
        assertEquals("the car has only one of them", listOf(Part.SETTINGS), changes("[ ]", null, true))
    }

    /** From a dark look to a light one: one popup of the installer goes, the other comes. */
    @Test fun theInstallerHasOneOfTheTwo() {
        val listed = mapOf(Part.INSTALLER_DARK.pkg to true, Part.INSTALLER_LIGHT.pkg to false)
        val both = listOf(Part.INSTALLER_DARK, Part.INSTALLER_LIGHT)
        assertEquals(none.toList(), DarkSettings.changes(listed, DarkSettings.wanted(match = true, light = false)))
        val light = DarkSettings.wanted(match = true, light = true)
        assertEquals(both, DarkSettings.changes(listed, light))
        assertEquals(listOf(DarkSettings.switch(Part.INSTALLER_DARK, false), DarkSettings.switch(Part.INSTALLER_LIGHT, true)), both.flatMap { DarkSettings.commands(it, listed[it.pkg] == true, it in light) })
        assertEquals(listOf(Part.INSTALLER_DARK), DarkSettings.changes(listed, none))
    }

    /** The styles are named by number: an installer with others is left alone. */
    @Test fun onlyTheInstallerItIsMadeFor() {
        val ids = DarkSettings.INSTALLER_IDS
        assertEquals(ids, java.io.File("../darksettings/installer-ids.txt").readLines().filter { it.isNotBlank() }.associate { l -> l.split(" ").let { it[0] to Integer.decode(it[1]) } })
        assertTrue(DarkSettings.fits(Part.INSTALLER_DARK) { ids.getValue(it) })
        assertFalse(DarkSettings.fits(Part.INSTALLER_LIGHT) { if (it == "TitleText") 0x7f100001 else ids.getValue(it) }); assertFalse(DarkSettings.fits(Part.INSTALLER_DARK) { 0 })
        assertTrue("Settings has none", DarkSettings.fits(Part.SETTINGS) { 0 })
    }

    /** Android 8.1 keeps an updated add-on's old file: on in its list, none of its colours on the screen. */
    @Test fun anUpdatedOneIsSwitchedOffAndOn() {
        val on = DarkSettings.listed(list("[x]", "[x]"))
        assertEquals(listOf(Part.CAR), DarkSettings.changes(on, dark, renewed = setOf(Part.CAR)))
        assertEquals(listOf(DarkSettings.switch(Part.CAR, false), DarkSettings.switch(Part.CAR, true)), DarkSettings.commands(Part.CAR, on = true, wanted = true))
        assertEquals(listOf(DarkSettings.switch(Part.CAR, true)), DarkSettings.commands(Part.CAR, on = false, wanted = true))
        assertEquals(listOf(DarkSettings.switch(Part.CAR, false)), DarkSettings.commands(Part.CAR, on = true, wanted = false))
        assertEquals("off and to stay off", emptyList<Part>(), DarkSettings.changes(DarkSettings.listed(list("[ ]", "[ ]")), none, renewed = setOf(Part.CAR)))
        assertEquals("not known yet", emptyList<Part>(), DarkSettings.changes(DarkSettings.listed(list(null, null)), dark, renewed = Part.entries.toSet()))
    }

    @Test fun waitsWhileSettingsIsInFront() {
        val both = Part.entries.toList()
        assertEquals(Step.SWITCH, DarkSettings.step(both, front = false))
        assertEquals(Step.WAIT, DarkSettings.step(both, front = true))
        assertEquals("not told: it may be in front", Step.WAIT, DarkSettings.step(both, front = null))
        assertEquals(Step.DONE, DarkSettings.step(emptyList(), front = true))
    }

    @Test fun knowsWhenSettingsIsInFront() {
        fun front(app: String) = DarkSettings.settingsInFront("    mResumedActivity: ActivityRecord{574a3cc u0 $app t40}\n  ResumedActivity: ActivityRecord{574a3cc u0 $app t40}\n")
        assertTrue(front("com.android.settings/.Settings")); assertTrue(front("com.android.settings/.SubSettings"))
        assertTrue(front("com.android.car.settings/.common.CarSettingActivity")); assertTrue(front("com.android.packageinstaller/.PackageInstallerActivity"))
        assertFalse(front("org.oceanlive.nova/.ui.MainActivity")); assertFalse(front("com.android.settings.intelligence/.Search"))
        assertFalse("behind something else", DarkSettings.settingsInFront("  * Hist #0: ActivityRecord{1 u0 com.android.settings/.Settings t4}"))
        assertFalse(DarkSettings.settingsInFront(""))
    }

    @Test fun installsOnceAndNotWhileDriving() {
        assertTrue(DarkSettings.mayInstall(match = true, tried = false, drives = false))
        assertFalse("while driving", DarkSettings.mayInstall(match = true, tried = false, drives = true))
        assertFalse("one attempt per start", DarkSettings.mayInstall(match = true, tried = true, drives = false))
        assertFalse("switched off", DarkSettings.mayInstall(match = false, tried = false, drives = false))
    }

    @Test fun installsWhatIsMissingOrOlder() {
        assertTrue("missing", DarkSettings.needed(true, null, 1)); assertTrue("older", DarkSettings.needed(true, 1, 2))
        assertFalse("the same", DarkSettings.needed(true, 2, 2)); assertFalse("newer", DarkSettings.needed(true, 3, 2))
        assertFalse("the car doesn't have that app", DarkSettings.needed(false, null, 1))
    }

    @Test fun startsWithTheNextRestart() {
        val both = setOf(Part.SETTINGS, Part.CAR)
        assertTrue(DarkSettings.waiting(both, DarkSettings.listed(list(null, null)))); assertTrue(DarkSettings.waiting(both, DarkSettings.listed(list("[ ]", null))))
        assertFalse(DarkSettings.waiting(both, DarkSettings.listed(list("[ ]", "[x]"))))
        assertFalse("only the installed ones", DarkSettings.waiting(setOf(Part.SETTINGS), DarkSettings.listed(list("[x]", null))))
        assertFalse(DarkSettings.waiting(emptySet(), emptyMap()))
    }

    @Test fun readsTheInstallersAnswer() {
        assertTrue(DarkSettings.installed("Success\n")); assertFalse(DarkSettings.installed("Failure [INSTALL_FAILED_INSUFFICIENT_STORAGE]"))
        assertTrue(DarkSettings.otherKey("Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE: Package org.oceanlive.nova.darksettings signatures do not match]"))
        assertFalse(DarkSettings.otherKey("Success"))
    }

    /** Without this "cmd" ends the connection to the car's ADB, which every other command shares. */
    @Test fun everyCommandKeepsAwayFromTheConnection() {
        val all = listOf(DarkSettings.list(), DarkSettings.install("/data/local/tmp/a.apk")) + Part.entries.flatMap { listOf(DarkSettings.switch(it, true), DarkSettings.switch(it, false), DarkSettings.uninstall(it)) }
        for (c in all) assertTrue(c, c.endsWith(" </dev/null 2>&1 | cat"))
        assertEquals("cmd overlay enable --user 0 org.oceanlive.nova.darksettings </dev/null 2>&1 | cat", DarkSettings.switch(Part.SETTINGS, true))
        assertEquals("cmd overlay disable --user 0 org.oceanlive.nova.darkcarsettings </dev/null 2>&1 | cat", DarkSettings.switch(Part.CAR, false))
    }

    /** The add-ons are built with the names Driftwood looks for. */
    @Test fun theAddOnsHaveTheseNames() {
        val dir = java.io.File("../darksettings")
        val build = java.io.File(dir, "build.gradle.kts").readText()
        for ((p, flavor) in listOf(Part.SETTINGS to "settings", Part.CAR to "carsettings", Part.FILES to "files", Part.FILES_LIGHT to "fileslight", Part.INSTALLER_DARK to "installerdark", Part.INSTALLER_LIGHT to "installerlight")) {
            val own = build.substringAfter("create(\"$flavor\") {").substringBefore("\n        }")
            assertTrue(p.name, "applicationId = \"${p.pkg}\"" in own); assertTrue(p.name, "\"colours\" to \"${p.target}\"" in own)
            assertEquals("darksettings/$flavor.apk", p.asset)
        }
    }
}
