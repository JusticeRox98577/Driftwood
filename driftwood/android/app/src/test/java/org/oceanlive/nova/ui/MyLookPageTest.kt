package org.oceanlive.nova.ui

import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.Platform
import org.oceanlive.nova.icc.StripDesign

/** The page of a theme of the driver's own (ui/MyLookEditor.kt), whole: on the car's screen, and where there is no climate bar. */
class MyLookPageTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = DeviceConfig(screenWidth = 1080, screenHeight = 2500, xdpi = 128, ydpi = 128, density = Density.create(128)))
    private val results = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {}
        }
    }

    @After fun reset() { MyLooks.setForPreview(emptyList()); Themes.setForPreview(NovaLooks.Ocean, night = false) }

    private fun shot(name: String, look: NovaLook, icc: Boolean = true) {
        Themes.setForPreview(look, hour = 20f, night = true)
        paparazzi.snapshot("my-theme-$name") {
            CompositionLocalProvider(LocalMotion provides false, LocalInspectionMode provides true, LocalPlatform provides if (icc) Platform.ICC else Platform.AI_BOX, LocalActivityResultRegistryOwner provides results) {
                NovaTheme { Column(Modifier.fillMaxSize().background(NovaColors.Deep).padding(30.dp)) { ThemePicker() } }
            }
        }
    }

    /** The search has the page's settings only while there is a page, and the climate bar's only where there is that bar. */
    @Test fun theSearchFindsWhatIsThere() {
        val page = listOf("Theme name", "Accent color", "Background color", "Background picture", "Cards", "Round corners"); val bar = listOf("Bar design")
        fun rows(mine: Boolean, icc: Boolean) = SettingsHere(false, icc, emptyList(), display = false, dev = false, mine = mine).let { h -> SettingsIndex.of(h).filter { it.section == "Theme" }.mapNotNull { it.row } }
        for (icc in listOf(false, true)) assertTrue(rows(false, icc).none { it in page + bar })
        assertTrue(rows(true, false).containsAll(page) && rows(true, false).none { it in bar }); assertTrue(rows(true, true).containsAll(page + bar))
    }

    /** The list of every look, with one of the driver's own among them. */
    @Test fun theThemeList() {
        MyLooks.setForPreview(listOf(MyLook("a", "Night sea", "Ocean", accent = 0x5CE1E6, ground = 0x050F22)))
        for ((n, l) in listOf("driftwood" to NovaLooks.Driftwood, "stock" to NovaLooks.Stock)) {
            Themes.setForPreview(l, hour = 20f, night = true)
            paparazzi.snapshot("theme-list-$n") {
                CompositionLocalProvider(LocalMotion provides false, LocalInspectionMode provides true, LocalPlatform provides Platform.ICC) {
                    NovaTheme { Column(Modifier.fillMaxSize().background(NovaColors.Deep).padding(30.dp)) { ThemeList({}, {}) } }
                }
            }
        }
    }

    /** What the page's buttons open: the colour picker, and the lists. */
    @Test fun whatTheRowsOpen() {
        val sea = MyLook("a", "Night sea", "Ocean", accent = 0x5CE1E6, ground = 0x050F22)
        for ((n, l) in listOf("sea" to sea.look(), "stock" to NovaLooks.Stock, "paper" to MyLook("c", "Paper", "Driftwood", accent = 0x7A3A14, ground = 0xFBF4E6).look())) {
            Themes.setForPreview(l, hour = 20f, night = n != "paper")
            paparazzi.snapshot("my-theme-opened-$n") {
                CompositionLocalProvider(LocalMotion provides false, LocalInspectionMode provides true, LocalPlatform provides Platform.ICC) {
                    NovaTheme { Column(Modifier.fillMaxSize().background(NovaColors.Deep).padding(30.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                        Box(Modifier.width(560.dp)) { ColorPicker(0x5CE1E6, ACCENTS, { c -> if (n == "stock") MyColors.paint(l.after(true), c, null) else sea.copy(accent = c).look() }, {}) {} }
                        Row(horizontalArrangement = Arrangement.spacedBy(30.dp)) {
                            Column(Modifier.width(300.dp)) { DropList(Tongue.entries.map { it.label } + "Car's language", 3) {} }
                            Column { DesignList(sea.withStrip(StripDesign.BEAM), StripDesign.BEAM) {} }
                        }
                    } }
                }
            }
        }
    }

    /** The wheel: red at its right, then clockwise through yellow and green; white in the middle; a black one turns bright. */
    @Test fun theColourWheel() {
        fun at(x: Float, y: Float, from: Hsv = Hsv(10f, .5f, .8f)) = onWheel(from, x, y, 100f)
        assertEquals(Hsv(0f, 1f, .8f), at(100f, 0f)); assertEquals(90f, at(0f, 50f).h, .01f); assertEquals(.5f, at(0f, 50f).s, .001f)
        assertEquals(270f, at(0f, -100f).h, .01f); assertEquals("outside it", 1f, at(-300f, 0f).s, 0f); assertEquals(0f, at(0f, 0f).s, 0f)
        assertEquals(0xFF0000, at(100f, 0f, Hsv.of(0x000000)).rgb())
    }

    @Test fun thePage() {
        val sea = MyLook("a", "Night sea", "Ocean", accent = 0x5CE1E6, ground = 0x050F22)
        val red = MyLook("b", "Night red", "Carbon", accent = 0xFF4343, cards = SurfaceStyle.OUTLINED, corners = .25f, heading = MyFont.NUNITO, body = MyFont.NUNITO).withStrip(StripDesign.BEAM)
        val old = MyLook("c", "Older", "Driftwood", accent = 0x7A3A14, ground = 0xFBF4E6).withStrip(StripDesign.RIDGE)
        MyLooks.setForPreview(listOf(sea, red, old))
        for (m in listOf(sea, red, old)) shot(m.title.replace(" ", "-").lowercase(), m.look())
        shot("without-a-bar", sea.look(), icc = false)
        shot("ready-made", NovaLooks.Ocean)
        MyLooks.setForPreview(emptyList()); shot("none-yet", NovaLooks.Ocean)
    }
}
