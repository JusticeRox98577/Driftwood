package org.oceanlive.nova.icc

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Minimal JDWP client: injects a DEX into a debuggable process by calling
 * Class.forName(className, true, new PathClassLoader(dexPath, null)) over JDWP,
 * which triggers the Bridge static initializer and starts it with the host process's permissions.
 */
class Jdwp(private val inp: InputStream, private val out: OutputStream) {

    private var nextId = 1
    private var objIdSize = 8
    private var methodIdSize = 8
    private var refTypeIdSize = 8

    fun inject(dexPath: String, className: String): String {
        handshake()
        idSizes()

        val handlerClass = classBySignature("Landroid/os/Handler;")
        val dispatch = method(handlerClass, "dispatchMessage", "(Landroid/os/Message;)V")
        val requestId = setBreakpoint(handlerClass, dispatch)
        val thread = try {
            waitBreakpoint(requestId)
        } finally {
            try { clearBreakpoint(requestId) } catch (_: Exception) {}
        }

        try {
            val classClass = classBySignature("Ljava/lang/Class;")
            val pclClass = classBySignature("Ldalvik/system/PathClassLoader;")
            val forName = method(classClass, "forName", "(Ljava/lang/String;ZLjava/lang/ClassLoader;)Ljava/lang/Class;")
            val pclCtor = method(pclClass, "<init>", "(Ljava/lang/String;Ljava/lang/ClassLoader;)V")

            val dexStr = createString(dexPath)
            val nameStr = createString(className)

            val loader = newInstance(pclClass, thread, pclCtor, listOf(obj(dexStr), nullObj()))
            invokeStatic(classClass, thread, forName, listOf(obj(nameStr), bool(true), obj(loader)))
            return "inject ok"
        } finally {
            try { cmd(1, 9, ByteArray(0)) } catch (_: Exception) {}
        }
    }

    private fun setBreakpoint(classId: Long, methodId: Long): Int {
        val b = ByteArrayOutputStream()
        b.write(2); b.write(2); b.write(intBytes(1)); b.write(7); b.write(1)
        b.write(idBytes(classId, refTypeIdSize))
        b.write(idBytes(methodId, methodIdSize))
        b.write(longBytes(0L))
        val d = cmd(15, 1, b.toByteArray())
        return getInt(d, 0)
    }

    private fun waitBreakpoint(requestId: Int): Long {
        while (true) {
            val pkt = readPacket()
            if ((pkt.flags.toInt() and 0x80) != 0) continue
            if (pkt.errorCode != ((64 shl 8) or 100)) continue
            val d = pkt.data
            var p = 1
            val events = getInt(d, p); p += 4
            for (i in 0 until events) {
                val kind = d[p].toInt() and 0xff; p += 1
                if (kind == 2) {
                    val rid = getInt(d, p); p += 4
                    val tid = readId(d, p, objIdSize); p += objIdSize
                    p += 1 + refTypeIdSize + methodIdSize + 8
                    if (rid == requestId) return tid
                } else {
                    throw IOException("unexpected jdwp event kind $kind")
                }
            }
        }
    }

    private fun clearBreakpoint(requestId: Int) {
        val b = ByteArrayOutputStream()
        b.write(2); b.write(intBytes(requestId))
        cmd(15, 2, b.toByteArray())
    }

    private fun handshake() {
        out.write("JDWP-Handshake".toByteArray()); out.flush()
        val h = ByteArray(14); var o = 0
        while (o < 14) { val r = inp.read(h, o, 14 - o); if (r < 0) throw IOException("jdwp handshake eof"); o += r }
        if (String(h) != "JDWP-Handshake") throw IOException("bad jdwp handshake: ${String(h)}")
    }

    private fun cmd(cmdSet: Int, command: Int, data: ByteArray): ByteArray {
        val id = nextId++
        val len = 11 + data.size
        val pkt = ByteArray(len)
        putInt(pkt, 0, len); putInt(pkt, 4, id)
        pkt[8] = 0; pkt[9] = cmdSet.toByte(); pkt[10] = command.toByte()
        System.arraycopy(data, 0, pkt, 11, data.size)
        out.write(pkt); out.flush()
        while (true) {
            val reply = readPacket()
            if (reply.id == id && (reply.flags.toInt() and 0x80) != 0) {
                if (reply.errorCode != 0) throw IOException("jdwp error ${reply.errorCode} (set $cmdSet cmd $command)")
                return reply.data
            }
        }
    }

    private class Packet(val id: Int, val flags: Byte, val errorCode: Int, val data: ByteArray)

    private fun readPacket(): Packet {
        val head = readFully(11)
        val len = getInt(head, 0); val id = getInt(head, 4)
        val flags = head[8]
        val err = ((head[9].toInt() and 0xff) shl 8) or (head[10].toInt() and 0xff)
        val data = if (len > 11) readFully(len - 11) else ByteArray(0)
        return Packet(id, flags, err, data)
    }

    private fun readFully(n: Int): ByteArray {
        val b = ByteArray(n); var o = 0
        while (o < n) { val r = inp.read(b, o, n - o); if (r < 0) throw IOException("jdwp eof"); o += r }
        return b
    }

    private fun idSizes() {
        val d = cmd(1, 7, ByteArray(0))
        methodIdSize = getInt(d, 4)
        objIdSize = getInt(d, 8)
        refTypeIdSize = getInt(d, 12)
    }

