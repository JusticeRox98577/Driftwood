package org.oceanlive.nova.icc

import android.content.Context
import org.oceanlive.nova.sec.Ecdsa
import java.io.BufferedReader
import java.io.OutputStream
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.spec.PKCS8EncodedKeySpec

object BridgeAuthClient {
    private var privateKey: PrivateKey? = null
    private var rawPub: ByteArray? = null

    fun init(ctx: Context) {
        try {
            val pkcs8 = ctx.assets.open("bridge/key.p8").use { it.readBytes() }
            val pub = ctx.assets.open("bridge/key.pub").use { it.readBytes() }
            privateKey = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(pkcs8))
            rawPub = pub
        } catch (e: Exception) {
            android.util.Log.w("BridgeAuth", "no bridge key in assets", e)
        }
    }

    @JvmStatic
    fun handshake(inp: BufferedReader, out: OutputStream): Boolean {
        val pk = privateKey ?: return false
        val pub = rawPub ?: return false
        val challengeLine = inp.readLine() ?: return false
        if (!challengeLine.startsWith("CHALLENGE ")) return false
        val challengeHex = challengeLine.substring(10).trim()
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
