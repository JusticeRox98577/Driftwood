package org.oceanlive.nova.voice

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oceanlive.nova.icc.ClimateActions
import org.oceanlive.nova.icc.ClimateControl.Control
import org.oceanlive.nova.icc.ClimateControl.Temp
import org.oceanlive.nova.icc.ClimateProgram
import org.oceanlive.nova.icc.StockClimate
import org.oceanlive.nova.icc.StockClimate.Vent
import org.oceanlive.nova.icc.VhalBridge
import org.oceanlive.nova.icc.VhalProps
import org.oceanlive.nova.voice.ClimateAction.*
import org.oceanlive.nova.voice.ClimatePlan.Now
import org.oceanlive.nova.voice.ClimatePlan.Step
import org.oceanlive.nova.voice.VoiceIntent.Climate

/** What a climate command sends and says, by what the car read just before; then the whole way to a pretend car. */
class ClimatePlanTest {
    private val on = Now(on = Control.entries.filter { it.toggle }.associateWith { true }, fan = 3, driverC = 21.0, passengerC = 24.0, linked = false, airflow = 1)
    private val off = on.copy(on = on.on.mapValues { false })
    private fun plan(c: Climate, now: Now = on, f: Boolean = true, rhd: Boolean = false, power: Boolean = false, maxOn: Boolean = false) = ClimatePlan.of(c, now, f, rhd, power, maxOn)

    @Test fun degreesAsTheyWereSaid() {
        assertEquals(ClimatePlan.Plan(listOf(Step.Temp(Temp.DRIVER, 21.0)), "70 degrees."), plan(Climate(TEMPERATURE, 70.0)))
        assertEquals(ClimatePlan.Plan(listOf(Step.Temp(Temp.DRIVER, 21.5)), "21.5 degrees."), plan(Climate(TEMPERATURE, 21.5)))
        assertEquals(ClimatePlan.Plan(listOf(Step.Temp(Temp.PASSENGER, 22.0)), "72 degrees for the passenger."), plan(Climate(TEMPERATURE, 72.0, ClimateSide.PASSENGER)))
        // both sides when they are linked, or asked for
        for (c in listOf(Climate(TEMPERATURE, 70.0, ClimateSide.BOTH) to on, Climate(TEMPERATURE, 70.0) to on.copy(linked = true), Climate(TEMPERATURE, 70.0, ClimateSide.PASSENGER) to on.copy(linked = true)))
            assertEquals(listOf(Step.Temp(Temp.DRIVER, 21.0), Step.Temp(Temp.PASSENGER, 21.0)), plan(c.first, c.second).steps)
        // every whole degree °F comes back as itself on the car's half degrees
        for (f in 64..90) { val c = ClimatePlan.celsius(f.toDouble())!!; assertEquals(f.toLong(), Math.round(c * 9 / 5 + 32)); assertTrue(c in 18.0..32.0 && c * 2 % 1.0 == 0.0) }
        for (n in listOf(17.5, 33.0, 63.0, 91.0, 0.0, 100.0, 40.0)) plan(Climate(TEMPERATURE, n)).let { assertTrue("$n", it.steps.isEmpty()); assertTrue(it.say.startsWith("I can set")) }
        assertEquals("70 degrees. The fan is off.", plan(Climate(TEMPERATURE, 70.0), on.copy(fan = 0)).say)
    }

    @Test fun warmerAndCooler() {
        // 21.0 °C is 70 °F
        assertEquals("72 degrees.", plan(Climate(WARMER)).say); assertEquals("71 degrees.", plan(Climate(WARMER, 1.0)).say); assertEquals("67 degrees.", plan(Climate(COOLER, 3.0)).say)
        assertEquals("22 degrees.", plan(Climate(WARMER), f = false).say); assertEquals("19 degrees.", plan(Climate(COOLER, 2.0), f = false).say)
        assertEquals(listOf(Step.Temp(Temp.PASSENGER, 23.0)), plan(Climate(COOLER, side = ClimateSide.PASSENGER), f = false).steps)
        assertEquals(ClimatePlan.Plan(emptyList(), "That's the warmest I can set."), plan(Climate(WARMER), on.copy(driverC = 32.5)))
        assertEquals(ClimatePlan.Plan(emptyList(), "That's the coolest I can set."), plan(Climate(COOLER), on.copy(driverC = 18.0)))
        assertEquals("the last bit of the way", listOf(Step.Temp(Temp.DRIVER, 32.0)), plan(Climate(WARMER, 5.0), on.copy(driverC = 31.5)).steps)
    }

