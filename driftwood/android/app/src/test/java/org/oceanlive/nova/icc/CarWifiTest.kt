package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.oceanlive.nova.icc.CarWifi.Answer
import org.oceanlive.nova.link.Gear

class CarWifiTest {
    private lateinit var car: FakeCar
    @Before fun setUp() { car = FakeCar().install(); VhalBridge.ownerBuild = { true } }
    @After fun tearDown() = car.uninstall()

    private fun hex(b: ByteArray) = b.joinToString(" ") { "%02x".format(it) }
    /** What the car's side makes of [p]. */
    private fun joined(p: List<ByteArray>) = p.flatMap { it.drop(1) }.takeWhile { it != 0.toByte() }.toByteArray().toString(Charsets.UTF_8)

    @Test fun thePieces() {
        assertEquals(listOf("11 4f 63 65 61 6e 00 00"), CarWifi.pieces("Ocean").map(::hex))
        assertEquals(listOf("12 31 32 33 34 35 36 37", "22 38 00 00 00 00 00 00"), CarWifi.pieces("12345678").map(::hex))
        assertEquals("a full last piece has an empty one behind it", listOf("12 31 32 33 34 35 36 37", "22 00 00 00 00 00 00 00"), CarWifi.pieces("1234567").map(::hex))
        for (t in listOf("a", "Ocean Live", "Ann’s iPhone", "x".repeat(63), "y".repeat(32))) {
            val p = CarWifi.pieces(t)
            assertEquals(t, joined(p)); assertTrue(p.all { it.size == 8 })
            p.forEachIndexed { i, m -> assertEquals(i + 1, m[0].toInt() and 0xFF shr 4); assertEquals(p.size, m[0].toInt() and 15) }
        }
    }

    @Test fun whatCanBeSent() {
        assertNull(CarWifi.check("Ann’s iPhone", "12345678")); assertNull(CarWifi.check("n", "p".repeat(63)))
        for ((n, p) in listOf("" to "12345678", " " to "12345678", "n" to "1234567", "n" to "", "n" to "p".repeat(64), "n".repeat(33) to "12345678", "a\nb" to "12345678", "n" to "1234\u00005678"))
            assertNotNull("$n/$p", CarWifi.check(n, p))
    }

    @Test fun theOrder() {
        val c = CarWifi.commands("Ocean", "12345678")
        assertEquals(listOf("SETI 557843830 1", "SETI 557843739 2", "SETBY 560990734 11,4f,63,65,61,6e,00,00",
            "SETBY 560990733 12,31,32,33,34,35,36,37", "SETBY 560990733 22,38,00,00,00,00,00,00"), c)
    }

    @Test fun theAnswer() {
        fun a(before: Int?, vararg seen: Int?, up: Boolean = false) = CarWifi.answer(before, seen.toList(), up)
        assertEquals(Answer.WAITING, a(0)); assertEquals(Answer.JOINED, a(0, 0, 1)); assertEquals(Answer.JOINED, a(2, 2, null, 1)); assertEquals(Answer.JOINED, a(null, 1))
        assertEquals("the old hotspot's", Answer.WAITING, a(1, 1, 1)); assertEquals(Answer.JOINED, a(1, 1, 2, 0, 1)); assertEquals(Answer.STILL, a(1, 1, 1, up = true))
        assertEquals("not final yet", Answer.WAITING, a(0, 2)); assertEquals(Answer.FAILED, a(0, 2, up = true)); assertEquals(Answer.FAILED, a(1, 1, 2, up = true)); assertEquals(Answer.FAILED, a(null, null, up = true))
    }

    private fun sets() = car.sent.filter { it.startsWith("SET") }

    @Test fun onlyInParkAndOnlyInTheOwnersCar() {
        val parked = GatedWrites.Readings(flashFlag = 0, gearSig = 1, gearSigValid = 1, speedKmh = 0.0, speedValid = 1, headUnitGear = Gear.P, demo = false, parkingBrake = 2)
        assertNull(CarWifi.refusal(parked))
        for (r in listOf(parked.copy(demo = true), parked.copy(flashFlag = 1), parked.copy(flashFlag = null), parked.copy(gearSig = 4), parked.copy(headUnitGear = Gear.D, gearSig = null, gearSigValid = null),
            parked.copy(speedKmh = 5.0), parked.copy(speedKmh = null))) assertNotNull("$r", CarWifi.refusal(r))
        VhalBridge.ownerBuild = { false }
        assertTrue(VhalBridge.writeCarWifi("Ocean", "12345678") is VhalBridge.Result.Err); assertTrue(sets().isEmpty())
        VhalBridge.ownerBuild = { true }
        assertTrue(VhalBridge.writeCarWifi("Ocean", "short") is VhalBridge.Result.Err); assertTrue(sets().isEmpty())
    }

    /** All of it goes out in order; a bridge that knows no bytes stops it; and neither the log nor the answer has the password. */
    @Test fun sent() {
        val answers = mutableListOf<VhalBridge.Result>()
        assertTrue("the pretend bridge has no SETBY", VhalBridge.writeCarWifi("Ocean", "secret-password").also { answers += it } is VhalBridge.Result.Err)
        assertEquals(3, sets().size); car.sent.clear()
        VhalBridge.transport = VhalBridge.Transport { l -> car.sent += l; if (l.startsWith("SETBY")) "OK" else car.reply(l) }
        assertTrue(VhalBridge.writeCarWifi("Ocean", "secret-password").isOk)
        assertEquals(CarWifi.commands("Ocean", "secret-password"), sets())
        VhalBridge.transport = VhalBridge.Transport { l -> if (l.startsWith("SETBY 560990733")) "ERR bad bytes ${l.substringAfterLast(' ')}" else "OK" }
        answers += VhalBridge.writeCarWifi("Ocean", "secret-password")
        for (r in answers) { val m = (r as VhalBridge.Result.Err).message; assertTrue(m, "," !in m && "secret" !in m) }
        for (p in listOf(CarWifi.NAME, CarWifi.PASSWORD)) assertTrue("no list a driver copies has it", VhalPrivate.hidden(p))
    }
}
