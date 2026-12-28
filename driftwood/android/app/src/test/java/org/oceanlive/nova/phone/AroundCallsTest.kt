package org.oceanlive.nova.phone

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.Grants
import org.oceanlive.nova.media.PauseBook
import org.oceanlive.nova.ui.SteadyTaps

/** What happens round a call: the screen that changes by itself, the music that waits, and turning the page on. */
class AroundCallsTest {
    @Test fun aTapCountsOnlyOnWhatHasBeenThere() {
        var now = 0L; val t = SteadyTaps { now }; assertFalse(t.ok)
        t.shows("call"); assertFalse(t.ok); now += 999; assertFalse(t.ok); now += 1; assertTrue(t.ok)
        // drawn again with the same thing: nothing changes
        t.shows("call"); assertTrue(t.ok)
        // the other side hangs up as the finger comes down on Hang up: a recent call is there now, and isn't called
        t.shows("lists"); assertFalse(t.ok); now += 300; assertFalse("nor by the second tap", t.ok); now += 700; assertTrue(t.ok)
        // the phone rings as the finger comes down on a contact: Answer is there now
        t.shows("call"); assertFalse(t.ok); now += 500; t.shows("call, another waits"); now += 600; assertFalse("the keys moved again", t.ok); now += 400; assertTrue(t.ok)
    }

    /** The voice panel had paused a player, and a phone rings: it plays again after the call, once. */
    @Test fun musicWaitsForTheEndOfTheCall() {
        val calls = AfterCall(); val book = PauseBook(); val played = ArrayList<String>(); var plays = true
        fun sessions() = listOf(PauseBook.Session("player", plays))
        fun resume() { if (calls.keep(::resume)) return; val k = book.toResume(sessions()); played += k; if (k.isNotEmpty()) plays = true }
        book.toPause(sessions()); plays = false
        assertTrue(calls.set(true).isEmpty()); resume(); assertTrue(played.isEmpty())
        // it ends as the next one rings: still nothing
        val kept = calls.set(false); assertEquals(1, kept.size); calls.set(true); kept.forEach { it() }; assertTrue(played.isEmpty())
        calls.set(false).forEach { it() }; assertEquals(listOf("player"), played); calls.set(true); assertTrue(calls.set(false).isEmpty())
        // no call: at once
        book.toPause(sessions()); plays = false; resume(); assertEquals(2, played.size)
    }

    /** The key that was tapped is gone as soon as the page is on; the contacts are read all the same. */
    @Test fun turnedOnThoughTheKeyIsGone() = runBlocking {
        val key = CoroutineScope(Dispatchers.Unconfined); val granted = CompletableDeferred<String?>(); val did = ArrayList<String>()
        val job = launch(Dispatchers.Unconfined) { Calls.allow({ granted.await() }, { did += "ask" }, { did += "read" }) }
        key.cancel(); assertTrue(did.isEmpty()); granted.complete(null); job.join(); assertEquals(listOf("read"), did)
        Calls.allow({ Grants.NO_ADB }, { did += "ask" }, { did += "read" }); Calls.allow({ error("") }, { did += "ask" }, { did += "read" }); Calls.allow({ "Android didn't grant it." }, { did += "ask" }, { did += "read" })
        assertEquals(listOf("read", "ask", "ask", "read"), did)
    }
}
