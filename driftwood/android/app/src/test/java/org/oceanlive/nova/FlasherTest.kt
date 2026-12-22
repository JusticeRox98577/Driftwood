package org.oceanlive.nova

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.link.BootHello
import org.oceanlive.nova.link.Flasher
import org.oceanlive.nova.link.Frame
import org.oceanlive.nova.link.Msg
import org.oceanlive.nova.link.Session

/** A stand-in for fw/lib/novaboot's session: takes the protocol the way the bootloader does. */
class FakeBootloader(val target: Int, val failAt: Int = -1, val dropEvery: Int = 0) {
    var flash = ByteArray(0)
    var started = false
    var inBootloader = false
    private var next = 0
    private var size = 0
    private var count = 0

    private fun result(type: Int, err: Int, n: Int) =
        byteArrayOf(type.toByte(), err.toByte(), n.toByte(), (n ushr 8).toByte(), (n ushr 16).toByte(), (n ushr 24).toByte())

    fun hello() = ByteArray(35).also { it[0] = 1; it[1] = target.toByte(); it[2] = (0x10 * target).toByte() }

    /** a message for this bootloader; returns (type, payload) answers */
    fun handle(type: Int, p: ByteArray): List<Pair<Int, ByteArray>> {
        if (dropEvery > 0 && ++count % dropEvery == 0) return emptyList() // a lost message
        return when (type) {
            Msg.BOOT_ENTER -> { inBootloader = true; listOf(Msg.BL_HELLO to hello()) }
            Flasher.BL_BEGIN -> {
                size = (p[12].toInt() and 0xFF) or ((p[13].toInt() and 0xFF) shl 8)
                flash = ByteArray(0x100 + size); p.copyInto(flash); next = 0
                listOf(Msg.BL_RESULT to result(type, 0, 0))
            }
            Flasher.BL_DATA -> {
                val off = (p[0].toInt() and 0xFF) or ((p[1].toInt() and 0xFF) shl 8)
                if (off == next) { p.copyInto(flash, 0x100 + off, 4); next += p.size - 4 }
                listOf(Msg.BL_RESULT to result(type, if (off <= next) 0 else 10, next))
            }
            Flasher.BL_END -> listOf(Msg.BL_RESULT to result(type, if (failAt == Flasher.BL_END) 4 else 0, next))
            Msg.BL_RUN -> { started = true; listOf(Msg.BL_RESULT to result(type, 0, 0)) }
            else -> emptyList()
        }
    }
}

class FlasherTest {
    private fun image(target: Int, size: Int) = ByteArray(0x100 + size) { i ->
        when (i) { 0 -> 0x4E; 1 -> 0x56; 2 -> 0x49; 3 -> 0x4D; 4 -> 1; 5 -> target; 8 -> 3; 9 -> 0; 10 -> 2; 11 -> 0; 12 -> (size and 0xFF); 13 -> (size ushr 8); in 14 until 64 -> 0; in 128 until 0x100 -> 0; else -> (i * 13) }.toByte() // like a real image: the header area after the signature is zero
    }

    /** wires a Session to a fake supervisor (direct) or card (relayed) bootloader */
    private fun run(target: Int, bl: FakeBootloader, img: ByteArray): Pair<Boolean, String> {
        var done: Pair<Boolean, String>? = null
        val inbox = ArrayList<ByteArray>()
        lateinit var s: Session
        s = Session(send = { b ->
            val f = Frame.decode(b, b.size - 1)!!
            val (type, p) = if (f.type == Msg.CARD_BL) (f.payload[0].toInt() and 0xFF) to f.payload.copyOfRange(1, f.payload.size)
            else f.type to f.payload
            if ((f.type == Msg.CARD_BL) != (target == Msg.TARGET_CARD) && f.type != Msg.HEARTBEAT && f.type != Msg.HELLO) return@Session
            if (f.type == Msg.HEARTBEAT || f.type == Msg.HELLO) return@Session
            for ((t, q) in bl.handle(type, p)) {
                inbox += if (target == Msg.TARGET_CARD) Frame.encode(Msg.CARD_BL_REPLY, 0, byteArrayOf(t.toByte()) + q)
                else Frame.encode(t, 0, q)
            }
        }, firmware = "t")
        var now = 0L
        s.flash(target, img, now) { ok, why -> done = ok to why }
        while (done == null && now < 600_000) {
            now += 50
            while (inbox.isNotEmpty()) { val m = inbox.removeAt(0); s.receive(m, m.size, now) }
            s.tick(now)
        }
        return done ?: (false to "timeout")
    }

