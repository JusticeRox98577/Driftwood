package org.oceanlive.nova.icc

import android.content.Context
import org.oceanlive.nova.sec.Ecdsa
import java.io.BufferedReader
import java.io.File
import java.io.OutputStream
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec

object BridgeAuthClient {
    private var privateKey: PrivateKey? = null
    private var rawPub: ByteArray? = null
    @Volatile private var where: File? = null

    /**
     * Says where the key is kept, as the process starts, before anything asks the bridge; the key is read (or made, once) on a
     * thread of its own. Whoever signs in sooner reads it there ([key]).
     */
    fun init(ctx: Context) = init(File(ctx.filesDir, "bridge"))
    internal fun init(dir: File) {
        where = dir
        Thread({ key() }, "bridge-key").apply { isDaemon = true; start() }
    }

    /** The key and its public half, null without one. Reads files until there is one: never on the main thread. */
    @Synchronized private fun key(): Pair<PrivateKey, ByteArray>? {
        if (privateKey == null) where?.let(::load)
        return (privateKey ?: return null) to (rawPub ?: return null)
    }

    private fun load(dir: File) {
        try {
            val p8File = File(dir, "key.p8")
            val pubFile = File(dir, "key.pub")

            if (p8File.exists() && pubFile.exists()) {
                val pkcs8 = p8File.readBytes()
                val pub = pubFile.readBytes()
                privateKey = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(pkcs8))
                rawPub = pub
            } else {
                dir.mkdirs()
                val kpg = KeyPairGenerator.getInstance("EC")
                kpg.initialize(ECGenParameterSpec("secp256r1"))
                val kp = kpg.generateKeyPair()
                privateKey = kp.private
                val ecPub = kp.public as ECPublicKey
                val x = pad32(ecPub.w.affineX.toByteArray())
                val y = pad32(ecPub.w.affineY.toByteArray())
                val raw = ByteArray(65)
                raw[0] = 0x04
                System.arraycopy(x, 0, raw, 1, 32)
                System.arraycopy(y, 0, raw, 33, 32)
                rawPub = raw
                p8File.writeBytes(kp.private.encoded)
                pubFile.writeBytes(raw)
            }
        } catch (e: Exception) {
            android.util.Log.w("BridgeAuth", "bridge key init failed", e)
        }
    }

    private fun pad32(b: ByteArray): ByteArray {
        if (b.size == 32) return b
        if (b.size > 32) return b.copyOfRange(b.size - 32, b.size)
        val out = ByteArray(32)
        System.arraycopy(b, 0, out, 32 - b.size, b.size)
        return out
    }

    const val GREETING = "CHALLENGE "

    /** Answers the bridge's [greeting] (its first line, [GREETING] and the challenge). True: this key is approved. */
    fun handshake(greeting: String, inp: BufferedReader, out: OutputStream): Boolean {
        if (!greeting.startsWith(GREETING)) return false
        val (pk, pub) = key() ?: return false
        val challengeHex = greeting.substring(GREETING.length).trim()
        val challenge = fromHex(challengeHex)
        val sig = Ecdsa.sign(pk, challenge)
        val authLine = "AUTH ${toHex(pub)} ${toHex(sig)}\n"
        out.write(authLine.toByteArray(Charsets.US_ASCII))
        out.flush()
        val reply = inp.readLine() ?: return false
        return reply.trim().startsWith("OK")
    }

    private fun toHex(b: ByteArray): String {
        val sb = StringBuilder(b.size * 2)
        for (v in b) sb.append(String.format("%02x", v.toInt() and 0xff))
        return sb.toString()
    }

    private fun fromHex(hex: String): ByteArray {
        val len = hex.length / 2
        val out = ByteArray(len)
        for (i in 0 until len) out[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        return out
    }
}
