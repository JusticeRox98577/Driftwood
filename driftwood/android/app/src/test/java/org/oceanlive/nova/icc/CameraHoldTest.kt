package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The camera is always given back: the car's own rear camera may need it. */
class CameraHoldTest {
    private val did = CopyOnWriteArrayList<String>()
    @Volatile private var saved = false
    @Volatile private var stops: () -> Boolean = { true }
    @Volatile private var starts: () -> CameraHold.Answer = { CameraHold.Answer(null) }
    @Volatile private var clock = 1_000L
    @Volatile private var bridgeGone = false

    @Before fun setUp() {
        CameraHold.resetForTest()
        CameraHold.retryMs = 2; CameraHold.slowMs = 60_000; CameraHold.now = { clock }
        CameraHold.save = { saved = it; did += if (it) "saved" else "forgotten" }
        CameraHold.bridge = object : CameraHold.Bridge {
            override fun start(type: CameraBridge.Type): CameraHold.Answer { did += "start ${type.code}"; return starts() }
            override fun probe(): CameraHold.Answer { did += "probe"; return CameraHold.Answer("OK") }
            override fun stop(): CameraHold.Stopped { did += "stop"
                return if (bridgeGone) CameraHold.Stopped.NO_BRIDGE else if (stops()) CameraHold.Stopped.YES else CameraHold.Stopped.NO }
            override fun abort() { did += "abort" }
        }
    }
    @After fun tearDown() { bridgeGone = true; CameraHold.release(); CameraHold.resetForTest() }

    private fun await(what: String, ok: () -> Boolean) {
        val until = System.nanoTime() + 5_000_000_000
        while (!ok()) { assertTrue("never: $what; $did", System.nanoTime() < until); Thread.sleep(2) }
    }

    @Test fun itIsWrittenDownBeforeItIsTaken() {
        assertNull(CameraHold.start(CameraBridge.Type.SURROUND)); assertEquals(listOf("saved", "start 1"), did.toList()); assertTrue(CameraHold.held)
        CameraHold.release(); assertFalse(CameraHold.held); assertFalse(saved)
        did.clear(); CameraHold.release(); assertTrue("nothing held, nothing sent", did.isEmpty())
    }

    /** It may still be starting, and "stopped" only mean "not yet started": stopped again until that can't be any more. */
    @Test fun aStartWithoutAnAnswerIsStoppedUntilItMustBeOver() {
        starts = { CameraHold.Answer("The bridge didn't answer", heard = false) }
        assertEquals("The bridge didn't answer", CameraHold.start(CameraBridge.Type.REAR)); CameraHold.release()
        await("asked again and again") { did.count { it == "stop" } > 5 }
        assertTrue("not believed yet", CameraHold.held); assertTrue(saved)
        clock += CameraHold.UNSETTLED_MS; await("given back") { !CameraHold.held }; assertFalse(saved)
    }

    @Test fun aBridgeThatIsGoneHoldsNothing() {
        starts = { CameraHold.Answer(null, heard = false) }
        CameraHold.start(CameraBridge.Type.REAR); bridgeGone = true; CameraHold.release()
        assertFalse(CameraHold.held); assertFalse(saved)
    }

    @Test fun aStopThatDoesntWorkIsTriedUntilItDoes() {
        stops = { false }
        CameraHold.start(CameraBridge.Type.SURROUND); CameraHold.release()
        assertTrue("still written down", saved); await("tried again") { did.count { it == "stop" } > 4 }; assertTrue(CameraHold.held)
        stops = { true }; await("given back") { !CameraHold.held }; assertFalse(saved)
        val n = did.count { it == "stop" }; Thread.sleep(30); assertEquals("and then left alone", n, did.count { it == "stop" })
    }

    /** After many tries it asks rarely; a new showing that ends in that time is given back quickly all the same. */
    @Test fun aNewReleaseIsntHeldUpByAnOldLongWait() {
        stops = { false }
        CameraHold.start(CameraBridge.Type.SURROUND); CameraHold.release()
        await("the quick tries are used up") { did.count { it == "stop" } > CameraHold.QUICK_TRIES }; Thread.sleep(20)
        CameraHold.start(CameraBridge.Type.REAR); val n = did.count { it == "stop" }; CameraHold.release()
        await("quick tries again") { did.count { it == "stop" } > n + 3 }
    }

    /** The bridge may take the stop before it is done starting: it is stopped again once the start is over. */
    @Test fun aStopDuringAStartIsRepeatedAfterIt() {
        val waiting = CountDownLatch(1); val go = CountDownLatch(1)
        starts = { waiting.countDown(); go.await(5, TimeUnit.SECONDS); CameraHold.Answer(null) }
        val t = Thread { CameraHold.start(CameraBridge.Type.REAR) }.apply { start() }
        assertTrue(waiting.await(5, TimeUnit.SECONDS))
        CameraHold.release(); assertTrue("abort" in did); assertTrue("not believed yet", CameraHold.held); assertTrue(saved)
        go.countDown(); t.join(5_000)
        await("given back") { !CameraHold.held }
        assertTrue("a stop after the start", did.lastIndexOf("stop") > did.lastIndexOf("start 0")); assertFalse(saved)
    }

    /** Given back by the other thread a moment before the start: it isn't asked for any more. */
    @Test fun aStartNobodyWantsAnyMoreIsntSent() {
        assertEquals(CameraHold.GIVEN_UP, CameraHold.start(CameraBridge.Type.SURROUND) { false })
        assertFalse("start 1" in did); await("nothing kept") { !CameraHold.held }
    }

    /** A new showing right after the old one: the old stop never lands on the new start. */
    @Test fun anOldStopNeverEndsANewStart() {
        val stopping = CountDownLatch(1); val go = CountDownLatch(1)
        CameraHold.start(CameraBridge.Type.SURROUND)
        stops = { stopping.countDown(); go.await(5, TimeUnit.SECONDS); true }
        Thread { CameraHold.release() }.start(); assertTrue(stopping.await(5, TimeUnit.SECONDS))
        val t = Thread { CameraHold.start(CameraBridge.Type.REAR) }.apply { start() }
        Thread.sleep(50); assertFalse("waits for the stop", "start 0" in did)
        go.countDown(); t.join(5_000)
        assertEquals("start 0", did.last { it.startsWith("st") }); assertTrue(CameraHold.held); assertTrue(saved)
    }
}
