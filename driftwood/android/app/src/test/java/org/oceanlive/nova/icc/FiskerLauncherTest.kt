package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oceanlive.nova.icc.FiskerLauncher.Command
import org.oceanlive.nova.icc.FiskerLauncher.Outcome
import org.oceanlive.nova.icc.FiskerLauncher.State
import org.oceanlive.nova.link.Gear
import java.io.File
import java.net.ConnectException

class FiskerLauncherTest {
    private val remove = "SH pm hide com.tomtom.ivi.fisker.product.fiskerapp"
    private val bringBack = "SH pm unhide com.tomtom.ivi.fisker.product.fiskerapp"
    private val hidden = "Package com.tomtom.ivi.fisker.product.fiskerapp new hidden state: true"
    private val shown = "Package com.tomtom.ivi.fisker.product.fiskerapp new hidden state: false"
    private val sent = mutableListOf<String>()
    /** What pm really prints (seen on the car): its "new hidden state" line. */
    private var reply: (String) -> List<String> = { line ->
        if (line == bringBack) listOf("OK exit=0", shown) else listOf("OK exit=0", hidden)
    }
    private var up = true
    private var gear: Gear? = Gear.P
    private var clock = 1_000_000L

    @Before fun setUp() {
        VhalBridge.resetForTest()
        VhalBridge.now = { clock }
        VhalBridge.sleep = { clock += it }
        VhalBridge.gear = { gear }
        VhalBridge.transport = object : VhalBridge.Transport {
            override fun exchange(line: String): String? {
                if (!up) throw ConnectException("refused")
                sent += line; return "OK 1"
            }
            override fun exchangeReply(line: String): List<String> {
                if (!up) throw ConnectException("refused")
                sent += line; return reply(line)
            }
        }
    }

    @After fun tearDown() = VhalBridge.resetForTest()

    private val shSent get() = sent.filter { it.startsWith("SH") }

    // ---- the closed set of commands ----

    @Test fun exactlyTwoFixedCommands() {
        assertEquals(2, Command.entries.size)
        assertEquals(remove, Command.REMOVE.line)
        assertEquals(bringBack, Command.BRING_BACK.line)
        assertEquals(setOf(remove, bringBack), Command.entries.map { it.line }.toSet())
    }

    /** Every way the bridge can be asked to run something: only these two lines ever go out. */
    @Test fun onlyTheTwoShLinesCanEverBeSent() {
        for (g in listOf(Gear.P, Gear.D, Gear.R, Gear.N, null)) for (c in Command.entries) {
            gear = g; VhalBridge.fiskerLauncher(c)
        }
        assertTrue(shSent.isNotEmpty())
        assertTrue(shSent.toString(), shSent.all { it == remove || it == bringBack })
    }