    /** The two programs of ten minutes: started once, ended once, and said so when there is nothing to do. */
    @Test fun programs() {
        for ((a, k) in mapOf(WARM_ME_UP to ClimateProgram.Kind.WARM, CLEAR_WINDOWS to ClimateProgram.Kind.CLEAR)) {
            val runs = ClimateProgram.State(k)
            fun of(v: Double, s: ClimateProgram.State?) = ClimatePlan.of(Climate(a, v), on, fahrenheit = true, rhd = false, power = false, maxOn = false, running = s)
            assertEquals(listOf(Step.Program(k, true)), of(1.0, null).steps); assertEquals(ClimatePlan.Plan(listOf(Step.Program(k, false)), "Your climate is back."), of(0.0, runs))
            // it runs, but the climate was switched off meanwhile: that does nothing for anybody
            assertEquals(listOf(Step.Program(k, true)), ClimatePlan.of(Climate(a, 1.0), on.copy(fan = 0), fahrenheit = true, rhd = false, power = false, maxOn = false, running = runs).steps)
            for ((v, s) in listOf(1.0 to runs, 0.0 to null, 0.0 to ClimateProgram.State(ClimateProgram.Kind.entries.first { it != k }))) assertTrue(of(v, s).steps.isEmpty())
        }
        assertEquals("ok", ClimatePlan.program(VhalBridge.Result.Ok("Warming"), "ok")); assertEquals("Both defrosts are on already.", ClimatePlan.program(VhalBridge.Result.Err("Both defrosts are on already"), "ok"))
        assertEquals(ClimatePlan.NOT_READ, ClimatePlan.program(VhalBridge.Result.Err(ClimateProgram.NOT_READ), "ok"))
    }

    /** A key that goes back and forth: only when it was read, and stands the other way. */
    @Test fun keysThatSwitchBackAndForth() {
        for ((a, k) in mapOf(AC to Control.AC, AUTO to Control.AUTO, RECIRC to Control.RECIRC, FRONT_DEFROST to Control.FRONT_DEFROST, REAR_DEFROST to Control.REAR_DEFROST, WHEEL_HEAT to Control.WHEEL_HEAT)) {
            assertEquals(listOf(Step.Press(k, false)), plan(Climate(a, 1.0), off).steps); assertEquals(listOf(Step.Press(k, true)), plan(Climate(a, 0.0), on).steps)
            for ((want, now) in listOf(1.0 to on, 0.0 to off)) plan(Climate(a, want), now).let { assertTrue("$a", it.steps.isEmpty()); assertTrue(it.say.endsWith("already.")) }
            for (want in listOf(0.0, 1.0)) assertEquals("$a not read", ClimatePlan.Plan(emptyList(), ClimatePlan.NOT_READ), plan(Climate(a, want), on.copy(on = on.on - k)))
        }
        assertEquals("The A/C is on.", plan(Climate(AC, 1.0), off).say)
    }

    @Test fun nothingReadNothingGuessed() {
        for (c in listOf(Climate(WARMER), Climate(COOLER, 2.0), Climate(FAN_UP), Climate(FAN_DOWN), Climate(FAN), Climate(AC, 0.0), Climate(FRONT_DEFROST, 1.0)))
            assertEquals("$c", ClimatePlan.Plan(emptyList(), ClimatePlan.NOT_READ), plan(c, Now()))
        // a level says all by itself
        assertEquals(listOf(Step.Fan(3)), plan(Climate(FAN, 3.0), Now()).steps); assertEquals(1, plan(Climate(TEMPERATURE, 70.0), Now()).steps.size)
    }

