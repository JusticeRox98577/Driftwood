package org.oceanlive.nova.ui

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Platform
import org.oceanlive.nova.link.NovaState

/**
 * Settings' start page and its pages at the size of the Ocean's own center screen (HomeOnTheCarTest), upright and turned,
 * and on the small screens of AI boxes. Record: ./gradlew :app:recordPaparazziDebug
 */
class SettingsStartScreensTest {
    private fun screen(w: Int, h: Int, dpi: Int = 128) = DeviceConfig(screenWidth = w, screenHeight = h, xdpi = dpi, ydpi = dpi,
        orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT, density = Density.create(dpi))

    @get:Rule val paparazzi = Paparazzi(deviceConfig = screen(1080, 1804), theme = "android:Theme.Material.NoActionBar")

    private val cached = Platform::class.java.getDeclaredField("cached").apply { isAccessible = true }
    private var was: Any? = null

    @Before fun onTheCar() {
        was = cached.get(null); cached.set(null, Platform.ICC)
        Motion.setForPreview(false)
        (Tour.flow(paparazzi.context) as kotlinx.coroutines.flow.MutableStateFlow<Boolean?>).value = false
        OpenTab.flow.value = null
        Hub.setState(NovaState()); Hub.setSignals(emptyMap())
    }

    @After fun back() {
        cached.set(null, was)
        OpenTab.flow.value = null
        SettingsFocus.flow.value?.let { SettingsFocus.done(it) }
        Themes.setForPreview(NovaLooks.Ocean, night = false)
    }

    private fun shot(name: String, night: Boolean = false, look: NovaLook = NovaLooks.Driftwood) {
        Themes.setForPreview(look, hour = 20f, night = night)
        backTaken = null
        paparazzi.snapshot(name) {
            CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides true,
                LocalOnBackPressedDispatcherOwner provides backs) {
                NovaTheme { Box(Modifier.drawWithContent { drawContent(); backTaken = backs.onBackPressedDispatcher.hasEnabledCallbacks() }) { NovaApp(start = Tab.SETTINGS, hardware = false) } }
            }
        }
    }

    /** Android's Back, as an activity has it: whether the page drawn last would take it. */
    private val backs = object : OnBackPressedDispatcherOwner {
        override val lifecycle: Lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
        override val onBackPressedDispatcher = OnBackPressedDispatcher()
    }
    private var backTaken: Boolean? = null

    private fun developer(on: Boolean) { (DevMode.flow(paparazzi.context) as kotlinx.coroutines.flow.MutableStateFlow<Boolean>).value = on }

    @Test fun startPage() {
        for (night in listOf(false, true)) { shot("settings-start${if (night) "-night" else ""}", night); assertEquals(false, backTaken) }
        paparazzi.unsafeUpdateConfig(screen(1920, 964))
        shot("settings-start-turned")
        cached.set(null, Platform.AI_BOX)
        for ((w, h) in listOf(1024 to 600, 800 to 480)) { paparazzi.unsafeUpdateConfig(screen(w, h, 160)); shot("settings-start-${w}x$h") }
    }

    @Test fun startPageInEveryLook() {
        for (look in NovaLooks.all) shot("settings-start-${look.name.replace(' ', '-')}", night = true, look = look)
    }

    @Test fun withDeveloperOptions() {
        developer(true)
        try { shot("settings-start-developer") } finally { developer(false) }
    }

    /** A link or a search result opens its category's page with the section open. Back is Settings' there, and not on the start page (startPage). */
    @Test fun pages() {
        for (s in listOf(SettingsSection.DOCK_TABS, SettingsSection.TIRES)) {
            SettingsFocus.request(s)
            shot("settings-page-${s.category.id}")
            assertEquals("$s", true, backTaken)
        }
        SettingsFound.open(SettingsIndex.entries.first { it.row == "Turn on below" })
        shot("settings-search-result", night = true)
        assertEquals(true, backTaken)
        paparazzi.unsafeUpdateConfig(screen(1920, 964))
        SettingsFocus.request(SettingsSection.UPDATES)
        shot("settings-page-updates-turned")
        assertEquals(true, backTaken)
    }
}
