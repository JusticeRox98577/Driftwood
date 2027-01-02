package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.icc.HeadUnit
import org.oceanlive.nova.icc.LowTire
import org.oceanlive.nova.icc.LowTire.Wheel
import org.oceanlive.nova.icc.OpenParts
import org.oceanlive.nova.icc.OpenParts.Part

/** Home's one line (ui/HomeNow.kt), and the tires' words (ui/OpenCar.kt). */
class HomeNowTest {
    private fun pick(open: List<Part> = emptyList(), wheels: List<Wheel> = emptyList(), tires: String? = "–", parked: Boolean = true, moving: Boolean = false, meant: Boolean = false,
                     charge: ChargeWords.Doing? = null, time: String? = null, note: String? = null, weak12: Boolean = false) =
        HomeNow.pick(OpenParts.Now(open = open, read = true), wheels, tires, parked, moving, meant, charge, time, note, weak12)?.text

    @Test fun nothingToSayNoLine() {
        assertNull(pick()); assertNull(HomeNow.pick(null, emptyList(), null, false, false, false, null, null, null))
        for (d in ChargeWords.Doing.entries) if (d != ChargeWords.Doing.CHARGING && d != ChargeWords.Doing.FINISHED && d != ChargeWords.Doing.ERROR) assertNull("$d", pick(charge = d, time = "7:40"))
        assertNull("no time from the car, no line", pick(charge = ChargeWords.Doing.CHARGING))
    }

    @Test fun oneAtATimeTheMostUrgentFirst() {
        val open = listOf(Part.REAR_LEFT); val wheels = listOf(Wheel.REAR_LEFT); val c = ChargeWords.Doing.CHARGING
        assertEquals("Rear left tire: check it", pick(open, wheels, charge = c, time = "7:40", note = "The left low beam doesn't work"))
        assertEquals("The left low beam doesn't work", pick(open, charge = c, time = "7:40", note = "The left low beam doesn't work"))
        assertEquals("Rear left window open", pick(open, charge = c, time = "7:40")); assertEquals("Charging done at 7:40", pick(charge = c, time = "7:40"))
        assertEquals("Charging is finished", pick(charge = ChargeWords.Doing.FINISHED)); assertEquals("Charging error. Connect the cable again", pick(open, charge = ChargeWords.Doing.ERROR))
        assertEquals("Check the tires", pick(tires = TireText.CHECK))
        assertEquals(HomeNow.About.entries.sortedByDescending { it.urgent }, HomeNow.About.entries.toList())
    }

    @Test fun onTheRoadOnlyWhatMustBeShut() {
        assertNull("a window is open because somebody opened it", pick(listOf(Part.REAR_LEFT, Part.ROOF), parked = false, moving = true))
        assertEquals("Trunk open", pick(listOf(Part.TRUNK, Part.REAR_LEFT), parked = false, moving = true))
        assertEquals("Rear left door open", pick(listOf(Part.REAR_LEFT_DOOR), listOf(Wheel.REAR_LEFT), parked = false, moving = true))
        // in Park doors open and close; the trunk is worth a word
        assertNull(pick(listOf(Part.REAR_LEFT_DOOR))); assertEquals("Trunk open", pick(listOf(Part.TRUNK, Part.DRIVER_DOOR)))
        assertNull("camping or dog mode", pick(listOf(Part.REAR_LEFT), meant = true)); assertNull("the gear isn't known", pick(listOf(Part.REAR_LEFT, Part.TRUNK), parked = false))
        assertNull(pick(note = "x", parked = false, moving = true))
    }

    /** The 12 V battery's card stands on Home as it did: only what is more urgent takes its place. */
    @Test fun besideThe12VCard() {
        assertNull(pick(listOf(Part.REAR_LEFT), weak12 = true)); assertNull(pick(charge = ChargeWords.Doing.CHARGING, time = "7:40", weak12 = true))
        // a tire's warning may stay on for weeks: it stands over that card, and never in its place
        assertEquals("Rear left tire: check it", pick(wheels = listOf(Wheel.REAR_LEFT), weak12 = true))
        assertEquals("only what must be shut on the road", listOf(HomeNow.About.DOOR), HomeNow.About.entries.filter { it.hides12 })
    }

