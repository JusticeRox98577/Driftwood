package org.oceanlive.nova.cast

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * A small ADB client (the same protocol a computer's `adb` speaks) for Nova Link over USB: Nova on the ICC
 * talks to an AI box (or any Android device with USB debugging on), several streams at once. The first time,
 * the box asks "Allow USB debugging?" for Nova's key; with "Always allow" ticked it never asks again.
 */
class AdbClient internal constructor(private val io: Transport) : Closeable {

    /** The wire: USB bulk endpoints or a TCP socket (adb over Wi-Fi). */
    interface Transport : Closeable { fun write(b: ByteArray); fun read(b: ByteArray, len: Int) }

    class Stream internal constructor(private val c: AdbClient, val localId: Int) : Closeable {
        @Volatile var remoteId = 0
        internal val incoming = LinkedBlockingQueue<ByteArray>()
        internal val okays = LinkedBlockingQueue<Boolean>()
        @Volatile var closed = false
        private var pending: ByteArray? = null; private var pos = 0

        // ADB's flow control: the box sends the next piece only after an OKAY. It is held back while MAX_WAITING bytes
        // wait here unread, so a stream nobody reads can't fill the memory.
        private val flow = Any()
        private var waiting = 0
        private var owedOkay = false

        internal fun arrived(data: ByteArray) {
            val ok = synchronized(flow) { waiting += data.size; (waiting <= MAX_WAITING).also { owedOkay = !it } }
            incoming.offer(data)
            if (ok) c.send(OKAY, localId, remoteId)
        }

        private fun taken(p: ByteArray): ByteArray {
            val ok = synchronized(flow) { waiting -= p.size; (owedOkay && waiting <= MAX_WAITING / 2).also { if (it) owedOkay = false } }
            if (ok) runCatching { c.send(OKAY, localId, remoteId) }
            return p
        }

        /** Sends [data] in pieces the box accepts, waiting for each to be taken (ADB's flow control). */
        fun write(data: ByteArray) {
            var off = 0
            while (off < data.size) {
                check(!closed) { "stream closed" }
                val n = minOf(c.maxData, data.size - off)
                c.send(WRTE, localId, remoteId, data.copyOfRange(off, off + n))
                okays.poll(10, TimeUnit.SECONDS) ?: error("box stopped answering")
                off += n
            }
        }

        /** Reads exactly [len] bytes. */
        fun readFully(len: Int): ByteArray {
            val out = ByteArray(len); var got = 0
            while (got < len) {
                val p = pending ?: taken(incoming.take()).also { if (it.isEmpty()) { closed = true; error("stream closed") } }.also { pending = it; pos = 0 }
                val n = minOf(len - got, p.size - pos)
                System.arraycopy(p, pos, out, got, n); got += n; pos += n
                if (pos == p.size) pending = null
            }
            return out
        }

        /** Everything until the box closes the stream (for short shell commands). */
        fun readAll(timeoutMs: Long = 15_000): String {
            val b = ByteArrayOutputStream(); val end = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < end) {
                val p = taken(incoming.poll(200, TimeUnit.MILLISECONDS) ?: continue)
                if (p.isEmpty()) break
                b.write(p)
            }
            return b.toString()
        }

        fun input(): InputStream = object : InputStream() {
            override fun read(): Int = readFully(1)[0].toInt() and 0xff
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                val p = pending ?: taken(incoming.take()).also { if (it.isEmpty()) { closed = true; return -1 }; pending = it; pos = 0 }
                val n = minOf(len, p.size - pos)
                System.arraycopy(p, pos, b, off, n); pos += n
                if (pos == p.size) pending = null
                return n
            }
        }

        fun output(): OutputStream = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) = this@Stream.write(b.copyOfRange(off, off + len))
        }

        override fun close() { if (!closed) { closed = true; runCatching { c.send(CLSE, localId, remoteId) } }; c.streams.remove(localId) }
    }

    @Volatile var maxData = 4096; private set
    private val nextId = AtomicInteger(1)
    internal val streams = ConcurrentHashMap<Int, Stream>()
    private val opens = ConcurrentHashMap<Int, LinkedBlockingQueue<Boolean>>()
    /** Streams given up on before the box answered: a late answer is closed at once, so the box doesn't keep the stream. */
    private val givenUp = HashSet<Int>()
    private val sendLock = Any()
    @Volatile private var alive = true

    internal fun send(cmd: Int, a0: Int, a1: Int, data: ByteArray = ByteArray(0)) = synchronized(sendLock) {
        io.write(header(cmd, a0, a1, data)); if (data.isNotEmpty()) io.write(data)
    }

    private fun readMessage(): Triple<IntArray, ByteArray, Int> {
        val h = ByteArray(24); io.read(h, 24)
        val bb = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = bb.int; val a0 = bb.int; val a1 = bb.int; val len = bb.int
        require(len in 0..(1 shl 20)) { "bad ADB message" }
        val data = ByteArray(len); if (len > 0) io.read(data, len)
        return Triple(intArrayOf(cmd, a0, a1), data, len)
    }

    /** Connects, with the key handshake; [onAsk] is told when the box shows "Allow USB debugging?". */
    private fun handshake(key: AdbKey, onAsk: () -> Unit) {
        send(CNXN, VERSION, 256 * 1024, "host::nova\u0000".toByteArray())
        var signed = false
        while (true) {
            val (m, data, _) = readMessage()
            when (m[0]) {
                CNXN -> { maxData = minOf(m[2], 256 * 1024).coerceAtLeast(4096); return }
                AUTH -> if (m[1] == AUTH_TOKEN) {
                    if (!signed) { send(AUTH, AUTH_SIGNATURE, 0, key.sign(data)); signed = true }
                    else { send(AUTH, AUTH_RSAPUBLICKEY, 0, key.publicKeyAdb()); onAsk() }
                }
            }
        }
    }

    internal fun pump() = thread(name = "adb-read", isDaemon = true) {
        try {
            while (alive) {
                val (m, data, _) = readMessage()
                val (cmd, a0, a1) = Triple(m[0], m[1], m[2])
                when (cmd) {
                    OKAY -> {
                        val late = synchronized(givenUp) {
                            val s = streams[a1]
                            if (s == null) givenUp.remove(a1)
                            else { if (s.remoteId == 0) { s.remoteId = a0; opens.remove(a1)?.offer(true) } else s.okays.offer(true); false }
                        }
                        if (late) send(CLSE, a1, a0)
                    }
                    WRTE -> { val s = streams[a1] ?: continue; s.arrived(data) }
                    CLSE -> { val s = streams[a1] ?: continue
                        opens.remove(a1)?.offer(false); s.closed = true; s.incoming.offer(ByteArray(0)); streams.remove(a1) }
                }
            }
        } catch (_: Exception) {
        } finally {
            alive = false
            streams.values.forEach { it.closed = true; it.incoming.offer(ByteArray(0)); it.okays.offer(false) }
            opens.values.forEach { it.offer(false) }
        }
    }

    /** Opens a stream to [destination] (e.g. "shell:ls", "sync:", "localabstract:scrcpy"); null if refused. */
    fun open(destination: String, timeoutMs: Long = 5000): Stream? {
        val id = nextId.getAndIncrement()
        val s = Stream(this, id); streams[id] = s
        val q = LinkedBlockingQueue<Boolean>(); opens[id] = q
        send(OPEN, id, 0, "$destination\u0000".toByteArray())
        val answer = q.poll(timeoutMs, TimeUnit.MILLISECONDS)
        if (answer == true) return s
        // Refused, or no answer in time. An answer that comes just now, or later, must not leave the stream open on the
        // box (scrcpy would send its picture into it).
        val justOpened = synchronized(givenUp) {
            streams.remove(id); opens.remove(id)
            if (answer == null && s.remoteId == 0) givenUp += id
            s.remoteId != 0
        }
        if (justOpened) runCatching { send(CLSE, id, s.remoteId) }
        return null
    }

    fun shell(command: String): String = open("shell:$command")?.use { it.readAll() } ?: ""

    /** Copies [file] to [remotePath] on the box (ADB's file sync). */
    fun push(file: File, remotePath: String, mode: Int = 420 /* 0644 */) {
        val s = open("sync:") ?: error("the box refused file copy")
        s.use {
            val spec = "$remotePath,${0x8000 or mode}".toByteArray()
            it.write(syncHeader("SEND", spec.size) + spec)
            file.inputStream().use { inp ->
                val buf = ByteArray(64 * 1024)
                while (true) { val n = inp.read(buf); if (n <= 0) break; it.write(syncHeader("DATA", n) + buf.copyOf(n)) }
            }
            it.write(syncHeader("DONE", (System.currentTimeMillis() / 1000).toInt()))
            val r = String(it.readFully(8), 0, 4)
            check(r == "OKAY") { "the box couldn't save the file ($r)" }
            runCatching { it.write(syncHeader("QUIT", 0)) }
        }
    }

    override fun close() { alive = false; runCatching { io.close() } }

    companion object {
        const val CNXN = 0x4e584e43; const val AUTH = 0x48545541; const val OPEN = 0x4e45504f
        const val OKAY = 0x59414b4f; const val CLSE = 0x45534c43; const val WRTE = 0x45545257
        const val VERSION = 0x01000001
        const val AUTH_TOKEN = 1; const val AUTH_SIGNATURE = 2; const val AUTH_RSAPUBLICKEY = 3
        /** Unread bytes a stream may hold before the box has to wait. */
        const val MAX_WAITING = 512 * 1024
        private const val USB_CHUNK = 16384

        /**
         * Pure: how much to ask USB for when [left] bytes are still expected: no more than that, rounded up to whole
         * packets. A bulk read ends only when the buffer is full or a short packet comes, and the box sends no empty one,
         * so asking for more would wait for the box's next message whenever the length is a whole number of packets.
         */
        fun usbReadSize(left: Int, packet: Int, max: Int = USB_CHUNK): Int = minOf(max, (left + packet - 1) / packet * packet)

        /** Pure: whether a transfer of [size] bytes must be ended with an empty packet (a whole number of packets). */
        fun needsZeroPacket(size: Int, packet: Int): Boolean = size > 0 && size % packet == 0

        /** Pure: one ADB message header (little-endian; checksum = byte sum; magic = command xor all ones). */
        fun header(cmd: Int, a0: Int, a1: Int, data: ByteArray): ByteArray {
            var sum = 0; for (b in data) sum += b.toInt() and 0xff
            return ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(cmd).putInt(a0).putInt(a1).putInt(data.size).putInt(sum).putInt(cmd xor -1).array()
        }

        /** Pure: a sync request: 4-letter id and a little-endian number. */
        fun syncHeader(id: String, n: Int): ByteArray =
            ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).put(id.toByteArray()).putInt(n).array()

        /** Pure: whether a USB interface is ADB (vendor class 0xff, subclass 0x42, protocol 1). */
        fun isAdb(cls: Int, sub: Int, proto: Int) = cls == 0xff && sub == 0x42 && proto == 1

        fun adbInterface(d: UsbDevice): UsbInterface? =
            (0 until d.interfaceCount).map { d.getInterface(it) }.firstOrNull { isAdb(it.interfaceClass, it.interfaceSubclass, it.interfaceProtocol) }

        /**
         * Connects over USB to [device] (Nova must already have permission for it). [opened] gets the connection before the
         * handshake, which waits as long as the box shows its question: closing it ends the wait.
         */
        fun usb(context: Context, device: UsbDevice, onAsk: () -> Unit, opened: (Closeable) -> Unit = {}): AdbClient {
            val um = context.getSystemService(UsbManager::class.java)
            val itf = adbInterface(device) ?: error("${device.productName ?: "This device"} has no USB debugging connection")
            val conn = um.openDevice(device) ?: error("couldn't open the USB device")
            val t = try {
                check(conn.claimInterface(itf, true)) { "couldn't claim USB debugging" }
                var inEp: UsbEndpoint? = null; var outEp: UsbEndpoint? = null
                for (i in 0 until itf.endpointCount) {
                    val e = itf.getEndpoint(i)
                    if (e.type == UsbConstants.USB_ENDPOINT_XFER_BULK) { if (e.direction == UsbConstants.USB_DIR_IN) inEp = e else outEp = e }
                }
                UsbTransport(conn, itf, inEp ?: error("no USB input"), outEp ?: error("no USB output"))
            } catch (e: Throwable) { runCatching { conn.releaseInterface(itf) }; conn.close(); throw e }
            return over(context, t, onAsk, opened)
        }

        /** The client on an open connection, which is closed again when the handshake fails. */
        private fun over(context: Context, t: Transport, onAsk: () -> Unit, opened: (Closeable) -> Unit): AdbClient = try {
            opened(t)
            AdbClient(t).also { it.handshake(AdbKey.get(context), onAsk); it.pump() }
        } catch (e: Throwable) { runCatching { t.close() }; throw e }

        /** Connects over the network (a box with "adb over Wi-Fi" on port 5555). */
        fun tcp(context: Context, host: String, port: Int = 5555, onAsk: () -> Unit, opened: (Closeable) -> Unit = {}): AdbClient {
            val s = Socket()
            try { s.tcpNoDelay = true; s.connect(InetSocketAddress(host, port), 8000) } catch (e: Throwable) { runCatching { s.close() }; throw e }
            val inp = s.getInputStream(); val out = s.getOutputStream()
            val t = object : Transport {
                override fun write(b: ByteArray) { out.write(b); out.flush() }
                override fun read(b: ByteArray, len: Int) { var g = 0; while (g < len) { val n = inp.read(b, g, len - g); if (n < 0) error("closed"); g += n } }
                override fun close() = s.close()
            }
            return over(context, t, onAsk, opened)
        }
    }

    private class UsbTransport(val conn: UsbDeviceConnection, val itf: UsbInterface, val inEp: UsbEndpoint, val outEp: UsbEndpoint) : Transport {
        private var buf = ByteArray(0); private var have = 0; private var at = 0
        private val chunk = ByteArray(USB_CHUNK)
        private val closed = java.util.concurrent.atomic.AtomicBoolean()
        override fun write(b: ByteArray) {
            var off = 0
            while (off < b.size) {
                val n = conn.bulkTransfer(outEp, b, off, minOf(16384, b.size - off), 5000)
                check(n > 0) { "USB write failed" }
                off += n
            }
            if (needsZeroPacket(b.size, outEp.maxPacketSize)) check(conn.bulkTransfer(outEp, b, 0, 0, 5000) >= 0) { "USB write failed" }
        }
        override fun read(b: ByteArray, len: Int) {
            var got = 0
            while (got < len) {
                if (at == have) {
                    val n = conn.bulkTransfer(inEp, chunk, usbReadSize(len - got, inEp.maxPacketSize), 0)
                    check(n >= 0) { "USB read failed" }
                    buf = chunk; have = n; at = 0
                    if (n == 0) continue
                }
                val n = minOf(len - got, have - at)
                System.arraycopy(buf, at, b, got, n); at += n; got += n
            }
        }
        override fun close() { if (closed.compareAndSet(false, true)) { runCatching { conn.releaseInterface(itf) }; conn.close() } }
    }
}

