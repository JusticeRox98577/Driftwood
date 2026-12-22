package org.oceanlive.nova.cast

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey

class AdbScrcpyTest {
    @Test fun adbHeader() {
        val h = AdbClient.header(AdbClient.CNXN, AdbClient.VERSION, 4096, byteArrayOf(1, 2, 3))
        val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(AdbClient.CNXN, b.int); assertEquals(AdbClient.VERSION, b.int); assertEquals(4096, b.int)
        assertEquals(3, b.int); assertEquals(6, b.int); assertEquals(AdbClient.CNXN xor -1, b.int)
        assertArrayEquals("CNXN".toByteArray(), h.copyOf(4))   // the command reads as its name on the wire
    }

    @Test fun syncHeader() = assertArrayEquals(byteArrayOf('D'.code.toByte(), 'A'.code.toByte(), 'T'.code.toByte(), 'A'.code.toByte(), 0, 1, 0, 0),
        AdbClient.syncHeader("DATA", 256))

    @Test fun recognisesTheAdbInterface() {
        assertTrue(AdbClient.isAdb(0xff, 0x42, 1))
        assertTrue(!AdbClient.isAdb(0xff, 0x42, 3))   // fastboot-style, not ADB
    }

    @Test fun androidPublicKeyStruct() {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val pub = kp.public as RSAPublicKey
        val s = AdbKey.androidPubKey(pub.modulus, 65537)
        assertEquals(4 + 4 + 256 + 256 + 4, s.size)
        val b = ByteBuffer.wrap(s).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(64, b.int)
        val n0inv = b.int.toLong() and 0xffffffffL
        // n0inv * n == -1 (mod 2^32)
        val r32 = BigInteger.ONE.shiftLeft(32)
        assertEquals(r32 - BigInteger.ONE, pub.modulus.multiply(BigInteger.valueOf(n0inv)).mod(r32))
        val modLe = ByteArray(256).also { b.get(it) }
        assertEquals(pub.modulus, BigInteger(1, modLe.reversedArray()))
        b.position(4 + 4 + 256 + 256); assertEquals(65537, b.int)
    }

    @Test fun signsLikeAdb() {
        // adb verifies RSA PKCS#1 v1.5 over the token as a SHA-1 digest: the same as SHA1withRSA over data whose SHA-1 is the token.
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val data = "nova".toByteArray(); val token = java.security.MessageDigest.getInstance("SHA-1").digest(data)
        val ours = Signature.getInstance("NONEwithRSA").run { initSign(kp.private)
            update(byteArrayOf(0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14) + token); sign() }
        assertTrue(Signature.getInstance("SHA1withRSA").run { initVerify(kp.public); update(data); verify(ours) })
    }

    @Test fun scrcpyTouchIs32BytesInV27Layout() {
        val m = Scrcpy.touch(0, 100, 200, 1280, 720)
        assertEquals(32, m.size)
        val b = ByteBuffer.wrap(m)
        assertEquals(2, b.get().toInt()); assertEquals(0, b.get().toInt()); assertEquals(-2L, b.long)
        assertEquals(100, b.int); assertEquals(200, b.int)
        assertEquals(1280, b.short.toInt() and 0xffff); assertEquals(720, b.short.toInt() and 0xffff)
        assertEquals(0xffff, b.short.toInt() and 0xffff)
        assertEquals(0, Scrcpy.touch(1, 1, 1, 10, 10).let { ByteBuffer.wrap(it, 26, 2).short.toInt() })   // no pressure on lift
    }

    @Test fun scrcpyVideoHeaders() {
        val meta = ByteBuffer.allocate(12).putInt(Scrcpy.H264).putInt(1280).putInt(720).array()
        assertEquals(Scrcpy.Meta(Scrcpy.H264, 1280, 720), Scrcpy.meta(meta))
        val p = Scrcpy.packet(ByteBuffer.allocate(12).putLong(Scrcpy.FLAG_CONFIG).putInt(42).array())
        assertTrue(p.config); assertEquals(42, p.size)
    }

    @Test fun serverCommandUsesTheBundledVersion() {
        val c = Scrcpy.startCommand()
        assertTrue(c.contains("com.genymobile.scrcpy.Server 2.7 ")); assertTrue(c.contains("audio=false")); assertTrue(c.contains("tunnel_forward=true"))
    }

