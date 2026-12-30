package org.oceanlive.nova.icc

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Minimal ADB client for JDWP injection. Separate from [LocalAdb] (which handles shell commands
 * and the ADB-to-computer feature) because this one needs raw stream and sync-push support.
 */
class MiniAdb(private val host: String = "127.0.0.1", private val port: Int = PORT) {

    companion object {
        const val PORT = 9250
        const val EARLY_PORT = 5555
        const val A_CNXN = 0x4e584e43
        const val A_AUTH = 0x48545541
        const val A_OPEN = 0x4e45504f
        const val A_OKAY = 0x59414b4f
        const val A_WRTE = 0x45545257
        const val A_CLSE = 0x45534c43
        const val A_VERSION = 0x01000001
        const val MAXDATA = 256 * 1024
    }

    private lateinit var sock: Socket
    private lateinit var inp: InputStream
    private lateinit var out: OutputStream
    private var nextLocalId = 1

    fun connect(waitMs: Long = 12_000) {
        val deadline = System.currentTimeMillis() + waitMs
        var lastErr: Exception? = null
        while (System.currentTimeMillis() < deadline) {
            for (p in intArrayOf(port, EARLY_PORT)) {
                if (System.currentTimeMillis() >= deadline) break
                try {
                    sock = Socket()
                    sock.connect(InetSocketAddress(host, p), 3000)
                    sock.tcpNoDelay = true
                    inp = sock.getInputStream()
                    out = sock.getOutputStream()
                    sendMessage(A_CNXN, A_VERSION, MAXDATA, "host::features=shell_v2,cmd\u0000".toByteArray())
                    val m = readMessage()
                    when (m.cmd) {
                        A_CNXN -> return
                        A_AUTH -> throw IOException("adbd on port $p requires AUTH; keyless connect refused")
                        else -> throw IOException("unexpected handshake reply 0x${Integer.toHexString(m.cmd)} on port $p")
                    }
                } catch (e: Exception) {
                    lastErr = e
                    try { sock.close() } catch (_: Exception) {}
                }
            }
            Thread.sleep(500)
        }
        throw IOException("connect to adbd failed (tried ports $PORT and $EARLY_PORT)", lastErr)
    }

    fun shell(command: String, timeoutMs: Int = 60_000): String {
        val (sIn, sOut) = openStream("shell:$command")
        val buf = ByteArrayOutputStream()
        try {
            sock.soTimeout = timeoutMs
            val tmp = ByteArray(8192)
            while (true) {
                val n = sIn.read(tmp)
                if (n < 0) break
                buf.write(tmp, 0, n)
            }
        } catch (_: IOException) {
        } finally {
            try { sOut.close() } catch (_: Exception) {}
            sock.soTimeout = 0
        }
        return buf.toString("UTF-8")
    }

    fun push(bytes: ByteArray, remotePath: String, mode: Int = 0x81A4) {
        val localId = nextLocalId++
        sendMessage(A_OPEN, localId, 0, "sync:\u0000".toByteArray())
        var ok = readMessage()
        while (ok.arg1 != localId) ok = readMessage()
        require(ok.cmd == A_OKAY) { "sync open refused" }
        val remoteId = ok.arg0

        fun wrteSync(payload: ByteArray) {
            sendMessage(A_WRTE, localId, remoteId, payload)
            val r = readMessage()
            require(r.cmd == A_OKAY) { "sync WRTE not acked" }
        }

        val spec = "$remotePath,$mode".toByteArray()
        wrteSync(syncReq("SEND", spec.size) + spec)
        var off = 0
        while (off < bytes.size) {
            val n = minOf(64 * 1024, bytes.size - off)
            wrteSync(syncReq("DATA", n) + bytes.copyOfRange(off, off + n))
            off += n
        }
        wrteSync(syncReq("DONE", (System.currentTimeMillis() / 1000).toInt()))
        val reply = readStreamPayload(localId, remoteId)
        val id = String(reply, 0, minOf(4, reply.size))
        if (id == "FAIL") throw IOException("push failed: " + String(reply, 8, reply.size - 8))
        sendMessage(A_CLSE, localId, remoteId, ByteArray(0))
    }

