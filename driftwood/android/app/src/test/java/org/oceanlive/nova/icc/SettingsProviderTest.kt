package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SettingsProviderTest {
    private val pin = CoastPlayInstall.MAINTAINER_CERT
    private val start = SettingsProvider.State(true, CarButtons.DEFAULTS, CarKeys.Config())
    /** Every press reaches Driftwood: its window in front, the poller and the bridge up. */
    private val all = SettingsProvider.Reach(buttons = true, keys = true, bridge = true)

    private fun SettingsProvider.Companion.value(s: SettingsProvider.State, key: String, launcher: FiskerLauncher.State? = null) =
        rows(s, launcher).first { it.key == key }.value

    @Test fun onlyMaintainerSignedCoastPlayMayWrite() {
        assertTrue(SettingsProvider.writeAllowedOf(listOf("com.coastplay")) { listOf(pin) })
        assertFalse(SettingsProvider.writeAllowedOf(listOf("com.coastplay")) { listOf("00".repeat(32)) })   // another signer
        assertFalse(SettingsProvider.writeAllowedOf(listOf("com.evil")) { listOf(pin) })
        assertFalse(SettingsProvider.writeAllowedOf(emptyList()) { listOf(pin) })
        assertFalse(SettingsProvider.writeAllowedOf(listOf("com.coastplay")) { listOf(pin, pin) })
        // reading: CarDataProvider's own check
        assertFalse(CarDataProvider.allowedOf(listOf("com.evil")) { listOf(pin) })
    }

    @Test fun onlyTheCarsOwnKeysArePassedOn() {
        assertEquals(SettingsProvider.PassedKey(291, down = true, repeat = 0), SettingsProvider.passedKey(291, 0, 0))
        assertEquals(SettingsProvider.PassedKey(287, down = false, repeat = 2), SettingsProvider.passedKey(287, 1, 2))
        for (code in listOf(0, 4, 24, 87, 283, 0x10000)) assertNull(SettingsProvider.passedKey(code, 0, 0))   // Android's own, junk
        assertNull(SettingsProvider.passedKey(291, 2, 0)); assertNull(SettingsProvider.passedKey(291, -1, 0)); assertNull(SettingsProvider.passedKey(291, 0, -1))
    }

    /** The key at CoastPlay's window and its line in the car's log are one press, whichever comes first. */
    @Test fun aPassedKeyAndItsLineActOnce() {
        var acts = 0
        val act = { _: Int -> acts++; true }
        for (lineFirst in listOf(true, false)) for (i in 0 until 10) {
            val once = CarKeyOnce(); acts = 0
            val at = 5_000L + i
            val line = { once.log(291, true, 0, at + 15, focused = false, may = { true }, go = act) }
            if (lineFirst) line()
            assertTrue(once.window(291, true, 0, at, go = act))
            if (!lineFirst) line()
            assertEquals(1, acts)
        }
    }

    @Test fun schemaRowAndEveryKey() {
        val rows = SettingsProvider.rows(start, null)
        assertEquals(SettingsProvider.Row("schema", "1", "int"), rows.first())
        val keys = rows.map { it.key }
        assertEquals(keys.size, keys.toSet().size)
        assertTrue("carButtonsOn" in keys)
        assertEquals("DRIVER_TEMP", SettingsProvider.value(start, "carButtons.DRIVER_TEMP"))
        assertEquals("false", SettingsProvider.value(start, "carButtons.DRIVER_TEMP.flip"))
        assertEquals("HOME", SettingsProvider.value(start, "carButtons.HOME"))
        assertEquals("ROTATE_SCREEN", SettingsProvider.value(start, "carButtons.HOME.long"))
        assertEquals("NOTHING", SettingsProvider.value(start, "carButtons.RIGHT_UP.long"))
        assertFalse("carButtons.HOME.flip" in keys)                 // push buttons don't flip
        assertFalse("carButtons.FAN.long" in keys)                  // rockers have no hold action
        assertEquals("VOLUME_UP", SettingsProvider.value(start, "carKeys.287"))
        assertEquals("NOTHING", SettingsProvider.value(start, "carKeys.290"))
        assertEquals("rocker", rows.first { it.key == "carButtons.FAN" }.type)
        assertEquals("action", rows.first { it.key == "carKeys.287" }.type)
        assertNull(SettingsProvider.value(start, "fiskerLauncherHidden"))
        assertEquals("true", SettingsProvider.value(start, "fiskerLauncherHidden", FiskerLauncher.State.REMOVED))
        assertEquals("false", SettingsProvider.value(start, "fiskerLauncherHidden", FiskerLauncher.State.INSTALLED))
    }

    @Test fun aValidWriteIsApplied() {
        val s = SettingsProvider.edit(start, mapOf(
            "carButtonsOn" to "false",
            "carButtons.FAN" to "TRACKS",
            "carButtons.FAN.flip" to "true",
            "carButtons.RIGHT_UP" to "NEXT_TRACK",
            "carButtons.HOME.long" to "NOTHING",
            "carKeys.301" to "PLAY_PAUSE",
        ))
        assertFalse(s.on)
        assertEquals(CarButtons.Rocker.TRACKS, s.buttons.rockers[CarButtons.Button.FAN])
        assertTrue(s.buttons.isFlipped(CarButtons.Button.FAN))
        assertEquals(CarButtons.Action.NEXT_TRACK, s.buttons.pushes[CarButtons.Button.RIGHT_UP])
        assertNull(s.buttons.long(CarButtons.Button.HOME))
        assertEquals(CarButtons.Action.PLAY_PAUSE, s.keys.action(301))
        // what Driftwood saves from it reads back the same (CarButtonsRunner.save / saveKeys)
        assertEquals(s.buttons, CarButtons.fromSaved(CarButtons.toSaved(s.buttons)))
        assertEquals(s.keys, CarKeys.fromSaved(CarKeys.toSaved(s.keys)))
        // untouched settings stay
        assertEquals(CarButtons.Rocker.DRIVER_TEMP, s.buttons.rockers[CarButtons.Button.DRIVER_TEMP])
        assertEquals(CarButtons.Action.HOME, s.buttons.pushes[CarButtons.Button.HOME])
    }

    @Test fun aBadWriteWritesNothing() {
        val bad = listOf(
            mapOf("carButtons.FAN" to "NEXT_TRACK"),                       // an action where a rocker choice goes
            mapOf("carButtons.HOME" to "TRACKS"),                          // a rocker choice where an action goes
            mapOf("carButtons.HOME" to "home"),                            // names are exact
            mapOf("carButtons.FAN.long" to "HOME"),                        // rockers have no hold action
            mapOf("carButtons.HOME.flip" to "true"),                       // push buttons don't flip
            mapOf("carButtons.TRUNK" to "HOME"),                           // no such button
            mapOf("carButtons.FAN.flip" to "1"),                           // true or false only
            mapOf("carButtonsOn" to "yes"),
            mapOf("ambientLightOn" to "1"), mapOf("ambientLightOn" to null),
            mapOf("ambientLightBrightness" to "16"), mapOf("ambientLightBrightness" to "-1"), mapOf("ambientLightBrightness" to "+4"),
            mapOf("ambientLightBrightness" to "04"), mapOf("ambientLightBrightness" to "4.0"), mapOf("ambientLightBrightness" to ""),
            mapOf("ambientLightBrightness" to "٤"), mapOf("ambientLightBrightness" to null),
            mapOf("ambientLightOn" to "true", "ambientLightBrightness" to "99"),
            mapOf("carKeys.0" to "HOME"), mapOf("carKeys.70000" to "HOME"), mapOf("carKeys.x" to "HOME"),
            mapOf("carKeys.+12" to "HOME"), mapOf("carKeys.0301" to "HOME"), mapOf("carKeys.٣٠١" to "HOME"),
            mapOf("fiskerLauncherHidden" to "true"),                       // read only
            mapOf("schema" to "2"),
            mapOf("theme" to "ocean"),                                     // not served here
            mapOf("carButtons.FAN" to null),
            emptyMap(),
            // one bad key fails the whole update, the good ones included
            mapOf("carButtonsOn" to "false", "carButtons.RIGHT_UP" to "NEXT_TRACK", "carKeys.301" to "LAUNCH"),
        )
        for (values in bad) {
            var written = false
            try {
                SettingsProvider.edit(start, values)
                written = true
            } catch (_: IllegalArgumentException) {}
            if (written) fail("taken: $values")
        }
    }

    @Test fun theAmbientLightingIsServedAndChanged() {
        val rows = SettingsProvider.rows(start, null)
        assertEquals(SettingsProvider.Row("ambientLightOn", "true", "boolean"), rows.first { it.key == "ambientLightOn" })
        assertEquals(SettingsProvider.Row("ambientLightBrightness", "4", "int"), rows.first { it.key == "ambientLightBrightness" })
        for (b in 0..15) {
            val s = SettingsProvider.edit(start.copy(ambient = AmbientLight.Settings(false, 4)),
                mapOf("ambientLightOn" to "true", "ambientLightBrightness" to "$b"))
            assertEquals(AmbientLight.Settings(true, b), s.ambient)
            assertEquals(start, s.copy(ambient = start.ambient))      // the buttons and keys stay
        }
        // the brightness alone leaves the switch as it is
        assertEquals(AmbientLight.Settings(false, 9), SettingsProvider.edit(
            start.copy(ambient = AmbientLight.Settings(false, 4)), mapOf("ambientLightBrightness" to "9")).ambient)
    }

    /** CoastPlay's slider is the owner's choice: the default value counts too while nothing was saved. */
    @Test fun theAmbientLightingIsSavedWhenChangedOrNeverSaved() {
        val four = mapOf("ambientLightOn" to "true", "ambientLightBrightness" to "4")
        assertEquals(AmbientLight.Settings(true, 4), SettingsProvider.ambientToSave(start, four, saved = false))
        assertNull(SettingsProvider.ambientToSave(start, four, saved = true))
        assertEquals(AmbientLight.Settings(true, 7), SettingsProvider.ambientToSave(start, four + ("ambientLightBrightness" to "7"), saved = true))
        assertNull(SettingsProvider.ambientToSave(start, mapOf("carButtonsOn" to "false"), saved = false))
        // through the runner (it sends at once), and only after every value was checked
        val update = source("override fun update(", "override fun getType(")
        assertTrue(update.contains("AmbientLightRunner.save("))
        assertTrue(update.indexOf("ambientToSave(") < update.indexOf("CarButtonsRunner.setEnabledByCoastPlay("))
        // and CoastPlay is told when it changes in Settings here
        val watched = source("private fun watched(", "private fun bool(")
        assertTrue(watched.contains("AmbientLight.ON_KEY") && watched.contains("AmbientLight.BRIGHTNESS_KEY"))
    }

    /** The code of SettingsProvider's [from] up to [to] (it needs Android to run). */
    private fun source(from: String, to: String) = java.io.File("src/main/java/org/oceanlive/nova/icc/SettingsProvider.kt").readText()
        .substringAfter(from).substringBefore(to)

    /** CoastPlay turning "Use the car's buttons" off and on is not the owner choosing to act next to Fisker's launcher. */
    @Test fun coastPlaysSwitchIsNotTheOwnersChoice() {
        assertEquals(false, CarButtons.savedFromCoastPlay(false))
        assertNull(CarButtons.savedFromCoastPlay(true))                  // the default again: on, and nothing saved
        val ownerSaved = CarButtons.savedFromCoastPlay(true) != null
        assertFalse(FiskerLauncher.defaultMayAct(ownerSaved, FiskerLauncher.State.INSTALLED))   // one press acts once
        assertTrue(FiskerLauncher.defaultMayAct(ownerSaved, FiskerLauncher.State.REMOVED))
        assertTrue(SettingsProvider.claimed(start, ownerSaved, FiskerLauncher.State.INSTALLED, all).isEmpty())
        val update = source("override fun update(", "override fun getType(")
        assertTrue(update.contains("CarButtonsRunner.setEnabledByCoastPlay("))
        assertFalse(update.contains("CarButtonsRunner.setEnabled("))
    }

    @Test fun onlyAVerifiedCoastPlayIsToldAboutChanges() {
        assertEquals(listOf("com.coastplay"), SettingsProvider.readersOf { if (it == "com.coastplay") listOf(pin) else emptyList() })
        assertEquals(CoastPlaySwap.PACKAGES, SettingsProvider.readersOf { listOf(pin) })
        assertTrue(SettingsProvider.readersOf { listOf("00".repeat(32)) }.isEmpty())       // another signer
        assertTrue(SettingsProvider.readersOf { emptyList() }.isEmpty())                   // not installed
        val tell = source("private fun tell(", "private fun prefs(")
        assertTrue(tell.contains("Intent(ACTION_CHANGED).setPackage(p)"))                  // by name, never to every app
        // the CoastPlay versions out now watch the URIs: both notified until they listen for the broadcast
        assertTrue(tell.contains("notifyChange(SETTINGS_URI, null)") && tell.contains("notifyChange(CLAIMED_URI, null)"))
    }

    @Test fun claimedFollowsTheSettings() {
        val c = SettingsProvider.claimed(start, ownerSaved = false, launcher = FiskerLauncher.State.REMOVED, reach = all)
        val buttons = c.filter { it.kind == "button" }.map { it.id }
        assertEquals(listOf("DRIVER_TEMP", "PASSENGER_TEMP", "FAN", "VOLUME", "HOME"), buttons)
        assertEquals("ROTATE_SCREEN", c.first { it.id == "HOME" }.long)
        val keys = c.filter { it.kind == "key" }.map { it.id.toInt() }
        // the car's keys Driftwood takes by default; not the right wheel press (Nothing), not a media key that only
        // does its own thing (it goes on to the media session)
        assertTrue(listOf(287, 288, 291, 292, 289, 286, 284, 285).all { it in keys })
        assertFalse(290 in keys)
        assertFalse(CarKeys.MEDIA_NEXT in keys)

        // a pad button given an action, a rocker set to Nothing, a key set to Nothing
        val s = SettingsProvider.edit(start, mapOf("carButtons.RIGHT_UP" to "NEXT_TRACK", "carButtons.FAN" to "NOTHING",
            "carKeys.287" to "NOTHING", "carKeys.87" to "PLAY_PAUSE"))
        val c2 = SettingsProvider.claimed(s, ownerSaved = true, launcher = FiskerLauncher.State.REMOVED, reach = all)
        assertTrue(c2.any { it.kind == "button" && it.id == "RIGHT_UP" && it.action == "NEXT_TRACK" })
        assertFalse(c2.any { it.id == "FAN" })
        assertFalse(c2.any { it.kind == "key" && it.id == "287" })
        assertTrue(c2.any { it.kind == "key" && it.id == "87" && it.action == "PLAY_PAUSE" })   // remapped: taken

        // Fisker's launcher shown and the switch never saved: the buttons are left to it, and its input service gets the keys
        val shown = SettingsProvider.claimed(start, ownerSaved = false, launcher = FiskerLauncher.State.INSTALLED, reach = all)
        assertTrue(shown.isEmpty())
        // the switch saved: Driftwood acts on the buttons next to it, still never on the keys
        val saved = SettingsProvider.claimed(start, ownerSaved = true, launcher = FiskerLauncher.State.INSTALLED, reach = all)
        assertTrue(saved.any { it.kind == "button" } && saved.none { it.kind == "key" })
        // switched off: nothing
        assertTrue(SettingsProvider.claimed(start.copy(on = false), ownerSaved = true, launcher = null, reach = all).isEmpty())
    }

    /** A press listed as claimed is left alone by CoastPlay: one that never reaches Driftwood would do nothing at all. */
    @Test fun onlyWhatReachesDriftwoodIsClaimed() {
        fun claims(reach: SettingsProvider.Reach) =
            SettingsProvider.claimed(start, ownerSaved = true, launcher = FiskerLauncher.State.REMOVED, reach = reach)
        // another app (CoastPlay) in front: the car sends it the keys; the buttons are read whatever is in front
        assertTrue(claims(all.copy(keys = false)).let { c -> c.isNotEmpty() && c.none { it.kind == "key" } })
        // no vehicle-data bridge: no buttons, and the volume keys are left to the car
        val noBridge = claims(SettingsProvider.Reach(buttons = false, keys = true, bridge = false))
        assertTrue(noBridge.none { it.kind == "button" })
        assertEquals(setOf("284", "285", "286", "289"), noBridge.map { it.id }.toSet())
        // Driftwood's process only started to answer this query: nothing
        assertTrue(claims(SettingsProvider.Reach(buttons = false, keys = false, bridge = false)).isEmpty())
    }

    /** Over another app the presses come from the car's log: what Driftwood acts on there is listed, nothing else. */
    @Test fun keysReadFromTheCarsLogAreClaimed() {
        fun keys(log: CarKeyLog.Scope, launcher: FiskerLauncher.State? = FiskerLauncher.State.REMOVED, s: SettingsProvider.State = start, bridge: Boolean = true) =
            SettingsProvider.claimed(s, ownerSaved = true, launcher = launcher, reach = SettingsProvider.Reach(buttons = false, keys = false, bridge = bridge, log = log)).map { it.id }.toSet()
        val every = setOf("284", "285", "286", "287", "288", "289", "291", "292")
        assertEquals(every, keys(CarKeyLog.Scope.ALL))
        assertTrue(keys(CarKeyLog.Scope.NONE).isEmpty())                             // as before the log was read
        // CoastPlay on screen: its next, previous and play / pause stay its own, the car's volume is Driftwood's
        assertEquals(setOf("287", "288", "291", "292"), keys(CarKeyLog.Scope.NOT_TRACKS))
        assertTrue(keys(CarKeyLog.Scope.NOT_TRACKS, bridge = false).isEmpty())       // nor can Driftwood change it without the bridge
        assertTrue(keys(CarKeyLog.Scope.ALL, launcher = FiskerLauncher.State.INSTALLED).isEmpty())
        assertTrue(keys(CarKeyLog.Scope.ALL, s = start.copy(on = false)).isEmpty())
        // a key Android knows: the app in front gets the event itself, so Driftwood takes it only in its own window
        val remapped = SettingsProvider.edit(start, mapOf("carKeys.87" to "PLAY_PAUSE", "carKeys.301" to "HOME", "carKeys.302" to "NEXT_TRACK"))
        assertEquals(every + "301" + "302", keys(CarKeyLog.Scope.ALL, s = remapped))
        assertTrue("301" in keys(CarKeyLog.Scope.NOT_TRACKS, s = remapped) && "302" !in keys(CarKeyLog.Scope.NOT_TRACKS, s = remapped))
        // Driftwood's own window in front: every key, as always
        assertTrue(SettingsProvider.claimed(remapped, true, FiskerLauncher.State.REMOVED, all.copy(log = CarKeyLog.Scope.NOT_TRACKS)).any { it.id == "87" })
        // CoastPlay is told when it changes, and the answer is asked for afresh each time
        assertTrue(source("override fun onCreate()", "private fun tell(").contains("CarKeyLogReader.claims(ctx)"))
    }

    /** "Use the car's buttons" saved is the owner's choice (it acts next to Fisker's launcher): the value in force isn't one. */
    @Test fun theSameValueAgainChangesNothing() {
        val same = SettingsProvider.rows(start, null).filter { it.key != "schema" && it.key != "fiskerLauncherHidden" }.associate { it.key to it.value }
        assertEquals(SettingsProvider.Changes(null, null, null), SettingsProvider.changes(start, SettingsProvider.edit(start, same)))
        // a key nobody mapped does nothing already
        assertEquals(start, SettingsProvider.edit(start, mapOf("carKeys.301" to "NOTHING")))
        // each part on its own
        val on = SettingsProvider.changes(start, SettingsProvider.edit(start, mapOf("carButtonsOn" to "false", "carButtons.FAN" to "FAN")))
        assertEquals(SettingsProvider.Changes(false, null, null), on)
        val fan = SettingsProvider.edit(start, mapOf("carButtonsOn" to "true", "carButtons.FAN" to "TRACKS"))
        assertNull(SettingsProvider.changes(start, fan).on)
        // only that button is saved, not every default with it
        assertEquals(mapOf("carButtons.FAN" to "TRACKS"), CarButtons.toSaved(fan.buttons, start.buttons))
        assertEquals(CarButtons.toSaved(fan.buttons), CarButtons.toSaved(fan.buttons, null))
        // and the write uses exactly that
        val update = java.io.File("src/main/java/org/oceanlive/nova/icc/SettingsProvider.kt").readText()
            .substringAfter("override fun update(").substringBefore("override fun getType(")
        assertTrue(update.contains("changes(now, edit(now, asked))") && !update.contains("asked.containsKey"))
    }

    @Test fun keysAreLimited() {
        val many = (1000..1000 + SettingsProvider.MAX_KEYS).associate { "carKeys.$it" to "HOME" }
        try { SettingsProvider.edit(start, many); fail("taken") } catch (_: IllegalArgumentException) {}
        assertEquals(SettingsProvider.MAX_KEYS, SettingsProvider.edit(start, many.entries.drop(1).associate { it.toPair() }).keys.chosen.size)
    }
}
