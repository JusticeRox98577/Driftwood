package org.oceanlive.nova.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.Platform
import org.oceanlive.nova.icc.Grants
import org.oceanlive.nova.perf.CompilePolicy
import org.oceanlive.nova.ui.DockTabs
import org.oceanlive.nova.ui.SettingsIndex
import org.oceanlive.nova.ui.SettingsSections
import org.oceanlive.nova.ui.StockKey
import org.oceanlive.nova.ui.StockMenu
import org.oceanlive.nova.ui.Tab
import org.oceanlive.nova.update.NovaFront
import java.io.File

/** Who has the Phone page, and what no part of it may do. */
class PhoneGateTest {
    private val src = File("src/main/java/org/oceanlive/nova")
    private fun code(f: File) = f.readText().replace(Regex("/\\*[\\s\\S]*?\\*/"), "").lines().joinToString("\n") { it.substringBefore("//") }
    private val all by lazy { src.walkTopDown().filter { it.extension == "kt" }.associate { it.relativeTo(src).invariantSeparatorsPath to code(it) } }
    private val phone get() = all.filterKeys { it.startsWith("phone/") }

    /** The owner's own car alone, until a drive with it went well. */
    @Test fun whoHasIt() {
        assertFalse(Calls.CONFIRMED); assertEquals(OwnerPreview.untriedCommands, Calls.OFFERED)
        val tabs = DockTabs.platformTabs(false, Platform.ICC); assertEquals(Calls.OFFERED, Tab.PHONE in tabs); assertEquals(Calls.OFFERED, StockKey.PHONE in StockMenu.keys(tabs, true)); assertEquals(Calls.OFFERED, SettingsSections.shown("Phone", false, true, tabs))
        assertFalse(Tab.PHONE in DockTabs.platformTabs(false, Platform.ICC, phone = false)); assertTrue(Tab.PHONE in DockTabs.platformTabs(false, Platform.ICC, phone = true))
        for (hw in listOf(true, false)) for (p in Platform.entries) if (hw || p != Platform.ICC) assertFalse("$p", Tab.PHONE in DockTabs.platformTabs(hw, p, phone = true))
        assertEquals(Calls.OFFERED, Grants.bridgeGrantLines("x").any { "READ_CONTACTS" in it }); assertTrue(Grants.commands("x").none { "CONTACTS" in it || "CALL_LOG" in it })
    }

    @Test fun theManifests() {
        val main = File("src/main/AndroidManifest.xml").readText(); val own = File("src/iccFast/AndroidManifest.xml").readText()
        for (p in listOf("CONTACTS", "CALL_LOG", "CALL_PHONE", "ANSWER_PHONE_CALLS", "InCallService", "INCALL", "ACTION_DIAL", "action.DIAL", "action.CALL")) assertFalse(p, p in main)
        assertEquals(setOf("READ_CONTACTS", "READ_CALL_LOG"), Regex("android\\.permission\\.(\\w+)").findAll(own).map { it.groupValues[1] }.toSet()); 
        // beside the phone's two: only what the owner tries on the owner's car, nobody else can open it, and it is never for driving
        assertEquals(listOf("org.oceanlive.nova.world.WorldTestActivity", "org.oceanlive.nova.world.WindowTestActivity"), Regex("<(?:activity|activity-alias|service|receiver|provider)\\s+android:name=\"([^\"]+)\"").findAll(own).map { it.groupValues[1] }.toList())
        assertEquals(2, Regex("android:exported=\"false\"").findAll(own).count()); assertFalse("exported=\"true\"" in own); assertFalse("intent-filter" in own); assertFalse("<meta-data" in own)
        assertEquals("no other build has a manifest of its own", listOf("iccFast"), File("src").listFiles()!!.filter { it.name != "main" && File(it, "AndroidManifest.xml").exists() }.map { it.name })
    }

    /** What every build shows says nothing of it while only one has it. */
    @Test fun nothingInTheHelp() {
        if (Calls.CONFIRMED) return
        for (f in File("src/main/assets/help").walkTopDown().filter { it.isFile }) for (w in listOf("Phone page", "Calls on this screen", "Phone button on the wheel")) assertFalse("${f.name}: $w", w in f.readText())
    }

    /** Driftwood isn't Android's phone app, and a call never goes through the car's own telephony. */
    @Test fun neverThePhoneApp() {
        for ((f, c) in all) for (w in listOf("InCallService", "ACTION_DIAL", "ACTION_CALL", "placeCall", "CALL_PHONE", "ANSWER_PHONE_CALLS", "dialer_default_application", "endCall(", "acceptRingingCall")) assertFalse("$f: $w", w in c)
    }