    /**
     * The source: the only string literals starting with "SH" are the two fixed lines, in FiskerLauncher.kt, and no
     * public function takes a String and sends SH (VhalBridge.fiskerLauncher takes only the enum).
     */
    @Test fun noOtherShLineExistsInTheApp() {
        // (1) the only "SH ..." string literals in the app: the two fisker lines, and Grants' one grant-line builder
        val literal = Regex("\"SH(?:[ \"\\\\$]|\\b)[^\"\\n]*\"?")
        val found = File("src/main/java").walkTopDown().filter { it.extension == "kt" || it.extension == "java" }
            .flatMap { f -> literal.findAll(code(f.readText())).map { f.name to it.value } }.toSet()
        assertEquals(setOf(
            "FiskerLauncher.kt" to "\"$remove\"", "FiskerLauncher.kt" to "\"$bringBack\"",
            "Grants.kt" to "\"SH \$cmd\"",
        ), found)
        // the fisker command strings are written nowhere else, comments included
        val anywhere = File("src/main/java").walkTopDown().filter { it.isFile }
            .filter { f -> f.readText().let { "pm hide" in it || "pm unhide" in it } }.map { it.name }.toSet()
        assertEquals(setOf("FiskerLauncher.kt"), anywhere)
        // (CoastPlay's own switch turns CoastPlay alone off, over the car's ADB: CoastPlayOffTest)
        val coast = File("src/main/java/org/oceanlive/nova/icc/CoastPlayOff.kt").readText()
        for (no in listOf("tomtom", "fisker", "exchangeReply", "VhalBridge")) assertFalse(no, no in coast)
        assertEquals("one place sends, and only what command() makes", 1, Regex("LocalAdb\\.exec\\(command\\(pkg, off\\)").findAll(coast).count()); assertEquals(1, Regex("LocalAdb\\.exec").findAll(coast).count())
        // (2) an "SH " line is built in exactly one place: Grants.sh()
        val builders = File("src/main/java").walkTopDown().filter { it.extension == "kt" }
            .filter { Regex("\"SH \\$|\"SH \" *\\+").containsMatchIn(code(it.readText())) }.map { it.name }.toSet()
        assertEquals(setOf("Grants.kt"), builders)
        // (3) exchangeReply is called only with the fisker enum's line or a grant line, and only in VhalBridge
        val callFiles = File("src/main/java").walkTopDown().filter { it.extension == "kt" }
            .filter { Regex("""\.exchangeReply\(""").containsMatchIn(code(it.readText())) }.map { it.name }.toSet()
        assertEquals(setOf("VhalBridge.kt"), callFiles)
        val calls = File("src/main/java").walkTopDown().filter { it.extension == "kt" }
            .flatMap { f -> Regex("""\.exchangeReply\(([^)]*)\)""").findAll(code(f.readText())).map { it.groupValues[1] } }.toSet()
        assertEquals(setOf("c.line", "line"), calls)
        // (4) grant() guards every line against the fixed allowlist before it sends
        val bridge = File("src/main/java/org/oceanlive/nova/icc/VhalBridge.kt").readText()
        assertTrue(Regex("""fun fiskerLauncher\(c: FiskerLauncher\.Command\)""").containsMatchIn(bridge))
        assertFalse(Regex("""fun (?:\w*[Ss]hell\w*|sendSh\w*)\(""").containsMatchIn(bridge))
        val grantBody = code(bridge).substringAfter("fun grant(line: String)").substringBefore("\n    }")
        assertTrue("grant must check Grants.bridgeGrantLines", "Grants.bridgeGrantLines(pkg)" in grantBody)
        assertTrue("the allowlist check comes before the send",
            grantBody.indexOf("bridgeGrantLines") in 0 until grantBody.indexOf("exchangeReply"))
        // grant takes no caller package: it grants only ownPackage, so no caller can aim it at another app
        assertTrue("grant must not take a caller package", "fun grant(pkg" !in bridge)
        assertTrue("the package comes from ownPackage", "ownPackage" in grantBody)
        // an SH line is built in exactly one private place, so nothing else can make one to send
        val grantsSrc = File("src/main/java/org/oceanlive/nova/icc/Grants.kt").readText()
        assertTrue("Grants.sh must be private", Regex("private fun sh\\(").containsMatchIn(grantsSrc))
        // exchangeReply is reachable only in VhalBridge; exchange/exchangeAll/exchangeInto never carry an SH line
        for (m in listOf("exchange", "exchangeAll", "exchangeInto")) {
            val calls = File("src/main/java").walkTopDown().filter { it.extension == "kt" }
                .flatMap { f -> Regex("""\.$m\(([^)]*)\)""").findAll(code(f.readText())).map { it.groupValues[1] } }
                .filter { it.isNotBlank() }.toList()
            assertTrue("$m carries an SH line: $calls", calls.none { it.contains("sh(") || it.contains("\"SH") })
        }
    }

