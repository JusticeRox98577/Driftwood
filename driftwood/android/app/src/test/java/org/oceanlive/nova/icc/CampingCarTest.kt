package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oceanlive.nova.link.Gear
import java.io.File

/** Camping mode's optional parts (icc/CampingCar.kt) against a pretend car, and the pure logic beside them. */
class CampingCarTest {
    private val L = CampingCarLogic
    private val W = VhalBridge.WriteRules
    private lateinit var fake: FakeCar
    private val logged = mutableListOf<String>()
    private var saved = CampingBefore()
    private val savedAll = mutableListOf<CampingBefore>()
    private var running = true
    /** The pretend car follows what it is sent (false: it takes the write but nothing changes). */
    private var follows = true
    /** The record can be saved (false: a full or broken disk). */
    private var saves = true

    private val mute = "FISKER_BUS1_ICC_MUTECTRL"; private val chime = "FISKER_BUS1_ICC_CHIMEVOLSET"
    private val alert = "FISKER_BUS1_ICC_ALERTVOLSET"; private val lamp = "FISKER_BUS1_ICC_INTRLAMPTISET"
    private val open = "FISKER_BUS1_ICC_ATMLAMPOPENCMD"; private val bri = "FISKER_BUS1_ICC_SETATMLAMPBRI"
    private val acReq = "FISKER_BUS1_ICC_ACSWTREQ"; private val recircReq = "FISKER_BUS1_ICC_ECCINTEXTCIRCREQ"
    private val workshop = GatedWrites.Target.WORKSHOP_MODE.propName; private val kl15 = GatedWrites.Target.KL15_PREVENT.propName

    @Before fun setUp() {
        fake = FakeCar().install()
        with(fake.values) {
            put(W.MUTE_STATUS, "0"); put(W.CHIME_VOLUME_STATUS, "12"); put(W.ALERT_VOLUME_STATUS, "20")
            put(W.LAMP_TIMER_STATUS, "3"); put(W.AMBIENT_STATUS, "1"); put(W.AMBIENT_BRI_STATUS, "7")
            put(CampingCar.AC, "0"); put(CampingCar.CIRCULATION, "1"); put(DogModeLogic.CLIMATE_ON, "1"); put(CampingCar.FRONT_DEFROST, "0")
            put(CampingCar.FOOTWELL, "40"); put(CampingCar.PARKING_BRAKE, "2")
        }
        fake.onSet = { name, v ->
            if (follows) with(fake.values) {
                fun flip(k: String) = put(k, if (get(k) == "1") "0" else "1")
                when (name) {
                    mute -> put(W.MUTE_STATUS, v)
                    chime -> put(W.CHIME_VOLUME_STATUS, v)
                    alert -> put(W.ALERT_VOLUME_STATUS, v)
                    lamp -> put(W.LAMP_TIMER_STATUS, "${v.toInt() - 1}")
                    open -> { put(W.AMBIENT_STATUS, v); put(CampingCar.FOOTWELL, if (v == "1") "40" else "5") }
                    bri -> put(W.AMBIENT_BRI_STATUS, v)
                    acReq -> flip(CampingCar.AC)
                    recircReq -> flip(CampingCar.CIRCULATION)
                    workshop -> put(GatedWrites.WORKSHOP_FEEDBACK, if (v == "1") "9" else "1")
                }
            }
        }
    }

    @After fun tearDown() = fake.uninstall()

    private fun car(loaded: CampingBefore = CampingBefore()) = CampingCar(loaded,
        save = { if (saves) { saved = it; savedAll += it }; saves }, now = { fake.clock }, sleep = { fake.clock += it }, log = { logged += it })

    /** The writes sent since the last call, as "MUTECTRL=1" (without the climate marker). */
    private fun writes(): List<String> = fake.sets.mapNotNull { l ->
        val p = l.split(' ')
        val n = VhalProps.byId.getValue(p[1].toInt()).name
        if (n == "FISKER_BUS1_ICC_ECCSYSSWTCMD") null else "${n.removePrefix("FISKER_BUS1_ICC_")}=${p[2]}"
    }.also { fake.sent.clear() }

    private fun none() = CampingOptions(keepOn = false, screenOff = false, lightsOff = false, quiet = false, freshAir = false, dryMinutes = 0)
    private fun CampingCar.go(o: CampingOptions, token: GatedWrites.Token? = GatedWrites.confirm("test"), agreed: Boolean = true, v12: Boolean = true) =
        apply(o, agreed, token, v12) { running }
    private fun CampingCar.said(p: CampingPart) = snapshot()[p]?.text.orEmpty()

    // ---- the options ----

    @Test fun defaultsAndRanges() {
        val d = CampingOptions()
        assertTrue("the screen goes dark by default", d.screenOff)
        assertFalse(d.keepOn); assertFalse(d.quiet); assertFalse(d.lightsOff)
        assertEquals(0, d.dryMinutes); assertEquals(10, d.maxHours); assertTrue(d.freshAir)
        assertEquals(1, L.maxHours(0)); assertEquals(24, L.maxHours(99)); assertEquals(6, L.maxHours(6))
        assertEquals(0, L.dryMinutes(7)); assertEquals(20, L.dryMinutes(20))
    }

    @Test fun nothingChosenWritesNothing() {
        val c = car()
        c.go(none()); c.tick(none(), 0)
        assertTrue(writes().isEmpty()); assertFalse(c.pending)
        assertTrue(c.putBack("end", ownerAwake = true)); assertTrue(writes().isEmpty())
    }

    // ---- 1: keep the car on ----

    @Test fun keepsTheCarOnWithWorkshopModeThenTurnsItOff() {
        val c = car()
        c.go(none().copy(keepOn = true))
        assertEquals(listOf("WORKSHOPMODE=1", "KL15PWROFFPREVFLAG=2"), writes())
        assertTrue(saved.workshop)
        assertEquals(CampingCar.KEPT_ON, c.said(CampingPart.KEEP_ON))
        assertTrue(savedAll.first().workshop); assertTrue(savedAll.first().powerOff)
        assertTrue(c.putBack("the car left Park", ownerAwake = true))
        assertEquals("the power-off prevention's own clear is never sent", listOf("WORKSHOPMODE=2"), writes())
        assertTrue(saved.isEmpty); assertFalse(c.pending)
        assertTrue("the car still reads the power-off prevention: not forgotten", saved.powerOff)
        // a new start isn't held up by it, and it goes once the car reads it gone
        fake.values[kl15] = "1"
        c.powerOffCheck()
        assertEquals(CampingBefore(), saved)
    }

    @Test fun thePowerOffPreventionThatEndsWithWorkshopModeIsForgotten() {
        val old = fake.onSet
        fake.onSet = { n, v -> old(n, v); if (n == workshop && v == "2") fake.values[kl15] = "0" }
        val c = car()
        c.go(none().copy(keepOn = true))
        assertTrue(c.putBack("end", ownerAwake = true))
        assertEquals(CampingBefore(), saved)
        // never asked for: nothing to look at
        fake.uninstall(); setUp(); fake.values[GatedWrites.WORKSHOP_AVAILABLE] = "0"
        car().go(none().copy(keepOn = true))
        assertEquals(CampingBefore(), saved)
    }

