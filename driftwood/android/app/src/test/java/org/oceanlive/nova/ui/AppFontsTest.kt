package org.oceanlive.nova.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Platform
import org.oceanlive.nova.R
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.icc.StockClimate
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.media.Media
import org.oceanlive.nova.media.NowPlaying

/** One font for every look (ui/AppFonts.kt): the choice, what stands in for the car's own, its digits, and pictures of each. */
class AppFontsTest {
    private fun screen(w: Int, h: Int, dpi: Int = 128) = DeviceConfig(screenWidth = w, screenHeight = h, xdpi = dpi, ydpi = dpi,
        orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT, density = Density.create(dpi))
    @get:Rule val paparazzi = Paparazzi(deviceConfig = screen(1080, 1804), theme = "android:Theme.Material.NoActionBar", useDeviceResolution = true)

    private val cached = Platform::class.java.getDeclaredField("cached").apply { isAccessible = true }
    private var was: Any? = null
    private val look = Themes.current

    private fun res(id: Int): Typeface = paparazzi.context.resources.getFont(id)
    /** In place of the car's font, which is nowhere but in the car: Sora, which runs wider than it. */
    private val car by lazy { StockArt.CarFonts(res(R.font.sora_semibold), null, res(R.font.sora_bold)) }
    private fun use(f: AppFont) = AppFonts.setForPreview(f, car.takeIf { f == AppFont.FISKER })

    @Before fun onTheCar() {
        was = cached.get(null); cached.set(null, Platform.ICC)
        Motion.setForPreview(false)
        (Tour.flow(paparazzi.context) as MutableStateFlow<Boolean?>).value = false
        OpenTab.flow.value = null
        Hub.setState(NovaState(linkUp = true, vehicle = Vehicle(Gear.P, 0, true)))
        Hub.setSignals(mapOf(CarKeys.SOC to 78.0, CarKeys.RANGE_KM to 344.0, CarKeys.OUTSIDE_C to 5.0, CarKeys.LOCKED to 1.0))
        Media.setForPreview(NowPlaying("Midnight Coastline", "Harbor Lights", "Spotify", "com.spotify.music", true, 84_000, 0, 1f, 221_000, null))
        StockClimate.setForPreview(StockClimate.Readings(power = true, sync = true, ac = true, auto = false, recirc = false, frontDefrost = false, rearDefrost = false, wheel = true,
            airflow = 4, driverC = 32.5, passengerC = 32.5, fan = 4, driverSeat = 3, passengerSeat = 0, rearLeftSeat = 0, rearRightSeat = 0, rearLocked = true), airbag = false, offers = StockClimate.Offers.ALL)
    }
    @After fun back() {
        cached.set(null, was)
        AppFonts.setForPreview(AppFont.THEME); Themes.setForPreview(look, night = false)
        StockClimate.setForPreview(null); Hub.setState(NovaState()); Hub.setSignals(emptyMap()); Media.setForPreview(null, allowed = false)
    }

    // ---- the choice ----

    @Test fun theDefaultIsTheLastAndFiskersOnlyWhereItIs() {
        assertEquals(listOf("Fisker", "Inter", "Nunito Sans", "Theme"), AppFont.offered(car = true).map { it.title })
        assertEquals(listOf("Inter", "Nunito Sans", "Theme"), AppFont.offered(car = false).map { it.title })
        for (f in AppFont.entries) assertEquals(f, AppFont.of(f.saved))
        for (s in listOf(null, "", "comic")) assertEquals(AppFont.THEME, AppFont.of(s))
    }

    @Test fun itIsKept() {
        val c = KeptSettings(paparazzi.context)
        AppFonts.load(c); assertEquals(AppFont.THEME, AppFonts.choice)
        AppFonts.set(c, AppFont.NUNITO); assertSame(NunitoSans, AppFonts.family)
        AppFonts.setForPreview(AppFont.THEME); AppFonts.load(c); assertEquals(AppFont.NUNITO, AppFonts.shown)
    }

    @Test fun themeIsWhatEachLookHas() {
        for (l in NovaLooks.all) { assertSame(l.name, l.heading, AppFonts.heading(l)); assertSame(l.name, l.body, AppFonts.body(l)) }
        assertNull(AppFonts.face(paparazzi.context, 500))
    }

    /** A Fisker that was chosen in another car, or before a change of it: each look's own, and the choice stays. */
    @Test fun withoutTheCarsFontItIsTheThemes() {
        AppFonts.setForPreview(AppFont.FISKER)
        assertEquals(AppFont.FISKER, AppFonts.choice); assertEquals(AppFont.THEME, AppFonts.shown)
        themeIsWhatEachLookHas()
        use(AppFont.FISKER)
        for (l in NovaLooks.all) assertSame(car.family, AppFonts.body(l))
        for (w in listOf(400, 500, 700)) assertNotNull(AppFonts.face(paparazzi.context, w))
    }