    @Test fun fan() {
        assertEquals("Fan 4.", plan(Climate(FAN_UP)).say); assertEquals(listOf(Step.Fan(2)), plan(Climate(FAN_DOWN)).steps)
        for ((c, now) in listOf(Climate(FAN_UP) to on.copy(fan = 7), Climate(FAN_DOWN) to on.copy(fan = 1), Climate(FAN_DOWN) to on.copy(fan = 0), Climate(FAN, 0.0) to on, Climate(FAN, 8.0) to on, Climate(FAN, 2.5) to on, Climate(FAN) to on))
            assertTrue("$c", plan(c, now).steps.isEmpty())
        assertEquals("The fan goes from 1 to 7.", plan(Climate(FAN, 12.0)).say)
        assertEquals(listOf(Step.Fan(1)), plan(Climate(FAN_UP), on.copy(fan = 0)).steps); assertEquals(listOf(Step.Fan(2)), plan(Climate(FAN), on.copy(fan = 0)).steps)
    }

    @Test fun seatsAirAndPower() {
        assertEquals(ClimatePlan.Plan(listOf(Step.Seat(true, 3)), "Your seat heat is on high."), plan(Climate(SEAT, 3.0)))
        assertEquals(ClimatePlan.Plan(listOf(Step.Seat(true, 0), Step.Seat(false, 0)), "Both seats' heat is off."), plan(Climate(SEAT, 0.0, ClimateSide.BOTH)))
        assertEquals(listOf(Step.Air(3)), plan(Climate(AIR, 3.0)).steps)
        // the whole climate on or off: only where that may be tried
        for (v in listOf(0.0, 1.0)) { assertEquals(ClimatePlan.Plan(emptyList(), ClimatePlan.NO_POWER), plan(Climate(POWER, v))); assertEquals(listOf(Step.Power(v == 1.0)), plan(Climate(POWER, v), power = true).steps) }
        assertEquals(listOf(Step.MaxAc), plan(Climate(MAX_AC, 1.0)).steps); assertTrue(plan(Climate(MAX_AC, 1.0), maxOn = true).steps.isEmpty()); assertEquals(listOf(Step.MaxAc), plan(Climate(MAX_AC, 0.0), maxOn = true).steps)
    }

    /** At the driver: the two vents either side of the wheel, each turned in and a little up; the other two on a right-hand-drive car. */
    @Test fun ventsAtMe() {
        fun places(c: Climate, rhd: Boolean = false) = plan(c, rhd = rhd).steps.map { it as Step.Point }.associate { it.vent to (it.x to it.y) }
        val x = ClimatePlan.AT_X; val y = ClimatePlan.AT_Y
        assertTrue("to the right, and up", x in 20..90 && y in -90..-20)
        assertEquals(mapOf(Vent.LEFT to (x to y), Vent.MID_LEFT to (-x to y)), places(Climate(VENTS_AT)))
        assertEquals(mapOf(Vent.RIGHT to (-x to y), Vent.MID_RIGHT to (x to y)), places(Climate(VENTS_AT), rhd = true))
        assertEquals(places(Climate(VENTS_AT), rhd = true), places(Climate(VENTS_AT, side = ClimateSide.PASSENGER)))
        assertEquals(Vent.entries.toSet(), places(Climate(VENTS_AT, side = ClimateSide.BOTH)).keys)
        val away = places(Climate(VENTS_AWAY)); assertTrue(away.getValue(Vent.LEFT).first < 0 && away.getValue(Vent.MID_LEFT).first > 0)
        assertTrue(places(Climate(VENTS_CENTER, side = ClimateSide.BOTH)).values.all { it == 0 to 0 })
        assertEquals(Vent.entries.map { Step.Close(it) }.toSet(), plan(Climate(VENTS_CLOSE, side = ClimateSide.BOTH)).steps.toSet())
        // no air comes out of them now: it says so
        assertTrue(plan(Climate(VENTS_AT), on.copy(airflow = 3)).say.contains("air to my face")); assertEquals("The vents are moved toward you.", plan(Climate(VENTS_AT)).say)
    }

    /** Short, plain, and one sentence says what was done. */
    @Test fun words() {
        for (a in ClimateAction.entries) for (v in listOf(null, 0.0, 1.0, 70.0)) for (now in listOf(on, off, Now())) {
            val say = plan(Climate(a, v), now, power = true).say
            assertTrue("$a $v: $say", say.length in 4..90 && say.endsWith(".") && (say.first().isUpperCase() || say.first().isDigit()))
        }
        for (m in listOf(VhalBridge.NOT_AVAILABLE, VhalBridge.NO_REPLY, "refused: value 9 not allowed", "not now, the car is saving its battery", "refused: ${VhalBridge.FLASHING}")) ClimatePlan.failed(m).let { assertTrue(it, it.length in 10..90 && "ERR" !in it && "refused" !in it) }
    }
}

