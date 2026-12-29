package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.SafeStart
import org.oceanlive.nova.StockTrial
import org.oceanlive.nova.icc.ClimateBar
import org.oceanlive.nova.icc.ClimateOverlay
import java.io.File

/**
 * The car stays usable with the Stock look: a look that can't start gives way to Driftwood's (CrashGuard.kt, StockTrial),
 * it stays in the car it was chosen in, and its Settings never leave the lower screen without a climate bar.
 */
class StockSafetyTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = DeviceConfig(screenWidth = 953, screenHeight = 600, xdpi = 128, ydpi = 128,
        orientation = ScreenOrientation.LANDSCAPE, density = Density.create(128)), theme = "android:Theme.Material.NoActionBar")

    private val context by lazy { KeptSettings(paparazzi.context) }
    private val nova get() = context.getSharedPreferences("nova", 0)
    private val crash get() = context.getSharedPreferences("driftwood_crash", 0)
    /** What waits for the good minute to be over. */
    private val later = mutableListOf<Pair<Long, () -> Unit>>()

    @Before fun aCarAtRest() { Themes.setForPreview(NovaLooks.Ocean, hour = 12f, night = false); process() }
    @After fun back() { SafeStart.setForTest(false); StockTrial.resetForTest(); Themes.setForPreview(NovaLooks.Ocean, hour = 12f, night = false) }

    /** Driftwood starts again; nothing of the last process is left but what was saved. */
    private fun process(safeStart: Boolean = false) {
        SafeStart.setForTest(safeStart); StockTrial.resetForTest(); later.clear()
        StockTrial.later = { ms, job -> later += ms to job }
        StockTrial.load(context)
    }
    private fun start(safeStart: Boolean = false): String { process(safeStart); Themes.reload(context); return Themes.chosenName }
    private fun starts() = crash.getInt("stock_starts", 0)

    @Test fun afterRepeatedCrashesTheDriftwoodLookIsBackForGood() {
        Themes.set(context, NovaLooks.Stock)
        assertEquals("Stock", start())
        assertEquals("three crashes in a minute: the next start is a safe one", "Driftwood", start(safeStart = true))
        assertTrue("and it says so", StockTrial.gaveUp.value)
        // saved, not only shown: neither the end of the safe start, a profile read again nor the next start brings it back
        SafeStart.setForTest(false); Themes.reload(context); assertEquals("Driftwood", Themes.chosenName)
        assertEquals("Driftwood", start()); assertEquals("Driftwood", nova.getString("theme", null)); assertFalse(nova.getBoolean("themeStock", false))
        assertTrue("the line waits until it was read", StockTrial.gaveUp.value)
        StockTrial.seen(context); assertFalse(StockTrial.gaveUp.value); process(); assertFalse(StockTrial.gaveUp.value)
        assertTrue("OV Oops" in STOCK_GAVE_UP_LINE && "Settings, Theme" in STOCK_GAVE_UP_LINE && "Driftwood look is back" in STOCK_GAVE_UP_LINE)
    }

    /** Crashes too slow for the crash window, a hang, a black screen: only that the starts don't last a minute is known. */
    @Test fun theFourthStartInARowThatDidntLastGivesUpToo() {
        Themes.set(context, NovaLooks.Stock)
        for (n in 1..3) { assertEquals("start $n", "Stock", start()); assertEquals(n, starts()); assertFalse(StockTrial.gaveUp.value) }
        assertEquals("Driftwood", start()); assertTrue(StockTrial.gaveUp.value); assertEquals(0, starts())
    }

    @Test fun aMinuteThatWentWellStartsTheCountAgain() {
        Themes.set(context, NovaLooks.Stock)
        repeat(20) {
            assertEquals("Stock", start()); assertEquals(listOf(StockTrial.GOOD_MS), later.map { it.first })
            if (it % 3 == 2) { later.single().second(); assertEquals(0, starts()) }
        }
        // read again and again in one process (the driver's profile): one start
        start(); val n = starts(); repeat(5) { Themes.reload(context) }; assertEquals(n, starts()); assertEquals("Stock", Themes.chosenName)
    }

    @Test fun everyOtherLookIsLeftAlone() {
        for (look in NovaLooks.all) if (!look.stock) {
            Themes.set(context, look)
            repeat(6) { assertEquals(look.name, start(safeStart = it % 2 == 0)) }
            assertEquals(0, starts()); assertFalse(StockTrial.gaveUp.value); assertTrue(later.isEmpty())
        }
    }

    /** Picked again by hand it gets a new chance, also while the safe start still lasts. */
    @Test fun pickedAgainItGetsANewChance() {
        Themes.set(context, NovaLooks.Stock); start(safeStart = true); assertEquals("Driftwood", Themes.chosenName)
        Themes.set(context, NovaLooks.Stock)
        assertFalse("the owner has seen it", StockTrial.gaveUp.value)
        Themes.reload(context); assertEquals("Stock", Themes.chosenName); assertEquals("Stock", start())
    }

    /** Stock is the look Driftwood comes with: every car is put on it once, and what is picked after that stays. */
    @Test fun everyCarIsPutOnStockOnce() {
        val was = Themes.ocean
        try {
            Themes.ocean = { false }; nova.edit().clear().apply(); assertEquals("not on another screen", "Driftwood", start()); assertFalse(nova.contains("themeStockForAll"))
            Themes.ocean = { true }
            assertEquals("a new car", "Stock", start())
            nova.edit().clear().putString("theme", "Midnight").putBoolean("themeStock", false).apply()
            assertEquals("not in a safe start", "Midnight", start(safeStart = true)); assertFalse(StockTrial.gaveUp.value)
            assertEquals("a car with another look", "Stock", start()); assertEquals("which is kept", "Midnight", nova.getString("theme", null))
            Themes.set(context, NovaLooks.Aurora); repeat(3) { assertEquals("picked since", "Aurora", start()) }
            nova.edit().clear().apply(); start(); crash.edit().clear().apply()
            repeat(3) { start() }; assertEquals("it can't start there", "Driftwood", start()); assertEquals("and doesn't come back", "Driftwood", start())
        } finally { Themes.ocean = was; nova.edit().clear().apply() }
    }

    /** [Themes.KEY] goes to the driver's account: Stock never stands there, and a name from there never brings it. */
    @Test fun stockStaysInTheCarItWasChosenIn() {
        Themes.set(context, NovaLooks.Midnight); Themes.set(context, NovaLooks.Stock)
        assertEquals("the account still says", "Midnight", nova.getString("theme", null)); assertTrue(nova.getBoolean("themeStock", false))
        // the look was changed in the other car: this one stays with Stock, and has the new one when it leaves it
        nova.edit().putString("theme", "Ember").apply(); assertEquals("Stock", start())
        nova.edit().remove("themeStock").apply(); assertEquals("Ember", start())
        // whatever wrote the name there: it was not chosen in this car
        val n = starts(); nova.edit().putString("theme", "Stock").apply(); assertEquals("Driftwood", start()); assertEquals(n, starts())
        Themes.set(context, NovaLooks.Stock); Themes.set(context, NovaLooks.Aurora)
        assertEquals("Aurora", nova.getString("theme", null)); assertFalse(nova.getBoolean("themeStock", false))
    }

    // ---- the climate bar on the lower screen (Settings, Display)

    /** The owner's car: Fisker's launcher is hidden, and Driftwood's strip is the only one there is. */
    @Test fun fiskersBarThatIsntThereNeverTakesDriftwoodsAway() {
        assertEquals("not read yet counts as not there", ClimateBar.FISKER_UNAVAILABLE, ClimateOverlay.pick(context, fisker = true))
        assertTrue(ClimateOverlay.enabled(context)); assertNull(nova.getString(ClimateBar.PREF, null))
        val page = File("src/main/java/org/oceanlive/nova/ui/StockFirst.kt").readText()
        assertFalse("the old switch, which leaves the display empty", "ClimateOverlay.setEnabled" in page)
        assertTrue("ClimateOverlay.pick(context, fisker = i == 1)?.let { toast(it) }" in page)
        // that switch stays in its section, for whoever wants it
        assertTrue("ClimateOverlay.setEnabled(context, it)" in File("src/main/java/org/oceanlive/nova/ui/AdbScreen.kt").readText())
    }

    @Test fun theBarThatShowsIsLit() {
        assertEquals(setOf(0), StockStrip.lit(ClimateBar.Shown.DRIFTWOOD)); assertEquals(setOf(1), StockStrip.lit(ClimateBar.Shown.FISKER)); assertEquals(emptySet<Int>(), StockStrip.lit(ClimateBar.Shown.OFF))
    }

    /** The notice, in a safe start and alone. */
    @Test fun theNotice() {
        Themes.setForPreview(NovaLooks.Driftwood, hour = 20f, night = true)
        crash.edit().putBoolean("stock_gave_up", true).apply(); StockTrial.load(context); assertTrue(StockTrial.gaveUp.value)
        for (safe in listOf(true, false)) {
            SafeStart.setForTest(safe)
            paparazzi.snapshot("safe-start-stock${if (safe) "" else "-alone"}") {
                NovaTheme { Box(Modifier.fillMaxSize().background(NovaColors.Deep)) { Column(Modifier.padding(30.dp)) { SafeStartNotice() } } }
            }
        }
    }

    /** Color inversion: said while it is on, unless the driver wants it. */
    @Test fun colorInversion() {
        val look = org.oceanlive.nova.icc.ColorInversion
        try {
            for ((name, l) in listOf("driftwood" to NovaLooks.Driftwood, "stock" to NovaLooks.Stock)) {
                Themes.setForPreview(l, hour = 20f, night = true); look.setForTest(true)
                paparazzi.snapshot("color-inversion-$name") {
                    NovaTheme { Box(Modifier.fillMaxSize().background(NovaColors.Deep)) { Column(Modifier.padding(30.dp)) { ColorInversionNotice() } } }
                }
            }
        } finally { look.setForTest(false) }
    }

    /** The tour's Wi-Fi step, before the bridge downloads. */
    @Test fun theTourConnectsFirst() {
        Themes.setForPreview(NovaLooks.Driftwood, hour = 20f, night = true); Tour.saveStep(context, 2)
        try { paparazzi.snapshot("tour-wifi") { NovaTheme { Onboarding {} } } } finally { Tour.saveStep(context, 0) }
    }
}