    @Test fun updatesTheSupervisor() {
        val img = image(Msg.TARGET_SUPERVISOR, 4321)
        val bl = FakeBootloader(Msg.TARGET_SUPERVISOR)
        assertEquals(true to "installed", run(Msg.TARGET_SUPERVISOR, bl, img))
        assertArrayEquals(img, bl.flash)
        assertTrue(bl.started)
        assertEquals(0x00020003L, Flasher.imageVersion(img, Msg.TARGET_SUPERVISOR))
    }

    @Test fun updatesTheCardThroughTheSupervisor() {
        val img = image(Msg.TARGET_CARD, 3000)
        val bl = FakeBootloader(Msg.TARGET_CARD)
        assertEquals(true to "installed", run(Msg.TARGET_CARD, bl, img))
        assertArrayEquals(img, bl.flash)
    }

    /** What [hello] says makes the flasher answer; returns the message types it sent after it. */
    private fun answers(hello: BootHello, img: ByteArray): Pair<List<Int>, String?> {
        val sent = ArrayList<Int>()
        var why: String? = null
        val f = Flasher(Msg.TARGET_SUPERVISOR, img, { type, _ -> sent += type }) { _, w -> why = w }
        f.start(0)
        sent.clear()
        f.onHello(hello, 10)
        return sent to why
    }
    private fun hello(version: Long, dev: Boolean = false, valid: Boolean = true) =
        BootHello(Msg.TARGET_SUPERVISOR, "00", valid, 0, version, dev, 0, 0, 0, 0, ByteArray(35))

    @Test fun nothingIsErasedForAnOlderVersionOrADevelopersBuild() {
        val img = image(Msg.TARGET_SUPERVISOR, 500)          // 0.2.3
        assertEquals(listOf(Flasher.BL_BEGIN), answers(hello(0x00020002), img).first)
        assertEquals(listOf(Flasher.BL_BEGIN), answers(hello(0x00020003, valid = false), img).first)   // the same again repairs it
        for (h in listOf(hello(0x00020003), hello(0x00030000), hello(0x00010000, dev = true))) {
            val (sent, why) = answers(h, img)
            assertEquals(emptyList<Int>(), sent)
            assertNotNull(why)
        }
    }

    @Test fun aFileThatIsNoUpdateFailsInsteadOfThrowing() {
        var r: Pair<Boolean, String>? = null
        Session(send = {}, firmware = "t").flash(Msg.TARGET_SUPERVISOR, ByteArray(10), 0) { ok, why -> r = ok to why }
        assertEquals(false, r?.first)
    }

    @Test fun survivesLostMessages() {
        val img = image(Msg.TARGET_SUPERVISOR, 2000)
        val bl = FakeBootloader(Msg.TARGET_SUPERVISOR, dropEvery = 4)
        assertEquals(true, run(Msg.TARGET_SUPERVISOR, bl, img).first)
        assertArrayEquals(img, bl.flash)
    }

    @Test fun reportsARefusedImage() {
        val r = run(Msg.TARGET_SUPERVISOR, FakeBootloader(Msg.TARGET_SUPERVISOR, failAt = Flasher.BL_END), image(1, 500))
        assertEquals(false, r.first)
        assertTrue(r.second, r.second.startsWith("signature does not match"))
    }
}