    @Test fun theRecordIsSavedBeforeWorkshopModeIsAsked() {
        var atWrite: CampingBefore? = null
        val old = fake.onSet
        fake.onSet = { n, v -> if (n == workshop && v == "1") atWrite = saved; old(n, v) }
        car().go(none().copy(keepOn = true))
        assertTrue(atWrite!!.workshop)
    }

    @Test fun workshopModeOffInAnyGear() {
        val c = car()
        c.go(none().copy(keepOn = true)); writes()
        VhalBridge.gear = { Gear.D }
        fake.values[GatedWrites.SPEED] = "12.0"
        assertTrue(c.putBack("the car left Park", ownerAwake = true))
        assertEquals(listOf("WORKSHOPMODE=2"), writes())
    }

    /** Demo switched on, and the update flag unread: everything Driftwood changed still goes back. */
    @Test fun everythingGoesBackInDemoAndWithTheUpdateFlagUnread() {
        val c = car()
        c.go(CampingOptions(keepOn = true, quiet = true, lightsOff = true, freshAir = false)); writes()
        VhalBridge.useCarFlashFlag()
        fake.values.remove(GatedWrites.FLASH_FLAG)
        VhalBridge.demo = { true }; VhalBridge.gear = { null }
        assertTrue(c.putBack("the car left Park", ownerAwake = true))
        assertEquals(listOf("MUTECTRL=0", "ALERTVOLSET=20", "CHIMEVOLSET=12", "WORKSHOPMODE=2", "INTRLAMPTISET=4", "SETATMLAMPBRI=7", "ATMLAMPOPENCMD=1"), writes())
        assertTrue(saved.isEmpty)
        // and nothing else gets through in Demo, not even the same values again
        assertTrue(VhalBridge.writeAmbient(7) is VhalBridge.Result.Err)
        assertTrue(VhalBridge.writeProp(VhalProps.byName.getValue(chime), "12") is VhalBridge.Result.Err)
    }

    /** An update being installed holds the way back up, but nothing is forgotten. */
    @Test fun anUpdateDelaysTheWayBack() {
        val c = car()
        c.go(none().copy(keepOn = true, quiet = true)); writes()
        fake.values[GatedWrites.FLASH_FLAG] = "1"; VhalBridge.useCarFlashFlag()
        assertFalse(c.putBack("end", ownerAwake = true))
        assertTrue(writes().isEmpty()); assertTrue(saved.workshop); assertTrue(saved.mute); assertEquals(20, saved.alert)
        fake.values[GatedWrites.FLASH_FLAG] = "0"; fake.clock += 10_000
        assertTrue(c.putBack("end", ownerAwake = true)); assertTrue(saved.isEmpty)
    }

    @Test fun keepOnRefusals() {
        fun refused(why: String, set: () -> Unit = {}, agreed: Boolean = true, v12: Boolean = true,
                    token: () -> GatedWrites.Token? = { GatedWrites.confirm("t") }) {
            fake.uninstall(); setUp(); set()
            val c = car()
            c.go(none().copy(keepOn = true), token(), agreed, v12)
            assertTrue("$why: nothing sent: ${fake.sets}", writes().isEmpty())
            assertFalse(why, c.pending); assertFalse(why, saved.powerOff)
            assertTrue(c.said(CampingPart.KEEP_ON), c.said(CampingPart.KEEP_ON).startsWith("Not kept on") && why in c.said(CampingPart.KEEP_ON))
            assertTrue(why, c.snapshot().getValue(CampingPart.KEEP_ON).warn)
        }
        refused("doesn't offer", { fake.values[GatedWrites.WORKSHOP_AVAILABLE] = "1" })
        refused("needs a tap", token = { null })
        refused("needs your confirmation", token = { GatedWrites.tap("start") })       // a Start tap alone
        refused("too old", { fake.clock += 60_000 }, token = { GatedWrites.Token("old", 1_000_000L, confirmed = true) })
        refused("agree", agreed = false)
        refused("12 V battery", v12 = false)                                          // the 12 V can't be watched
        refused("owner's build", { GatedWrites.ownerBuild = { false } })
        refused("locked", { GatedWrites.benchTested = false })                        // until its bench test
        refused("locked", { GatedWrites.epbApplied = null })
        refused("parking brake isn't on", { fake.values[GatedWrites.PARKING_BRAKE] = "1" })
        refused("can't read the parking brake", { fake.values.remove(GatedWrites.PARKING_BRAKE) })
        refused("gear signal isn't valid", { fake.values[GatedWrites.GEAR_SIG_VLD] = "0" })
        refused("gear readings disagree", { VhalBridge.gear = { Gear.D } })
        refused("moving", { fake.values[GatedWrites.SPEED] = "3.0" })
    }

    @Test fun workshopModeThatNeverComesUpIsTurnedOffAgain() {
        follows = false
        val c = car()
        c.go(none().copy(keepOn = true))
        val w = writes()
        assertEquals("WORKSHOPMODE=1", w.first())
        assertTrue("WORKSHOPMODE=2" in w); assertFalse("KL15PWROFFPREVFLAG=2" in w)
        assertFalse(c.pending)
        assertTrue(c.said(CampingPart.KEEP_ON).contains(CampingCar.CAN_POWER_DOWN))
    }

    @Test fun theCarLeavingWorkshopModeWarnsOnceAndIsCleanedUp() {
        val c = car(); val o = none().copy(keepOn = true)
        c.go(o); writes()
        assertNull(c.tick(o, 5_000))
        fake.values[GatedWrites.WORKSHOP_FEEDBACK] = "1"
        assertNull("one odd reading", c.tick(o, 10_000))
        assertNotNull(c.tick(o, 15_000))
        assertEquals(listOf("WORKSHOPMODE=2"), writes())
        assertTrue(c.said(CampingPart.KEEP_ON).contains(CampingCar.CAN_POWER_DOWN))
        assertFalse(c.pending)
        assertNull(c.tick(o, 20_000))
    }

    /** It left, but its off isn't confirmed (it reads Active again): said as it is, and tried again at every check. */
    @Test fun anUnconfirmedOffIsSaidAndTriedAgain() {
        val c = car(); val o = none().copy(keepOn = true)
        c.go(o); writes()
        fake.values[GatedWrites.WORKSHOP_FEEDBACK] = "1"
        c.tick(o, 5_000)
        follows = false
        val old = fake.onSet
        fake.onSet = { n, v -> old(n, v); if (n == workshop) fake.values[GatedWrites.WORKSHOP_FEEDBACK] = "9" }
        assertTrue(c.tick(o, 10_000)!!.contains(CampingCar.MAY_BE_ON))
        assertTrue(c.said(CampingPart.KEEP_ON).contains(CampingCar.MAY_BE_ON)); assertTrue(saved.workshop)
        writes(); fake.clock += 5_000
        c.tick(o, 15_000)
        assertEquals("tried again although it reads Active", listOf("WORKSHOPMODE=2"), writes())
        assertFalse("never called kept on", c.said(CampingPart.KEEP_ON) == CampingCar.KEPT_ON)
        fake.onSet = old; follows = true; fake.clock += 5_000
        c.tick(o, 20_000)
        assertFalse(c.pending); assertTrue(c.said(CampingPart.KEEP_ON).contains(CampingCar.CAN_POWER_DOWN))
    }

