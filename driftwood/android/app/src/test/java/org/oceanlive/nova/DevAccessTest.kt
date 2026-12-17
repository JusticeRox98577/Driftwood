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
        val revoke = ByteArray(96).also { it[5] = 2; for (i in 0 until 12) it[12 + i] = (i + 1).toByte() }
        s.deliverTokens(listOf(revoke))
        s.tick(0)
        assertTrue("a revocation asks for a supervisor restart at once", sent.any { it.type == Msg.BOOT_ENTER })
        sent.clear()
        val h = Frame.encode(Msg.BL_HELLO, 0, hello(7, 1, 20))
        s.receive(h, h.size, 10)
        assertEquals(listOf(Msg.BL_TOKEN, Msg.BL_RUN), sent.map { it.type })
        assertEquals(1, hellos)
        assertEquals(7L, s.state.bootHello?.certSerial)
        assertEquals(0, s.tokensPending)
    }

    @Test fun cardTokensGoThroughTheSupervisor() {
        val sent = ArrayList<Frame.Decoded>()
        val s = Session(send = { b -> sent += Frame.decode(b, b.size - 1)!! }, firmware = "t")
        val card = hello(9, 1, 20).also { it[1] = 2; for (i in 0 until 12) it[2 + i] = (0x40 + i).toByte() }
        // the card bootloader's HELLO arrives wrapped; the server answers with a revocation for that chip
        val wrapped = Frame.encode(Msg.CARD_BL_REPLY, 0, byteArrayOf(Msg.BL_HELLO.toByte()) + card)
        s.receive(wrapped, wrapped.size, 0)
        assertEquals(2, s.state.cardBootHello?.target)
        val revoke = ByteArray(96).also { it[5] = 2; card.copyInto(it, 12, 2, 14) }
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