    /** After an update one line says so, in Park and after everything else, once for each version, and never after a first install. */
    @Test fun whatIsNewIsSaidOnce() {
        fun news(parked: Boolean = true, open: List<Part> = emptyList(), weak12: Boolean = false) =
            HomeNow.pick(OpenParts.Now(open = open, read = true), emptyList(), "–", parked, !parked, false, null, null, null, weak12, news = "2.7.1")?.text
        assertEquals("Driftwood 2.7.1: what's new", news()); assertNull("not on the road", news(parked = false)); assertNull(news(weak12 = true))
        assertEquals("Trunk open", news(open = listOf(Part.TRUNK)))
        assertTrue("from a Driftwood that didn't have this line yet", WhatsNew.due(null, "2.7.1", updated = true)); assertTrue(WhatsNew.due("2.7.1", "2.8.0", updated = true))
        for (updated in listOf(true, false)) assertTrue("read, or driven with it", !WhatsNew.due("2.7.1", "2.7.1", updated))
        assertTrue("a first install", !WhatsNew.due(null, "2.7.1", updated = false))
    }

    /** Each beta is told of, also one of the same version, with its own note on top; a public build as ever. */
    @Test fun eachBetaIsToldOf() {
        assertEquals("2.7.1", WhatsNew.mark("2.7.1", 20701099, beta = false))
        val first = WhatsNew.mark("2.7.1", 20701100, beta = true); val second = WhatsNew.mark("2.7.1", 20701101, beta = true)
        assertTrue(WhatsNew.due("2.7.1", first, updated = true)); assertTrue(!WhatsNew.due(first, first, updated = true)); assertTrue(WhatsNew.due(first, second, updated = true))
        assertEquals("This is a beta.\n\n• a", WhatsNew.withBeta("This is a beta.", "• a")); assertEquals("• a", WhatsNew.withBeta(null, "• a")); assertNull(WhatsNew.withBeta(null, null))
    }

    @Test fun aTapLeadsWhereItBelongs() {
        for (a in HomeNow.About.entries - HomeNow.About.NEWS) { assertTrue("$a", HomeNow.opens(a, Tab.entries) in listOf(Tab.CAR, Tab.BATTERY)); assertNull("hidden pages", HomeNow.opens(a, listOf(Tab.HOME))) }
        assertNull("the news open right there", HomeNow.opens(HomeNow.About.NEWS, Tab.entries))
        assertEquals(Tab.BATTERY, HomeNow.opens(HomeNow.About.CHARGING, Tab.entries)); assertEquals(Tab.CAR, HomeNow.opens(HomeNow.About.TIRE, Tab.entries))
    }

    @Test fun theTiresInWords() {
        val dark = LowTire.Lamps(dark = true); val none = LowTire.Lamps(); val warn = mapOf(HeadUnit.TIRE_WARNING to 1.0); val quiet = mapOf(HeadUnit.TIRE_WARNING to 0.0)
        assertEquals("Rear left tire: check it", OpenTires.words(LowTire.Lamps(listOf(Wheel.REAR_LEFT)), warn, true))
        assertEquals("which one isn't said", TireText.CHECK, OpenTires.words(none, warn, true)); assertEquals(TireText.CHECK, OpenTires.words(LowTire.Lamps(warns = true), emptyMap(), true))
        assertEquals("No warning", OpenTires.words(dark, emptyMap(), true)); assertEquals("No warning", OpenTires.words(none, quiet, true))
        assertEquals("nobody said", "–", OpenTires.words(none, emptyMap(), true)); assertEquals("–", OpenTires.words(none, quiet, false))
        // where something measures them, a low one is meant too
        val kpa = mapOf(CarKeys.TIRE_FL to 283.0, CarKeys.TIRE_FR to 200.0, CarKeys.TIRE_RL to 280.0, CarKeys.TIRE_RR to 276.0)
        assertEquals(listOf(Wheel.FRONT_RIGHT), OpenTires.wheels(none, kpa)); assertEquals("Front right tire: check it", OpenTires.words(dark, kpa, true))
        assertEquals(TireText.OK, OpenTires.words(none, kpa + (CarKeys.TIRE_FR to 283.0), true))
    }

