package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Platform
import org.oceanlive.nova.icc.CoastPlaySwap
import org.oceanlive.nova.icc.ScreenSleep
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.profile.Profile
import org.oceanlive.nova.profile.ProfileIcon
import org.oceanlive.nova.profile.ProfilePicture
import org.oceanlive.nova.profile.Profiles
import java.io.File

/** Pictures of a driver's own picture wherever it shows, of the CoastPlay key's line, and of "Screen sleep time". */
class DriverPictureScreensTest {
    private fun screen(w: Int, h: Int) = DeviceConfig(screenWidth = w, screenHeight = h, xdpi = 128, ydpi = 128,
        orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT, density = Density.create(128))
    private val looked = Looked()
    @get:Rule val paparazzi = Paparazzi(deviceConfig = screen(1080, 1804), theme = "android:Theme.Material.NoActionBar", useDeviceResolution = true, snapshotHandler = looked.handler)

    private val cached = Platform::class.java.getDeclaredField("cached").apply { isAccessible = true }
    private var was: Any? = null
    @Suppress("UNCHECKED_CAST")
    private val profiles = Profiles::class.java.getDeclaredField("_state").apply { isAccessible = true }.get(Profiles) as MutableStateFlow<Profiles.State>

    private val boat = Profile("a1", "Jane", colour = 0, picture = ProfilePicture.Icon(ProfileIcon.BOAT).encode())
    private val letters = Profile("b2", "Tom", colour = 1, picture = "t:TK")
    private val fox = Profile("c3", "Ann", colour = 4, picture = "e:🦊")
    private val plain = Profile("d4", "Mia", colour = 3)
    private fun driving(p: Profile, vararg others: Profile) { profiles.value = Profiles.State(profiles = listOf(p) + others, active = p.id, last = p.id, loaded = true) }

    @Before fun onTheCar() {
        was = cached.get(null); cached.set(null, Platform.ICC)
        Motion.setForPreview(false); (Tour.flow(paparazzi.context) as MutableStateFlow<Boolean?>).value = false
        OpenTab.flow.value = null; coastPlaySeen = "com.coastplay"
        Hub.setState(NovaState(linkUp = true, vehicle = Vehicle(Gear.P, 0, true)))
    }
    @After fun back() {
        cached.set(null, was); coastPlaySeen = null; OpenTab.flow.value = null
        profiles.value = Profiles.State(); CoastPlayKey.sayForPreview(null); ScreenSleep.resetForTest()
        Hub.setState(NovaState()); Themes.setForPreview(NovaLooks.Ocean, night = false)
        emojiDrawn = { e -> runCatching { android.graphics.Paint().hasGlyph(e) }.getOrDefault(false) }
    }

