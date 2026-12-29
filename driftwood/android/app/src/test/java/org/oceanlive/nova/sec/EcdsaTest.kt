package org.oceanlive.nova.sec

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class EcdsaTest {
    private val msg = "GETI 557842752".toByteArray()

    @Test fun signsAndVerifies() {
        val k = Ecdsa.generate()
        val sig = Ecdsa.sign(k.private, msg)
        assertEquals(64, sig.size)
        assertTrue(Ecdsa.verify(k.public, msg, sig))
    }

    @Test fun rejectsATamperedMessage() {
        val k = Ecdsa.generate()
        val sig = Ecdsa.sign(k.private, msg)
        assertFalse(Ecdsa.verify(k.public, "GETI 557842753".toByteArray(), sig))
    }

    @Test fun rejectsATamperedSignature() {
        val k = Ecdsa.generate()
        val sig = Ecdsa.sign(k.private, msg)
        sig[10] = (sig[10] + 1).toByte()
        assertFalse(Ecdsa.verify(k.public, msg, sig))
        assertFalse(Ecdsa.verify(k.public, msg, sig.copyOf(63)))   // wrong length
        assertFalse(Ecdsa.verify(k.public, msg, ByteArray(64)))    // all zero
    }

    @Test fun rejectsTheWrongKey() {
        val a = Ecdsa.generate(); val b = Ecdsa.generate()
        val sig = Ecdsa.sign(a.private, msg)
        assertFalse(Ecdsa.verify(b.public, msg, sig))
    }

    @Test fun rawPublicKeyRoundTrips() {
        val k = Ecdsa.generate()
        val raw = Ecdsa.rawOf(k.public)
        assertEquals(65, raw.size); assertEquals(0x04, raw[0].toInt())
        val back = Ecdsa.publicFromRaw(raw)
        assertArrayEquals(raw, Ecdsa.rawOf(back))
        assertTrue(Ecdsa.verify(back, msg, Ecdsa.sign(k.private, msg)))
    }

    @Test fun spkiAndPkcs8RoundTrip() {
        val k = Ecdsa.generate()
        val pub = Ecdsa.publicFromSpki(k.public.encoded)      // .encoded is SPKI / PKCS8 for the JCA EC keys
        val priv = Ecdsa.privateFromPkcs8(k.private.encoded)
        assertTrue(Ecdsa.verify(pub, msg, Ecdsa.sign(priv, msg)))
    }

    /** The DER the provider speaks and the 64-byte r‖s the wire (and WebCrypto) speak convert both ways. */
    @Test fun derAndP1363Convert() {
        val rnd = Random(1)
        repeat(300) {
            val sig = ByteArray(64).also { rnd.nextBytes(it) }
            sig[0] = (sig[0].toInt() and 0x7F).toByte(); if (sig[0].toInt() == 0) sig[0] = 1   // r, s non-zero and in range-ish
            sig[32] = (sig[32].toInt() and 0x7F).toByte(); if (sig[32].toInt() == 0) sig[32] = 1
            assertArrayEquals(sig, Ecdsa.derToP1363(Ecdsa.p1363ToDer(sig)))
        }
    }

    /** Edge cases for the DER integer encoding: a high top bit needs a 0x00, leading zeros are dropped. */
    @Test fun derIntegerEdges() {
        val highBit = ByteArray(64) { 0 }.also { it[0] = 0x80.toByte(); it[32] = 0xFF.toByte(); it[63] = 1 }
        assertArrayEquals(highBit, Ecdsa.derToP1363(Ecdsa.p1363ToDer(highBit)))
        val leadingZeros = ByteArray(64) { 0 }.also { it[31] = 7; it[63] = 9 }
        assertArrayEquals(leadingZeros, Ecdsa.derToP1363(Ecdsa.p1363ToDer(leadingZeros)))
    }
}