    @Test fun grantRunsOnlyOwnPackageGrantLines() {
        val pkg = "org.oceanlive.nova"
        val allow = Grants.bridgeGrantLines(pkg)
        // every allowed line is a pm grant / cmd notification for OUR package, nothing else
        val shape = Regex("""^SH (pm grant \Q$pkg\E [\w.]+|cmd notification allow_listener \Q$pkg\E/[\w.]+)$""")
        assertTrue(allow.toString(), allow.isNotEmpty() && allow.all { shape.matches(it) })
        gear = Gear.P
        reply = { listOf("OK exit=0") }
        // with no own package set, nothing is granted
        VhalBridge.ownPackage = null
        assertFalse(VhalBridge.grant(allow.first())); assertTrue(shSent.isEmpty())
        VhalBridge.ownPackage = pkg
        // anything not in the list is refused, without being sent: a shell command, another app's grant, a missing prefix
        for (bad in listOf("SH rm -rf /", "SH pm grant com.evil android.permission.READ_LOGS",
                "pm grant $pkg android.permission.READ_LOGS", allow.first().replace(pkg, "com.other")))
            assertFalse(bad, VhalBridge.grant(bad))
        assertTrue(shSent.isEmpty())
        // an allowed line goes out and its success is read
        assertTrue(VhalBridge.grant(allow.first()))
        assertEquals(listOf(allow.first()), shSent)
        // a non-zero exit, or a failure line, reads as not done
        reply = { listOf("OK exit=1") }; assertFalse(VhalBridge.grant(allow.first()))
        reply = { listOf("OK exit=0", "Error: nope") }; assertFalse(VhalBridge.grant(allow.first()))
    }

    /** [src] without its comments (KDoc may quote the protocol; only code counts). */
    private fun code(src: String): String =
        src.replace(Regex("/\\*[\\s\\S]*?\\*/"), "").lines().joinToString("\n") { l ->
            val t = l.trimStart(); if (t.startsWith("//")) "" else l.replace(Regex(" // .*$"), "")
        }

    // ---- sending ----

    @Test fun sendsAndParsesSuccess() {
        assertEquals(Outcome.Done(Command.REMOVE), VhalBridge.fiskerLauncher(Command.REMOVE))
        assertEquals(listOf(remove), shSent)
        assertEquals(Outcome.Done(Command.BRING_BACK), VhalBridge.fiskerLauncher(Command.BRING_BACK))
        assertEquals(listOf(remove, bringBack), shSent)
    }

    @Test fun worksInAnyGearButNeverInDemo() {
        for (g in listOf(Gear.D, Gear.R, Gear.N, Gear.UNKNOWN, null)) {
            gear = g
            assertEquals(Outcome.Done(Command.REMOVE), VhalBridge.fiskerLauncher(Command.REMOVE))
        }
        sent.clear(); VhalBridge.demo = { true }
        assertEquals(Outcome.Refused(FiskerLauncher.NOT_IN_DEMO), VhalBridge.fiskerLauncher(Command.REMOVE))
        assertTrue(sent.isEmpty())
    }

    @Test fun refusedOnTheMainThread() {
        VhalBridge.onMainThread = { true }
        assertTrue(VhalBridge.fiskerLauncher(Command.BRING_BACK) is Outcome.Refused)
        assertTrue(sent.isEmpty())
    }

    @Test fun bridgeDown() {
        up = false
        assertEquals(Outcome.BridgeDown, VhalBridge.fiskerLauncher(Command.REMOVE))
        assertTrue(shSent.isEmpty())
    }

    /** Sent but nothing came back in time: its own message, and the bridge isn't marked down. */
    @Test fun sentWithoutAnswer() {
        reply = { throw VhalBridge.NoReplyException() }
        assertEquals(Outcome.NoAnswer, VhalBridge.fiskerLauncher(Command.REMOVE))
        assertEquals(listOf(remove), shSent)
        assertEquals(true, VhalBridge.availableCached())
    }