    @Test fun workshopModeThatCantBeReadAnyMoreIsSaidOnce() {
        val c = car(); val o = none().copy(keepOn = true)
        c.go(o); writes()
        fake.values.remove(GatedWrites.WORKSHOP_FEEDBACK)
        val warned = (1..6).mapNotNull { fake.clock += 5_000; c.tick(o, it * 5_000L) }
        assertEquals(listOf(CampingCar.CANT_TELL), warned)
        assertTrue(c.snapshot().getValue(CampingPart.KEEP_ON).warn); assertTrue(writes().isEmpty())
        fake.values[GatedWrites.WORKSHOP_FEEDBACK] = "9"
        c.tick(o, 60_000)
        assertEquals(CampingCar.KEPT_ON, c.said(CampingPart.KEEP_ON))
    }

    /** Fisker ignores the feedback for 2.3 s: a reading that turns off only for a moment isn't believed. */
    @Test fun theOffNeedsTwoReadingsAfterFiskersIgnoreTime() {
        val c = car()
        c.go(none().copy(keepOn = true)); writes()
        val t0 = fake.clock
        assertTrue(c.putBack("end", ownerAwake = true))
        assertTrue(fake.clock - t0 >= GatedWrites.FEEDBACK_IGNORE_MS + CampingCar.READBACK_MS)
    }

    /** The bridge gone at the end: nothing is forgotten, and the next try turns it off. */
    @Test fun aLostBridgeKeepsTheRecordUntilItIsBack() {
        val c = car()
        c.go(none().copy(keepOn = true, quiet = true)); writes()
        val real = VhalBridge.transport
        VhalBridge.transport = VhalBridge.Transport { throw java.io.IOException("gone") }
        fake.clock += 600_000
        assertFalse(c.putBack("Driftwood lost its connection to the car", ownerAwake = false))
        assertTrue(saved.workshop); assertTrue(saved.mute); assertEquals(12, saved.chime)
        VhalBridge.transport = real
        fake.clock += 600_000
        assertTrue(c.putBack("Driftwood lost its connection to the car", ownerAwake = false))
        val w = writes()
        assertTrue(w.containsAll(listOf("MUTECTRL=0", "ALERTVOLSET=20", "CHIMEVOLSET=12", "WORKSHOPMODE=2")))
        assertTrue(saved.isEmpty)
    }

    /** Workshop Mode is never called off on the strength of a write alone: the car has to read it off. */
    @Test fun workshopModeStillActiveIsSentAgain() {
        val c = car()
        c.go(none().copy(keepOn = true)); writes()
        follows = false                                              // the 2 changes nothing
        assertFalse(c.putBack("end", ownerAwake = true))
        assertTrue(saved.workshop)
        fake.clock += 10_000; writes()
        assertFalse(c.putBack("end", ownerAwake = true))
        assertTrue("WORKSHOPMODE=2" in writes())
        follows = true; fake.clock += 10_000
        assertTrue(c.putBack("end", ownerAwake = true)); assertTrue(saved.isEmpty)
    }

    // ---- 3: lights ----

    @Test fun lightsOffAndBack() {
        val c = car(); val o = none().copy(lightsOff = true)
        c.go(o)
        assertEquals(listOf("ATMLAMPOPENCMD=0", "INTRLAMPTISET=1"), writes())
        assertEquals(7, saved.ambient); assertEquals(4, saved.lampTimer)
        assertTrue(c.holdsAmbient)
        assertTrue(c.said(CampingPart.FOOTWELL).contains("Dropped from 40 to 5"))
        assertTrue(c.said(CampingPart.FOOTWELL).contains(L.NOT_CONFIRMED))
        assertTrue(c.putBack("end", ownerAwake = true))
        assertEquals(listOf("INTRLAMPTISET=4", "SETATMLAMPBRI=7", "ATMLAMPOPENCMD=1"), writes())
        assertFalse(c.holdsAmbient)
        assertEquals("3", fake.values[W.LAMP_TIMER_STATUS]); assertEquals("7", fake.values[W.AMBIENT_BRI_STATUS])
    }

    @Test fun ambientThatStaysOnGetsTheLowestBrightness() {
        val old = fake.onSet
        fake.onSet = { n, v -> old(n, v); if (n == open) fake.values[W.AMBIENT_STATUS] = "1" }
        val c = car()
        c.go(none().copy(lightsOff = true))
        assertEquals(listOf("ATMLAMPOPENCMD=0", "SETATMLAMPBRI=0", "INTRLAMPTISET=1"), writes())
        assertEquals(7, saved.ambient)
        assertTrue(c.said(CampingPart.LIGHTS).contains("lowest"))
        assertTrue(c.putBack("end", ownerAwake = true))
        assertTrue("SETATMLAMPBRI=7" in writes())
    }

    @Test fun lightsThatAreOffOrUnreadAreLeftAlone() {
        fake.values[W.AMBIENT_STATUS] = "0"; fake.values[W.LAMP_TIMER_STATUS] = "0"
        val c = car()
        c.go(none().copy(lightsOff = true))
        assertTrue(writes().isEmpty()); assertFalse(c.pending)
        assertTrue(c.putBack("end", ownerAwake = true)); assertFalse(c.holdsAmbient)
        for (v in listOf(null, "9")) {
            if (v == null) { fake.values.remove(W.AMBIENT_STATUS); fake.values.remove(W.LAMP_TIMER_STATUS) }
            else { fake.values[W.AMBIENT_STATUS] = "1"; fake.values[W.AMBIENT_BRI_STATUS] = "99"; fake.values[W.LAMP_TIMER_STATUS] = v }
            val d = car()
            d.go(none().copy(lightsOff = true))
            assertTrue("$v", writes().isEmpty()); assertFalse(d.pending)
        }
    }

    @Test fun ambientComingBackOnIsSwitchedOffAFewTimes() {
        val c = car(); val o = none().copy(lightsOff = true)
        c.go(o); writes()
        for (i in 1..6) { fake.values[W.AMBIENT_STATUS] = "1"; fake.clock += 5_000; c.tick(o, i * 5_000L) }
        assertEquals(CampingCar.AMBIENT_RETRIES, writes().count { it == "ATMLAMPOPENCMD=0" })
    }

    @Test fun footwellWords() {
        assertTrue(L.footwellText(40, 40).startsWith("Didn't drop"))
        assertTrue(L.footwellText(null, 3).contains("doesn't report"))
    }

    @Test fun lampTimerEncodingIsFiskers() {
        assertEquals(listOf(1, 2, 3, 4, 5), (0..4).map { L.lampRequest(it) })
        assertNull(L.lampRequest(5)); assertNull(L.lampRequest(-1)); assertNull(L.lampRequest(null))
    }

    // ---- 4: sounds ----

    @Test fun quietAndBack() {
        val c = car()
        c.go(none().copy(quiet = true))
        assertEquals(listOf("MUTECTRL=1", "CHIMEVOLSET=0", "ALERTVOLSET=0"), writes())
        assertEquals(CampingBefore(mute = true, chime = 12, alert = 20), saved)
        assertTrue(c.said(CampingPart.SOUND).contains("Muted")); assertTrue(c.said(CampingPart.SOUND).contains("Chimes 12 to 0"))
        assertTrue(c.said(CampingPart.SOUND).contains(L.SOUND_NOTE))
        assertTrue(c.putBack("end", ownerAwake = true))
        assertEquals("the driver's sounds come back", listOf("MUTECTRL=0", "ALERTVOLSET=20", "CHIMEVOLSET=12"), writes())
        assertEquals("12", fake.values[W.CHIME_VOLUME_STATUS]); assertEquals("20", fake.values[W.ALERT_VOLUME_STATUS])
        assertTrue(saved.isEmpty)
    }

