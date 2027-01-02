package org.oceanlive.nova.ui

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.car.ArchiveFormat
import org.oceanlive.nova.car.CarHealth
import org.oceanlive.nova.car.EnergyBackup
import org.oceanlive.nova.icc.*
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.update.CheckResult
import org.oceanlive.nova.update.InstallKind
import org.oceanlive.nova.update.InstallPhase
import org.oceanlive.nova.update.InstallText
import org.oceanlive.nova.update.afterCheckStatus
import org.oceanlive.nova.update.checkingEnd
import org.oceanlive.nova.update.coastCheckStatus
import org.oceanlive.nova.update.installResultText
import org.oceanlive.nova.update.updateTargetName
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

    /** What the energy history says after a backup, a restore or a clear, and the buttons for them. */
    @Test fun whatTheEnergyHistorySaysIsTranslated() {
        fun src(n: String) = File("src/main/java/org/oceanlive/nova/$n.kt").readText()
        val said = listOf("car/EnergyBackup", "car/TripLog", "ui/EnergyFiles").flatMap { f ->
            Regex("""(?:status\.value = |job\(|EnergyLink\((?:if \(expanded\) "[^"]+" else )?)"([^"]+[^" ])"""").findAll(src(f)).map { it.groupValues[1] } } +
            listOf("Hide energy backups", EnergyBackup.verified("Jan 2, 2027, 8:00:00 AM", 0), EnergyBackup.verified("Jan 2, 2027, 8:00:00 AM", 3),
                "Monthly and annual trends", "Annual", "Show earlier periods", "Measured charges", "2 of 3 priced", "First recorded charge Jan 2, 2027",
                ArchiveFormat.otherCurrency(null, "CAD", true)!!, ArchiveFormat.otherCurrency("USD", "CAD", true)!!)
        assertTrue("only ${said.size} found", said.size > 22)
        for (t in Tongue.entries - Tongue.ENGLISH) { load(t.code); assertEquals(t.code, emptyList<String>(), said.filter { Lang.t(it) == it }) }
        load("de")
        assertEquals("Sicherung geprüft · Jan 2 · 3 beschädigte Einträge ausgelassen", Lang.t(EnergyBackup.verified("Jan 2", 3)))
    }

    /**
     * What the climate, charging, camping, the cameras, the steering wheel, the car's Wi-Fi and CoastPlay's key say, whatever
     * came out. Read with a table whose every word is "жж": a word that is still in English has no text of its own in the files.
     */
    @Test fun whatTheCarsFeaturesSayIsTranslated() {
        val keys = File("src/main/assets/lang/de.json").readText().let(::JSONObject)
        val marked = JSONObject()
        for (k in keys.keys()) marked.put(k, k.split(Regex("(?=\\{\\d\\})|(?<=\\{\\d\\})")).joinToString("") { if (it.startsWith("{")) it else it.replace(Regex("[A-Za-z]"), "ж") })
        Lang.loadJson(marked.toString(), code = "de")
        val left = features().map { it to Lang.t(it).replace(OWN, "") }.filter { (_, said) -> Regex("[A-Za-z]{2}").containsMatchIn(said) }
        assertEquals("not in assets/lang (add it to all files)", emptyList<String>(), left.map { "${it.first} -> ${it.second}" })

        load("de")
        assertEquals("Offen: Kofferraum und Fenster hinten links", OpenParts.opened(listOf(OpenParts.Part.TRUNK, OpenParts.Part.REAR_LEFT), emptyMap()))
        // sentence after sentence; one that isn't in the table leaves all of it as it is
        assertEquals(Lang.t("Muted") + ". " + Lang.t("Chimes already at the lowest") + ".", Lang.t("Muted. Chimes already at the lowest."))
        assertEquals("Muted. Something else.", Lang.t("Muted. Something else."))
        // a text of two sentences is looked up as one before its sentences are
        assertEquals("Version 12 installiert, Version 11 läuft noch. Für die neue den Bildschirm neu starten", Lang.t("Version 12 installed, version 11 still runs. Restart the screen to use the new one"))
        load("ja")
        assertEquals(Lang.t("Muted") + "。" + Lang.t("Already muted") + "。", Lang.t("Muted. Already muted."))
        assertEquals("トランク、左後の窓とルーフ", OpenParts.names(listOf(OpenParts.Part.ROOF, OpenParts.Part.TRUNK, OpenParts.Part.REAR_LEFT)))
    }

    private fun features(): List<String> = buildList {
        val ok = GatedWrites.Readings(flashFlag = 0, gearSig = HeadUnit.GEARSIG_P, gearSigValid = GatedWrites.VALID, speedKmh = 0.0, speedValid = GatedWrites.VALID, headUnitGear = Gear.P, demo = false)
        val reasons = listOfNotNull(GatedWrites.flashReason(ok.copy(flashFlag = null)), GatedWrites.flashReason(ok.copy(flashFlag = 2)),
            GatedWrites.parkReason(ok.copy(gearSigValid = 7)), GatedWrites.parkReason(ok.copy(gearSig = null)), GatedWrites.parkReason(ok.copy(gearSig = 4)),
            GatedWrites.parkReason(ok.copy(headUnitGear = Gear.R)), GatedWrites.parkReason(ok.copy(gearSig = null, gearSigValid = null, headUnitGear = Gear.R)),
            GatedWrites.stationaryReason(ok.copy(speedKmh = null)), GatedWrites.stationaryReason(ok.copy(speedKmh = 40.0)),
            GatedWrites.brakeReason(ok, null), GatedWrites.brakeReason(ok, 1), GatedWrites.brakeReason(ok.copy(parkingBrake = 2), 1),
            VhalBridge.NO_REPLY, VhalBridge.NO_RESPONSE, VhalBridge.NOT_AVAILABLE, CampingCarLogic.NOT_CONFIRMED)
        addAll(reasons)
        for (f in listOf(null, 1, 2, 3, 4, 8, 9, 12)) add(GatedWrites.feedbackText(f))

        // the climate
        for (p in listOf(AmpVolume.Plan.Send(11), AmpVolume.Plan.NotRead, AmpVolume.Plan.AtEnd(0), AmpVolume.Plan.AtEnd(40), AmpVolume.Plan.OutOfRange(63))) add(AmpVolume.note(p))
        for (why in reasons.take(4)) { add("MAX A/C: $why; press again to put the climate back"); add("Fan: $why"); add("MAX A/C: $why. Tap again to put your climate back") }
        add("Your climate is back. The fan was off, it is at ${MaxAc.LOWEST_FAN} now. The seat heat can't be read: check it")
        val seats = mapOf(AutoSeatHeat.Seat.DRIVER to AutoSeatHeat.SeatState(level = 2, managed = true), AutoSeatHeat.Seat.PASSENGER to AutoSeatHeat.SeatState(level = 1, managed = true, overridden = true),
            AutoSeatHeat.Seat.WHEEL to AutoSeatHeat.SeatState(level = 1, managed = true))
        add(AutoSeatHeat.statusText(AutoSeatHeat.State())!!)
        add(AutoSeatHeat.statusText(AutoSeatHeat.State(phase = AutoSeatHeat.Phase.ACTIVE, seats = seats))!!)
        for (why in listOf("switched off", "finished (you took over)", "finished: stepped down to off", "5 °C outside, not below 4 °C: seats left alone",
            "2 °C outside, but nothing to warm: driver seat (you changed it), passenger seat (nobody detected), wheel (not read as off)", "warming driver seat, passenger seat, no step-down"))
            add(AutoSeatHeat.statusText(AutoSeatHeat.State(phase = AutoSeatHeat.Phase.DONE, why = why))!!)
        for (phase in ClimateAutoOnStart.Phase.entries) for (front in listOf(true, false)) for (panel in listOf(true, false)) for (late in listOf(true, false))
            (ClimateAutoOnStart.decide(phase, ClimateAutoOnStart.Seen(parked = true, fiskerInFront = front, notice = null, panel = panel, menuButton = false, auto = null, takenOver = false), true, late, 9)
                as? ClimateAutoOnStart.Act.Stop)?.let { add(it.why) }
        add((ClimateAutoOnStart.startCheck(true, false, true, true, "a", "b", 0) as ClimateAutoOnStart.StartCheck.Skip).why!!)
        add((ClimateAutoOnStart.startCheck(true, true, false, true, "a", "b", Long.MAX_VALUE) as ClimateAutoOnStart.StartCheck.Skip).why!!)
        add((ClimateAutoOnStart.startCheck(true, true, true, false, "a", "b", 0) as ClimateAutoOnStart.StartCheck.Skip).why!!)
        for (o in CarProfilePlanner.Outcome.entries) add(CarProfilePlanner.ItemResult(ClimateControl.Control.FAN, o, "reads 3, wanted 4").said)
        add("Applied \"7\" for key fob 2: nothing to do")
        add("\"7\" not applied for key fob 2: Left alone: the windshield defrost is on")
        add("72° · AUTO · A/C · Fan 3 · Vents · Driver seat heat 2 · key fob 1 (auto in Park)")
        val vents = StockClimate.Vent.entries.joinToString { it.label.lowercase() }
        for (said in listOf("closed $vents, opened as before", "closed $vents, opened as before; somebody else moved $vents", "nothing sent", "none of them says it is open, nothing sent", "the car didn't take it"))
            add("Last time: $said")

        // charging
        for (s in listOf(null, ChargeStartStop.State(null, null, null, null), ChargeStartStop.State(7.2, 2, 2, 1), ChargeStartStop.State(0.0, null, null, null), ChargeStartStop.State(0.0, 1, 1, 0), ChargeStartStop.State(0.0, 0, 0, 0)))
            for (a in ChargeStartStop.Action.entries) { if (s != null) ChargeStartStop.notApplicable(a, s)?.let { add(it) }; add(ChargeStartStop.stateText(s)) }
        for (a in ChargeStartStop.Action.entries) for (yes in listOf(true, false)) for (released in listOf(true, false)) {
            add(ChargeStartStop.outcomeText(a, ChargeStartStop.Outcome.Sent(yes, released, null, emptyList())))
            add(ChargeStartStop.outcomeText(a, ChargeStartStop.Outcome.WriteFailed("the car's bridge refused the press", released)))
        }
        val limit = ChargeTire.Target.LIMIT
        for (o in listOf(ChargeTire.Outcome.Confirmed(80), ChargeTire.Outcome.NotConfirmed(80, 85, true), ChargeTire.Outcome.NotConfirmed(80, 85, false), ChargeTire.Outcome.WriteFailed("the car's bridge refused 85 %")))
            add(ChargeTire.outcomeText(limit, o))
        for (s in listOf(ChargeTire.Step.NotRead, ChargeTire.Step.AtEnd(100), ChargeTire.Step.Unsupported(83))) add(ChargeTire.stepText(limit, s)!!)
        ChargeStartStop.disabledWhy(false, false)?.let { add(it) }; ChargeTire.rateDisabledWhy(false, false)?.let { add(it) }

        // camping and dog mode
        for ((before, after) in listOf(null to null, 40 to 10, 40 to 40)) add(CampingCarLogic.footwellText(before, after))
        for (applied in listOf(null, 1)) for (code in listOf(null, 1, 2)) add("${CampingPart.PARKING_BRAKE.label}: ${CampingCarLogic.parkingBrakeText(code, applied)}")
        for (ms in listOf(0L, 20 * 60_000L, 80 * 60_000L)) { add(DogModeLogic.elapsed(ms)); add(CampingModeLogic.chipText(ms, 3, 71.0)) }
        for (why in listOf(CampingModeLogic.ENDED_LOW_SOC, CampingModeLogic.ENDED_LOW_12V, CampingModeLogic.ENDED_NO_GEAR, CampingModeLogic.ENDED_BRIDGE, CampingModeLogic.ENDED_MAX_HOURS, CampingModeLogic.ENDED_POWER_DOWN,
            CampingModeLogic.ENDED_RESTARTED, CampingModeLogic.ENDED_CAR_OFF, CampingModeLogic.ENDED_GUARD_FAILED)) for (limited in listOf(true, false)) add(CampingModeLogic.endNotice(why, limited)!!)
        add(CampingModeLogic.mayStart(true, Gear.P, false, false, true, 15.0, 13.0, 20)!!)
        addAll(CampingModeLogic.agreementText(true).split("\n\n") + CampingModeLogic.agreementText(false).split("\n\n"))
        for (show in WorkshopPromptLogic.Show.entries) for (now in listOf(0L, 90_000L)) add(WorkshopPromptLogic.text(WorkshopPromptLogic.State(show), now))
        // (put together in icc/CampingCar.kt, which needs the car)
        for (why in reasons) {
            add("Not kept on: $why. ${CampingCar.CAN_POWER_DOWN}"); add("The car left Workshop Mode ($why). ${CampingCar.CAN_POWER_DOWN}"); add("A/C not changed: $why")
            add("Not muted ($why). Chimes not changed ($why). Alerts already at the lowest. ${CampingCarLogic.SOUND_NOTE}.")
            add("Interior lamp timer not changed ($why). Ambient lighting didn't go off ($why).")
        }
        add("Muted. Chimes volume can't be read, left alone. Alerts volume can't be read, left alone. ${CampingCarLogic.SOUND_NOTE}.")
        add("Interior lamps on the shortest timer. Ambient lighting at its lowest.")
        add("Chimes set to 0 (no reading back; not confirmed on this car yet). Alerts reads 3, asked for 0 (not confirmed on this car yet).")

        // the cameras
        val about = Watched.About.entries.map { it.words } + DriveGuard.UNREAD
        for (w in about) {
            add("The camera closed: $w. ${DriveGuard.STAYS_SHUT}")
            add("Last signal, left: closed, $w")
            add("${DrivingCameras.TITLE} turned itself off at 52 km/h (32 mph): $w while the left camera was open. Turn it on again in Park.")
            add("Above 14 km/h (9 mph) the cameras stay shut for now: since the last picture, $w. They open again when it reads as before, or when you turn this off and on again in Park.")
        }
        for (w in Watched.FAULTS) { add("The camera closed: ${DriveGuard.sinceParked(w)}."); for (s in SideCamera.Side.entries) DriveGuard.wentBack(w, s).let { add(it.page!!); add("${DrivingCameras.TITLE} turned itself off: ${it.line}. Turn it on again in Park.") } }
        for (v in listOf(null, 52.0)) for (e in listOf(DriveGuard.byTheCar(v), DriveGuard.notSent(v))) { add(e.page!!); add("Last signal, right: closed, ${e.line}") }
        add(DriveGuard.UNGUARDED.page!!)
        add(TurnCameraText.NEW); for (d in listOf(true, false)) { add(TurnCameraText.what(d)); add(camerasLine(d) + ".") }

        // the steering wheel, the car's Wi-Fi, CoastPlay's key, the screen
        for (e in RecallResult.entries) add(e.line)
        for (e in SteeringAdjust.End.entries) for (off in listOf(true, false)) add(SteeringAdjust.outcomeText(SteeringAdjust.Outcome.Ended(e, 1, off)))
        for (g in PositionGroup.entries) add(g.label); for (a in PositionAxis.entries) add(a.label)
        for (s in listOf(null, 1, 2)) add(CarWifi.words(s))
        for ((n, p) in listOf("" to "", "n".repeat(40) to "", "a\n" to "", "a" to "b", "a" to "b".repeat(70))) add(CarWifi.check(n, p)!!)
        for (r in reasons) add("Not now: $r.")
        for (gear in listOf(true, false)) for (only in listOf(true, false)) for (can in listOf(true, false)) for (no in listOf(true, false)) for (back in listOf(true, false))
            add(CoastPlaySwap.whyNotUp(CoastPlaySwap.KeyState(gear, back, only, false, can, no)))
        for (o in ScreenRotation.Orientation.entries) { add(ScreenRotation.doneNote(o, true)); add(ScreenRotation.doneNote(o, false)); add(ScreenRotation.timeoutNote(o, null, null)); add(ScreenRotation.timeoutNote(o, o, true)); add(ScreenRotation.timeoutNote(o, o, false)) }

        // what is open, and the car's health
        val p = OpenParts.Part.entries
        for (one in p) for (far in listOf(null, .4f, 1f)) { val much = if (far == null) emptyMap() else mapOf(one to far); add(OpenParts.opened(listOf(one), much)); add(OpenParts.stillOpen(listOf(one), much)) }
        add(OpenParts.opened(p, p.associateWith { .4f })); add(OpenParts.stillOpen(p)); add(OpenParts.stillOpen(listOf(OpenParts.Part.SMALL_LEFT, OpenParts.Part.SMALL_RIGHT)))
        add(OpenParts.opened(listOf(OpenParts.Part.SMALL_LEFT, OpenParts.Part.SMALL_RIGHT), mapOf(OpenParts.Part.SMALL_LEFT to .4f, OpenParts.Part.SMALL_RIGHT to 1f)))
        add(OpenParts.words(OpenParts.Now(maybe = p, read = true))!!); add(OpenParts.words(OpenParts.Now(closed = p.toSet() - OpenParts.Part.ROOF, read = true))!!)
        for (c in CarHealth.Check.entries) {
            add(HealthText.summary(CarHealth.Result(found = listOf(c)))); add(HealthText.summary(CarHealth.Result(found = listOf(c, c, c))))
            add(CarHealth.unclear(CarHealth.Result(unclear = listOf(c)))!!); add(CarHealth.note(CarHealth.Result(unclear = listOf(c)))!!)
        }
        add(CarHealth.unclear(CarHealth.Result(unclear = CarHealth.Check.entries))!!)

        // the box's firmware
        for (t in listOf("supervisor", "card", "nrf", "nrf-nova", "nrf-light").map(::updateTargetName)) addAll(listOf("Installing $t 1.2…", "Downloading $t…", "Downloading $t 1.2…", "$t 1.2 ready to install",
            "$t updated", "$t update failed: the download isn't the right firmware image. Trying again in ${waitText(3_600_000)}."))
    }

    private companion object {
        /** What stays as it is in every language: units and the car's own names. */
        val OWN = Regex("""km/h|mph|kW|°[CF]""")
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
