package org.oceanlive.nova

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.link.Build
import org.oceanlive.nova.link.CanFrame
import org.oceanlive.nova.link.Card
import org.oceanlive.nova.link.Frame
import org.oceanlive.nova.link.FrameReader
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.Msg
import org.oceanlive.nova.link.PowerState
import org.oceanlive.nova.link.Session
import org.oceanlive.nova.link.Status
import org.oceanlive.nova.link.Tap
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.link.Why

class LinkTest {
    /** Frames made by the firmware's C library (fw/lib/novalink), so both sides agree byte for byte. */
    private val fromC = mapOf(
        "heartbeat" to "040205060440e201050102ecb800",
        "status" to "0403c806030201066a310f59a300",
        "vehicle" to "022002040201010401622a00",
        "card" to "042101070607011444020402254300",
        "tap" to "0422091b080403030220a10705c409c40901086307070180841e024d010101035b6000",
        "can" to "0410032b03020103a1030103e8030112080102030405060708040310f1da18e9030102090101010101010101010104abe32500",
        "shutdown" to "04300402050105662600",
        "zeros300" to "027f032c01010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010103f3e300",
    )

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun decode(name: String) = hex(fromC.getValue(name)).let { Frame.decode(it, it.size - 1)!! }

    @Test fun crcCheckValue() = assertEquals(0x29B1, Frame.crc16("123456789".toByteArray()))

    @Test fun encodesExactlyLikeTheFirmware() {
        assertEquals(fromC["heartbeat"], Frame.encode(Msg.HEARTBEAT, 5, Build.heartbeat(123456, true, 2)).toHex())
        assertEquals(fromC["shutdown"], Frame.encode(Msg.SHUTDOWN_REQ, 4, byteArrayOf(1, 5)).toHex())
        assertEquals(fromC["zeros300"], Frame.encode(0x7F, 0, ByteArray(300)).toHex())
    }

