package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Platform
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.phone.CallRules
import org.oceanlive.nova.phone.CallState
import org.oceanlive.nova.phone.Calls
import org.oceanlive.nova.phone.CallsUi
import org.oceanlive.nova.phone.EmergencyAsk
import org.oceanlive.nova.phone.Person
import org.oceanlive.nova.phone.PhoneBook
import org.oceanlive.nova.phone.PhoneCall
import org.oceanlive.nova.phone.Recent

/** Pictures of the Phone page, a call, the card and the pill, with made-up people. */
class PhoneScreensTest {
    private val looked = Looked()
    private fun screen(w: Int, h: Int, dpi: Int = 128) = DeviceConfig(screenWidth = w, screenHeight = h, xdpi = dpi, ydpi = dpi,
        orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT, density = Density.create(dpi))
    @get:Rule val paparazzi = Paparazzi(deviceConfig = screen(1080, 1804), theme = "android:Theme.Material.NoActionBar", snapshotHandler = looked.handler, useDeviceResolution = true)

    private val cached = Platform::class.java.getDeclaredField("cached").apply { isAccessible = true }
    private var was: Any? = null
    private val context by lazy { KeptSettings(paparazzi.context) }
    private val now = PREVIEW_NOW.time
    private val people = listOf("Alder Finch" to 1, "Brook Marlow" to 2, "Coral Tidewater of the Long Harbour Road Sailing Club" to 1, "Dune Sandoval" to 1, "Ember Reef" to 1, "Fern Hollis" to 1, "Gale Winter" to 1, "Harbor Garage" to 1)
        .mapIndexed { i, (n, k) -> Person(n, (0 until k).map { (if (it == 0) "Mobile" else "Work") to "555-01${i}$it" }, i in setOf(1, 4)) }
    private val recents = people.take(7).mapIndexed { i, p -> Recent(p.name.takeIf { i != 3 }, p.numbers[0].second, Recent.Kind.entries[i % 4], now - i * 5_400_000L, if (i == 1) 3 else 1) } + Recent(null, "", Recent.Kind.IN, null, 1)
    private val book = PhoneBook.Book(people, recents, listOf(people[1], people[4], people[0], people[7]), PhoneBook.State.READY)
    private val ready = CallsUi(on = true, able = true, phone = "A", phones = listOf("A"))
    private fun call(s: CallState, number: String = "555-0100", id: String = "$s") = PhoneCall(id, "A", number, s, false)

    @Before fun onTheCar() {
        was = cached.get(null); cached.set(null, Platform.ICC); Motion.setForPreview(false)
        (Tour.flow(paparazzi.context) as MutableStateFlow<Boolean?>).value = false
        gear(Gear.P); PhoneBook.setForPreview(book); Calls.setForPreview(ready)
    }
    @After fun back() {
        cached.set(null, was); OpenTab.flow.value = null; LAST_FOR_PREVIEW = null; coastPlaySeen = null
        PhoneBook.clear(); Calls.setForPreview(CallsUi()); Hub.setState(NovaState()); Themes.setForPreview(NovaLooks.Ocean, night = false)
    }
    private fun gear(g: Gear, speed: Int = 0) = Hub.setState(NovaState(linkUp = true, vehicle = Vehicle(g, speed, true)))