    private fun shot(name: String, look: NovaLook = NovaLooks.Stock, night: Boolean = true, inspect: Boolean = true, content: @Composable () -> Unit) {
        Themes.setForPreview(look, hour = 20f, night = night)
        paparazzi.snapshot("driver-$name") {
            CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides inspect, LocalHardware provides false) { NovaTheme { content() } }
        }
    }

    /** Every icon has its own lines, inside its field. */
    @Test fun ourOwnIcons() {
        assertEquals(ProfileIcon.entries.size, ProfileIcon.entries.map { profileLines(it) }.toSet().size)
        for (i in ProfileIcon.entries) { val b = profilePath(i).getBounds(); assertTrue("$i $b", b.left >= 1f && b.top >= 1f && b.right <= 23f && b.bottom <= 23f && maxOf(b.width, b.height) > 16f) }
        shot("icons") {
            Column(Modifier.fillMaxSize().background(Stock.colours.body).padding(30.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                for (row in ProfileIcon.entries.chunked(4)) Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    for (i in row) ProfileInitial(plain.copy(colour = i.ordinal % 8, picture = ProfilePicture.Icon(i).encode()), 200.dp)
                }
            }
        }
    }

    /** The card behind "Change", in the look of the page it is on. */
    @Test fun theCard() {
        for (look in listOf(NovaLooks.Stock, NovaLooks.Ocean)) for (p in listOf(boat, letters)) shot("card-${look.name.lowercase()}-${p.name.lowercase()}", look) {
            Box(Modifier.fillMaxSize().background(NovaColors.Deep).padding(40.dp)) { ProfilePictureCard(p) {} }
        }
        shot("card-day", night = false) { Box(Modifier.fillMaxSize().padding(40.dp)) { ProfilePictureCard(fox) {} } }
    }

    @Test fun theTopBarAndTheOtherLooks() {
        for (p in listOf(boat, letters, fox, plain)) { driving(p); shot("bar-${p.name.lowercase()}") { NovaApp(start = Tab.HOME, hardware = false) } }
        driving(boat); shot("bar-day", night = false) { NovaApp(start = Tab.HOME, hardware = false) }
        for (p in listOf(boat, letters)) { driving(p); shot("bubble-${p.name.lowercase()}", NovaLooks.Ocean) { Box(Modifier.padding(60.dp)) { ProfileBubble() } } }
    }

    /** "Who's driving?" and the rows in Settings, in both looks. */
    @Test fun thePickerAndTheRows() {
        driving(boat, letters, fox, plain)
        for (look in listOf(NovaLooks.Stock, NovaLooks.Ocean)) {
            profiles.value = profiles.value.copy(picker = true, pickerSince = android.os.SystemClock.elapsedRealtime())
            shot("picker-${look.name.lowercase()}", look, inspect = false) { Box(Modifier.fillMaxSize()) { ProfilePickerHost() } }
            profiles.value = profiles.value.copy(picker = false)
            shot("rows-${look.name.lowercase()}", look) { Column(Modifier.fillMaxSize().background(NovaColors.Deep).padding(30.dp)) { ProfileSettings() } }
        }
        // a driver's row, tapped open in Park: one small row for the picture
        for (look in listOf(NovaLooks.Stock, NovaLooks.Ocean)) shot("row-${look.name.lowercase()}", look) {
            Column(Modifier.fillMaxSize().background(NovaColors.Deep).padding(30.dp)) { ProfileRow(letters, current = true, canDelete = true, parked = true, problem = null, opened = true) }
        }
        shot("settings") {
            CompositionLocalProvider(LocalStockSettings provides StockSettingsState(StockName.PROFILE, StockSettingsState.ALL)) { SettingsScreen() }
        }
    }

    /**
     * Driftwood as a window over other apps has no dialogs: the card stands under the row with "Change"
     * and doesn't squeeze it.
     */
    @Test fun theCardWithoutDialogs() {
        fun page(name: String, look: NovaLook, content: @Composable () -> Unit) = shot(name, look, inspect = false) {
            CompositionLocalProvider(LocalDialogsAllowed provides false) { Column(Modifier.fillMaxSize().background(NovaColors.Deep).padding(30.dp)) { content() } }
            }.let { looked.last!! }
        for ((look, end) in listOf(NovaLooks.Stock to 230, NovaLooks.Ocean to 196)) {                  // how far down the row with the picture reaches
            fun row(open: Boolean) = page("inline-row-${look.name.lowercase()}-$open", look) { ProfileRow(letters, current = true, canDelete = true, parked = true, problem = null, opened = true, changing = open) }
            val shut = row(false); val open = row(true)
            // the row with the picture, its name and "Change" is the same with the card open under it
            for (y in 60 until end step 4) for (x in 60 until 1020 step 4) assertTrue("${look.name} $x, $y", alike(shut[x, y], open[x, y]))
            assertTrue("and the card is there", (end + 10 until 700 step 4).any { y -> shut[500, y] != open[500, y] })
        }
        fun mine(open: Boolean) = page("inline-stock-page-$open", NovaLooks.Stock) { StockYourPicture(boat, "Letters, an icon or an emoji, in your color", parked = true, opened = open) }
        val shut = mine(false); val open = mine(true)
        for (y in 30 until 98 step 4) for (x in 30 until 1050 step 4) assertEquals("$x, $y", shut[x, y], open[x, y])
        assertTrue((300 until 800 step 4).any { y -> shut[300, y] != open[300, y] })
    }

    /** An emoji from another car that this screen has no picture for: the letter, not an empty box. */
    @Test fun anEmojiThisScreenCantDraw() {
        emojiDrawn = { false }
        shot("no-emoji") { Box(Modifier.fillMaxSize().background(Stock.colours.body).padding(40.dp)) { Column { ProfileInitial(fox, 200.dp); ProfilePictureCard(fox) {} } } }
        val letter = looked.last!!
        shot("letter") { Box(Modifier.fillMaxSize().background(Stock.colours.body).padding(40.dp)) { Column { ProfileInitial(fox.copy(picture = ""), 200.dp) } } }
        val same = looked.last!!
        for (y in 40 until 180 step 3) for (x in 40 until 180 step 3) assertEquals("$x, $y", same[x, y], letter[x, y])
    }

    /** The key's line at the top of the screen. The key itself is as the stock ones: its sign alone, and its name for TalkBack. */
    @Test fun theCoastPlayKey() {
        shot("key") { NovaApp(start = Tab.MEDIA, hardware = false) }
        val quiet = looked.last!!
        CoastPlayKey.sayForPreview(CoastPlaySwap.whyNotUp(CoastPlaySwap.KeyState(gearRead = false, reverse = false, windowsOnly = true, showing = false, canDrive = true, noPhone = true)))
        for (night in listOf(false, true)) shot("key-line${if (night) "" else "-day"}", night = night) { NovaApp(start = Tab.MEDIA, hardware = false) }
        assertFalse("the line is on the screen", (0 until 1080 step 4).all { looked.last!![it, 95] == quiet[it, 95] })
        val menu = File("src/main/java/org/oceanlive/nova/ui/StockMenu.kt").readText()
        assertTrue("\"Open \${k.label}\"" in menu); assertFalse("no word on a key", "StockWord(" in menu)
    }

    /** On its side and on a small screen the line is still inside its page. */
    @Test fun theLineOnOtherScreens() {
        CoastPlayKey.sayForPreview(CoastPlaySwap.whyNotUp(CoastPlaySwap.KeyState(gearRead = false, reverse = false, windowsOnly = false, showing = false, canDrive = true, noPhone = false)))
        paparazzi.unsafeUpdateConfig(screen(1920, 964)); shot("key-line-turned") { NovaApp(start = Tab.HOME, hardware = false) }
        paparazzi.unsafeUpdateConfig(screen(800, 480)); shot("key-line-small") { NovaApp(start = Tab.HOME, hardware = false) }
    }

    @Test fun screenSleepTime() {
        val fiskers = ScreenSleep.Shown(now = 7200, asked = true, own = ScreenSleep.NEWER)
        val states = listOf("fisker" to fiskers, "hidden" to fiskers.copy(reads = false, now = 300, note = "The car has it now: 5 min"), "foreign" to fiskers.copy(now = 300), "none" to ScreenSleep.Shown(asked = true))
        for ((n, s) in states) for (look in listOf(NovaLooks.Stock, NovaLooks.Ocean)) {
            ScreenSleep.setForPreview(s)
            shot("sleep-$n-${look.name.lowercase()}", look) { Column(Modifier.fillMaxSize().background(NovaColors.Deep).padding(40.dp)) {
                if (!Stock.on) SettingNote(ScreenSleepText.WHAT)
                ScreenSleepControl(page = true)
            } }
        }
        shot("sleep-page") {
            CompositionLocalProvider(LocalStockSettings provides StockSettingsState(StockName.DISPLAY, StockSettingsState.ALL, down = 700)) { SettingsScreen() }
        }
    }
    /** The same but for a look's own shading, which goes over a longer card. */
    private fun alike(a: Int, b: Int) = (0..16 step 8).all { kotlin.math.abs((a shr it and 0xFF) - (b shr it and 0xFF)) <= 12 }

    /** Which app has the car's data, under the car data bridge: one or the other (icc/PulseCompanionOff.kt). */
    @Test fun whoHasTheCarsData() {
        for (look in listOf(NovaLooks.Stock, NovaLooks.Ocean)) {
            fun pick(pulse: Boolean) = shot("car-data-${look.name.lowercase()}-${if (pulse) "pulse" else "driftwood"}", look, inspect = false) {
                Column(Modifier.fillMaxSize().background(NovaColors.Deep).padding(30.dp)) {
                    StockSettingAs("Car data bridge", "Car data bridge", if (pulse) org.oceanlive.nova.icc.BridgeSetup.COMPANION_HAS_IT else "Version 5, running", page = true) { StockButton("Update now") { } }
                    CarDataPick(pulse) { }
                }
            }.let { looked.last!! }
            val a = pick(true); val b = pick(false)
            assertTrue(look.name, (60 until 500 step 3).any { y -> (60 until 1020 step 3).any { x -> !alike(a[x, y], b[x, y]) } })
        }
    }
}