    /** Leaving Park must give the car its sounds back; nothing else may be written there. */
    @Test fun soundsComeBackOutOfParkButOnlyTheOldValues() {
        val c = car()
        c.go(none().copy(quiet = true)); writes()
        VhalBridge.gear = { Gear.D }
        fun prop(n: String) = VhalProps.byName.getValue(n)
        assertTrue(VhalBridge.writeProp(prop(chime), "5") is VhalBridge.Result.Err)
        assertTrue(VhalBridge.writeProp(prop(mute), "1") is VhalBridge.Result.Err)
        assertTrue(c.putBack("the car left Park", ownerAwake = true))
        assertEquals(listOf("MUTECTRL=0", "ALERTVOLSET=20", "CHIMEVOLSET=12"), writes())
        // and once they are back, not even those
        assertTrue(VhalBridge.writeProp(prop(chime), "12") is VhalBridge.Result.Err)
    }

    @Test fun soundsThatAreQuietOrUnreadAreLeftAlone() {
        fake.values[W.MUTE_STATUS] = "1"; fake.values[W.CHIME_VOLUME_STATUS] = "0"; fake.values.remove(W.ALERT_VOLUME_STATUS)
        val c = car()
        c.go(none().copy(quiet = true))
        assertTrue(writes().isEmpty()); assertFalse(c.pending)
        fake.values[W.ALERT_VOLUME_STATUS] = "77"                      // outside the amplifier's scale: couldn't be put back
        c.go(none().copy(quiet = true))
        assertTrue(writes().isEmpty()); assertFalse(c.pending)
    }

    @Test fun aSoundWriteTheCarIgnoresSaysNotConfirmed() {
        follows = false
        val c = car()
        c.go(none().copy(quiet = true))
        assertTrue(c.said(CampingPart.SOUND).contains(L.NOT_CONFIRMED))
        assertEquals("still put back", 12, saved.chime)
        writes(); assertTrue("the car reads the old values", c.putBack("end", ownerAwake = true))
        assertTrue("CHIMEVOLSET=12" in writes()); assertTrue(saved.isEmpty)
    }

    /** The driver's chimes and alerts are only forgotten once the car reads them back; until then they may still be sent. */
    @Test fun soundsThatDontComeBackStayOnTheRecordAndArmed() {
        val c = car()
        c.go(none().copy(quiet = true)); writes()
        follows = false; VhalBridge.gear = { Gear.D }
        assertFalse(c.putBack("the car left Park", ownerAwake = true))
        assertEquals(CampingBefore(mute = true, chime = 12, alert = 20), saved)
        assertEquals("sent, and once more", 2, writes().count { it == "CHIMEVOLSET=12" })
        val left = L.notBack(c.before)!!
        for (w in listOf("mute", "chimes", "alerts", "before you drive")) assertTrue(w, w in left)
        // the same instance, later, still driving
        fake.clock += 5_000
        assertFalse(c.putBack("the car left Park", ownerAwake = true)); assertTrue("CHIMEVOLSET=12" in writes())
        // and after a restart of Driftwood
        VhalBridge.armRestore(chime, null); VhalBridge.armRestore(alert, null); VhalBridge.armRestore(mute, null)
        val d = car(CampingBefore.decode(saved.encode()))
        follows = true
        assertTrue(d.putBack("Driftwood restarted", ownerAwake = false, climate = false, workshop = false))
        assertEquals("12", fake.values[W.CHIME_VOLUME_STATUS]); assertEquals("0", fake.values[W.MUTE_STATUS])
        assertTrue(saved.isEmpty); assertNull(L.notBack(saved))
        assertTrue("not armed any more", VhalBridge.writeProp(VhalProps.byName.getValue(chime), "12") is VhalBridge.Result.Err)
    }

    /** Only the reading is missing: it isn't sent again and again, and what somebody else set meanwhile is left alone. */
    @Test fun aMissingReadingIsWaitedForAndSomeoneElsesChangeIsKept() {
        val c = car()
        c.go(none().copy(quiet = true)); writes()
        fake.values.remove(W.CHIME_VOLUME_STATUS)
        val old = fake.onSet
        fake.onSet = { n, v -> if (n != chime && n != alert) old(n, v) }
        assertFalse(c.putBack("end", ownerAwake = true)); assertEquals(12, saved.chime); writes()
        fake.clock += 5_000
        assertFalse(c.putBack("end", ownerAwake = true))
        assertFalse("CHIMEVOLSET=12" in writes())
        // the owner sets the alerts himself; the chimes read right again
        fake.values[W.ALERT_VOLUME_STATUS] = "9"; fake.values[W.CHIME_VOLUME_STATUS] = "12"; fake.clock += 5_000
        assertTrue(c.putBack("end", ownerAwake = true))
        assertTrue(writes().isEmpty()); assertEquals("9", fake.values[W.ALERT_VOLUME_STATUS]); assertTrue(saved.isEmpty)
    }

    @Test fun ambientLightingIsOnlyForgottenOnceItReadsBack() {
        val c = car()
        c.go(none().copy(lightsOff = true)); writes()
        follows = false
        assertFalse(c.putBack("end", ownerAwake = true))
        assertEquals(7, saved.ambient); assertEquals(4, saved.lampTimer); assertTrue(c.holdsAmbient)
        follows = true; fake.clock += 5_000
        assertTrue(c.putBack("end", ownerAwake = true))
        assertEquals("7", fake.values[W.AMBIENT_BRI_STATUS]); assertEquals("1", fake.values[W.AMBIENT_STATUS]); assertFalse(c.holdsAmbient)
    }

    /** Hours later or after a restart: what somebody set meanwhile is read first and stays, in the first try already. */
    @Test fun theFirstTryAfterARestartLeavesSomeoneElsesValuesAlone() {
        car().go(CampingOptions(quiet = true, lightsOff = true)); writes()
        fake.values[W.CHIME_VOLUME_STATUS] = "9"; fake.values[W.LAMP_TIMER_STATUS] = "1"
        fake.values[W.AMBIENT_STATUS] = "1"; fake.values[W.AMBIENT_BRI_STATUS] = "3"
        val c = car(CampingBefore.decode(saved.encode()))
        assertTrue(c.putBack("Driftwood restarted", ownerAwake = false, climate = false))
        assertEquals("only what still reads camping mode's own value", listOf("MUTECTRL=0", "ALERTVOLSET=20"), writes())
        assertTrue(saved.isEmpty); assertFalse(c.holdsAmbient)
    }

    /** The car holds a value above the one asked for (its own lowest): that is still Driftwood's, also after a restart. */
    @Test fun theCarsOwnLimitIsntTakenForSomeoneElsesValue() {
        val old = fake.onSet
        fake.onSet = { n, v -> old(n, if (n == chime && v == "0") "4" else v) }
        car().go(none().copy(quiet = true)); writes()
        assertEquals(mapOf("chime" to 4), saved.saw)
        val c = car(CampingBefore.decode(saved.encode()))
        assertTrue(c.putBack("Driftwood restarted", ownerAwake = false, climate = false))
        assertTrue("CHIMEVOLSET=12" in writes()); assertEquals("12", fake.values[W.CHIME_VOLUME_STATUS])
        assertEquals(CampingBefore(), saved)
    }

