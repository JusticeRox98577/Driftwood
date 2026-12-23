package org.oceanlive.nova.ui

import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.icc.LiveCamera.Phase
import org.oceanlive.nova.icc.LiveCamera.State
import org.oceanlive.nova.icc.LiveCamera.View
import org.oceanlive.nova.icc.LiveSession

/** The Cameras page on the Ocean's centre screen (the picture itself is drawn on a surface, which a preview hasn't got). */
class LiveCameraScreensTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = DeviceConfig(screenWidth = 1080, screenHeight = 1920, xdpi = 240, ydpi = 240,
        orientation = ScreenOrientation.PORTRAIT, density = Density.HIGH), theme = "android:Theme.Material.NoActionBar")

    private fun shot(name: String, st: State) = paparazzi.snapshot(name) { NovaTheme { LiveCameraScreen(st, {}, {}, {}) } }

    @Test fun camerasPage() {
        shot("cameras-live", State(View.LEFT, Phase.LIVE, null, 920, 512))
        shot("cameras-live-warning", State(View.RIGHT, Phase.LIVE, "Careful: the car says this is the left side", 920, 512, doubt = true))
        shot("cameras-no-picture", State(View.SURROUND, Phase.WAITING, LiveSession.NO_PICTURE))
        shot("cameras-test", State(report = "Bridge: 2 2.0-cam-isa\nBefore: the car shows view 0\nLeft view: asked for\nAfter: the car shows view 2\n" +
            "Picture: OK surround start=0 frames=1 920x512 fmt=3"))
        shot("cameras-too-fast", State(View.LEFT, Phase.OFF, LiveSession.TOO_FAST))
    }
}
