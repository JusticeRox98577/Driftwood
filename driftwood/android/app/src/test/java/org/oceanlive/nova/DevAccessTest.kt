package org.oceanlive.nova

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.link.BootHello
import org.oceanlive.nova.link.Frame
import org.oceanlive.nova.link.Msg
import org.oceanlive.nova.link.Session

class DevAccessTest {
    private fun hello(serial: Int, starts: Int, until: Int, check: Int = 0): ByteArray {
        val b = ByteArray(35)
        b[0] = 1; b[1] = 1
        for (i in 0 until 12) b[2 + i] = (i + 1).toByte()
        b[14] = 1
        fun put(o: Int, v: Int) { for (k in 0..3) b[o + k] = (v ushr (8 * k)).toByte() }
        put(15, serial); put(19, 0x00020003); b[23] = 1; put(24, starts); put(28, until); b[32] = 20; b[34] = check.toByte()
        return b
    }

    /** A token for the chip with [uid] (the test HELLO's by default): [kind] 1 renews, 2 revokes certificate [serial]. */
    private fun token(kind: Int, serial: Int, uid: ByteArray = ByteArray(12) { (it + 1).toByte() }) = ByteArray(96).also {
        it[5] = kind.toByte(); it[8] = serial.toByte(); uid.copyInto(it, 12)
    }
    private val answer = byteArrayOf(Msg.BL_TOKEN.toByte(), 0, 0, 0, 0, 0)
    private fun Session.hears(type: Int, p: ByteArray, now: Long) = Frame.encode(type, 0, p).let { receive(it, it.size, now) }

    @Test fun parsesTheBootloaderHello() {
        val h = BootHello.parse(hello(7, 31, 40))!!
        assertEquals("0102030405060708090a0b0c", h.uid)
        assertEquals(7L, h.certSerial)
        assertEquals("0.2.3", h.version)
        assertTrue(h.developerFirmware)
        assertEquals(31L, h.devStarts)
        assertEquals(40L, h.leaseUntil)
        assertEquals(20, h.certLease)
        assertTrue(DevAccess.shouldCheckIn(h))
        assertFalse(DevAccess.shouldCheckIn(BootHello.parse(hello(0, 0, 0))!!)) // ordinary box: never reports
        assertTrue(DevAccess.shouldCheckIn(BootHello.parse(hello(0, 0, 0, check = 13))!!))
    }

    @Test fun tokensGoInAtTheNextBootloaderHello() {
        val sent = ArrayList<Frame.Decoded>()
        var hellos = 0
        val s = Session(send = { b -> sent += Frame.decode(b, b.size - 1)!! }, firmware = "t", onBootHello = { hellos++ })
        val h0 = Frame.encode(Msg.BL_HELLO, 0, hello(7, 1, 20))
        s.receive(h0, h0.size, 0) // the app knows the supervisor's ID from an earlier HELLO
        hellos = 0
        sent.clear()
        val revoke = token(2, serial = 7)
        s.deliverTokens(listOf(revoke))
        s.tick(0)
        assertTrue("a revocation asks for a supervisor restart at once", sent.any { it.type == Msg.BOOT_ENTER })
        sent.clear()
        val h = Frame.encode(Msg.BL_HELLO, 0, hello(7, 1, 20))
        s.receive(h, h.size, 10)
        assertEquals(listOf(Msg.BL_TOKEN, Msg.BL_RUN), sent.map { it.type })
        assertEquals(1, hellos)
        assertEquals(7L, s.state.bootHello?.certSerial)
        assertEquals("kept until the bootloader answers it", 1, s.tokensPending)
        s.hears(Msg.BL_RESULT, answer, 20)
        assertEquals(0, s.tokensPending)
        // the server repeats a revocation at every check-in: the chip isn't restarted for it again
        sent.clear()
        s.deliverTokens(listOf(revoke))
        s.tick(60_000)
        assertEquals(0, s.tokensPending)
        assertFalse(sent.any { it.type == Msg.BOOT_ENTER })
    }