    /** A mute from long ago may be the driver's own by now: it is only undone in Park, and told. */
    @Test fun anOldMuteIsOnlyUndoneInPark() {
        val old = CampingBefore(mute = true)
        fake.values[W.MUTE_STATUS] = "1"
        VhalBridge.gear = { Gear.D }
        val c = car(old)
        assertFalse(c.putBack("Driftwood restarted", ownerAwake = false, late = true)); assertTrue(writes().isEmpty()); assertTrue(c.before.mute)
        assertTrue(L.notBack(c.before, late = true)!!.contains("in Park")); assertFalse(L.notBack(c.before)!!.contains("in Park"))
        VhalBridge.gear = { Gear.P }
        assertTrue(c.putBack("Driftwood restarted", ownerAwake = false, late = true)); assertEquals(listOf("MUTECTRL=0"), writes())
        // the driver unmuted it himself: forgotten, nothing sent
        VhalBridge.gear = { Gear.D }
        val d = car(old)
        assertTrue(d.putBack("Driftwood restarted", ownerAwake = false, late = true)); assertTrue(writes().isEmpty()); assertTrue(saved.isEmpty)
        // soon after the end: in any gear, as before
        fake.values[W.MUTE_STATUS] = "1"
        assertTrue(car(old).putBack("the car left Park", ownerAwake = false)); assertEquals(listOf("MUTECTRL=0"), writes())
        assertFalse(L.late(1_000, 1_000 + L.LATE_MS)); assertTrue(L.late(1_000, 1_001 + L.LATE_MS))
        assertTrue("before the car's last start", L.late(null, 5_000)); assertTrue(L.late(9_000, 5_000))
    }

    /** What can't be saved can't be put back after a restart: it isn't changed. */
    @Test fun nothingIsChangedWhenTheRecordCantBeSaved() {
        saves = false
        fake.values[CampingCar.CIRCULATION] = "0"
        val o = CampingOptions(keepOn = true, lightsOff = true, quiet = true, freshAir = true, dryMinutes = 60)
        val c = car()
        c.go(o); assertNotNull("the air is still said", c.tick(o, 0)); fake.clock += 5_000; c.tick(o, 5_000)
        assertTrue("${fake.sets}", writes().isEmpty()); assertFalse(c.pending)
        assertTrue(c.said(CampingPart.KEEP_ON).startsWith("Not kept on"))
    }

    @Test fun changesNeedParkAndNoDemo() {
        for (set in listOf<() -> Unit>({ VhalBridge.gear = { Gear.D } }, { VhalBridge.gear = { null } }, { VhalBridge.demo = { true } })) {
            fake.uninstall(); setUp(); set()
            fake.values[CampingCar.CIRCULATION] = "0"
            val o = CampingOptions(keepOn = true, lightsOff = true, quiet = true, freshAir = true, dryMinutes = 60)
            val c = car()
            c.go(o); c.tick(o, 5_000)
            assertTrue("${fake.sets}", writes().isEmpty())
        }
    }

    @Test fun anEndDuringTheStartStopsTheRest() {
        val old = fake.onSet
        fake.onSet = { n, v -> old(n, v); if (n == mute) running = false }
        val c = car()
        c.go(CampingOptions(keepOn = false, quiet = true, lightsOff = true))
        assertEquals(listOf("MUTECTRL=1"), writes())
        assertTrue(c.putBack("the car left Park", ownerAwake = true))
        assertEquals(listOf("MUTECTRL=0"), writes())
        assertNull(c.tick(CampingOptions(dryMinutes = 60), 0) { running })
        assertTrue("nothing is pressed after the end", writes().isEmpty())
    }

    // ---- 5: fresh air ----

    @Test fun freshAirIsOnlyAskedWhileItRecirculates() {
        val c = car(); val o = none().copy(freshAir = true)
        c.tick(o, 0); assertTrue(writes().isEmpty())
        fake.values[CampingCar.CIRCULATION] = "0"; fake.clock += 5_000
        c.tick(o, 5_000)
        assertEquals(listOf("ECCINTEXTCIRCREQ=1"), writes())
        fake.clock += 5_000; c.tick(o, 10_000)
        assertTrue("the car followed: no second press of a toggle", writes().isEmpty())
        fake.values.remove(CampingCar.CIRCULATION); fake.clock += 5_000
        c.tick(o, 15_000)
        assertTrue("unread: never pressed blind", writes().isEmpty())
        assertTrue(c.snapshot().getValue(CampingPart.AIR).warn)
    }

    @Test fun freshAirThreeTimesInTenMinutesThenAWarning() {
        follows = false
        fake.values[CampingCar.CIRCULATION] = "0"
        val c = car(); val o = none().copy(freshAir = true)
        val warned = ArrayList<Long>()
        val t0 = fake.clock
        while (fake.clock - t0 < 9 * 60_000L) { c.tick(o, fake.clock - t0)?.let { warned += fake.clock }; fake.clock += 5_000 }
        assertEquals(3, writes().count { it == "ECCINTEXTCIRCREQ=1" })
        assertEquals("warned once", 1, warned.size)
        assertTrue(logged.any { "owner warned" in it })
        while (fake.clock - t0 < 15 * 60_000L) { c.tick(o, fake.clock - t0); fake.clock += 5_000 }
        assertEquals("a new ten minutes: three more", 3, writes().size)
    }

    /** The first check may come before the start's own changes: they mustn't make it forget its press of a toggle. */
    @Test fun theStartDoesntForgetAnEarlierPress() {
        follows = false; fake.values[CampingCar.CIRCULATION] = "0"
        val c = car(); val o = none().copy(freshAir = true)
        c.begin(); c.tick(o, 0); c.go(o)
        fake.clock += 5_000; c.tick(o, 5_000)
        assertEquals(1, writes().size)
        c.begin(); fake.clock += 5_000; c.tick(o, 0)
        assertEquals("a new run starts afresh", 1, writes().size)
    }

    @Test fun airLogic() {
        assertEquals(CampingCarLogic.Air.FRESH, L.air(false, emptyList(), 0))
        assertEquals(CampingCarLogic.Air.UNKNOWN, L.air(null, emptyList(), 0))
        assertEquals(CampingCarLogic.Air.REQUEST, L.air(true, emptyList(), 0))
        assertEquals(CampingCarLogic.Air.WAIT, L.air(true, listOf(0L), 5_000))
        assertEquals(CampingCarLogic.Air.REQUEST, L.air(true, listOf(0L), 10_000))
        assertEquals(CampingCarLogic.Air.WARN, L.air(true, listOf(0L, 10_000, 20_000), 40_000))
        assertEquals(CampingCarLogic.Air.REQUEST, L.air(true, listOf(0L, 10_000, 20_000), 600_000))
    }

    @Test fun recirculationComesBackOnlyForAnOwnerWhoIsAwake() {
        for (awake in listOf(true, false)) {
            fake.values[CampingCar.CIRCULATION] = "0"
            val c = car(); val o = none().copy(freshAir = true)
            c.go(o); c.tick(o, 0); assertTrue(saved.recirc); writes()
            assertTrue(c.putBack("end", ownerAwake = awake))
            assertEquals(if (awake) listOf("ECCINTEXTCIRCREQ=1") else emptyList<String>(), writes())
            assertTrue(saved.isEmpty)
        }
        assertTrue(CampingModeLogic.ownerAwake(CampingModeLogic.ENDED_BY_OWNER))
        for (r in listOf(CampingModeLogic.ENDED_LEFT_PARK, CampingModeLogic.ENDED_NO_GEAR, CampingModeLogic.ENDED_RESTARTED, CampingModeLogic.ENDED_LOW_SOC, CampingModeLogic.ENDED_LOW_12V, CampingModeLogic.ENDED_MAX_HOURS,
                CampingModeLogic.ENDED_GUARD_FAILED, CampingModeLogic.ENDED_BRIDGE)) assertFalse(r, CampingModeLogic.ownerAwake(r))
    }