    /** A slow pm doesn't hold up the other writes (climate, the car's buttons): SH has its own lock. */
    @Test fun slowShDoesNotBlockWrites() {
        val inSh = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        reply = { inSh.countDown(); release.await(10, java.util.concurrent.TimeUnit.SECONDS); listOf("OK exit=0", hidden) }
        val t = Thread { VhalBridge.fiskerLauncher(Command.REMOVE) }
        t.start()
        try {
            assertTrue(inSh.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val done = java.util.concurrent.CountDownLatch(1)
            val w = Thread { VhalBridge.writeTemp(ClimateControl.Temp.DRIVER, 22.0); done.countDown() }
            w.start()
            assertTrue("a write waited for the SH command", done.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(sent.any { it.startsWith("SETF") })
        } finally {
            release.countDown(); t.join(5_000)
        }
    }

    // ---- reading the reply off the socket ----

    /** Feeds [lines] (a null: closed; "TIMEOUT": no line in time) and records each wait. */
    private fun readFrom(vararg lines: String?): Pair<List<String>, List<Int>> {
        val waits = mutableListOf<Int>()
        var i = 0
        val r = VhalBridge.readReply { ms ->
            waits += ms
            if (i >= lines.size) throw java.net.SocketTimeoutException()
            val l = lines[i++]
            if (l == "TIMEOUT") throw java.net.SocketTimeoutException()
            l
        }
        return r to waits
    }

    @Test fun readsReplyUntilItEndsNotUntilClose() {
        // stops at pm's last line without waiting for more (the bridge keeps the connection open)
        assertEquals(listOf("OK exit=0", hidden) to listOf(VhalBridge.REPLY_TIMEOUT_MS, VhalBridge.REPLY_IDLE_MS),
            readFrom("OK exit=0", hidden, "never read"))
        assertEquals(listOf("OK exit=0", shown), readFrom("OK exit=0", shown, "never read").first)
        assertEquals(listOf("OK exit=1", "Failure [DELETE_FAILED_INTERNAL_ERROR]"),
            readFrom("OK exit=1", "Failure [DELETE_FAILED_INTERNAL_ERROR]", "never read").first)
        // pm threw: keeps "Exception occurred..." and the exception's own line, not the stack trace
        assertEquals(listOf("OK exit=0", "Exception occurred while executing:", npe),
            readFrom("OK exit=0", "Exception occurred while executing:", npe, "\tat com.android.server.AppOpsService.checkPackage", "never read").first)
        // "Success" is no longer pm's last line here: read on to the idle end
        assertFalse(FiskerLauncher.replyEnds("Success"))
        assertFalse(FiskerLauncher.replyEnds("Exception occurred while executing:"))
        assertFalse(FiskerLauncher.replyEnds("\tat com.android.server.pm.PackageInstallerService.uninstall(PackageInstallerService.java:1)"))
        // an ERR is one line
        assertEquals(listOf("ERR unknown sub SH"), readFrom("ERR unknown sub SH", "never read").first)
        // a short idle after the first line ends it; so does the close
        assertEquals(listOf("OK exit=0", "something"), readFrom("OK exit=0", "something", "TIMEOUT").first)
        assertEquals(listOf("OK exit=0"), readFrom("OK exit=0", null).first)
        assertEquals(emptyList<String>(), readFrom(null).first)
        // at most MAX_REPLY_LINES
        assertEquals(VhalBridge.MAX_REPLY_LINES, readFrom("OK exit=0", *Array(80) { "x$it" }).first.size)
        // nothing before the long timeout: sent, no answer (not a connection failure)
        try { readFrom("TIMEOUT"); throw AssertionError("expected NoReplyException") } catch (e: VhalBridge.NoReplyException) { }
        assertTrue(FiskerLauncher.replyEnds("Error: java.lang.SecurityException"))
        assertFalse(FiskerLauncher.replyEnds("OK exit=0"))
    }

    @Test fun olderBridgeWithoutSh() {
        reply = { listOf("ERR unknown sub SH") }
        assertEquals(Outcome.NoSh, VhalBridge.fiskerLauncher(Command.REMOVE))
    }

    // ---- reply parsing ----

    private val npe = "java.lang.NullPointerException: Attempt to invoke virtual method 'int java.lang.String.hashCode()' on a null object reference"

    @Test fun parsesReplies() {
        assertEquals(hidden, FiskerLauncher.HIDDEN_LINE)
        assertEquals(shown, FiskerLauncher.SHOWN_LINE)
        assertEquals(Outcome.Done(Command.REMOVE), FiskerLauncher.outcome(Command.REMOVE, listOf("OK exit=0", hidden)))
        assertEquals(Outcome.Done(Command.BRING_BACK), FiskerLauncher.outcome(Command.BRING_BACK, listOf("OK exit=0\r", "$shown\r")))
        // each command's own success line only
        assertEquals(Outcome.Other("OK exit=0 · $hidden"), FiskerLauncher.outcome(Command.BRING_BACK, listOf("OK exit=0", hidden)))
        assertEquals(Outcome.Other("OK exit=0 · $shown"), FiskerLauncher.outcome(Command.REMOVE, listOf("OK exit=0", shown)))
        assertTrue(FiskerLauncher.outcome(Command.REMOVE, listOf("OK exit=0", "Package com.x new hidden state: true")) is Outcome.Other)
        assertTrue(FiskerLauncher.outcome(Command.REMOVE, listOf("OK exit=1", hidden)) is Outcome.Other)
        // "Success" is not a success any more (and an exit code of 0 alone never was)
        assertTrue(FiskerLauncher.outcome(Command.REMOVE, listOf("OK exit=0", "Success")) is Outcome.Other)
        // what the car really answered to the uninstall: exit 0, then an exception, and nothing changed
        val car = listOf("OK exit=0", "Exception occurred while executing:", npe,
            "\tat com.android.server.AppOpsService.checkPackage(AppOpsService.java:1)",
            "\tat com.android.server.pm.PackageInstallerService.uninstall(PackageInstallerService.java:1)")
        val o = FiskerLauncher.outcome(Command.REMOVE, car)
        assertTrue(o is Outcome.Other)
        assertTrue((o as Outcome.Other).text, o.text.startsWith("OK exit=0 · Exception occurred while executing: java.lang.NullPointerException"))
        assertTrue(o.text.length <= 160)
        // a failure line wins even next to a success line
        assertTrue(FiskerLauncher.outcome(Command.REMOVE, listOf("OK exit=0", hidden, "Error: something")) is Outcome.Other)
        assertEquals(Outcome.Other("OK exit=0 · Error: java.lang.SecurityException: denied"),
            FiskerLauncher.outcome(Command.BRING_BACK, listOf("OK exit=0", "Error: java.lang.SecurityException: denied")))
        assertEquals(Outcome.Other("OK exit=0 · Exception occurred while executing:"),
            FiskerLauncher.outcome(Command.REMOVE, listOf("OK exit=0", "Exception occurred while executing:")))
        assertTrue(FiskerLauncher.failed("Failure [x]"))
        assertFalse(FiskerLauncher.failed(hidden))
        assertEquals(Outcome.BridgeDown, FiskerLauncher.outcome(Command.REMOVE, null))
        assertEquals(Outcome.NoSh, FiskerLauncher.outcome(Command.REMOVE, listOf("ERR unknown sub SH")))
        assertEquals(Outcome.NoSh, FiskerLauncher.outcome(Command.REMOVE, listOf("ERR: unknown sub sh")))
        // exit 0 without the hidden-state line isn't done
        assertEquals(Outcome.Other("OK exit=0"), FiskerLauncher.outcome(Command.REMOVE, listOf("OK exit=0")))
        assertEquals(Outcome.Other("OK exit=1 · Failure [DELETE_FAILED_INTERNAL_ERROR]"),
            FiskerLauncher.outcome(Command.REMOVE, listOf("OK exit=1", "Failure [DELETE_FAILED_INTERNAL_ERROR]")))
        assertEquals(Outcome.Other("ERR denied"), FiskerLauncher.outcome(Command.REMOVE, listOf("ERR denied")))
        assertEquals(Outcome.Other("no response"), FiskerLauncher.outcome(Command.REMOVE, emptyList()))
        assertFalse(FiskerLauncher.noSh("ERR unknown sub SHX"))
        assertFalse(FiskerLauncher.noSh("OK unknown sub SH"))
        assertTrue((FiskerLauncher.outcome(Command.REMOVE, listOf("X".repeat(500))) as Outcome.Other).text.length <= 160)
    }

    @Test fun messages() {
        assertEquals("Hidden. Restart the screen to finish", FiskerLauncher.message(Outcome.Done(Command.REMOVE)))
        assertEquals("Brought back - restart the screen", FiskerLauncher.message(Outcome.Done(Command.BRING_BACK)))
        assertEquals("Your bridge doesn't support this yet (needs a bridge with SH)", FiskerLauncher.message(Outcome.NoSh))
        assertEquals("Vehicle data bridge not connected", FiskerLauncher.message(Outcome.BridgeDown))
        assertEquals("No answer from the bridge - check the status above", FiskerLauncher.message(Outcome.NoAnswer))
        assertEquals("ERR denied", FiskerLauncher.message(Outcome.Other("ERR denied")))
    }

    // ---- gating ----

    @Test fun gating() {
        assertNull(FiskerLauncher.gate(Command.REMOVE, icc = true, demo = false, driftwoodIsHome = true))
        assertNull(FiskerLauncher.gate(Command.BRING_BACK, icc = true, demo = false, driftwoodIsHome = false))
        assertNotNull(FiskerLauncher.gate(Command.REMOVE, icc = true, demo = false, driftwoodIsHome = false))
        assertNotNull(FiskerLauncher.gate(Command.REMOVE, icc = true, demo = true, driftwoodIsHome = true))
        assertNotNull(FiskerLauncher.gate(Command.BRING_BACK, icc = true, demo = true, driftwoodIsHome = true))
        assertNotNull(FiskerLauncher.gate(Command.REMOVE, icc = false, demo = false, driftwoodIsHome = true))
        assertNotNull(FiskerLauncher.gate(Command.BRING_BACK, icc = false, demo = false, driftwoodIsHome = true))
        assertNotNull(FiskerLauncher.gate(Command.REMOVE, icc = true, demo = false, driftwoodIsHome = true, carButtonsInBuild = false))
        assertTrue(FiskerLauncher.CAR_BUTTONS_IN_BUILD)
        assertTrue(FiskerLauncher.warnings(driftwoodIsHome = true, carButtonsOn = true).isEmpty())
        assertEquals(1, FiskerLauncher.warnings(driftwoodIsHome = false, carButtonsOn = true).size)
        assertEquals(2, FiskerLauncher.warnings(driftwoodIsHome = false, carButtonsOn = false).size)
        assertEquals(1, FiskerLauncher.warnings(driftwoodIsHome = true, carButtonsOn = true, carButtonsInBuild = false).size)
        // the section is on the head unit only (SettingsSections.ICC_ONLY; read from the source, as SettingsSections
        // pulls in the dock's icons, which need Android's graphics)
        val iccOnly = Regex("""val ICC_ONLY = setOf\(([^)]*)\)""").find(File("src/main/java/org/oceanlive/nova/ui/HelpContent.kt").readText())!!
        assertTrue("\"Fisker's launcher\"" in iccOnly.groupValues[1])
    }

    @Test fun confirmationSaysWhatHappens() {
        val t = FiskerLauncher.confirmText(Command.REMOVE)
        for (w in listOf("hidden for this profile", "nothing on the screen's system changes", "TomTom", "Alexa", "phone",
                "contacts", "settings", "reversible", "Bring back", "factory reset", "system update", "Restart the screen"))
            assertTrue(w, w in t)
        assertFalse("uninstall" in t.lowercase())
        assertTrue("Restart the screen" in FiskerLauncher.confirmText(Command.BRING_BACK))
    }

    // ---- state ----

    @Test fun stateTextAndButton() {
        assertEquals("Fisker's launcher: installed", FiskerLauncher.stateText(State.INSTALLED))
        assertEquals("Fisker's launcher: hidden", FiskerLauncher.stateText(State.REMOVED))
        assertEquals(Command.REMOVE, FiskerLauncher.commandFor(State.INSTALLED))
        assertEquals(Command.BRING_BACK, FiskerLauncher.commandFor(State.REMOVED))
        assertNull(FiskerLauncher.commandFor(State.UNKNOWN))
        assertEquals("Hide Fisker's launcher", FiskerLauncher.buttonText(Command.REMOVE))
        assertEquals("Bring back Fisker's launcher", FiskerLauncher.buttonText(Command.BRING_BACK))
    }

    @Test fun aSwitchedOffLauncherIsNotThereAndHasNoButton() {
        val installed = android.content.pm.ApplicationInfo.FLAG_INSTALLED
        assertEquals(State.DISABLED, FiskerLauncher.stateFromFlags(installed or 1, installed or 1, enabled = false))
        assertEquals(State.REMOVED, FiskerLauncher.stateFromFlags(null, installed or 1, enabled = false))
        val line = "package:${FiskerLauncher.PACKAGE}"
        assertEquals(State.DISABLED, FiskerLauncher.stateFromPmList("$line\n", "$line\n", enabled = ""))
        assertEquals(State.INSTALLED, FiskerLauncher.stateFromPmList("$line\n", "$line\n", enabled = "$line\n"))
        assertNull(FiskerLauncher.commandFor(State.DISABLED))
        assertTrue(FiskerLauncher.stateText(State.DISABLED).contains("disabled"))
    }

    @Test fun stateFromPackageManagerAndPm() {
        val installed = android.content.pm.ApplicationInfo.FLAG_INSTALLED
        assertEquals(State.INSTALLED, FiskerLauncher.stateFromFlags(installed or 1, installed or 1))
        // hidden: invisible to the normal query, but on the system (a hidden app keeps FLAG_INSTALLED)
        assertEquals(State.REMOVED, FiskerLauncher.stateFromFlags(null, installed or 1))
        // uninstalled for the user but kept (FLAG_INSTALLED clear): not hidden, and no button ("pm unhide" can't help)
        assertEquals(State.UNINSTALLED, FiskerLauncher.stateFromFlags(null, 1))
        assertEquals(State.UNINSTALLED, FiskerLauncher.stateFromFlags(1, 1))
        assertEquals(State.UNINSTALLED, FiskerLauncher.stateFromFlags(null, 0))
        assertNull(FiskerLauncher.commandFor(State.UNINSTALLED))
        assertEquals("Fisker's launcher: uninstalled for this profile, not hidden",
            FiskerLauncher.stateText(State.UNINSTALLED))
        assertEquals(State.UNKNOWN, FiskerLauncher.stateFromFlags(null, null))
        val line = "package:${FiskerLauncher.PACKAGE}"
        assertEquals(State.INSTALLED, FiskerLauncher.stateFromPmList("$line\n", "$line\n"))
        assertEquals(State.REMOVED, FiskerLauncher.stateFromPmList("", "$line\r\n"))
        assertEquals(State.UNKNOWN, FiskerLauncher.stateFromPmList("", ""))
        assertEquals(State.UNKNOWN, FiskerLauncher.stateFromPmList(null, null))
        // a longer package name with the same start doesn't count
        assertEquals(State.UNKNOWN, FiskerLauncher.stateFromPmList("${line}2\n", "${line}2\n"))
        assertEquals(FiskerLauncher.PACKAGE, BackButtonService.FISKER)
    }

    @Test fun commandsShownInSettingsAreTheExactHideAndUnhideLines() {
        assertEquals("pm hide com.tomtom.ivi.fisker.product.fiskerapp", FiskerLauncher.shellCommand(Command.REMOVE))
        assertEquals("pm unhide com.tomtom.ivi.fisker.product.fiskerapp", FiskerLauncher.shellCommand(Command.BRING_BACK))
        assertEquals("adb shell pm hide com.tomtom.ivi.fisker.product.fiskerapp", FiskerLauncher.adbCommand(Command.REMOVE))
        assertTrue(Command.REMOVE.line.endsWith(" " + FiskerLauncher.shellCommand(Command.REMOVE)))
    }

    /**
     * Whoever hides it or brings it back, and whatever the bridge answered: its state is read again, or Driftwood would go on
     * acting on keys that Fisker's app handles too. The bar on screen stays only while Fisker's launcher is there.
     */
    @Test fun itsStateIsReadAgainAfterEveryChange() {
        fun src(f: String) = java.io.File("src/main/java/org/oceanlive/nova/$f").readText()
        val ran = src("ui/FiskerLauncherSettings.kt").substringAfter("FiskerLauncher.run(app, c).also {", "").substringBefore("msg = ")
        assertTrue(ran.contains("ClimateOverlay.refreshLauncher(") && !ran.contains("Outcome"))
        val r = src("icc/CarButtonsRunner.kt")
        assertTrue(r.substringAfter("@Synchronized fun start(").substringBefore("generation").contains("watchLauncher(c)"))
        assertTrue(r.substringAfter("@Synchronized fun stop()").substringBefore("statusState").contains("unregisterReceiver(launcherWatch)"))
        for (a in listOf("ACTION_PACKAGE_ADDED", "ACTION_PACKAGE_REMOVED", "ACTION_PACKAGE_CHANGED")) assertTrue(a, r.substringAfter("private fun watchLauncher(").substringBefore("onFailure").contains(a))
        assertTrue(src("icc/ClimateOverlay.kt").contains("if (!keepBar || st != FiskerLauncher.State.INSTALLED) apply(app)"))
    }
}