    @Test fun aRefusedRevocationComesAgainButDoesntRestartTheChipForEver() {
        val sent = ArrayList<Int>()
        val s = Session(send = { b -> sent += Frame.decode(b, b.size - 1)!!.type }, firmware = "t")
        s.hears(Msg.BL_HELLO, hello(7, 1, 20), 0)
        val refused = answer.copyOf().also { it[1] = 9 }
        for (i in 1..10) {                                    // the server sends it at every check-in
            val t = i * 100_000L
            s.deliverTokens(listOf(token(2, serial = 7)))
            s.tick(t)
            if (sent.count { it == Msg.BOOT_ENTER } < i) break
            s.hears(Msg.BL_HELLO, hello(7, 1 + i, 20), t + 100)
            s.hears(Msg.BL_RESULT, refused, t + 200)
            assertEquals("not kept as given", 0, s.tokensPending)
        }
        assertEquals(Session.REVOKE_ROUNDS, sent.count { it == Msg.BOOT_ENTER })
        assertEquals(Session.REVOKE_ROUNDS, sent.count { it == Msg.BL_TOKEN })
    }

    @Test fun aRevocationThatWasNeverAnsweredComesAgain() {
        val sent = ArrayList<Int>()
        val s = Session(send = { b -> sent += Frame.decode(b, b.size - 1)!!.type }, firmware = "t")
        s.hears(Msg.BL_HELLO, hello(7, 1, 20), 0)
        s.deliverTokens(listOf(token(2, serial = 7)))
        for (i in 1..4) s.hears(Msg.BL_HELLO, hello(7, 1, 20), i * 500L)
        assertEquals(0, s.tokensPending)
        s.deliverTokens(listOf(token(2, serial = 7)))         // the next check-in
        assertEquals(1, s.tokensPending)
        s.hears(Msg.BL_HELLO, hello(7, 2, 20), 100_000)
        s.hears(Msg.BL_RESULT, answer, 100_100)               // taken now
        s.deliverTokens(listOf(token(2, serial = 7)))
        assertEquals(0, s.tokensPending)
    }

    @Test fun anOlderCertificatesRevocationWaitsForTheNextStart() {
        val sent = ArrayList<Int>()
        val s = Session(send = { b -> sent += Frame.decode(b, b.size - 1)!!.type }, firmware = "t")
        s.hears(Msg.BL_HELLO, hello(7, 1, 20), 0)
        s.deliverTokens(listOf(token(2, serial = 5)))       // the chip runs under 7 now
        s.tick(0)
        assertFalse(sent.contains(Msg.BOOT_ENTER))
        s.hears(Msg.BL_HELLO, hello(7, 2, 20), 100_000)
        assertTrue(sent.contains(Msg.BL_TOKEN))
    }

    @Test fun aLostTokenGoesOutAgainButNotForEver() {
        val sent = ArrayList<Int>()
        val s = Session(send = { b -> sent += Frame.decode(b, b.size - 1)!!.type }, firmware = "t")
        s.hears(Msg.BL_HELLO, hello(7, 1, 20), 0)
        s.deliverTokens(listOf(token(1, serial = 7)))
        for (i in 1..5) s.hears(Msg.BL_HELLO, hello(7, 1, 20), i * 500L)
        assertEquals(Session.TOKEN_SENDS, sent.count { it == Msg.BL_TOKEN })
        assertEquals(0, s.tokensPending)
    }

    @Test fun aRenewalForTheNrfNeedsNoFactoryScreen() {
        val sent = ArrayList<Int>()
        val s = Session(send = { b -> sent += Frame.decode(b, b.size - 1)!!.type }, firmware = "t")
        s.hears(Msg.BL_HELLO, hello(7, 1, 20).also { it[1] = Msg.TARGET_NRF.toByte() }, 0)
        s.deliverTokens(listOf(token(1, serial = 7)))
        s.tick(0)                                            // its link carries no STATUS
        assertEquals(1, sent.count { it == Msg.BOOT_ENTER })
        s.tick(Session.ENTER_RETRY_MS)                       // no answer: the next ask waits longer
        assertEquals(1, sent.count { it == Msg.BOOT_ENTER })
        s.tick(2 * Session.ENTER_RETRY_MS)
        assertEquals(2, sent.count { it == Msg.BOOT_ENTER })
    }

