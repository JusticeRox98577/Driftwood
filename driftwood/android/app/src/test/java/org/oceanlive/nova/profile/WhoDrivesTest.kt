package org.oceanlive.nova.profile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.profile.WhoDrives.By
import org.oceanlive.nova.profile.WhoDrives.Driver
import org.oceanlive.nova.profile.WhoDrives.Next

/** Who gets in, by phone or key: only when it is sure, once, and before the car moves. */
class WhoDrivesTest {
    private val jane = Driver("jane", phone = "AA:01", key = 1)
    private val rod = Driver("rod", phone = "BB:02", key = 2)
    private val guest = Driver("guest")
    private val both = listOf(jane, rod, guest)

    private fun next(vararg phones: String, key: Int? = null, since: Long = 30_000, first: Long? = 0, moving: Boolean = false, drivers: List<Driver> = both) =
        WhoDrives.next(drivers, phones.toSet(), key, since, first, moving)

    @Test fun onePhone() {
        assertEquals(Next.Known("jane", By.PHONE), next("AA:01")); assertEquals(Next.Known("rod", By.PHONE), next("BB:02", "CC:99"))
        assertEquals("their own key with it", Next.Known("jane", By.PHONE), next("AA:01", key = 1))
        // a second one may be connecting right behind it
        assertEquals(Next.Wait, next("AA:01", since = 5_000, first = 4_000)); assertEquals(Next.Known("jane", By.PHONE), next("AA:01", since = 10_000, first = 4_000))
        // nobody else has one: at once
        assertEquals(Next.Known("jane", By.PHONE), next("AA:01", since = 0, first = 0, drivers = listOf(jane, guest)))
    }

    @Test fun notSureIsAsked() {
        assertEquals("two phones", Next.Ask, next("AA:01", "BB:02")); assertEquals("also with a key", Next.Ask, next("AA:01", "BB:02", key = 1))
        assertEquals("a phone and somebody else's key", Next.Ask, next("AA:01", key = 2))
    }

    @Test fun theKey() {
        val keys = listOf(jane.copy(phone = null), rod.copy(phone = null))
        assertEquals(Next.Known("rod", By.KEY), next(key = 2, since = 0, drivers = keys))
        // a phone may still say something else
        assertEquals(Next.Wait, next(key = 2, since = 5_000)); assertEquals(Next.Known("rod", By.KEY), next(key = 2, since = WhoDrives.PHONES_MS))
        // one key for two drivers says nothing; a phone beside it does
        val shared = listOf(jane, rod.copy(key = 1))
        assertEquals(Next.Wait, next(key = 1, drivers = shared)); assertEquals(Next.Known("rod", By.PHONE), next("BB:02", key = 1, drivers = shared))
        assertEquals("a key nobody chose", Next.Known("jane", By.PHONE), next("AA:01", key = 7))
    }

    @Test fun nobodyLateOrMoving() {
        assertEquals(Next.Wait, next()); assertEquals("a stranger's phone", Next.Wait, next("CC:99"))
        assertEquals(Next.Wait, next(since = WhoDrives.OVER_MS - 1)); assertEquals(Next.Over, next(since = WhoDrives.OVER_MS))
        for (phones in listOf(emptyArray(), arrayOf("AA:01"), arrayOf("AA:01", "BB:02"))) assertEquals(Next.Over, next(*phones, key = 1, moving = true))
        assertTrue(WhoDrives.ASK_MS in WhoDrives.PHONES_MS..WhoDrives.OVER_MS)
        assertFalse(WhoDrives.looks(listOf(guest))); assertTrue(WhoDrives.looks(listOf(guest, jane.copy(phone = null))) && WhoDrives.looks(listOf(rod)))
    }

    @Test fun onePhoneIsOneDrivers() {
        val a = Profile("a", "Jane", phone = "AA:01", phoneName = "Jane's phone"); val b = Profile("b", "Rod")
        val moved = WhoDrives.givePhone(listOf(a, b), "b", "AA:01", "Jane's phone")
        assertEquals(listOf(null, "AA:01"), moved.map { it.phone }); assertEquals(listOf(null, "Jane's phone"), moved.map { it.phoneName })
        assertEquals(listOf(a.copy(phone = null, phoneName = null), b), WhoDrives.givePhone(listOf(a, b), "a", null, "x"))
        assertEquals(listOf(a, b.copy(phone = "BB:02", phoneName = "R")), WhoDrives.givePhone(listOf(a, b), "b", "BB:02", "R"))
    }