/** The same with a pretend car behind the bridge: what really goes out. */
class ClimateByVoiceTest {
    /** The ten minutes are over and the climate is off: asked for again, the windows are cleared, not only talked about. */
    @Test fun clearsTheWindowsAgain() {
        values["FISKER_BUS1_BCM_REDEFRSTHEATGCMD"] = "0"; values["FISKER_BUS1_ECC_CIRCSTS"] = "0"; values["FISKER_BUS1_ECC_WINDSPDSTS"] = "0"; values["FISKER_BUS1_ECC_ICCSYSSWTCMDFB"] = "2"
        val clockWas = org.oceanlive.nova.icc.ClimatePrograms.clock; val napWas = org.oceanlive.nova.icc.ClimatePrograms.nap
        org.oceanlive.nova.icc.ClimatePrograms.clock = { clock }; org.oceanlive.nova.icc.ClimatePrograms.nap = { clock += it }
        val waits = org.oceanlive.nova.icc.ClimateProgram.State(org.oceanlive.nova.icc.ClimateProgram.Kind.CLEAR, mapOf(org.oceanlive.nova.icc.ClimateProgram.Part.FRONT to 0.0), mapOf(org.oceanlive.nova.icc.ClimateProgram.Part.FRONT to 1.0), since = clock - 700_000, due = true)
        try {
            org.oceanlive.nova.icc.ClimatePrograms.setForPreview(waits)
            assertEquals("That isn't running.", say("stop clearing the windows")); assertTrue(sent.isEmpty())
            say("clear the windows")
            assertEquals(listOf(marker, "SETI ${id("ICC_MAXFRNTDEFRSTSET")} 1"), sent.take(2))
        } finally { org.oceanlive.nova.icc.ClimatePrograms.setForPreview(org.oceanlive.nova.icc.ClimateProgram.State()); org.oceanlive.nova.icc.ClimatePrograms.clock = clockWas; org.oceanlive.nova.icc.ClimatePrograms.nap = napWas }
    }

    private val sent = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val values = java.util.concurrent.ConcurrentHashMap<String, String>()
    private var up = true
    private var clock = 1_000_000L
    private val was = StockClimate.clock

    private fun id(name: String) = VhalProps.byName.getValue("FISKER_BUS1_$name").id
    private fun reply(line: String): String {
        val p = line.split(' ')
        return if (p[0].startsWith("GET")) VhalProps.byId[p[1].toInt()]?.name?.let { values[it] }?.let { "OK $it" } ?: "ERR not available" else { sent += line; "OK" }
    }

    @Before fun car() {
        VhalBridge.resetForTest()
        VhalBridge.transport = VhalBridge.Transport { l -> if (up) reply(l) else throw java.net.ConnectException("refused") }
        VhalBridge.now = { clock }; VhalBridge.sleep = { clock += it }
        StockClimate.clock = { java.lang.System.nanoTime() / 1_000_000 }
        ClimateActions.resetSeatsForTest()
        for ((n, v) in mapOf("ECC_ACSTS" to "0", "ECC_AUTOSTS" to "1", "ECC_MAXFRNTDEFRST" to "0", "ECC_WINDSPDSTS" to "3", "ECC_DRVRTSETSTS" to "21.0", "ECC_PASSTSETSTS" to "21.0", "ECC_SYNCSTS" to "0", "ECC_DRVRAIROUTLMOD" to "1"))
            values["FISKER_BUS1_$n"] = v
    }

    @After fun over() { StockClimate.clock = was; StockClimate.setForPreview(null); VhalBridge.resetForTest() }

    private fun say(text: String) = ClimateByVoice.run(VoiceCommands.parse(text) as Climate, fahrenheit = true, rhd = false)
    private val marker = "SETI ${id("ICC_ECCSYSSWTCMD")} 1"