    @Test fun aBootloaderLeftWaitingIsStarted() {
        val sent = ArrayList<Int>()
        val s = Session(send = { b -> sent += Frame.decode(b, b.size - 1)!!.type }, firmware = "t")
        s.hears(Msg.BL_HELLO, hello(0, 0, 0), 0)
        assertFalse("one HELLO is an ordinary start", sent.contains(Msg.BL_RUN))
        s.hears(Msg.BL_HELLO, hello(0, 0, 0), 500)
        assertEquals(1, sent.count { it == Msg.BL_RUN })
        // one that says why it can't start is left alone
        val t = ArrayList<Int>()
        val r = Session(send = { b -> t += Frame.decode(b, b.size - 1)!!.type }, firmware = "t")
        for (i in 0..3) r.hears(Msg.BL_HELLO, hello(0, 0, 0, check = 4), i * 500L)
        assertFalse(t.contains(Msg.BL_RUN))
    }

    @Test fun checkInsKeepTheirDistance() {
        assertTrue(DevAccess.due(force = false, changed = true, sinceLastMs = DevAccess.MIN_GAP_MS))
        assertFalse(DevAccess.due(force = false, changed = true, sinceLastMs = DevAccess.MIN_GAP_MS - 1))   // a chip that keeps restarting
        assertFalse(DevAccess.due(force = false, changed = false, sinceLastMs = DevAccess.MIN_GAP_MS))
        assertTrue(DevAccess.due(force = false, changed = false, sinceLastMs = DevAccess.PERIOD_MS))
    }

    @Test fun cardTokensGoThroughTheSupervisor() {
        val sent = ArrayList<Frame.Decoded>()
        val s = Session(send = { b -> sent += Frame.decode(b, b.size - 1)!! }, firmware = "t")
        val card = hello(9, 1, 20).also { it[1] = 2; for (i in 0 until 12) it[2 + i] = (0x40 + i).toByte() }
        // the card bootloader's HELLO arrives wrapped; the server answers with a revocation for that chip
        val wrapped = Frame.encode(Msg.CARD_BL_REPLY, 0, byteArrayOf(Msg.BL_HELLO.toByte()) + card)
        s.receive(wrapped, wrapped.size, 0)
        assertEquals(2, s.state.cardBootHello?.target)
        val revoke = token(2, serial = 9, uid = card.copyOfRange(2, 14))
        s.deliverTokens(listOf(revoke))
        s.tick(10)
        val enter = sent.last()
        assertEquals(Msg.CARD_BL, enter.type)
        assertEquals(Msg.BOOT_ENTER, enter.payload[0].toInt())
        assertEquals(2, enter.payload[1].toInt())
        sent.clear()
        s.receive(wrapped, wrapped.size, 20)
        assertEquals(listOf(Msg.CARD_BL, Msg.CARD_BL), sent.map { it.type })
        assertEquals(listOf(Msg.BL_TOKEN, Msg.BL_RUN), sent.map { it.payload[0].toInt() })
        s.hears(Msg.CARD_BL_REPLY, byteArrayOf(Msg.BL_RESULT.toByte()) + answer, 30)
        // a token for a chip this box doesn't have is dropped
        s.deliverTokens(listOf(ByteArray(96).also { it[5] = 2; it[12] = 0x77 }))
        assertEquals(0, s.tokensPending)
    }

    @Test fun renewalsWaitForTheFactoryScreen() {
        val sent = ArrayList<Int>()
        val s = Session(send = { b -> sent += Frame.decode(b, b.size - 1)!!.type }, firmware = "t")
        val h0 = Frame.encode(Msg.BL_HELLO, 0, hello(7, 1, 20))
        s.receive(h0, h0.size, 0)
        s.deliverTokens(listOf(ByteArray(96).also { it[5] = 1; for (i in 0 until 12) it[12 + i] = (i + 1).toByte() }))
        s.tick(0)
        assertFalse(sent.contains(Msg.BOOT_ENTER)) // Nova may be on screen: don't restart the supervisor
    }

    @Test fun readsTheServerReply() {
        val t = "ab".repeat(96)
        assertEquals(1, DevAccess.parseTokens("""{"tokens":["$t","nothex"]}""").size)
        assertEquals(0, DevAccess.parseTokens("""{"tokens":[]}""").size)
    }
}