    /** A driver keeps clear windows: out of known Park, or with front defrost on or unread, the climate stays as it is for good. */
    @Test fun theClimateIsOnlyPutBackInParkWithFrontDefrostOff() {
        val states = listOf<Pair<String, () -> Unit>>("in D" to { VhalBridge.gear = { Gear.D } }, "gear unknown" to { VhalBridge.gear = { null } },
            "defrost on" to { fake.values[CampingCar.FRONT_DEFROST] = "1" }, "defrost unread" to { fake.values.remove(CampingCar.FRONT_DEFROST) })
        for ((what, set) in states) {
            fake.uninstall(); setUp()
            fake.values[CampingCar.CIRCULATION] = "0"
            val c = car(); val o = none().copy(freshAir = true, dryMinutes = L.DRY_ALWAYS)
            c.tick(o, 0); fake.clock += 5_000; c.tick(o, 5_000)
            assertTrue(what, saved.ac); assertTrue(what, saved.recirc); writes()
            set()
            assertTrue("$what: nothing left to retry", c.putBack("turned off", ownerAwake = true))
            assertTrue("$what: ${fake.sets}", writes().isEmpty()); assertTrue(what, saved.isEmpty)
            assertEquals(what, "1", fake.values[CampingCar.AC]); assertEquals(what, "1", fake.values[CampingCar.CIRCULATION])
            assertNull("the driver is told nothing about it", L.notBack(saved))
        }
    }

    /** The recirculation button can switch the climate on: it isn't pressed while the climate is off. */
    @Test fun freshAirNeverSwitchesTheClimateOn() {
        fake.values[CampingCar.CIRCULATION] = "0"; fake.values[DogModeLogic.CLIMATE_ON] = "0"
        val c = car(); val o = none().copy(freshAir = true)
        assertEquals(L.AIR_CLIMATE_OFF, c.tick(o, 0)); fake.clock += 5_000
        assertNull("said once", c.tick(o, 5_000))
        assertTrue(writes().isEmpty()); assertTrue(c.snapshot().getValue(CampingPart.AIR).warn)
        // nor on the way back
        assertTrue(c.putBack("end", ownerAwake = true)); assertTrue(writes().isEmpty())
        // back on: asked for as usual; the climate unread: too (the people in the car need the air)
        fake.values[DogModeLogic.CLIMATE_ON] = "1"
        c.tick(o, 10_000); assertEquals(listOf("ECCINTEXTCIRCREQ=1"), writes())
        fake.values[CampingCar.CIRCULATION] = "0"; fake.values.remove(DogModeLogic.CLIMATE_ON)
        val d = car(); d.tick(o, 0); assertEquals(listOf("ECCINTEXTCIRCREQ=1"), writes())
    }

    // ---- 6: dry mode ----

    @Test fun dryModeForSomeMinutesOfEachHour() {
        val c = car(); val o = none().copy(dryMinutes = 10)
        val on = ArrayList<Int>(); val off = ArrayList<Int>()
        c.go(o)
        for (s in 0..(130 * 60) step 5) {
            c.tick(o, s * 1_000L)
            for (w in writes()) { assertEquals("ACSWTREQ=1", w); (if (fake.values[CampingCar.AC] == "1") on else off) += s / 60 }
            fake.clock += 5_000
        }
        assertEquals(listOf(0, 60, 120), on); assertEquals(listOf(10, 70, 130), off)
    }

    @Test fun dryModeAllTheTimeAndOffAtTheEnd() {
        val c = car(); val o = none().copy(dryMinutes = L.DRY_ALWAYS)
        for (i in 0..10) { c.tick(o, i * 600_000L); fake.clock += 5_000 }
        assertEquals(listOf("ACSWTREQ=1"), writes()); assertTrue(saved.ac)
        assertTrue(c.putBack("end", ownerAwake = false))
        assertEquals(listOf("ACSWTREQ=1"), writes()); assertEquals("0", fake.values[CampingCar.AC]); assertTrue(saved.isEmpty)
    }

    /** The end right after an "on" press the car hasn't followed yet: the A/C that comes on late is still switched off. */
    @Test fun anAcThatComesOnAfterTheEndIsStillSwitchedOff() {
        val old = fake.onSet
        fake.onSet = { n, v -> if (n != acReq) old(n, v) }
        val c = car(); val o = none().copy(dryMinutes = L.DRY_ALWAYS)
        c.tick(o, 0); assertEquals(listOf("ACSWTREQ=1"), writes())
        assertFalse("it reads off, but the press may still arrive", c.putBack("end", ownerAwake = true)); assertTrue(saved.ac)
        fake.values[CampingCar.AC] = "1"; fake.onSet = old; fake.clock += 5_000
        assertTrue(c.putBack("end", ownerAwake = true))
        assertEquals(listOf("ACSWTREQ=1"), writes()); assertEquals("0", fake.values[CampingCar.AC])
        // the press never arrived: after 10 s there is nothing to undo
        fake.onSet = { _, _ -> }
        val d = car(); d.tick(o, 0); writes(); fake.clock += CampingCarLogic.DRY_GAP_MS
        assertTrue(d.putBack("end", ownerAwake = true)); assertTrue(writes().isEmpty())
    }

    /** The hour's own "off" press is still on its way at the end: a second press would switch the A/C on again. */
    @Test fun anOffPressOnItsWayIsNotPressedAgainAtOnce() {
        val c = car(); val o = none().copy(dryMinutes = 10)
        c.tick(o, 0); fake.clock += 5_000; c.tick(o, 5_000); writes()
        val old = fake.onSet
        fake.onSet = { n, v -> if (n != acReq) old(n, v) }
        c.tick(o, 10 * 60_000L); assertEquals(listOf("ACSWTREQ=1"), writes())
        assertFalse(c.putBack("end", ownerAwake = true)); assertTrue(writes().isEmpty())
        fake.values[CampingCar.AC] = "0"; fake.clock += 5_000                       // it arrived
        assertTrue(c.putBack("end", ownerAwake = true)); assertTrue(writes().isEmpty()); assertFalse(saved.ac)
    }

    /** A refused A/C press leaves nothing to undo: an A/C the owner switches on later isn't switched off. */
    @Test fun aRefusedAcPressLeavesNothingToUndo() {
        VhalBridge.flashing = { true }
        val c = car(); c.tick(none().copy(dryMinutes = 60), 0)
        assertTrue(writes().isEmpty()); assertFalse(saved.ac)
    }