    fun openStream(service: String): Pair<InputStream, OutputStream> {
        val localId = nextLocalId++
        sendMessage(A_OPEN, localId, 0, (service + "\u0000").toByteArray())
        var ok = readMessage()
        while (ok.arg1 != localId) ok = readMessage()
        if (ok.cmd != A_OKAY) throw IOException("service '$service' refused (0x${Integer.toHexString(ok.cmd)})")
        val remoteId = ok.arg0

        val pending = ByteArrayOutputStream()
        var closed = false

        fun fill() {
            while (pending.size() == 0 && !closed) {
                val m = readMessage()
                when (m.cmd) {
                    A_WRTE -> {
                        pending.write(m.data)
                        sendMessage(A_OKAY, localId, remoteId, ByteArray(0))
                    }
                    A_CLSE -> { closed = true }
                    A_OKAY -> {}
                    else -> {}
                }
            }
        }

        val rawIn = object : InputStream() {
            private var bufData = ByteArray(0)
            private var pos = 0
            override fun read(): Int {
                val one = ByteArray(1)
                val n = read(one, 0, 1)
                return if (n <= 0) -1 else one[0].toInt() and 0xff
            }
            override fun read(b: ByteArray, o: Int, l: Int): Int {
                if (pos >= bufData.size) {
                    if (pending.size() == 0) fill()
                    if (pending.size() == 0 && closed) return -1
                    bufData = pending.toByteArray(); pending.reset(); pos = 0
                    if (bufData.isEmpty()) return -1
                }
                val n = minOf(l, bufData.size - pos)
                System.arraycopy(bufData, pos, b, o, n); pos += n
                return n
            }
        }

        val rawOut = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, o: Int, l: Int) {
                var off = o; var left = l
                while (left > 0) {
                    val n = minOf(MAXDATA, left)
                    sendMessage(A_WRTE, localId, remoteId, b.copyOfRange(off, off + n))
                    var acked = false
                    while (!acked) {
                        val m = readMessage()
                        when (m.cmd) {
                            A_OKAY -> acked = true
                            A_WRTE -> { pending.write(m.data); sendMessage(A_OKAY, localId, remoteId, ByteArray(0)) }
                            A_CLSE -> { closed = true; acked = true }
                            else -> {}
                        }
                    }
                    off += n; left -= n
                }
            }
            override fun close() {
                try { sendMessage(A_CLSE, localId, remoteId, ByteArray(0)) } catch (_: Exception) {}
            }
        }
        return Pair(rawIn, rawOut)
    }

    private fun readStreamPayload(localId: Int, remoteId: Int): ByteArray {
        while (true) {
            val m = readMessage()
            if (m.cmd == A_WRTE) {
                sendMessage(A_OKAY, localId, remoteId, ByteArray(0))
                return m.data
            }
            if (m.cmd == A_CLSE) return ByteArray(0)
        }
    }

    private data class Message(val cmd: Int, val arg0: Int, val arg1: Int, val data: ByteArray)

    private fun sendMessage(cmd: Int, arg0: Int, arg1: Int, data: ByteArray) {
        val header = ByteArray(24)
        putLE(header, 0, cmd)
        putLE(header, 4, arg0)
        putLE(header, 8, arg1)
        putLE(header, 12, data.size)
        putLE(header, 16, checksum(data))
        putLE(header, 20, cmd xor -1)
        out.write(header)
        if (data.isNotEmpty()) out.write(data)
        out.flush()
    }

    private fun readMessage(): Message {
        val header = readFully(24)
        val cmd = getLE(header, 0)
        val arg0 = getLE(header, 4)
        val arg1 = getLE(header, 8)
        val len = getLE(header, 12)
        val data = if (len > 0) readFully(len) else ByteArray(0)
        return Message(cmd, arg0, arg1, data)
    }

    private fun readFully(n: Int): ByteArray {
        val b = ByteArray(n); var off = 0
        while (off < n) {
            val r = inp.read(b, off, n - off)
            if (r < 0) throw IOException("adb stream closed")
            off += r
        }
        return b
    }

    private fun syncReq(id: String, n: Int): ByteArray {
        val b = ByteArray(8)
        System.arraycopy(id.toByteArray(), 0, b, 0, 4)
        putLE(b, 4, n)
        return b
    }

    private fun checksum(data: ByteArray): Int {
        var sum = 0
        for (x in data) sum += (x.toInt() and 0xff)
        return sum
    }

    private fun putLE(b: ByteArray, o: Int, v: Int) {
        b[o] = (v and 0xff).toByte()
        b[o + 1] = ((v ushr 8) and 0xff).toByte()
        b[o + 2] = ((v ushr 16) and 0xff).toByte()
        b[o + 3] = ((v ushr 24) and 0xff).toByte()
    }

    private fun getLE(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xff) or
        ((b[o + 1].toInt() and 0xff) shl 8) or
        ((b[o + 2].toInt() and 0xff) shl 16) or
        ((b[o + 3].toInt() and 0xff) shl 24)

    fun close() { try { sock.close() } catch (_: Exception) {} }
}
