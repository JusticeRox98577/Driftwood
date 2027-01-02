package org.oceanlive.nova.ui

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.update.CheckResult
import org.oceanlive.nova.update.InstallKind
import org.oceanlive.nova.update.InstallPhase
import org.oceanlive.nova.update.InstallText
import org.oceanlive.nova.update.afterCheckStatus
import org.oceanlive.nova.update.checkingEnd
import org.oceanlive.nova.update.coastCheckStatus
import org.oceanlive.nova.update.installResultText
import org.oceanlive.nova.update.waitText
import java.io.File

/** Every text that the screens show is in the language files. */
class LangTextsTest {
    @After fun english() { Lang.loadJson("{}", translated = false) }

    private fun load(code: String): JSONObject = File("src/main/assets/lang/$code.json").readText().let { Lang.loadJson(it, code = code); JSONObject(it) }

    /**
     * The texts written out where they are drawn: the first two of a call below, in every file of the ui folder but the two
     * pages in [REPORTS]. One that is put together elsewhere (a status, a constant) isn't seen here.
     */
    @Test fun whatIsWrittenOnTheScreensIsTranslated() {
        val table = load("de")
        val files = File("src/main/java/org/oceanlive/nova/ui").listFiles()!!.filter { it.extension == "kt" && it.name !in REPORTS }.sortedBy { it.name }
        var seen = 0
        val missing = files.flatMap { f ->
            val src = f.readText()
            CALL.findAll(src).flatMap { m -> texts(src, m.range.last + 1, if (m.groupValues[1] == "OptionSaid") 1 else 2) }
                .filter { s -> s.replace("\u0000", "").let { w -> Regex("[A-Za-z]{3}").containsMatchIn(w) } && RAW.none(s::startsWith) }.onEach { seen++ }
                .filter { s ->
                    var n = 0
                    val shown = s.replace("\u0000", "7")
                    Regex("\u0000").replace(s) { "{${n++}}" }.let { k -> !table.has(k) && !table.has(k.removePrefix("‹  ").removeSuffix("  ›")) } && Lang.t(shown) == shown
                }.map { "${f.name}: ${it.replace("\u0000", "{}")}" }.toList()
        }
        assertTrue("only $seen texts found", seen > 1500)
        assertEquals("not in assets/lang (add them to all files)", emptyList<String>(), missing)
    }

    /** What the updater says after a check, on its card and about an install, whatever came out. */
    @Test fun whatTheUpdaterSaysIsTranslated() {
        val results = listOf(CheckResult.UpToDate, CheckResult.Downloaded("0.9.1"), CheckResult.AlreadyWaiting("0.9.1"), CheckResult.Available("0.9.1"),
            CheckResult.Failed("HTTP 500"), CheckResult.Refused("download damaged"), CheckResult.Cancelled)
        val phases = results.map(::checkingEnd) + listOf(InstallPhase.Checking, InstallPhase.Downloading(1, 2), InstallPhase.Verifying, InstallPhase.WaitingForPark(""),
            InstallPhase.WaitingForPark("CoastPlay is open"), InstallPhase.WaitingForYou, InstallPhase.ReadyToInstall, InstallPhase.Installing, InstallPhase.Done(""), InstallPhase.Failed(""))
        val said = results.flatMap { r -> listOf(afterCheckStatus(r, null, 15 * 60_000L), afterCheckStatus(null, r, 6 * 3_600_000L), coastCheckStatus(r)) } +
            phases.flatMap { p -> listOf(InstallKind.NOVA_APP, InstallKind.OTHER).map { InstallText.phaseLabel(p, it) } } +
            listOf(true, false).flatMap { ok -> listOf("own", "org.videolan.vlc").map { installResultText(it, "own", "VLC", ok, "declined") } } +
            listOf(30_000L, 90_000L, 600_000L, 4_000_000L).mapNotNull { InstallText.etaText(0, it, 1000.0) } + waitText(6 * 3_600_000L)
        for (t in Tongue.entries - Tongue.ENGLISH) {
            val table = load(t.code)
            assertEquals(t.code, emptyList<String>(), said.toSet().filter { Lang.t(it) == it && !table.has(it) })
        }
        load("de")
        assertEquals("Update-Prüfung fehlgeschlagen: HTTP 500. Nächster Versuch in etwa 6 Std.", Lang.t(afterCheckStatus(CheckResult.Failed("HTTP 500"), null, 6 * 3_600_000L)))
        // a name and what it is may be long, and no short pattern gets the line
        assertEquals("Fehlgeschlagen: Zip file is missing its central directory, 12 bytes", Lang.t("Failed: Zip file is missing its central directory, 12 bytes"))
        assertEquals("Fahrerdisplay folgt der Helligkeit", Lang.t("Driver display follows brightness"))
    }

    private companion object {
        /** The box's own registers and what a report holds: read by who helps, in English like the report. */
        val REPORTS = setOf("StatusScreen.kt", "DriveCheck.kt")
        /** The numbers of Road view's "Raw values" pane. */
        val RAW = listOf("Reads \u0000/s", "lanes \u0000")
        val CALL = Regex("""(?<![\w.])(Text|RowTitle|SettingStatus|SettingNote|SettingTitle|SettingSwitch|SettingLine|StockSetting|StockOption|StockLine|StockHeading|StockButton|SubTitle|section|row|Heading|MusicAction|Fact|Metric|Choice|ChoiceChip|Small|BigButton|Group|Dropped|DropButton|OptionSaid|Say|toast)\(\s*(?=")""")

        /** The string literals that are the first [most] arguments from [at] on; what is put into one is a \u0000. */
        fun texts(src: String, at: Int, most: Int): List<String> {
            val out = ArrayList<String>()
            var i = at
            while (out.size < most && src[i] == '"' && !src.startsWith("\"\"\"", i)) {
                val said = StringBuilder()
                while (true) {
                    i = literal(src, i, said)
                    val plus = Regex("""\s*\+\s*(?=")""").matchAt(src, i) ?: break
                    i = plus.range.last + 1
                }
                val end = Regex("""\s*([,)])\s*""").matchAt(src, i) ?: break       // more is added to it: no whole text
                out += said.toString()
                if (end.groupValues[1] == ")") break
                i = end.range.last + 1
            }
            return out
        }

        /** Reads the literal at [at] into [said]; where it ends. */
        fun literal(src: String, at: Int, said: StringBuilder): Int {
            var i = at + 1
            while (src[i] != '"') when {
                src[i] == '\\' && src[i + 1] == 'u' -> { said.append(src.substring(i + 2, i + 6).toInt(16).toChar()); i += 6 }
                src[i] == '\\' -> { said.append(when (src[i + 1]) { 'n' -> '\n'; 't' -> '\t'; else -> src[i + 1] }); i += 2 }
                src.startsWith("\${", i) -> {
                    said.append('\u0000'); i += 2
                    var open = 1
                    while (open > 0) when (src[i]) { '"' -> i = literal(src, i, StringBuilder()); '{' -> { open++; i++ }; '}' -> { open--; i++ }; else -> i++ }
                }
                src[i] == '$' && (src[i + 1].isLetter() || src[i + 1] == '_') -> { said.append('\u0000'); i++; while (src[i].isLetterOrDigit() || src[i] == '_') i++ }
                else -> said.append(src[i++])
            }
            return i + 1
        }
    }
}
