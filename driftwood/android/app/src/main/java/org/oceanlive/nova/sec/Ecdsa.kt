package org.oceanlive.nova.sec

import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.AlgorithmParameters
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

/**
 * ECDSA on P-256 (secp256r1) with SHA-256, through the device's own JCA provider: the Ocean's ICC (Android 8.1, API 27)
 * has this built in, so there is no hand-written curve maths to get wrong. Used by the car-data bridge's auth
 * ([BridgeAuth]): Driftwood and the remote-diagnostics server sign, the bridge checks.
 *
 * Signatures are the 64-byte r‖s form (IEEE P1363), the same WebCrypto's `ECDSA`/`P-256` makes and takes, so the server
 * (WebCrypto) and the car interoperate without a format dance. Public keys are the raw 65-byte uncompressed point
 * (0x04‖X‖Y, WebCrypto's `raw` export) or X.509/SPKI; private keys are PKCS#8. The provider works in DER, so the
 * conversion to and from P1363 is done here and held to a round-trip test.
 */
object Ecdsa {
    const val SIG_LEN = 64          // r(32) ‖ s(32)
    const val RAW_PUB_LEN = 65      // 0x04 ‖ X(32) ‖ Y(32)
    private const val CURVE = "secp256r1"
    private const val SIG_ALG = "SHA256withECDSA"

    /** P-256's parameters, for building a public key from a raw point. */
    private val params: ECParameterSpec = AlgorithmParameters.getInstance("EC").run {
        init(ECGenParameterSpec(CURVE))
        getParameterSpec(ECParameterSpec::class.java)
    }

    /** A fresh P-256 key pair (for provisioning and tests). */
    fun generate(): KeyPair = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec(CURVE), SecureRandom())
        generateKeyPair()
    }

    fun privateFromPkcs8(der: ByteArray): PrivateKey =
        KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(der))

    fun publicFromSpki(der: ByteArray): PublicKey =
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der))

    /** A public key from the raw 65-byte uncompressed point (0x04‖X‖Y). */
    fun publicFromRaw(raw: ByteArray): PublicKey {
        require(raw.size == RAW_PUB_LEN && raw[0].toInt() == 0x04) { "expected a 65-byte uncompressed point" }
        val x = BigInteger(1, raw.copyOfRange(1, 33))
        val y = BigInteger(1, raw.copyOfRange(33, 65))
        return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), params))
    }

    /** The raw 65-byte uncompressed point for a P-256 public key. */
    fun rawOf(pub: PublicKey): ByteArray {
        val w = (pub as java.security.interfaces.ECPublicKey).w
        return byteArrayOf(0x04) + fixed(w.affineX, 32) + fixed(w.affineY, 32)
    }

    /** A 64-byte r‖s signature over [msg]. */
    fun sign(priv: PrivateKey, msg: ByteArray): ByteArray {
        val der = Signature.getInstance(SIG_ALG).run { initSign(priv); update(msg); sign() }
        return derToP1363(der)
    }

    /** Whether [sig] (64-byte r‖s) is a valid signature over [msg] by [pub]. A malformed signature is just false. */
    fun verify(pub: PublicKey, msg: ByteArray, sig: ByteArray): Boolean = runCatching {
        if (sig.size != SIG_LEN) return false
        Signature.getInstance(SIG_ALG).run { initVerify(pub); update(msg); verify(p1363ToDer(sig)) }
    }.getOrDefault(false)

    // ---- DER <-> P1363 (IEEE) for ECDSA signatures ----

    /** DER SEQUENCE{INTEGER r, INTEGER s} -> r(32)‖s(32). */
    internal fun derToP1363(der: ByteArray): ByteArray {
        var i = 0
        require(der[i++].toInt() and 0xFF == 0x30) { "not a DER sequence" }
        if (der[i].toInt() and 0x80 != 0) i += (der[i].toInt() and 0x7F) + 1 else i++   // skip the length
        fun readInt(): BigInteger {
            require(der[i++].toInt() and 0xFF == 0x02) { "expected a DER integer" }
            val len = der[i++].toInt() and 0xFF
            val v = BigInteger(1, der.copyOfRange(i, i + len)); i += len; return v
        }
        val r = readInt(); val s = readInt()
        return fixed(r, 32) + fixed(s, 32)
    }

    /** r(32)‖s(32) -> DER SEQUENCE{INTEGER r, INTEGER s}. */
    internal fun p1363ToDer(sig: ByteArray): ByteArray {
        val r = unsignedInt(sig.copyOfRange(0, 32))
        val s = unsignedInt(sig.copyOfRange(32, 64))
        val body = r + s
        return byteArrayOf(0x30) + derLen(body.size) + body
    }

    /** A minimal-length DER INTEGER, with a leading 0x00 when the top bit would make it negative. */
    private fun unsignedInt(v: ByteArray): ByteArray {
        var start = 0
        while (start < v.size - 1 && v[start].toInt() == 0) start++        // drop leading zeros, keep one digit
        var body = v.copyOfRange(start, v.size)
        if (body[0].toInt() and 0x80 != 0) body = byteArrayOf(0) + body
        return byteArrayOf(0x02) + derLen(body.size) + body
    }

    private fun derLen(n: Int): ByteArray =
        if (n < 0x80) byteArrayOf(n.toByte()) else byteArrayOf(0x81.toByte(), n.toByte())   // 64-byte bodies never exceed one length byte

    /** [v] as [n] big-endian bytes (left-padded or trimmed of a sign byte). */
    private fun fixed(v: BigInteger, n: Int): ByteArray {
        var b = v.toByteArray()
        if (b.size == n + 1 && b[0].toInt() == 0) b = b.copyOfRange(1, b.size)   // strip the sign byte
        if (b.size == n) return b
        val out = ByteArray(n)
        System.arraycopy(b, 0, out, n - b.size, b.size)
        return out
    }
}