    private fun shot(name: String, look: NovaLook = NovaLooks.Stock, night: Boolean = true, content: @Composable () -> Unit = { PageOnIts() }) {
        Themes.setForPreview(look, hour = 20f, night = night); OpenTab.flow.value = null
        paparazzi.snapshot("phone-$name${if (night) "" else "-day"}") {
            CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides true, LocalContext provides context) { NovaTheme { content() } }
        }
    }

    /** The whole of Driftwood where the build has the page; else the page alone on its card's size. */
    @Composable private fun PageOnIts() = if (Calls.OFFERED) NovaApp(start = Tab.PHONE, hardware = false) else Box(Modifier.fillMaxSize()) { Backdrop(); Box(Modifier.padding(40.dp)) { PhoneScreen() } }

    private fun talk(vararg c: PhoneCall, f: CallsUi.() -> CallsUi = { this }) = Calls.setForPreview(ready.copy(calls = c.toList(), soundInCar = true, muted = false).f())

    @Test fun lists() {
        shot("recents"); shot("recents", night = false); LAST_FOR_PREVIEW = 1; shot("contacts"); LAST_FOR_PREVIEW = 2; shot("keypad"); shot("keypad", night = false)
        gear(Gear.D, 5_000); shot("driving"); gear(Gear.UNKNOWN, 5_000); shot("no-gear"); gear(Gear.P); LAST_FOR_PREVIEW = null
        PhoneBook.setForPreview(PhoneBook.Book(recents = recents.map { it.copy(name = null) }, state = PhoneBook.State.NOT_ALLOWED_ON_PHONE)); shot("not-allowed")
        Calls.setForPreview(ready.copy(phone = null, phones = emptyList())); shot("no-phone"); coastPlaySeen = "com.coastplay"; shot("no-phone-carplay"); Calls.setForPreview(CallsUi()); shot("off"); shot("off", night = false)
    }

    @Test fun calls() {
        talk(call(CallState.ACTIVE, people[1].numbers[0].second)); shot("call"); shot("call", night = false)
        talk(call(CallState.ACTIVE)) { copy(soundInCar = false, sound = CallRules.ON_PHONE, muted = true, mutedByCar = true) }; shot("sound-on-phone")
        talk(call(CallState.ACTIVE, people[0].numbers[0].second), call(CallState.HELD, people[4].numbers[0].second)); shot("two")
        talk(call(CallState.ACTIVE, people[0].numbers[0].second), call(CallState.WAITING, people[2].numbers[0].second)); shot("waiting")
        talk(call(CallState.ASKED, people[6].numbers[0].second)) { copy(rest = "1234") }; shot("asking")
        talk(call(CallState.ACTIVE, "911")) { copy(emergencies = setOf("ACTIVE"), sure = "ACTIVE", soundInCar = false) }; shot("emergency-runs")
        Calls.setForPreview(ready.copy(emergency = EmergencyAsk("911", EmergencyAsk.Step.TOLD, 0))); shot("emergency"); shot("emergency", night = false)
        Calls.setForPreview(ready.copy(emergency = EmergencyAsk("911", EmergencyAsk.Step.FAILED, 0))); shot("emergency-failed")
    }

    @Test fun cardAndPill() {
        val ring = call(CallState.RINGING, people[2].numbers[0].second); val runs = call(CallState.ACTIVE, people[1].numbers[0].second)
        for (night in listOf(true, false)) shot("over", night = night) {
            Column(Modifier.fillMaxSize().padding(20.dp), Arrangement.spacedBy(30.dp)) {
                val card = Modifier.size(CallWindow.CARD.first.dp, CallWindow.CARD.second.dp); val pill = Modifier.size(CallWindow.PILL.first.dp, CallWindow.PILL.second.dp)
                CallOver(ready.copy(calls = listOf(ring)), CallRules.Show.RING_CARD, card)
                CallOver(ready.copy(calls = listOf(runs, ring.copy(state = CallState.WAITING))), CallRules.Show.RING_CARD, card)
                CallOver(ready.copy(calls = listOf(runs, ring.copy(phone = "B")), phones = listOf("A", "B")), CallRules.Show.RING_CARD, card)
                CallOver(ready.copy(calls = listOf(ring)), CallRules.Show.PILL, pill)
                CallOver(ready.copy(calls = listOf(runs), muted = false, soundInCar = true), CallRules.Show.PILL, pill)
                CallOver(ready.copy(calls = listOf(runs), muted = true, mutedByCar = true, soundInCar = true), CallRules.Show.PILL, pill)
                CallOver(ready.copy(calls = listOf(runs), muted = false, soundInCar = false, sound = CallRules.ON_PHONE), CallRules.Show.PILL, pill)
                CallOver(ready.copy(calls = listOf(runs.copy(number = "911")), emergencies = setOf("ACTIVE"), sure = "ACTIVE", muted = false), CallRules.Show.PILL, pill)
            }
        }
    }

    @Test fun otherLooksAndScreens() {
        for (look in listOf(NovaLooks.Driftwood, NovaLooks.Ocean)) {
            val night = look != NovaLooks.Driftwood
            Calls.setForPreview(ready); LAST_FOR_PREVIEW = null; shot("recents-${look.name}", look, night); LAST_FOR_PREVIEW = 1; shot("contacts-${look.name}", look, night); LAST_FOR_PREVIEW = 2; shot("keypad-${look.name}", look, night)
            talk(call(CallState.ACTIVE, people[1].numbers[0].second)); shot("call-${look.name}", look, night); Calls.setForPreview(CallsUi()); shot("off-${look.name}", look, night)
        }
        paparazzi.unsafeUpdateConfig(screen(1920, 964)); LAST_FOR_PREVIEW = null; Calls.setForPreview(ready); shot("recents-turned"); LAST_FOR_PREVIEW = 2; shot("keypad-turned")
        talk(call(CallState.ACTIVE), call(CallState.WAITING, people[1].numbers[0].second)); shot("call-turned")
    }
}