    @Test fun usbReadsNeverAskForMoreThanIsComing() {
        assertEquals(512, AdbClient.usbReadSize(24, 512))           // a header: a short packet ends it
        assertEquals(512, AdbClient.usbReadSize(512, 512))          // a whole packet: asking for more would hang
        assertEquals(1024, AdbClient.usbReadSize(513, 512))
        assertEquals(16384, AdbClient.usbReadSize(100_000, 512))
        assertTrue(AdbClient.needsZeroPacket(1024, 512))
        assertTrue(!AdbClient.needsZeroPacket(24, 512)); assertTrue(!AdbClient.needsZeroPacket(0, 512))
    }

    /** A box on the other end of the wire: what Nova sends is parsed into [sent]; [say] puts a message in front of Nova. */
    private class FakeBox : AdbClient.Transport {
        val sent = java.util.concurrent.LinkedBlockingQueue<Triple<Int, Int, Int>>()
        private val toNova = java.io.PipedOutputStream()
        private val inNova = java.io.PipedInputStream(toNova, 2 * 1024 * 1024)
        private var skip = 0
        override fun write(b: ByteArray) {
            if (skip > 0) { skip = 0; return }                      // the payload of the header before
            val h = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
            sent += Triple(h.int, h.int, h.int); skip = h.int
        }
        override fun read(b: ByteArray, len: Int) { var g = 0; while (g < len) { val n = inNova.read(b, g, len - g); check(n > 0) { "closed" }; g += n } }
        override fun close() { runCatching { toNova.close() } }
        fun say(cmd: Int, a0: Int, a1: Int, data: ByteArray = ByteArray(0)) { toNova.write(AdbClient.header(cmd, a0, a1, data)); toNova.write(data); toNova.flush() }
        fun next(): Triple<Int, Int, Int>? = sent.poll(2, java.util.concurrent.TimeUnit.SECONDS)
        fun quiet() = sent.poll(150, java.util.concurrent.TimeUnit.MILLISECONDS) == null
    }

    @Test fun aStreamAnsweredTooLateIsClosedOnTheBox() {
        val box = FakeBox(); val c = AdbClient(box); c.pump()
        assertEquals(null, c.open("localabstract:scrcpy", 50))
        assertEquals(Triple(AdbClient.OPEN, 1, 0), box.next())
        box.say(AdbClient.OKAY, 77, 1)
        assertEquals(Triple(AdbClient.CLSE, 1, 77), box.next())
        box.say(AdbClient.OKAY, 77, 1)
        assertTrue(box.quiet())                                     // once
        box.close()
    }

    @Test fun aStreamNobodyReadsMakesTheBoxWait() {
        val box = FakeBox(); val c = AdbClient(box); c.pump()
        val opening = java.util.concurrent.CompletableFuture.supplyAsync { c.open("shell:x") }
        assertEquals(AdbClient.OPEN, box.next()!!.first)
        box.say(AdbClient.OKAY, 5, 1)
        val s = opening.get()!!
        val piece = ByteArray(256 * 1024)
        repeat(2) { box.say(AdbClient.WRTE, 5, 1, piece); assertEquals(Triple(AdbClient.OKAY, 1, 5), box.next()) }
        box.say(AdbClient.WRTE, 5, 1, piece)
        assertTrue(box.quiet())                                     // 768 KB unread: no OKAY, so nothing more comes
        s.readFully(piece.size); assertTrue(box.quiet())
        s.readFully(piece.size); assertEquals(Triple(AdbClient.OKAY, 1, 5), box.next())
        box.close()
    }

    @Test fun aDamagedKeyIsMadeAnew() {
        val dir = java.nio.file.Files.createTempDirectory("adbkey").toFile()
        try {
            val token = ByteArray(20) { it.toByte() }
            val first = AdbKey.load(dir).sign(token)
            assertArrayEquals(first, AdbKey.load(dir).sign(token))  // kept
            java.io.File(dir, "private.der").apply { writeBytes(readBytes().copyOf(100)) }
            val second = AdbKey.load(dir).sign(token)
            assertArrayEquals(second, AdbKey.load(dir).sign(token)) // a new one, kept again
            assertEquals(setOf("private.der", "public.der"), dir.list()!!.toSet())
        } finally { dir.deleteRecursively() }
    }
}