    @Test fun dryModeLeavesTheOwnersAcAndClimateAlone() {
        fake.values[CampingCar.AC] = "1"
        val c = car(); val o = none().copy(dryMinutes = 10)
        c.tick(o, 0); fake.clock += 5_000; c.tick(o, 11 * 60_000L)
        assertTrue("already on by the owner: never turned off", writes().isEmpty())
        c.putBack("end", ownerAwake = true); assertTrue(writes().isEmpty())

        fake.values[CampingCar.AC] = "0"; fake.values[DogModeLogic.CLIMATE_ON] = "0"
        val d = car(); d.tick(o, 0)
        assertTrue("the climate is off: nothing pressed", writes().isEmpty())
        fake.values[DogModeLogic.CLIMATE_ON] = "1"; fake.values.remove(CampingCar.AC)
        d.tick(o, 5_000)
        assertTrue("unread: never pressed blind", writes().isEmpty())
    }

    @Test fun dryModeRespectsTheOwnersPressAndGivesUpAfterTwo() {
        var s = L.dry(CampingCarLogic.Dry(), wanted = true, ac = false, climateOn = true, ours = false, now = 0)
        assertTrue(s.second)
        s = L.dry(s.first, true, true, true, true, 5_000); assertTrue(s.first.settled); assertFalse(s.second)
        s = L.dry(s.first, true, false, true, true, 60_000); assertFalse("the owner switched it off", s.second)
        // the car never follows: two presses
        var d = CampingCarLogic.Dry(); var n = 0
        for (t in 0..600_000L step 5_000L) { val r = L.dry(d, true, false, true, true, t); d = r.first; if (r.second) n++ }
        assertEquals(CampingCarLogic.DRY_PRESSES, n)
    }

    // ---- 7: the parking brake ----

    @Test fun theParkingBrakeIsShownAndNeverWritten() {
        GatedWrites.epbApplied = null                                // as in the real build
        val c = car(); c.tick(none(), 0)
        assertTrue(c.said(CampingPart.PARKING_BRAKE).contains("code 2")); assertTrue(c.said(CampingPart.PARKING_BRAKE).contains(L.NOT_CONFIRMED))
        fake.values.remove(CampingCar.PARKING_BRAKE); c.tick(none(), 0)
        assertTrue(c.said(CampingPart.PARKING_BRAKE).contains("doesn't report"))
        val p = VhalProps.byName.getValue(CampingCar.PARKING_BRAKE)
        assertTrue(p.id in VhalProps.READ_ONLY_IDS); assertFalse(W.writable(p))
        for (v in 0..3) assertTrue(VhalBridge.writeProp(p, "$v") is VhalBridge.Result.Err)
        assertTrue(writes().isEmpty())
    }

    // ---- what has to be put back, across a restart ----

    @Test fun theRecordSurvivesARestart() {
        val b = CampingBefore(workshop = true, mute = true, chime = 12, alert = 20, lampTimer = 4, ambient = 7, ac = true, recirc = true, powerOff = true,
            saw = mapOf("chime" to 4, "ambient" to 1))
        assertEquals(b, CampingBefore.decode(b.encode()))
        assertTrue(CampingBefore.decode(null).isEmpty); assertTrue(CampingBefore.decode("").isEmpty); assertTrue(CampingBefore.decode("x;=;chime=;y=1").isEmpty)
        assertTrue("never write back what isn't allowed", CampingBefore.decode("chime=41;alert=-1;lamp=0;ambient=16;mute=2;workshop=7").isEmpty)

        val first = car()
        first.go(CampingOptions(keepOn = true, quiet = true, lightsOff = true)); writes()
        // Driftwood restarts: a new instance with the saved record. Workshop Mode is left to its own prompt.
        val c = car(CampingBefore.decode(saved.encode()))
        assertTrue(c.holdsAmbient)
        assertTrue(c.putBack("Driftwood restarted", ownerAwake = false, climate = false, workshop = false))
        val w = writes()
        assertTrue(w.containsAll(listOf("MUTECTRL=0", "ALERTVOLSET=20", "CHIMEVOLSET=12", "INTRLAMPTISET=4", "SETATMLAMPBRI=7", "ATMLAMPOPENCMD=1")))
        assertFalse(w.any { "WORKSHOP" in it })
        assertEquals(CampingBefore(workshop = true, powerOff = true), saved)
        fake.clock += 10_000
        assertTrue(c.workshopOffNow("prompt")); assertTrue(saved.isEmpty)
        assertEquals(listOf("WORKSHOPMODE=2"), writes())
    }

    @Test fun theClimateIsLeftAloneWhenItIsTooLate() {
        val c = car(CampingBefore(ac = true, recirc = true))
        fake.values[CampingCar.AC] = "1"
        assertTrue(c.putBack("Driftwood restarted", ownerAwake = true, climate = false))
        assertTrue(writes().isEmpty()); assertTrue(saved.isEmpty)
    }

    /** Everything on, then every way it can end: the car reads exactly what it read before (out of Park all but the climate). */
    @Test fun everyEndPutsEverythingBack() {
        val o = CampingOptions(keepOn = true, lightsOff = true, quiet = true, freshAir = true, dryMinutes = 60)
        val watched = listOf(W.MUTE_STATUS, W.CHIME_VOLUME_STATUS, W.ALERT_VOLUME_STATUS, W.LAMP_TIMER_STATUS, W.AMBIENT_STATUS,
            W.AMBIENT_BRI_STATUS, CampingCar.AC, CampingCar.CIRCULATION, GatedWrites.WORKSHOP_FEEDBACK)
        val M = CampingModeLogic
        for (why in listOf(M.ENDED_LEFT_PARK, M.ENDED_NO_GEAR, M.ENDED_BRIDGE, M.ENDED_POWER_DOWN, M.ENDED_NO_SOC, M.ENDED_LOW_SOC,
                M.ENDED_LOW_12V, M.ENDED_NO_12V, M.ENDED_MAX_HOURS, M.ENDED_GUARD_FAILED, M.ENDED_BY_OWNER)) {
            fake.uninstall(); setUp()
            val was = watched.associateWith { fake.values[it] }
            val c = car()
            c.go(o)
            for (i in 0..3) { c.tick(o, i * 5_000L); fake.clock += 5_000 }
            assertTrue(why, watched.count { fake.values[it] != was[it] } >= 6)
            if (why == M.ENDED_LEFT_PARK) VhalBridge.gear = { Gear.D }
            assertTrue(why, c.putBack(why, M.ownerAwake(why)))
            assertEquals(why, if (why == M.ENDED_LEFT_PARK) was + (CampingCar.AC to "1") else was, watched.associateWith { fake.values[it] })
            assertTrue(why, saved.isEmpty); assertFalse(why, c.holdsAmbient)
        }
    }

    // ---- the values that may go out ----

    @Test fun newWritesAreWhitelistedAndParkOnly() {
        val allowed = mapOf(mute to 0..1, chime to 0..40, alert to 0..40, lamp to 1..5)
        for ((n, r) in allowed) {
            val p = VhalProps.byName.getValue(n)
            assertTrue(n, W.writable(p)); assertFalse(n, p.id in VhalProps.READ_ONLY_IDS)
            for (v in r) assertNull("$n=$v", W.checkProp(p, "$v", Gear.P))
            for (v in listOf(r.first - 1, r.last + 1, 255)) assertNotNull("$n=$v", W.checkProp(p, "$v", Gear.P))
            for (g in listOf(Gear.D, Gear.R, Gear.N, null)) assertNotNull("$n in $g", W.checkProp(p, "${r.first}", g))
            assertTrue(n, n in W.RESTORABLE)
        }
        // ambient off: only its own Park-only path; the generic one still refuses 0
        assertNull(W.checkAmbientOff(Gear.P, false))
        for (g in listOf(Gear.D, Gear.R, Gear.N, Gear.UNKNOWN, null)) assertNotNull("$g", W.checkAmbientOff(g, false))
        assertNotNull(W.checkAmbientOff(Gear.P, true))
        assertNotNull(W.checkProp(VhalProps.byName.getValue(open), "0", Gear.P))
        assertEquals("SETI 557843822 0", W.ambientOffCommand())
    }

