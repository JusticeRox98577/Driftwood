package org.oceanlive.nova.sec

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPair

class BridgeAuthTest {
    private val local = Ecdsa.generate()
    private val server = Ecdsa.generate()
    private val cmd = "SETI 557842752 1".toByteArray()
    private val T = 1_800_000_000L   // a fixed "now" in seconds

    private fun verifier(now: Long = T, vararg ids: Pair<BridgeAuth.Scope, KeyPair>) =
        BridgeAuth.Verifier(ids.associate { it.first to BridgeAuth.Identity(it.second.public, it.first) }, now = { now })

    private fun ok(r: BridgeAuth.Result): BridgeAuth.Result.Ok {
        assertTrue("expected Ok, got " + (r as? BridgeAuth.Result.Err)?.reason, r is BridgeAuth.Result.Ok)
        return r as BridgeAuth.Result.Ok
    }
    private fun err(r: BridgeAuth.Result) = (r as BridgeAuth.Result.Err).reason

    @Test fun acceptsAValidLocalCommand() {
        val v = verifier(ids = arrayOf(BridgeAuth.Scope.LOCAL to local))
        val ch = v.newChallenge()
        val wire = BridgeAuth.signCommand(local.private, BridgeAuth.Scope.LOCAL, 1, T + 60, ch, cmd)
        val r = ok(v.check(wire))
        assertEquals(BridgeAuth.Scope.LOCAL, r.scope)
        assertArrayEquals(cmd, r.command)
    }

    @Test fun acceptsTheServerKeyUnderTheRemoteScope() {
        val v = verifier(ids = arrayOf(BridgeAuth.Scope.LOCAL to local, BridgeAuth.Scope.REMOTE to server))
        val ch = v.newChallenge()
        val wire = BridgeAuth.signCommand(server.private, BridgeAuth.Scope.REMOTE, 1, T + 60, ch, cmd)
        assertEquals(BridgeAuth.Scope.REMOTE, ok(v.check(wire)).scope)
    }

    @Test fun rejectsAKeyThatIsNotProvisioned() {
        val v = verifier(ids = arrayOf(BridgeAuth.Scope.LOCAL to local))   // no REMOTE key
        val ch = v.newChallenge()
        val wire = BridgeAuth.signCommand(server.private, BridgeAuth.Scope.REMOTE, 1, T + 60, ch, cmd)
        assertEquals(BridgeAuth.Reason.UNKNOWN_KEY, err(v.check(wire)))
    }

    @Test fun rejectsAForgedSignatureAndTheWrongSigner() {
        val v = verifier(ids = arrayOf(BridgeAuth.Scope.LOCAL to local))
        val ch = v.newChallenge()
        val wire = BridgeAuth.signCommand(local.private, BridgeAuth.Scope.LOCAL, 1, T + 60, ch, cmd)
        wire[wire.size - 70] = (wire[wire.size - 70] + 1).toByte()         // flip a command byte -> signature no longer matches
        assertEquals(BridgeAuth.Reason.BAD_SIGNATURE, err(v.check(wire)))
        // the server's key signing under the LOCAL scope that only the local key holds
        val v2 = verifier(ids = arrayOf(BridgeAuth.Scope.LOCAL to local))
        val ch2 = v2.newChallenge()
        val forged = BridgeAuth.signCommand(server.private, BridgeAuth.Scope.LOCAL, 1, T + 60, ch2, cmd)
        assertEquals(BridgeAuth.Reason.BAD_SIGNATURE, err(v2.check(forged)))
    }

    @Test fun theChallengeBindsTheCommandToItsSession() {
        val v = verifier(ids = arrayOf(BridgeAuth.Scope.LOCAL to local))
        val stale = v.newChallenge()
        val wire = BridgeAuth.signCommand(local.private, BridgeAuth.Scope.LOCAL, 1, T + 60, stale, cmd)
        v.newChallenge()                                                   // a new connection: the old challenge is gone
        assertEquals(BridgeAuth.Reason.BAD_SIGNATURE, err(v.check(wire)))
    }

    @Test fun rejectsReplayAndOutOfOrderCounters() {
        val v = verifier(ids = arrayOf(BridgeAuth.Scope.LOCAL to local))
        val ch = v.newChallenge()
        fun at(c: Long) = v.check(BridgeAuth.signCommand(local.private, BridgeAuth.Scope.LOCAL, c, T + 60, ch, cmd))
        ok(at(5))
        assertEquals(BridgeAuth.Reason.REPLAY, err(at(5)))                 // same counter again
        assertEquals(BridgeAuth.Reason.REPLAY, err(at(3)))                 // older counter
        ok(at(6))                                                          // forward is fine
    }

    @Test fun rejectsExpiredOrTooFarAhead() {
        val v = verifier(ids = arrayOf(BridgeAuth.Scope.LOCAL to local))
        val ch = v.newChallenge()
        val past = BridgeAuth.signCommand(local.private, BridgeAuth.Scope.LOCAL, 1, T - 1, ch, cmd)
        assertEquals(BridgeAuth.Reason.EXPIRED, err(v.check(past)))
        val tooFar = BridgeAuth.signCommand(local.private, BridgeAuth.Scope.LOCAL, 2, T + BridgeAuth.MAX_AGE_S + 5, ch, cmd)
        assertEquals(BridgeAuth.Reason.EXPIRED, err(v.check(tooFar)))
    }

    @Test fun withoutAClockTheChallengeAndCounterStillHold() {
        val v = verifier(now = 0, ids = arrayOf(BridgeAuth.Scope.LOCAL to local))
        val ch = v.newChallenge()
        val wire = BridgeAuth.signCommand(local.private, BridgeAuth.Scope.LOCAL, 1, 1, ch, cmd)   // "expires" long past, but no clock
        assertTrue(v.check(wire) is BridgeAuth.Result.Ok)
    }

    @Test fun refusesBeforeAChallengeIsIssuedAndOnJunk() {
        val v = verifier(ids = arrayOf(BridgeAuth.Scope.LOCAL to local))
        assertEquals(BridgeAuth.Reason.FORMAT, err(v.check(ByteArray(80))))   // no challenge issued yet
        v.newChallenge()
        assertEquals(BridgeAuth.Reason.FORMAT, err(v.check(ByteArray(3))))    // too short to parse
    }
}