    @Test fun onlyATapOrTheWheelAnswers() {
        val by = all.filter { (_, c) -> "Calls.answer(" in c || "Calls.phoneKey()" in c }.keys; assertEquals(setOf("ui/CallScreen.kt", "icc/CallKeys.kt"), by)
        assertTrue("CallKey(CallText.answer(u, c), NovaIcon.PHONE, keys, CallText.GREEN, wide = true) { Calls.answer(c) }" in all["ui/CallScreen.kt"]!!)
        for (w in listOf("hf.answer(", "hf.decline(", "hf.hold(", "hf.resume(", "hf.hangUp(", "hf.dial(", "hf.tone(", "hf.sound(")) assertEquals(w, setOf("phone/CallDesk.kt"), all.filter { w in it.value }.keys)
        val desk = all["phone/CallDesk.kt"]!!; for (w in listOf("hf.answer(", "hf.decline(", "hf.hold(", "hf.resume(", "hf.tone(")) { assertEquals(w, 1, desk.split(w).size - 1); assertTrue(w, desk.lines().single { w in it }.contains("command(Command.")) }
        val read = desk.substringAfter("fun read(): CallsUi").substringBefore("private fun command("); for (w in listOf("answer", "decline(", "hold(", "resume(", "hangUp", "dial(", "sound(")) assertFalse(w, "hf.$w" in read)
    }

    /** Names and numbers stay in memory: not spoken, sent, saved or logged. */
    @Test fun whatStaysInTheCar() {
        for ((f, c) in phone) {
            for (w in listOf("say(context", "sayNav", "CloudVoice", "copilot", "http", "URL(", "Socket", "DriveLog", "Profile", "File(", "it.message", "printStackTrace", "getStackTrace", "Crash")) assertFalse("$f: $w", w in c)
            if (f != "phone/Calls.kt") { assertFalse(f, "getSharedPreferences" in c); assertFalse(f, Regex("(?<!Call)Log\\.").containsMatchIn(c)) }
        }
        val calls = all["phone/Calls.kt"]!!; assertEquals("one place that logs", 1, Regex("util\\.Log\\.").findAll(calls).count())
        for (l in calls.lines().filter { Regex("\\blog\\(").containsMatchIn(it) && "fun log" !in it }) for (w in listOf("number", "name(", "phone.", "calls)", "\$u", "\$c")) assertFalse(l, w in l.substringAfter("log("))
        assertEquals("the page's switch, the wheel's, and what a crash leaves", setOf("ON", "WHEEL", "\"boot\"", "\"muted\"", "\"echo\"", "\"driver\"", "\"wrote\""), Regex("put(?:Boolean|String)\\(([^,]+),").findAll(calls).map { it.groupValues[1] }.toSet())
        // nobody else reads the lists: only the page and what lies over it
        assertEquals(setOf("phone/Calls.kt", "phone/PhoneBook.kt", "ui/CallScreen.kt", "ui/PhoneScreen.kt"), all.filter { "PhoneBook." in it.value && it.key != "phone/PhoneBook.kt" || it.key == "phone/PhoneBook.kt" }.keys)
        for (f in listOf("ui/PhoneScreen.kt", "ui/CallScreen.kt", "ui/CallWindow.kt")) for (w in listOf("DriveLog", "Log.", "getSharedPreferences", "rememberDraft", "VoiceTts.say")) assertFalse("$f: $w", w in all[f]!!)
        for (typed in listOf("find", "number", "which")) assertTrue("not into Android's saved state", Regex("var $typed by rememberKept(<Person\\?>)?\\(Tab.PHONE, \"PhoneScreen.$typed\", saved = false\\)").containsMatchIn(all["ui/PhoneScreen.kt"]!!))
        assertFalse("only in memory", Regex("SharedPreferences|File\\(|DriveLog|Log\\.").containsMatchIn(java.io.File("src/main/java/org/oceanlive/nova/ui/PageKept.kt").readText()))
    }

    /** The settings search says nothing of a page the build doesn't have. */
    @Test fun nothingInTheSearch() {
        val words = SettingsIndex.entries.first { it.title == "Dock tabs" }.words.lowercase().split(' '); assertEquals(Calls.OFFERED, "phone" in words); assertTrue("media" in words)
    }