    private fun classBySignature(sig: String): Long {
        val d = cmd(1, 2, jstr(sig))
        val count = getInt(d, 0)
        if (count < 1) throw IOException("class not found: $sig")
        return readId(d, 5, refTypeIdSize)
    }

    private fun method(refType: Long, name: String, signature: String): Long {
        val d = cmd(2, 5, idBytes(refType, refTypeIdSize))
        var p = 0
        val declared = getInt(d, p); p += 4
        for (i in 0 until declared) {
            val mId = readId(d, p, methodIdSize); p += methodIdSize
            val (nm, np) = rstr(d, p); p = np
            val (sg, sp) = rstr(d, p); p = sp
            p += 4
            if (nm == name && sg == signature) return mId
        }
        throw IOException("method not found: $name$signature")
    }

    private fun createString(s: String): Long {
        val d = cmd(1, 11, jstr(s))
        return readId(d, 0, objIdSize)
    }

    private fun newInstance(clazz: Long, thread: Long, ctor: Long, args: List<ByteArray>): Long {
        val b = ByteArrayOutputStream()
        b.write(idBytes(clazz, refTypeIdSize))
        b.write(idBytes(thread, objIdSize))
        b.write(idBytes(ctor, methodIdSize))
        b.write(intBytes(args.size))
        for (a in args) b.write(a)
        b.write(intBytes(1))
        val d = cmd(3, 4, b.toByteArray())
        var p = 0
        val (newObj, np) = readTagged(d, p); p = np
        val (exc, _) = readTagged(d, p)
        if (exc != 0L) throw IOException("constructor threw (exc id $exc)")
        return newObj
    }

    private fun invokeStatic(clazz: Long, thread: Long, m: Long, args: List<ByteArray>): Long {
        val b = ByteArrayOutputStream()
        b.write(idBytes(clazz, refTypeIdSize))
        b.write(idBytes(thread, objIdSize))
        b.write(idBytes(m, methodIdSize))
        b.write(intBytes(args.size))
        for (a in args) b.write(a)
        b.write(intBytes(1))
        val d = cmd(3, 3, b.toByteArray())
        var p = 0
        val (ret, np) = readTagged(d, p); p = np
        val (exc, _) = readTagged(d, p)
        if (exc != 0L) throw IOException("forName threw (exc id $exc)")
        return ret
    }

    private fun obj(id: Long): ByteArray {
        val b = ByteArray(1 + objIdSize); b[0] = 76
        putId(b, 1, id, objIdSize); return b
    }
    private fun nullObj(): ByteArray {
        val b = ByteArray(1 + objIdSize); b[0] = 76
        putId(b, 1, 0L, objIdSize); return b
    }
    private fun bool(v: Boolean): ByteArray = byteArrayOf(90, if (v) 1 else 0)

    private fun readTagged(d: ByteArray, p0: Int): Pair<Long, Int> {
        var p = p0
        val tag = d[p].toInt() and 0xff; p += 1
        return when (tag.toChar()) {
            'L','s','t','g','l','c','o','[' -> { val id = readId(d, p, objIdSize); Pair(id, p + objIdSize) }
            'Z','B' -> Pair(0L, p + 1)
            'C','S' -> Pair(0L, p + 2)
            'I','F' -> Pair(0L, p + 4)
            'J','D' -> Pair(0L, p + 8)
            'V' -> Pair(0L, p)
            else -> Pair(0L, p)
        }
    }

    private fun idBytes(id: Long, size: Int): ByteArray { val b = ByteArray(size); putId(b, 0, id, size); return b }
    private fun intBytes(v: Int): ByteArray { val b = ByteArray(4); putInt(b, 0, v); return b }
    private fun longBytes(v: Long): ByteArray { val b = ByteArray(8); for (i in 0 until 8) b[7 - i] = ((v ushr (8 * i)) and 0xff).toByte(); return b }
    private fun jstr(s: String): ByteArray {
        val u = s.toByteArray(Charsets.UTF_8); val b = ByteArray(4 + u.size)
        putInt(b, 0, u.size); System.arraycopy(u, 0, b, 4, u.size); return b
    }
    private fun rstr(d: ByteArray, p: Int): Pair<String, Int> {
        val n = getInt(d, p); val s = String(d, p + 4, n, Charsets.UTF_8); return Pair(s, p + 4 + n)
    }
    private fun readId(d: ByteArray, o: Int, size: Int): Long {
        var v = 0L; for (i in 0 until size) v = (v shl 8) or (d[o + i].toLong() and 0xff); return v
    }
    private fun putId(b: ByteArray, o: Int, v: Long, size: Int) {
        for (i in 0 until size) b[o + size - 1 - i] = ((v ushr (8 * i)) and 0xff).toByte()
    }
    private fun putInt(b: ByteArray, o: Int, v: Int) {
        b[o] = ((v ushr 24) and 0xff).toByte(); b[o + 1] = ((v ushr 16) and 0xff).toByte()
        b[o + 2] = ((v ushr 8) and 0xff).toByte(); b[o + 3] = (v and 0xff).toByte()
    }
    private fun getInt(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xff) shl 24) or ((b[o + 1].toInt() and 0xff) shl 16) or
        ((b[o + 2].toInt() and 0xff) shl 8) or (b[o + 3].toInt() and 0xff)
}
