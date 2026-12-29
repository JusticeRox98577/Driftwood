package org.oceanlive.nova.sec

import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom

/**
 * Who may talk to the car-data bridge. The bridge takes a command only when it is signed by an approved key — the car's
 * own Driftwood, or the remote-diagnostics server — and is fresh. This decides *who*; the bridge's command allowlist
 * (VhalBridge.grant and the Park/warning-only rules) still decides *what*, and this never widens it: an approved key
 * can do no more than that allowlist permits, and the remote key is held to a smaller [Scope] than the local one.
 *
 * The scheme follows the firmware's remote commands (fw/lib/novacmd): a per-connection random challenge (the "seed")
 * binds every command to that session, a strictly rising counter orders them, and an expiry bounds how long one is
 * good for. Signatures are P-256 ECDSA ([Ecdsa]).
 *
 *   open:     bridge -> caller   16-byte challenge (once per connection)
 *   command:  caller -> bridge   keyId(1) ‖ counter(8) ‖ expires(4) ‖ cmdLen(2) ‖ cmd ‖ sig(64)
 *   signed bytes = MAGIC ‖ version ‖ keyId ‖ counter ‖ expires ‖ challenge ‖ cmd
 */
object BridgeAuth {
    private val MAGIC = "DWB1".toByteArray(Charsets.US_ASCII)   // domain separation: these bytes are only ever a bridge command
    private const val VERSION = 1
    const val CHALLENGE_LEN = 16
    const val SIG_LEN = Ecdsa.SIG_LEN
    /** A command is good for at most this long after it was signed (when the bridge knows the time). */
    const val MAX_AGE_S = 120L

    /** Who a key belongs to. The id is one byte on the wire. */
    enum class Scope(val id: Int) { LOCAL(0), REMOTE(1) }

    /** An approved identity on the bridge: its public key and what it is allowed to be. */
    class Identity(val pub: PublicKey, val scope: Scope)

    sealed class Result {
        /** The command is authentic and fresh; [scope] says which allowlist to hold it to. */
        class Ok(val scope: Scope, val command: ByteArray) : Result()
        class Err(val reason: Reason) : Result()
    }
    enum class Reason { FORMAT, UNKNOWN_KEY, BAD_SIGNATURE, REPLAY, EXPIRED }

    /** The bytes a caller signs: fixed header, the session challenge, then the command. */
    internal fun signedBytes(keyId: Int, counter: Long, expires: Long, challenge: ByteArray, cmd: ByteArray): ByteArray {
        val b = java.io.ByteArrayOutputStream()
        b.write(MAGIC); b.write(VERSION); b.write(keyId and 0xFF)
        b.write(long8(counter)); b.write(int4(expires))
        b.write(challenge); b.write(cmd)
        return b.toByteArray()
    }

    /** Caller side (Driftwood, or a tool standing in for the server): the wire bytes for one signed command. */
    fun signCommand(priv: PrivateKey, scope: Scope, counter: Long, expires: Long, challenge: ByteArray, cmd: ByteArray): ByteArray {
        require(challenge.size == CHALLENGE_LEN) { "challenge must be $CHALLENGE_LEN bytes" }
        require(cmd.size <= 0xFFFF) { "command too long" }
        val sig = Ecdsa.sign(priv, signedBytes(scope.id, counter, expires, challenge, cmd))
        val b = java.io.ByteArrayOutputStream()
        b.write(scope.id and 0xFF); b.write(long8(counter)); b.write(int4(expires))
        b.write((cmd.size ushr 8) and 0xFF); b.write(cmd.size and 0xFF); b.write(cmd); b.write(sig)
        return b.toByteArray()
    }

    /**
     * Bridge side: one verifier per bridge, holding the approved keys and the last counter seen for each. [now] gives
     * Unix seconds, or 0 when the car has no clock yet (then the challenge and counter alone keep commands fresh).
     */
    class Verifier(
        private val approved: Map<Scope, Identity>,
        private val now: () -> Long = { System.currentTimeMillis() / 1000 },
        private val random: SecureRandom = SecureRandom(),
    ) {
        private var challenge = ByteArray(0)
        private val lastCounter = HashMap<Scope, Long>()

        /** A fresh challenge for a newly opened connection; send it to the caller before taking any command. */
        fun newChallenge(): ByteArray = ByteArray(CHALLENGE_LEN).also { random.nextBytes(it); challenge = it.copyOf() }

        /** Check one wire command against the current challenge. On [Result.Ok] the counter is spent. */
        fun check(wire: ByteArray): Result {
            if (challenge.size != CHALLENGE_LEN) return Result.Err(Reason.FORMAT)      // no challenge issued yet
            val p = Parse(wire) ?: return Result.Err(Reason.FORMAT)
            val scope = Scope.values().firstOrNull { it.id == p.keyId } ?: return Result.Err(Reason.UNKNOWN_KEY)
            val id = approved[scope] ?: return Result.Err(Reason.UNKNOWN_KEY)
            val signed = signedBytes(p.keyId, p.counter, p.expires, challenge, p.cmd)
            if (!Ecdsa.verify(id.pub, signed, p.sig)) return Result.Err(Reason.BAD_SIGNATURE)
            if (p.counter <= (lastCounter[scope] ?: 0L)) return Result.Err(Reason.REPLAY)
            val t = now()
            if (t > 0 && (p.expires < t || p.expires - t > MAX_AGE_S)) return Result.Err(Reason.EXPIRED)
            lastCounter[scope] = p.counter
            return Result.Ok(scope, p.cmd)
        }
    }

    private class Parse private constructor(
        val keyId: Int, val counter: Long, val expires: Long, val cmd: ByteArray, val sig: ByteArray,
    ) {
        companion object {
            operator fun invoke(w: ByteArray): Parse? {
                if (w.size < 1 + 8 + 4 + 2 + SIG_LEN) return null
                var i = 0
                val keyId = w[i++].toInt() and 0xFF
                val counter = readLong(w, i); i += 8
                val expires = readInt(w, i).toLong() and 0xFFFFFFFFL; i += 4
                val cmdLen = ((w[i].toInt() and 0xFF) shl 8) or (w[i + 1].toInt() and 0xFF); i += 2
                if (w.size != i + cmdLen + SIG_LEN) return null
                val cmd = w.copyOfRange(i, i + cmdLen); i += cmdLen
                val sig = w.copyOfRange(i, i + SIG_LEN)
                return Parse(keyId, counter, expires, cmd, sig)
            }
            private fun readLong(b: ByteArray, o: Int): Long {
                var v = 0L; for (j in 0 until 8) v = (v shl 8) or (b[o + j].toLong() and 0xFF); return v
            }
            private fun readInt(b: ByteArray, o: Int): Int {
                var v = 0; for (j in 0 until 4) v = (v shl 8) or (b[o + j].toInt() and 0xFF); return v
            }
        }
    }

    private fun long8(v: Long) = ByteArray(8) { ((v ushr (8 * (7 - it))) and 0xFF).toByte() }
    private fun int4(v: Long) = ByteArray(4) { ((v ushr (8 * (3 - it))) and 0xFF).toByte() }
}