/** Nova's own ADB key (RSA 2048), kept in its private files; the box remembers it after "Always allow". */
class AdbKey private constructor(private val priv: PrivateKey, private val pub: RSAPublicKey) {

    /** Signs the box's 20-byte token the way adb does (PKCS#1 v1.5 with the SHA-1 prefix, token as the digest). */
    fun sign(token: ByteArray): ByteArray =
        Signature.getInstance("NONEwithRSA").run { initSign(priv); update(SHA1_PREFIX + token); sign() }

    /** The public key in Android's own format, base64, then " nova@ocean" and a terminating zero. */
    fun publicKeyAdb(): ByteArray = (Base64.encodeToString(androidPubKey(pub.modulus, pub.publicExponent.toInt()), Base64.NO_WRAP) + " nova@ocean\u0000").toByteArray()

    companion object {
        private val SHA1_PREFIX = byteArrayOf(0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14)
        @Volatile private var cached: AdbKey? = null

        fun get(context: Context): AdbKey = cached ?: synchronized(this) {
            cached ?: load(File(context.filesDir, "adbkey")).also { cached = it }
        }

        /** The key kept in [dir], or a new one when there is none or the files are damaged (a power cut while writing). */
        internal fun load(dir: File): AdbKey {
            dir.mkdirs()
            val pf = File(dir, "private.der"); val uf = File(dir, "public.der")
            val kf = KeyFactory.getInstance("RSA")
            if (pf.exists() && uf.exists()) runCatching {
                return AdbKey(kf.generatePrivate(PKCS8EncodedKeySpec(pf.readBytes())), kf.generatePublic(X509EncodedKeySpec(uf.readBytes())) as RSAPublicKey)
            }
            val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            save(pf, kp.private.encoded); save(uf, kp.public.encoded)
            return AdbKey(kp.private, kp.public as RSAPublicKey)
        }

        /** Written whole or not at all: a temporary file, synced, then renamed. */
        private fun save(f: File, bytes: ByteArray) {
            val tmp = File(f.path + ".tmp")
            java.io.FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
            check(tmp.renameTo(f)) { "couldn't keep the key" }
        }

        /**
         * Pure: Android's RSA public key struct (mincrypt): word count, n0inv, modulus (little-endian),
         * R^2 mod n (little-endian), exponent. 2048-bit keys: 64 words.
         */
        fun androidPubKey(n: BigInteger, e: Int): ByteArray {
            val words = 64
            val r32 = BigInteger.ONE.shiftLeft(32)
            val n0inv = n.mod(r32).modInverse(r32).negate().mod(r32).toLong().toInt()
            val rr = BigInteger.ONE.shiftLeft(words * 32).pow(2).mod(n)
            fun le(v: BigInteger): ByteArray {
                val be = v.toByteArray(); val out = ByteArray(words * 4)
                for (i in out.indices) { val j = be.size - 1 - i; if (j >= 0) out[i] = be[j] }
                return out
            }
            return ByteBuffer.allocate(4 + 4 + words * 4 * 2 + 4).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(words).putInt(n0inv).put(le(n)).put(le(rr)).putInt(e).array()
        }
    }
}
