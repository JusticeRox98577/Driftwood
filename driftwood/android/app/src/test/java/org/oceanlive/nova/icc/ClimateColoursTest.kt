package org.oceanlive.nova.icc

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.ui.DEEP_SEA
import org.oceanlive.nova.ui.NovaLook
import org.oceanlive.nova.ui.NovaLooks
import org.oceanlive.nova.ui.SEA_FOAM
import org.oceanlive.nova.ui.contrast
import org.oceanlive.nova.ui.over

/** The climate strip's and panel's colours: Driftwood's teal, each other look's own, and white readable on all of them. */
class ClimateColoursTest {
    private val looks: List<NovaLook> = NovaLooks.all + NovaLooks.Galaxy + NovaLooks.Driftwood.after(true)

    @Test fun driftwoodIsTealNotBlue() {
        val day = ClimateColours.of(NovaLooks.Driftwood)
        val night = ClimateColours.of(NovaLooks.Driftwood.after(true))
        assertEquals(DEEP_SEA, day.end); assertEquals(SEA_FOAM, day.onFill); assertEquals(SEA_FOAM, night.onFill)
        assertNotEquals(day.mid, night.mid)
        for (c in listOf(day.end, day.mid, night.end, night.mid)) {
            assertTrue("green is close to blue, and red far below", c.green > c.blue * .7f && c.red < c.green * .5f)
        }
    }

    @Test fun whiteReadsOnTheWholeBarInEveryLook() {
        for (l in looks) {
            val c = ClimateColours.of(l)
            for (k in 0..10) {
                val bar = lerp(c.end, c.mid, k / 10f)
                assertTrue("${l.name}: white on the bar ${contrast(Color.White, bar)}", contrast(Color.White, bar) >= 4.5)
                // the panel: its faint sheen, a tile's fill and the slightly faded words on them
                val tile = Color.White.copy(alpha = .06f).over(Color.White.copy(alpha = .05f).over(bar))
                val words = Color.White.copy(alpha = .92f).over(tile)
                assertTrue("${l.name}: quiet words on a tile ${contrast(words, tile)}", contrast(words, tile) >= 4.0)
            }
            // the strip's lit places: white on the middle of the glow, large and bold there (3:1 is the least for that)
            val glow = c.onFill.copy(alpha = ClimateColours.GLOW_ALPHA / 255f).over(lerp(c.end, c.mid, .7f))
            assertTrue("${l.name}: white on the glow ${contrast(Color.White, glow)}", contrast(Color.White, glow) >= 3.8)
            assertTrue("${l.name}: words on a lit tile", contrast(c.onText, c.onFill) >= 4.5)
            assertTrue("${l.name}: a lit tile stands out from the bar", contrast(c.onFill, c.mid) >= 2.0)
            assertTrue("${l.name}: white on a note", contrast(Color.White, c.note) >= 7.0)
        }
    }
}
