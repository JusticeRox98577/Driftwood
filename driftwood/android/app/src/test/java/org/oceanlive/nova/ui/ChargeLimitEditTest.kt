package org.oceanlive.nova.ui

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.oceanlive.nova.icc.ChargeTire.Outcome
import org.oceanlive.nova.icc.ChargeTire.Rate
import org.oceanlive.nova.icc.ChargeTire.RateOutcome

class ChargeLimitEditTest {
    @Test fun acLimitIsImmediateWithOneWriteAndNoSuccessMessage() = runBlocking {
        val edit = ChargeLimitEdit(this, 0)
        val writes = mutableListOf<Rate>()
        fun tap(r: Rate) = edit.rate(Rate.A32, r) { target ->
            writes += target
            RateOutcome.Set(target,null,null,verified=true)
        }
        tap(Rate.A16)
        assertEquals(16, edit.state.value.desired)
        tap(Rate.A8)
        assertEquals(8, edit.state.value.desired)
        assertTrue(writes.isEmpty())
        yield()
        assertEquals(listOf(Rate.A8),writes)
        assertNull(edit.state.value.error)
        assertEquals(8, edit.state.value.verified)
        edit.rate(Rate.A8, Rate.A16) { RateOutcome.Set(it,null,null) }
        yield()
        assertNull(edit.state.value.verified)
        assertNull(edit.state.value.desired)
        assertTrue(edit.state.value.error!!.contains("16 A"))
    }
    @Test fun immediateTapsCoalesceAndStopAtBounds() = runBlocking {
        val edit = ChargeLimitEdit(this, 0)
        val writes = mutableListOf<Pair<Int, Int>>()
        repeat(5) { edit.tap(85, true) { a, b -> writes += a to b; Outcome.Confirmed(b) } }
        assertEquals(100, edit.state.value.desired)
        yield()
        assertEquals(listOf(85 to 100), writes)
        assertEquals(100, edit.state.value.verified)
        assertNull(edit.state.value.error)
    }

    @Test fun reversedTapsSendNothing() = runBlocking {
        val edit = ChargeLimitEdit(this, 0)
        for (more in listOf(true, false)) edit.tap(70, more) { _, _ -> error("unexpected write") }
        yield()
        assertNull(edit.state.value.error)
        assertNull(edit.state.value.desired)
    }

    @Test fun tapsDuringConfirmationQueueOnlyFinalValue() = runBlocking {
        val edit = ChargeLimitEdit(this, 0)
        val writes = mutableListOf<Pair<Int, Int>>()
        val reply = CompletableDeferred<Unit>()
        fun plus() = edit.tap(65, true) { a, b ->
            writes += a to b
            reply.await()
            Outcome.Confirmed(b)
        }
        plus()
        yield()
        plus()
        plus()
        assertEquals(80, edit.state.value.desired)
        assertEquals(listOf(65 to 70), writes)
        reply.complete(Unit)
        yield()
        assertEquals(listOf(65 to 70, 70 to 80), writes)
        assertNull(edit.state.value.error)
    }

    @Test fun failedWriteClearsPendingSelection() = runBlocking {
        val edit = ChargeLimitEdit(this, 0)
        edit.tap(80, false) { _, _ -> Outcome.Refused("Bridge unavailable") }
        yield()
        assertNull(edit.state.value.desired)
        assertNull(edit.state.value.verified)
        assertEquals("Bridge unavailable", edit.state.value.error)
    }

    /** A choice made while the one before it is being checked goes out also when that one isn't confirmed. */
    @Test fun aNewerChoiceSurvivesAnUnconfirmedOne() = runBlocking {
        val edit = ChargeLimitEdit(this, 0)
        val writes = mutableListOf<Rate>(); val reply = CompletableDeferred<Unit>()
        fun tap(r: Rate) = edit.rate(Rate.A32, r) { target ->
            writes += target
            if (target == Rate.A16) { reply.await(); RateOutcome.Set(target, null, null) } else RateOutcome.Set(target, null, null, verified = true)
        }
        tap(Rate.A16); yield()
        tap(Rate.A8); reply.complete(Unit)
        repeat(5) { yield() }
        assertEquals(listOf(Rate.A16, Rate.A8), writes)
        assertEquals(8, edit.state.value.verified); assertNull(edit.state.value.error)
    }
}