    /** What calls, answers or ends something counts only once it has been under the finger for a moment (ui/SteadyTaps.kt). */
    @Test fun noKeyIsNew() {
        val page = all["ui/PhoneScreen.kt"]!!; val call = all["ui/CallScreen.kt"]!!; val over = all["ui/CallWindow.kt"]!!
        assertTrue("Steady(part) { when (part)" in page); assertTrue("Steady(keysOf(u.calls))" in call); assertTrue("Steady(show to keysOf(u.calls))" in over); assertTrue("onClick = steady(onClick)" in call.substringAfter("fun CallKey(").substringBefore("\n}"))
        for (f in listOf("private fun Line(", "private fun CallSign(")) assertTrue(f, "steady(onClick)" in page.substringAfter(f).substringBefore(".padding(horizontal")); assertTrue("steady { onPerson(p) }" in page)
        for (l in call.lines() + over.lines()) if (Regex("Calls\\.(answer|decline|hangUp|hold|resume)\\(").containsMatchIn(l)) assertTrue(l, "CallKey(" in l)
    }

    /** "Turn on" goes on when its own part of the page is gone, and what is switched off stays empty. */
    @Test fun switchingOnAndOff() {
        val page = all["ui/PhoneScreen.kt"]!!; val switch = page.substringAfter("fun rememberPhoneSwitch(").substringBefore("\nprivate fun TurnOn("); assertFalse("rememberCoroutineScope" in switch); assertTrue("Driving.knownDriving" in switch)
        assertEquals("above the parts of the page", 1, page.split("= rememberPhoneSwitch").size - 1); assertTrue(page.indexOf("= rememberPhoneSwitch") < page.indexOf("Steady(part)"))
        val calls = all["phone/Calls.kt"]!!; val publish = calls.substringAfter("private fun publish(").substringBefore("private fun around("); assertTrue(publish.indexOf("if (off) return") in 0 until publish.indexOf("state.value ="))
        val stop = calls.substringAfter("fun stop()").substringBefore("private fun end()"); assertTrue(stop.indexOf("off = true") in 0 until stop.indexOf("PhoneBook.clear()")); assertTrue("PhoneBook.clear()" in stop.substringAfter("worker.execute"))
    }

    /** The window: gone in Reverse before anything else, no keys, and put back over Driftwood's own window under the buttons. */
    @Test fun theWindow() {
        val w = all["ui/CallWindow.kt"]!!; for (s in listOf("FLAG_NOT_FOCUSABLE", "FLAG_NOT_TOUCH_MODAL", "reverse = Driving.reversing(v)", "Hub.state.collect")) assertTrue(s, s in w)
        val raise = all["icc/BackButtonService.kt"]!!.substringAfter("private fun raiseButtons(").substringBefore("addMissing()"); assertTrue(raise.indexOf("CallWindow.again()") in 0 until raise.indexOf("wm.removeView(v)"))
        assertTrue("DriveOverlay.show(this) { raiseButtons() }" in all["icc/BackButtonService.kt"]!!)
    }

    /** Hidden in Dock tabs, the page is there for a call and until it is left. */
    @Test fun aHiddenPageIsThereForACall() {
        val hidden = setOf("PHONE", "WATCH")
        assertEquals(hidden, DockTabs.forCall(hidden, inCall = false, open = Tab.HOME)); assertEquals(hidden, DockTabs.forCall(hidden, false, null))
        assertEquals(setOf("WATCH"), DockTabs.forCall(hidden, inCall = true, open = Tab.HOME)); assertEquals(setOf("WATCH"), DockTabs.forCall(hidden, false, Tab.PHONE)); assertFalse("not in a build without it", Tab.PHONE in DockTabs.filter(DockTabs.platformTabs(false, Platform.ICC, phone = false), DockTabs.forCall(hidden, true, Tab.PHONE)))
    }

    @Test fun theRestOfDriftwoodWaits() {
        val pauser = all["media/MediaPauser.kt"]!!; for (f in listOf("fun resume() {", "private fun resumeLate(")) assertTrue(f, pauser.substringAfter(f).substringBefore("play(").contains("Calls.afterCall"))
        assertFalse(CompilePolicy.mayRestart(true, true, 1_000_000, false, false, false, false, false, inCall = true)); assertTrue(CompilePolicy.mayRestart(true, true, 1_000_000, false, false, false, false, false))
        assertFalse(NovaFront.mayOpenInstaller(tapped = false, novaFront = true, inCall = true)); assertTrue(NovaFront.mayOpenInstaller(true, false, inCall = true)); assertTrue(NovaFront.mayOpenInstaller(false, true, inCall = false))
        assertTrue("Calls.live ||" in all["voice/MicMute.kt"]!!); assertEquals(2, all["voice/VoiceActions.kt"]!!.split("quiet || inCall ||").size - 1)
        assertTrue(all["icc/CarButtonsRunner.kt"]!!.substringAfter("private fun media(").substringBefore("main.post").contains("Calls.live"))
    }
}