    /** Whatever comes from a reading nobody has compared with a car says so on Home, in every car but the owner's; what the car is known to say, or the driver set up, doesn't. */
    @Test fun aGuessSaysSo() {
        fun shown(vararg open: Part, wheels: List<Wheel> = emptyList()) = OpenShown(OpenParts.Now(open = open.toList(), read = true), wheels, "–")
        for ((what, about, s, job) in listOf(
            Quad(false, HomeNow.About.DOOR, shown(Part.TRUNK), false), Quad(false, HomeNow.About.OPEN, shown(Part.FRONT_LEFT, Part.REAR_LEFT), false), Quad(false, HomeNow.About.OPEN, shown(Part.FRONT_LEFT), false),
            Quad(true, HomeNow.About.TIRE, shown(wheels = listOf(Wheel.REAR_LEFT)), false), Quad(false, HomeNow.About.TIRE, shown(), false), Quad(true, HomeNow.About.HEALTH, shown(), false), Quad(false, HomeNow.About.HEALTH, shown(), true),
            Quad(true, HomeNow.About.CHARGED, shown(), false), Quad(true, HomeNow.About.CHARGING, shown(), false), Quad(true, HomeNow.About.CHARGE_ERROR, shown(), false))) assertEquals("$about", what, guessed(about, s, job))
        assertEquals("Trunk open (unconfirmed)", org.oceanlive.nova.OwnerPreview.guess("Trunk open", confirmed = false, owners = false))
        assertEquals("the owner's car is where it is compared", "Trunk open", org.oceanlive.nova.OwnerPreview.guess("Trunk open", confirmed = false, owners = true))
        assertEquals("Trunk open", org.oceanlive.nova.OwnerPreview.guess("Trunk open", confirmed = true, owners = false))
        val charging = ChargeNow(ChargeWords.Doing.CHARGING, "", null, time = "7:40"); val told = org.oceanlive.nova.OwnerPreview.tellsGuess(org.oceanlive.nova.icc.ChargeCodes.CONFIRMED)
        assertEquals(told, chargeGuess(charging) != null); assertEquals(told, chargeGuess(ChargeNow(ChargeWords.Doing.ERROR, "", null)) != null)
        assertEquals("the measured power alone is no guess", null, chargeGuess(ChargeNow(ChargeWords.Doing.CHARGING, "", null)))
    }
    private data class Quad(val guess: Boolean, val about: HomeNow.About, val shown: OpenShown, val job: Boolean)

    /** The Car page's words. */
    @Test fun theCarPagesFacts() {
        val sig = mapOf(CarKeys.LOCKED to 1.0, HeadUnit.TIRE_WARNING to 1.0)
        val shown = OpenShown(OpenParts.Now(open = listOf(Part.TRUNK), read = true), listOf(Wheel.FRONT_LEFT), "Front left tire: check it")
        assertEquals(listOf("Locked", "Trunk open", "Front left tire: check it"), StockCarFacts.of(sig, shown).map { it.second })
        // which wheel is meant is as much of a guess here as on Home, in every build but the owner's
        fun marked(s: String) = org.oceanlive.nova.OwnerPreview.guess(s, OpenParts.WHEELS_CONFIRMED)
        assertEquals(marked("Tires"), StockCarFacts.of(sig, shown).last().first); assertEquals("Tires", StockCarFacts.of(sig, OpenShown(OpenParts.Now(), emptyList(), "No warning")).last().first)
        assertEquals(marked("Front left tire: check it"), shown.wheelWords); assertNull(OpenShown(OpenParts.Now(), emptyList(), TireText.CHECK).wheelWords)
        assertEquals(". Trunk open. " + marked("Front left tire: check it"), shown.spoken); assertEquals("", OpenShown(OpenParts.Now(), emptyList(), "–").spoken)
    }

    /** A round the car hasn't renewed says when it was. */
    @Test fun anOldRoundOfTheHealthPage() {
        val at = java.util.GregorianCalendar(2026, 11, 24, 8, 39).timeInMillis
        val r = org.oceanlive.nova.car.HealthWatch.Round(org.oceanlive.nova.car.CarHealth.Result(quiet = 20), at)
        assertEquals(". Read just now", HealthText.readAt(r, at + 60_000)); assertEquals(". Read at 08:39", HealthText.readAt(r, at + 3 * 3_600_000L)); assertEquals("", HealthText.readAt(null, at))
        assertEquals("21,340 mi", HealthText.odometer(21_340 * 1.609344, org.oceanlive.nova.cluster.Units.MI)); assertEquals("–", HealthText.odometer(null, org.oceanlive.nova.cluster.Units.KM))
        val two = org.oceanlive.nova.car.CarHealth.Result(listOf(org.oceanlive.nova.car.CarHealth.Check.BRAKE_PADS, org.oceanlive.nova.car.CarHealth.Check.PLATE), 18)
        assertEquals("The brake pads are worn, and 1 more", HealthText.summary(two)); assertEquals("Not read yet", HealthText.summary(null)); assertEquals("Nothing found", HealthText.summary(r.result))
        assertEquals("One thing isn't clear yet", HealthText.summary(org.oceanlive.nova.car.CarHealth.Result(quiet = 19, unclear = listOf(org.oceanlive.nova.car.CarHealth.Check.BRAKE_PADS))))
    }