    /** The parts use only the checked writers, and only these. */
    @Test fun onlyCheckedWriters() {
        val root = File("src/main/java/org/oceanlive/nova").let { if (it.exists()) it else File("app/src/main/java/org/oceanlive/nova") }
        fun code(f: String) = File(root, f).readText().replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "").replace(Regex("""//[^\n]*"""), "")
        val c = code("icc/CampingCar.kt")
        for (bad in listOf("sendGated(", "SETI", "SETF", "transport", "VhalBridge.write(", "Control.TEMP", "557843920", "557843923")) assertFalse(bad, bad in c)
        assertEquals("A/C and recirculation only", setOf("ClimateControl.Control.RECIRC", "ClimateControl.Control.AC"),
            Regex("""writeClimate\(([A-Za-z.]+), 1\)""").findAll(c).map { it.groupValues[1] }.toSet())
        assertEquals(Regex("""writeClimate\(""").findAll(c).count(), Regex("""writeClimate\([A-Za-z.]+, 1\)""").findAll(c).count())
        // ambient off: camping mode, and the driver's own word for it (Park only in both: WriteRules.checkAmbientOff)
        val callers = root.walkTopDown().filter { it.extension == "kt" && "writeAmbientOff()" in it.readText() }.map { it.name }.toSet()
        assertEquals(setOf("CampingCar.kt", "CarVoice.kt", "VhalBridge.kt"), callers)
        // Workshop Mode is turned on in one place only, and the prompt can only turn it off
        val on = root.walkTopDown().filter { it.extension == "kt" && "GatedWrites.workshopOn(" in it.readText() }.map { it.name }.toList()
        assertEquals(listOf("CampingCar.kt"), on)
        assertFalse("workshopOn(" in code("icc/WorkshopPrompt.kt"))
    }

    // ---- 2: the dark screen ----

    @Test fun darkScreenTiming() {
        val until = CampingScreenLogic.awakeUntil(1_000)
        assertFalse(CampingScreenLogic.dark(1_000, until)); assertFalse(CampingScreenLogic.dark(30_999, until))
        assertTrue(CampingScreenLogic.dark(31_000, until))
        assertTrue(CampingScreenLogic.allowed(true, Gear.P))
        assertFalse(CampingScreenLogic.allowed(false, Gear.P))
        for (g in listOf(Gear.R, Gear.D, Gear.N, Gear.UNKNOWN, null)) assertFalse("$g", CampingScreenLogic.allowed(true, g))
    }

    // ---- Workshop Mode still on without camping mode ----

    private val P = WorkshopPromptLogic
    private fun obs(now: Long, fb: Int? = 9, ours: Boolean = false, camping: Boolean = false, parked: Boolean = true) =
        WorkshopPromptLogic.Obs(now, fb, ours, camping, parked)

    /** While driving the head unit gives no gear at all: anything but proven Park counts as driving. */
    @Test fun thePromptTakesOnlyProvenParkForPark() {
        val r = GatedWrites.Readings(flashFlag = 0, gearSig = 1, gearSigValid = 1, speedKmh = 0.0, speedValid = 1, headUnitGear = Gear.P, demo = false)
        assertTrue(P.parked(r)); assertTrue("the car's own valid P, standing", P.parked(r.copy(headUnitGear = null)))
        for (x in listOf(r.copy(headUnitGear = null, gearSig = null), r.copy(headUnitGear = null, gearSig = 4, speedKmh = 50.0), r.copy(gearSigValid = 0),
                r.copy(gearSig = null), r.copy(speedKmh = 5.0), r.copy(headUnitGear = Gear.D))) {
            assertFalse("$x", P.parked(x))
            assertTrue("$x: off at once", P.step(WorkshopPromptLogic.State(), obs(0, ours = true, parked = P.parked(x))).turnOff)
        }
    }

    @Test fun promptNothingWhenOffOrCamping() {
        assertTrue(P.step(WorkshopPromptLogic.State(), obs(0, fb = 1)).let { it.done && !it.turnOff })
        assertTrue(P.step(WorkshopPromptLogic.State(), obs(0, camping = true, ours = true)).let { it.done && !it.turnOff })
        val unread = P.step(WorkshopPromptLogic.State(), obs(0, fb = null))
        assertFalse("keeps looking until the car answers", unread.done); assertEquals(WorkshopPromptLogic.Show.NONE, unread.state.show)
    }

    @Test fun promptForSomeoneElsesWorkshopModeNeverTurnsItOff() {
        var s = WorkshopPromptLogic.State()
        for (t in 0..3_600_000L step 5_000L) {
            val r = P.step(s, obs(t)); s = r.state
            assertFalse(r.turnOff); assertFalse(r.done); assertEquals(WorkshopPromptLogic.Show.OTHER, s.show)
        }
        assertEquals("not over the road", WorkshopPromptLogic.Show.NONE, P.step(s, obs(0, parked = false)).state.show)
        assertTrue(P.step(s.copy(dismissed = true), obs(0)).let { it.done && !it.turnOff })
    }

    @Test fun ourWorkshopModeIsTurnedOffAfterAMinute() {
        var s = WorkshopPromptLogic.State(); val off = ArrayList<Long>()
        for (t in 0..90_000L step 1_000L) { val r = P.step(s, obs(t, ours = true)); s = r.state; assertEquals(WorkshopPromptLogic.Show.OURS, s.show); if (r.turnOff) off += t }
        assertEquals("at a minute, then every 10 s until it reads off", listOf(60_000L, 70_000L, 80_000L, 90_000L), off)
        assertTrue(P.text(P.step(WorkshopPromptLogic.State(), obs(0, ours = true)).state, 0).contains("in 60 s"))
        // driving off: at once
        assertTrue(P.step(WorkshopPromptLogic.State(), obs(0, ours = true, parked = false)).turnOff)
        // it reads off but was never taken back: sent once more; then nothing is left
        assertTrue(P.step(WorkshopPromptLogic.State(), obs(0, fb = 1, ours = true)).turnOff)
        assertTrue(P.step(s, obs(0, fb = 1, ours = false)).done)
    }

    @Test fun promptWhenTheCarCantBeReached() {
        var s = P.step(WorkshopPromptLogic.State(), obs(0, fb = null, ours = true)).state
        assertEquals(WorkshopPromptLogic.Show.NONE, s.show)
        val r = P.step(s, obs(20_000, fb = null, ours = true)); s = r.state
        assertEquals(WorkshopPromptLogic.Show.UNREACHABLE, s.show); assertFalse(r.done); assertFalse(r.turnOff)
        s = P.step(s.copy(dismissed = true), obs(25_000, fb = null, ours = true)).state
        assertEquals(WorkshopPromptLogic.Show.NONE, s.show)
        assertEquals("the car answers again: asked again", WorkshopPromptLogic.Show.OURS, P.step(s, obs(30_000, ours = true)).state.show)
    }
}