    @Test fun parsesTheFirmwareMessages() {
        assertEquals(Status(PowerState.RUN, true, Why.NONE, 12650, 0x0F), Status.parse(decode("status").payload))
        assertEquals(Vehicle(Gear.P, 0, true), Vehicle.parse(decode("vehicle").payload))
        val card = Card.parse(decode("card").payload)!!
        assertEquals(148500L, card.iccPclkKhz)
        assertTrue(card.ready && card.iccLocked && card.displayLocked && !card.relaysOn)
        assertEquals(2, card.iccMode)
        // display wake line (cable #28): card flags bits 5-7, as fw/lib/wake sets them
        assertTrue(!card.wakeDriven && !card.wakeHigh && !card.wakeFault)
        assertTrue(Card(0x6F, 0, 0, 0).run { relaysOn && wakeDriven && wakeHigh && !wakeFault })
        assertTrue(Card(0x47, 0, 0, 0).run { !wakeDriven && wakeHigh })
        assertTrue(Card(0x8F, 0, 0, 0).run { wakeFault && !wakeDriven && !wakeHigh })
        val tap = Tap.parse(decode("tap").payload)!!
        assertEquals(3, tap.kind)
        assertEquals(500000L, tap.rate)
        assertEquals(2000000L, tap.dataRate)
        assertEquals(listOf(2500, 2500, 0), tap.mV)
        assertEquals(listOf(7, 7, 1), tap.lineKind)
        assertEquals(77L, tap.count)
        val can = CanFrame.parseBatch(decode("can").payload)!!
        assertEquals(2, can.size)
        assertEquals(0x3A1L, can[0].id)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8), can[0].data)
        assertEquals(0x18DAF110L, can[1].id)
        assertTrue(can[1].extended && can[1].fd)
        assertEquals(12, can[1].data.size)
        assertEquals(0xAB.toByte(), can[1].data[11])
    }

    @Test fun damagedFramesAreDropped() {
        val good = hex(fromC.getValue("status"))
        val bad = good.copyOf().also { it[5] = (it[5] + 1).toByte() }
        val got = ArrayList<Int>()
        val r = FrameReader { got += it.type }
        r.push(byteArrayOf(0x41, 0x42) + byteArrayOf(0) + bad + good + good.copyOfRange(0, 4))
        r.push(good.copyOfRange(4, good.size))
        assertEquals(listOf(Msg.STATUS, Msg.STATUS), got)
        assertEquals(2L, r.bad)
        assertNull(CanFrame.parseBatch(byteArrayOf(3, 1, 0)))
    }

    @Test fun sessionHeartbeatsAndShutdown() {
        val sent = ArrayList<Frame.Decoded>()
        var shutdownSeconds = -1
        val s = Session(send = { b -> sent += Frame.decode(b, b.size - 1)!! }, firmware = "test", onShutdown = { shutdownSeconds = it })
        s.tick(0)
        assertEquals(Msg.HEARTBEAT, sent[0].type)
        assertEquals(1, sent[0].payload[4].toInt()) // wants Nova
        assertEquals(Msg.HELLO, sent[1].type)
        s.tick(50)
        assertEquals(2, sent.size) // next heartbeat only after 100 ms
        s.wantsNova = false
        s.tick(100)
        assertEquals(0, sent.last().payload[4].toInt())

        val st = hex(fromC.getValue("status"))
        s.receive(st, st.size, 120)
        assertTrue(s.state.linkUp)
        assertEquals(Why.NONE, s.state.status?.why)

        val sd = hex(fromC.getValue("shutdown"))
        s.receive(sd, sd.size, 130)
        assertEquals(5, shutdownSeconds)
        assertTrue(s.shutdownWanted)
        assertFalse("the power goes a few seconds after the acknowledgement", sent.any { it.type == Msg.SHUTDOWN_ACK })
        s.shuttingDownNow()                              // Android really shuts down
        assertEquals(Msg.SHUTDOWN_ACK, sent.last().type)
        s.tick(200)
        assertEquals(Msg.HEARTBEAT, sent.last().type)
        assertEquals(0, sent.last().payload[4].toInt()) // never asks for Nova while shutting down
        assertEquals(2, sent.last().payload[5].toInt())

        s.tick(2000) // nothing heard for > 1 s
        assertFalse(s.state.linkUp)
        assertNull(s.state.status)
        assertFalse(s.shutdownWanted)
    }

    private fun Session.hears(type: Int, now: Long, vararg p: Int) =
        Frame.encode(type, 0, ByteArray(p.size) { p[it].toByte() }).let { receive(it, it.size, now) }

    @Test fun aDriverWhoComesBackCancelsTheShutdown() {
        val sent = ArrayList<Int>()
        val s = Session(send = { b -> sent += Frame.decode(b, b.size - 1)!!.type }, firmware = "test")
        s.hears(Msg.SHUTDOWN_REQ, 0, 0, 5)
        s.hears(Msg.STATUS, 1, 3, 1, 0, 0, 0x30, 0)      // the same step's status: SHUTDOWN
        assertTrue(s.shutdownWanted)
        s.hears(Msg.STATUS, 101, 2, 1, 0, 0, 0x30, 0)    // RUN again: at once, before Android goes down
        assertFalse(s.shutdownWanted)
        assertNull(s.state.shutdownIn)
        s.shuttingDownNow()
        assertFalse(sent.contains(Msg.SHUTDOWN_ACK))
    }

    @Test fun theNrfsLinkStaysUpBetweenItsReports() {
        // it reports every 2 s and sends nothing else: with the supervisor's 1 s limit its link went up and down all the time
        var downs = 0
        val s = Session(send = {}, firmware = "test", onState = { if (!it.linkUp) downs++ }, linkTimeoutMs = Session.NRF_LINK_TIMEOUT_MS)
        s.hears(Msg.NRF_STATUS, 0, *IntArray(32))
        for (t in 20L..10_000L step 20) { if (t % 2_000 == 0L) s.hears(Msg.NRF_STATUS, t, *IntArray(32)); s.tick(t) }
        assertEquals(0, downs)
        s.tick(10_000 + Session.NRF_LINK_TIMEOUT_MS + 1)
        assertFalse(s.state.linkUp)
    }

    @Test fun aBootloaderThatCantStartIsLeftInPeace() {
        // it switches the box off after 10 quiet minutes with the ignition off: heartbeats would start those over for ever
        val sent = ArrayList<Int>()
        val s = Session(send = { b -> sent += Frame.decode(b, b.size - 1)!!.type }, firmware = "test")
        val hello = IntArray(35).also { it[0] = 1; it[1] = 1; it[34] = 4 }   // its firmware can't start
        for (t in 0L..20_000L step 20) {
            if (t % 500 == 0L) s.hears(Msg.BL_HELLO, t, *hello)
            s.tick(t)
        }
        assertEquals(emptyList<Int>(), sent)
        s.hears(Msg.STATUS, 20_010, 2, 1, 0, 0, 0x30, 0)                     // its firmware runs: at once again
        s.tick(20_010)
        assertTrue(sent.contains(Msg.HEARTBEAT))
        // and a bootloader that has gone quiet (an ordinary start) doesn't stop them for long
        s.hears(Msg.BL_HELLO, 21_000, *hello)
        sent.clear()
        s.tick(21_000 + Session.BOOT_WAIT_MS + 1)
        assertTrue(sent.contains(Msg.HEARTBEAT))
    }

    @Test fun theGearIsForgottenWithTheLink() {
        val s = Session(send = {}, firmware = "test")
        s.hears(Msg.VEHICLE, 0, 1, 0, 0, 1)
        assertNotNull(s.state.vehicle)
        s.tick(Session.LINK_TIMEOUT_MS + 1)
        assertNull(s.state.vehicle)
        s.hears(Msg.VEHICLE, 2_000, 1, 0, 0, 1)
        s.portClosed()                                   // at once, without waiting for the time limit
        assertNull(s.state.vehicle)
        assertFalse(s.state.linkUp)
    }

    /** The link goes on, but the gear's own message stopped: the last gear must not stand for the car's now. */
    @Test fun aReadingThatStopsIsForgotten() {
        val s = Session(send = {}, firmware = "test")
        s.hears(Msg.VEHICLE, 0, 1, 0, 0, 1)
        for (t in 100L..900L step 100) { s.hears(Msg.STATUS, t, 2, 1, 0, 0, 0x30, 0); s.tick(t) }
        assertNotNull(s.state.vehicle)
        s.hears(Msg.STATUS, 1_010, 2, 1, 0, 0, 0x30, 0); s.tick(1_010)
        assertNull("no gear for a second", s.state.vehicle); assertTrue(s.state.linkUp); assertNotNull(s.state.status)
        for (t in 1_100L..2_200L step 100) { s.hears(Msg.VEHICLE, t, 1, 0, 0, 1); s.tick(t) }
        assertNotNull(s.state.vehicle); assertNull("and the other way round", s.state.status)
    }

    @Test fun frameCountersAloneDontRedrawTheScreens() {
        var states = 0
        val s = Session(send = {}, firmware = "test", onState = { states++ })
        for (i in 0 until 50) s.hears(Msg.VEHICLE, i * 20L, 1, 0, 0, 1)     // a second of the same gear
        assertTrue("$states states", states <= 3)
    }

    @Test fun canFilterLayout() {
        val p = Build.canFilter(1, listOf(0x123L to 0x7FFL))
        assertArrayEquals(byteArrayOf(1, 1, 0x23, 1, 0, 0, 0xFF.toByte(), 7, 0, 0), p)
        assertNotNull(Build.hello("x"))
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
}