    @Test fun headingsAndTextInEveryLookButTerminalsHeadings() {
        for ((f, family) in listOf(AppFont.INTER to Inter, AppFont.NUNITO to NunitoSans)) {
            use(f)
            for (l in NovaLooks.all) {
                assertSame(l.name, family, AppFonts.body(l))
                assertSame(l.name, if (l.heading == FontFamily.Monospace) FontFamily.Monospace else family, AppFonts.heading(l))
                Themes.setForPreview(l); assertSame("the driver display keeps its own", l.body, LookBody)
            }
        }
        assertTrue(NovaLooks.all.any { it.heading == FontFamily.Monospace })
    }

    /** A theme of the driver's own has its font on its own page. */
    @Test fun aThemeOfOnesOwnKeepsItsFont() {
        val mine = MyLook("a", "A", "Driftwood", heading = MyFont.SERIF, body = MyFont.SERIF).look()
        use(AppFont.NUNITO)
        assertSame(FontFamily.Serif, AppFonts.body(mine)); assertSame(FontFamily.Serif, AppFonts.heading(mine))
        Themes.setForPreview(mine); assertNull(AppFonts.face(paparazzi.context, 500))
        Themes.setForPreview(NovaLooks.Driftwood); assertNotNull(AppFonts.face(paparazzi.context, 500))
    }

    // ---- digits of equal width ----

    private fun widths(face: Typeface): Float = Paint().apply { typeface = face; textSize = 200f; fontFeatureSettings = "tnum" }
        .let { p -> ('0'..'9').map { p.measureText(it.toString()) } }.let { it.max() - it.min() }

    @Test fun theDigitsAreEquallyWide() {
        for (f in listOf(AppFont.INTER, AppFont.NUNITO)) { use(f); for (w in listOf(400, 500, 700)) assertTrue("$f $w", widths(AppFonts.face(paparazzi.context, w)!!) < 1f) }
    }

    @Test fun aNumberThatMovesKeepsTheChosenFontOrTakesIntersDigits() {
        fun digits() = liveNumbers("12 of 48 MB").spanStyles.map { it.item }.distinct().single()
        for (l in listOf(NovaLooks.Driftwood, NovaLooks.Stock)) {
            Themes.setForPreview(l)
            for ((f, family) in listOf(AppFont.INTER to Inter, AppFont.NUNITO to NunitoSans)) { use(f); assertSame(family, digits().fontFamily); assertEquals("tnum", digits().fontFeatureSettings) }
            AppFonts.setForPreview(AppFont.FISKER, car)
            assertSame(if (car.even) car.family else Inter, digits().fontFamily); assertEquals("tnum", digits().fontFeatureSettings)
        }
        // each look's own: as ever
        use(AppFont.THEME); Themes.setForPreview(NovaLooks.Driftwood); assertEquals(LiveNumberStyle, digits())
        use(AppFont.INTER); Themes.setForPreview(NovaLooks.all.first { it.heading == FontFamily.Monospace }); assertEquals(LiveNumberStyle, digits())
    }

    @Test fun onlyADownloadCounts() {
        assertTrue(isDownload("Downloading Android 5: 45 %")); assertTrue(!isDownload("Up to date")); assertTrue(!isDownload("Installing CoastPlay 26.12.22…"))
    }

    // ---- pictures ----

    private fun shot(name: String, l: NovaLook, night: Boolean, content: @Composable () -> Unit) {
        Themes.setForPreview(l, hour = 20f, night = night)
        paparazzi.snapshot(name) {
            CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides true) { NovaTheme { content() } }
        }
    }
    private val looks = listOf("stock" to NovaLooks.Stock, "driftwood" to NovaLooks.Driftwood)
    private fun pages(size: String, night: Boolean, vararg tabs: Tab) {
        for (f in AppFont.entries.dropLast(1)) for ((n, l) in looks) for (t in tabs) {
            use(f); OpenTab.flow.value = null
            shot("font-${f.saved}-$n-${t.name.lowercase()}$size${if (night) "" else "-day"}", l, night) { NovaApp(start = t, hardware = false) }
        }
    }
    @Test fun upright() { pages("", true, Tab.HOME, Tab.SETTINGS, Tab.BATTERY, Tab.CAR); pages("", false, Tab.HOME, Tab.SETTINGS) }
    @Test fun turned() { paparazzi.unsafeUpdateConfig(screen(1920, 964)); pages("-turned", true, Tab.HOME, Tab.SETTINGS) }
    @Test fun small() { paparazzi.unsafeUpdateConfig(screen(800, 480, 160)); pages("-800x480", false, Tab.HOME, Tab.SETTINGS) }

    /** The choice itself, each word in its own font. */
    @Test fun theSetting() {
        for ((size, config) in listOf("" to screen(953, 500), "-800x480" to screen(590, 370, 160))) {
            paparazzi.unsafeUpdateConfig(config)
            for ((n, l) in looks) for (night in listOf(true, false)) {
                use(AppFont.FISKER)
                shot("font-setting-$n$size${if (night) "" else "-day"}", l, night) {
                    Box(Modifier.fillMaxSize().background(if (Stock.on) Stock.colours.card else NovaColors.Deep).padding(20.dp)) { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { FontSetting(page = true) } }
                }
            }
        }
    }
}