    /** The phone and the climate stay on this car: never in what goes to the account, nor in a log or a report. */
    @Test fun phonesStayInTheCar() {
        val p = Profile("abcdef12", "Jane", version = 2, token = "tok", email = "j@x", phone = "AA:BB:CC:DD:EE:FF", phoneName = "Jane's iPhone", climate = "c1")
        assertEquals(p, Profile.fromJson(p.toJson())!!.copy(data = p.data))
        val sent = ProfileWire.putBody(p).toString()
        for (s in listOf("AA:BB", "iPhone", "phone", "climate", "c1")) assertFalse(s, s in sent)
        val merged = ProfileWire.mergeRemote(p, RemoteProfile(3, 900, "Jane", 0, ProfileData()))
        assertEquals("AA:BB:CC:DD:EE:FF" to "c1", merged.phone to merged.climate)
        // saved before this was there
        Profile.fromJson(Profile("abcdef12", "Jane").toJson())!!.let { assertNull(it.phone); assertNull(it.climate) }
        val src = java.io.File("src/main/java/org/oceanlive/nova")
        for (f in listOf("profile/Profiles.kt", "profile/WhoDrives.kt", "ui/DriverKnown.kt")) for (l in java.io.File(src, f).readLines())
            if (Regex("""Log\.|DriveLog|log\(""").containsMatchIn(l)) assertFalse("$f: $l", "phone" in l.lowercase() || "address" in l.lowercase())
    }

    /** Looked for at the car's start and after a sleep, not when only Driftwood started again; a tap ends it. */
    @Test fun onlyWhenSomebodyGetsIn() {
        val code = java.io.File("src/main/java/org/oceanlive/nova/profile/Profiles.kt").readText()
        assertTrue("if (org.oceanlive.nova.icc.CarStart.justNow(c)) whoGetsIn(c, org.oceanlive.nova.icc.CarProfiles.GetsIn.atStart(c)) else if (_state.value.active != Profile.GUEST) ask()" in code)
        assertEquals(3, Regex("""whoGetsIn\(c""").findAll(code).count())
        for (f in listOf("fun choose(", "fun closePicker(")) assertTrue(f, "looking?.cancel()" in code.substringAfter(f).substringBefore("\n    /**"))
        assertTrue("Demo.on.value) { ask(); return }" in code)
    }

    /** The screen went dark and came on again in the night: nobody got in, and the climate of the campers or the dog stays. */
    @Test fun nobodyGetsInWhileCamping() {
        assertTrue(WhoDrives.getsIn(camping = false, dog = false))
        assertFalse(WhoDrives.getsIn(camping = true, dog = false)); assertFalse(WhoDrives.getsIn(camping = false, dog = true))
    }

    /** Only a 1 was ever read for a key: were it a 1 for every key, one driver's look and places would come for everybody. */
    @Test fun aKeySaysWhoDrivesOnlyForWhomItWasChosen() {
        assertFalse(org.oceanlive.nova.icc.CarProfiles.KEY_CONFIRMED)
        val src = java.io.File("src/main/java/org/oceanlive/nova")
        // only a driver's own climate has one, and it gets there by a tap on "Key 1" alone, where it is marked
        assertTrue("private fun keyOf(c: Context, p: Profile): Int? = p.climate?.let {" in java.io.File(src, "profile/Profiles.kt").readText())
        val ui = java.io.File(src, "ui/DriverKnown.kt").readText()
        assertTrue("guess = !CarProfiles.KEY_CONFIRMED) { onKey(if (k == mine) null else k) }" in ui); assertTrue("if (icc && !preview)" in ui)
        // without keys the phone alone counts
        val phones = listOf(WhoDrives.Driver("jane", "AA:01"), WhoDrives.Driver("rod"))
        assertEquals(WhoDrives.Next.Wait, WhoDrives.next(phones, emptySet(), 1, WhoDrives.ASK_MS, null, false)); assertFalse(WhoDrives.looks(listOf(WhoDrives.Driver("rod"))))
    }
}