    /** "Look again" says that it looks, and what came of it. */
    @Test fun lookingAgain() {
        val at = java.util.GregorianCalendar(2026, 11, 24, 8, 39).timeInMillis
        val r = org.oceanlive.nova.car.HealthWatch.Round(org.oceanlive.nova.car.CarHealth.Result(quiet = 20), at)
        val asked = org.oceanlive.nova.car.HealthWatch.Asked.LOOKING; val none = org.oceanlive.nova.car.HealthWatch.Asked.NO_ANSWER
        assertEquals(HealthText.Look.LOOKING, HealthText.look(asked, true)); assertEquals(HealthText.Look.LOOKING, HealthText.look(asked, null)); assertEquals(HealthText.Look.NO_ANSWER, HealthText.look(none, true)); assertEquals(HealthText.Look.ANSWERED, HealthText.look(null, true))
        for (a in listOf(asked, none, null)) assertEquals("no way to the car", HealthText.Look.NO_WAY, HealthText.look(a, false))
        assertEquals("Looking…", HealthText.headline(r.result, HealthText.Look.LOOKING)); assertEquals("Nothing found", HealthText.headline(r.result, HealthText.Look.ANSWERED))
        val worn = org.oceanlive.nova.car.CarHealth.Result(listOf(org.oceanlive.nova.car.CarHealth.Check.BRAKE_PADS), 19)
        for (l in HealthText.Look.entries) { assertEquals("what is wrong stays", "One thing to look at", HealthText.headline(worn, l)); if (l != HealthText.Look.ANSWERED) assertTrue("nobody answered now", "Nothing found" != HealthText.headline(r.result, l)) }
        assertEquals("Looking…", HealthText.line(r.copy(result = worn), HealthText.Look.LOOKING, at)); assertTrue(HealthText.line(r, HealthText.Look.ANSWERED, at).endsWith("key's battery. Read just now"))
        assertTrue(HealthText.line(null, HealthText.Look.NO_ANSWER, at).endsWith("Try again in a moment")); assertTrue("Last read at 08:39" in HealthText.line(r, HealthText.Look.NO_ANSWER, at + 3_600_000))
        assertEquals("Driftwood can't reach the car's own readings now", HealthText.line(null, HealthText.Look.NO_WAY, at)); assertTrue(HealthText.line(r, HealthText.Look.NO_WAY, at).endsWith("Last read at 08:39"))
    }

    /** The driver's door is where the wheel is. */
    @Test fun sidesOnThePicture() {
        assertTrue(OpenShapes.left(Part.DRIVER_DOOR, rhd = false)); assertTrue(OpenShapes.left(Part.PASSENGER_DOOR, rhd = true))
        assertTrue(!OpenShapes.left(Part.DRIVER_DOOR, rhd = true) && !OpenShapes.left(Part.PASSENGER_DOOR, rhd = false))
        for (r in listOf(true, false)) { assertTrue(OpenShapes.left(Part.REAR_LEFT_DOOR, r)); assertTrue(!OpenShapes.left(Part.REAR_RIGHT_DOOR, r)) }
        for ((p, at) in OpenShapes.GLASS) for (v in at) assertTrue("$p", v in 0f..1f)
    }

    /** A translation of the notes that hasn't this version yet doesn't leave its drivers without any. */
    @Test fun notesInEnglishWhereTheTranslationLags() {
        val own = "2.13.1\n• b"; val english = "2.25.0\n• new\n\n2.13.1\n• a"
        assertEquals(listOf("• new", "• b", "• new", null), listOf(WhatsNew.notes(own, english, "2.25.0"), WhatsNew.notes(own, english, "2.13.1"), WhatsNew.notes(null, english, "2.25.0"), WhatsNew.notes(own, english, "9.9.9")))
    }
}