    @Test fun whatGoesOut() {
        assertEquals("70 degrees.", say("set it to seventy")); assertEquals(listOf("SETF ${id("ICC_DRVRTSET")} 21.0"), sent.toList()); sent.clear()
        assertEquals("Fan 5.", say("fan to five")); assertEquals(listOf(marker, "SETI ${id("ICC_AIRVOLSET")} 5"), sent.toList()); sent.clear()
        assertEquals("The A/C is on.", say("ac on")); assertEquals(listOf(marker, "SETI ${id("ICC_ACSWTREQ")} 1"), sent.toList()); sent.clear()
        // the car's own code for the warmest is 1
        assertEquals("Your seat heat is on high.", say("warm up my seat")); assertEquals(listOf(marker, "SETI ${id("ICC_DRVRSEATHEATGREQ")} 1"), sent.toList()); sent.clear()
        assertEquals("Auto is on already.", say("climate on auto")); assertTrue(sent.isEmpty())
    }

    @Test fun ventsGoOutOnceEach() {
        assertEquals("The vents are moved toward you.", say("point the vents at me"))
        assertEquals(listOf("SETI ${id("ICC_LEOUTLUPDWNMOTACTVCMD")} 4", "SETI ${id("ICC_LEOUTLLERIMOTACTVCMD")} 9", "SETI ${id("ICC_MIDLEOUTLUPDWNMOTACTVCMD")} 4", "SETI ${id("ICC_MIDLEOUTLLERIMOTACTVCMD")} 3"), sent.toList())
    }

    /** Not read, no bridge, the demo car, the car saving its battery, and a car that doesn't report its climate's switch: nothing goes out, and the answer says so. */
    @Test fun nothingGoesOut() {
        values.remove("FISKER_BUS1_ECC_ACSTS")
        assertEquals(ClimatePlan.NOT_READ, say("ac on"))
        StockClimate.setForPreview(null, offers = StockClimate.Offers.FIRST.copy(power = false)); assertEquals(ClimatePlan.NO_POWER, say("climate off")); StockClimate.setForPreview(null)
        values["FISKER_BUS1_BCM_APPLIANCECLSLVL"] = "3"
        assertTrue(say("warm up my seat").contains("saving its battery"))
        VhalBridge.demo = { true }
        assertEquals(ClimatePlan.DEMO, say("set it to seventy"))
        VhalBridge.demo = { false }; up = false; VhalBridge.recheck()
        assertEquals(ClimatePlan.NO_CAR, say("set it to seventy"))
        assertTrue("$sent", sent.isEmpty())
    }

    /** The whole climate is only said to be off once the car's own reading shows it. */
    @Test fun theWholeClimate() {
        val status = "FISKER_BUS1_ECC_ICCSYSSWTCMDFB"; StockClimate.followMs = 5
        try {
            values[status] = "1"; assertEquals(ClimatePlan.NOT_SHOWN, say("climate off")); assertEquals("SETI ${id("ICC_ECCSYSSWTCMD")} 2", sent.last())
            values.remove(status); assertEquals(ClimatePlan.NOT_SHOWN, say("climate off"))
            values[status] = "2"; assertEquals("The climate is off.", say("climate off"))
            values[status] = "1"; assertEquals("The climate is on.", say("climate on")); assertEquals(marker, sent.last())
        } finally { StockClimate.followMs = 500 }
    }

    /** Only what the climate page's own keys send, whatever is said. */
    @Test fun onlyTheClimatesOwnCommands() {
        val allowed = (Control.entries.map { it.prop } + Temp.entries.map { it.prop } + org.oceanlive.nova.icc.ClimateControl.VentControl.entries.flatMap { listOf(it.upDown, it.leftRight) } + org.oceanlive.nova.icc.ClimateControl.MARKER)
            .map { VhalProps.byName.getValue(it).id }.toSet()
        for (c in ClimateWords.COMMANDS) (VoiceCommands.parse(c) as? Climate)?.takeIf { it.action !in setOf(POWER, MAX_AC, WARM_ME_UP, CLEAR_WINDOWS) }?.let { ClimateByVoice.run(it, fahrenheit = true, rhd = false) }
        assertTrue(sent.size > 30)
        for (s in sent) assertTrue(s, s.split(' ')[1].toInt() in allowed)
    }
}
