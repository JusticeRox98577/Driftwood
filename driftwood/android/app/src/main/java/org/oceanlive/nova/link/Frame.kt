package org.oceanlive.nova.link

/**
 * Nova link framing, the same bytes as fw/lib/novalink (docs/software.md, "Nova link"):
 *
 *     COBS( type:u8 | seq:u8 | len:u16 LE | payload | crc16:u16 LE ) 0x00
 *
 * CRC-16/CCITT-FALSE over type..payload. Pure Kotlin: tested on the PC against vectors made by the C library.
 */
object Frame {
    const val MAX_PAYLOAD = 512
    private const val HEADER = 4

    fun crc16(data: ByteArray, from: Int = 0, to: Int = data.size, start: Int = 0xFFFF): Int {
        var crc = start
        for (i in from until to) {
            crc = crc xor ((data[i].toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if (crc and 0x8000 != 0) ((crc shl 1) xor 0x1021) and 0xFFFF else (crc shl 1) and 0xFFFF
            }
        }
        return crc
    }

    fun cobsEncode(data: ByteArray): ByteArray {
        val out = ByteArray(data.size + data.size / 254 + 2)
        var codeAt = 0
        var o = 1
        var code = 1
        for (b in data) {
            if (b.toInt() == 0) {
                out[codeAt] = code.toByte()
                codeAt = o++
                code = 1
            } else {
                out[o++] = b
                if (++code == 0xFF) {
                    out[codeAt] = code.toByte()
                    codeAt = o++
                    code = 1
                }
            }
        }
        out[codeAt] = code.toByte()
        return out.copyOf(o)
    }

    /** null when [data] is not valid COBS. */
    fun cobsDecode(data: ByteArray, len: Int = data.size): ByteArray? {
        val out = ByteArray(len)
        var i = 0
        var o = 0
        while (i < len) {
            val code = data[i++].toInt() and 0xFF
            if (code == 0) return null
            for (k in 1 until code) {
                if (i >= len || data[i].toInt() == 0) return null
                out[o++] = data[i++]
            }
            if (code != 0xFF && i < len) out[o++] = 0
        }
        return out.copyOf(o)
    }

    /** A complete frame, delimiter included, ready to write to the UART. */
    fun encode(type: Int, seq: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        require(payload.size <= MAX_PAYLOAD) { "payload too long" }
        val raw = ByteArray(HEADER + payload.size + 2)
        raw[0] = type.toByte()
        raw[1] = seq.toByte()
        raw[2] = payload.size.toByte()
        raw[3] = (payload.size shr 8).toByte()
        payload.copyInto(raw, HEADER)
        val crc = crc16(raw, 0, HEADER + payload.size)
        raw[HEADER + payload.size] = crc.toByte()
        raw[HEADER + payload.size + 1] = (crc shr 8).toByte()
        return cobsEncode(raw) + byteArrayOf(0)
    }

    class Decoded(val type: Int, val seq: Int, val payload: ByteArray)

    /** One frame without its 0x00 delimiter; null if it is damaged. */
    fun decode(enc: ByteArray, len: Int = enc.size): Decoded? {
        val raw = cobsDecode(enc, len) ?: return null
        if (raw.size < HEADER + 2) return null
        val n = (raw[2].toInt() and 0xFF) or ((raw[3].toInt() and 0xFF) shl 8)
        if (n > MAX_PAYLOAD || raw.size != HEADER + n + 2) return null
        val crc = crc16(raw, 0, HEADER + n)
        val got = (raw[HEADER + n].toInt() and 0xFF) or ((raw[HEADER + n + 1].toInt() and 0xFF) shl 8)
        if (crc != got) return null
        return Decoded(raw[0].toInt() and 0xFF, raw[1].toInt() and 0xFF, raw.copyOfRange(HEADER, HEADER + n))
    }
}

/** Splits a byte stream into frames at the 0x00 delimiters; damaged frames are counted and dropped. */
class FrameReader(private val onFrame: (Frame.Decoded) -> Unit) {
    private val buf = ByteArray(Frame.MAX_PAYLOAD * 2 + 16)
    private var n = 0
    private var overflow = false
    var good = 0L
        private set
    var bad = 0L
        private set

    fun push(data: ByteArray, len: Int = data.size) {
        for (i in 0 until len) {
            val b = data[i]
            if (b.toInt() == 0) {
                if (overflow) {
                    bad++
                } else if (n > 0) {
                    val f = Frame.decode(buf, n)
                    if (f == null) bad++ else {
                        good++
                        onFrame(f)
                    }
                }
                n = 0
                overflow = false
            } else if (n >= buf.size) {
                overflow = true
            } else {
                buf[n++] = b
            }
        }
    }
}
