package org.oceanlive.nova.ui

import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.icc.InlayCard
import org.oceanlive.nova.icc.InlayDisplay
import org.oceanlive.nova.icc.InlaySession.State
import org.oceanlive.nova.icc.InlayTestRules
import org.oceanlive.nova.icc.InlayTestRules.End
import org.oceanlive.nova.icc.InlayTestRules.Look
import org.oceanlive.nova.icc.InlayTestRules.Seen

/** Pictures of the driver display test: its page on the Ocean's screen, step by step, and the card itself, pixel by pixel. */
class InlayTestScreensTest {
    private fun screen(w: Int, h: Int) = DeviceConfig(screenWidth = w, screenHeight = h, xdpi = 128, ydpi = 128,
        orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT, density = Density.create(128))
    private val looked = Looked()
    @get:Rule val paparazzi = Paparazzi(deviceConfig = screen(1080, 1804), theme = "android:Theme.Material.NoActionBar", useDeviceResolution = true, snapshotHandler = looked.handler)

    @After fun back() { Themes.setForPreview(NovaLooks.Ocean, night = false) }

    private fun page(name: String, st: State, look: NovaLook = NovaLooks.Stock, night: Boolean = true) {
        Themes.setForPreview(look, hour = 20f, night = night)
        paparazzi.snapshot("inlay-$name") { NovaTheme { InlayTestScreen(st) {} } }
    }

    private val some = Seen(setOf("C1", "D1", "E1", "C2", "D2", "E2"))
    private val before = State()
    private val running = State(begun = true, up = true, left = 13, goes = 1, picture = "Android's picture there is 1280 x 400")
    private val over = running.copy(up = false, left = 0, note = End.TIME.words)
    private val said = over.copy(goes = 2, look = Look.CHARGING, seen = mapOf(Look.NORMAL to Seen(none = true, clear = true), Look.CHARGING to some.copy(clear = true)))

    @Test fun thePageStepByStep() {
        page("before", before); page("ticked", before.copy(ticked = true)); page("not-parked", before.copy(blocked = InlayTestRules.whyNot(InlayTestRules.Car(null, 0.0))))
        page("looking", before.copy(looking = true)); page("running", running); page("running-tapped", running.copy(look = Look.CHARGING, seen = said.seen))
        page("over", over); page("looks-wrong", said.copy(seen = mapOf(Look.CHARGING to some.copy(clear = false)))); page("said", said)
        page("sent", said.copy(done = true, note = null, sent = "Sent at 14:32. Its number: p1a2b3c4")); page("not-sent", said.copy(sent = "Not sent: no internet. What you tapped is kept. Try again"))
        page("over-day", said, night = false); page("running-ocean", running, NovaLooks.Ocean); page("over-driftwood-day", said, NovaLooks.Driftwood, night = false)
        paparazzi.unsafeUpdateConfig(screen(1920, 1004)); page("turned", running); page("turned-over", said)
    }

    /** Each step says the next one, to the end. */
    @Test fun whatToDoNext() {
        val up = State(begun = true, up = true, goes = 1); val none = mapOf(Look.NORMAL to Seen(none = true)); val all = mapOf(Look.NORMAL to Seen(none = true, clear = true))
        for ((want, st) in listOf(
            "You may see none of it" to before, "One moment" to before.copy(looking = true), "Look at the driver display" to up, "Press Stop" to up.copy(seen = none),
            "Now tap what you saw, or none of it" to up.copy(up = false), "Now answer the question" to up.copy(up = false, seen = none), "Now send the result" to up.copy(up = false, seen = all),
            "Try again, or send the result" to State(begun = true), "Now tap what you saw" to up.copy(up = false, look = Look.CHARGING, seen = all),
            "Run it once more while charging" to up.copy(up = false, seen = all, done = true), "All sent" to up.copy(up = false, seen = all + (Look.CHARGING to some.copy(clear = true)), done = true),
        )) assertTrue("$want: ${inlayNext(st)}", want in inlayNext(st))
    }

    /** Black, greys and nothing else, exactly as large as it may be, with every field where its name says. */
    @Test fun theCard() {
        paparazzi.unsafeUpdateConfig(screen(InlayDisplay.WIDTH, InlayDisplay.HEIGHT))
        paparazzi.snapshot(InlayCard(paparazzi.context), "inlay-card")
        val p = looked.last!!; assertEquals(1280 to 360, p.w to p.h)
        fun grey(c: Int) = c and 0xFF
        for (y in 0 until p.h) for (x in 0 until p.w) p[x, y].let { c ->
            val r = c shr 16 and 0xFF; val g = c shr 8 and 0xFF; val b = c and 0xFF
            assertTrue("a colour at $x,$y", maxOf(r, g, b) - minOf(r, g, b) <= 12); assertEquals("not opaque at $x,$y", 0xFF, c ushr 24)
        }
        for ((x, y) in listOf(0 to 0, 1279 to 0, 0 to 359, 1279 to 359, 640 to 0, 0 to 180, 1279 to 180)) assertTrue("the frame at $x,$y", grey(p[x, y]) > 200)
        for (c in 0 until InlayTestRules.COLUMNS) for (r in 0 until InlayTestRules.ROWS) {
            val x = c * 160; val y = r * 120; val name = InlayTestRules.field(c, r)
            if (c > 0) assertTrue("the line left of $name", grey(p[x, y + 60]) in 130..190); if (r > 0) assertTrue("the line over $name", grey(p[x + 80, y]) in 130..190)
            assertEquals("$name is black inside", 0, grey(p[x + 12, y + 14]))
            val lit = (y + 20 until y + 100).sumOf { v -> (x + 20 until x + 140).count { u -> grey(p[u, v]) > 200 } }
            assertTrue("$name can be read: $lit", lit > 900)
        }
    }

    @Test fun theWords() {
        assertEquals("Trip running: tap every field you see on the driver display", inlayFieldsTitle(Look.TRIP, up = true)); assertEquals("Normal: tap every field you saw on the driver display", inlayFieldsTitle(Look.NORMAL, up = false))
        // the owner's own line, and why it is so short
        val page = java.io.File("src/main/java/org/oceanlive/nova/ui/InlayTestPage.kt").readText()
        for (words in listOf("Run it once more while charging.", "seconds at most: Android's picture there is 40 lines too high.", "What does the driver display show now?", "I am in Park and looking at the driver display")) assertTrue(words, words in page)
    }
}
