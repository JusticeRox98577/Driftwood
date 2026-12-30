package org.oceanlive.nova.cluster

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.oceanlive.nova.ui.ClusterApp
import org.oceanlive.nova.ui.NovaTheme
import java.lang.ref.WeakReference

/**
 * The driver display. Started by [ClusterDisplay] on the secondary display, or on the main screen as a
 * development preview ([EXTRA_PREVIEW]). It hosts only Nova's own Compose UI (ui/ClusterScreen.kt): no
 * other app's surfaces, no media or video, no casting (docs/nova-app.md, "Driver display").
 */
class ClusterActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        org.oceanlive.nova.ui.Lang.load(newBase)
        super.attachBaseContext(org.oceanlive.nova.ui.Lang.wrap(newBase))
    }

    private val preview get() = intent?.getBooleanExtra(EXTRA_PREVIEW, false) == true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // the last guard: never over the Ocean's climate bar, however this was started
        if (!preview && !ClusterDisplay.possible(org.oceanlive.nova.Platform.get(this))) { finish(); return }
        if (!preview) {
            // one driver display at a time
            onCluster?.get()?.takeIf { it !== this && !it.isFinishing }?.finish()
            onCluster = WeakReference(this)
            ClusterDisplay.launching.clear()   // arrived: a later refresh may launch again once this one closes
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        org.oceanlive.nova.ui.Themes.load(this)   // the chosen look, before the first frame
        org.oceanlive.nova.ui.Themes.paint(window)
        setContent {
            // Settings' "Motion effects" here too, with the same default as Driftwood's own screen (ui/MainActivity.kt)
            val hw = org.oceanlive.nova.Demo.hardwarePresent(this)
            val motion by org.oceanlive.nova.ui.Motion.flow(this, default = hw).collectAsState()
            CompositionLocalProvider(org.oceanlive.nova.ui.LocalMotion provides motion) {
                NovaTheme(ownFonts = true) { org.oceanlive.nova.ui.WindowFollowsLook(window); ClusterApp(preview = preview, onClose = { finish() }) }
            }
        }
    }

    override fun onDestroy() {
        if (onCluster?.get() === this) onCluster = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PREVIEW = "preview"
        private var onCluster: WeakReference<ClusterActivity>? = null

        /** Whether the driver display is up (so it isn't started twice). */
        val showing: Boolean get() = onCluster?.get()?.let { !it.isFinishing && !it.isDestroyed } == true

        /** Closes the driver display (the setting was switched off or the display went away). */
        fun closeOnCluster() {
            onCluster?.get()?.finish()
            onCluster = null
            ClusterDisplay.launching.clear()   // a launch on its way to a display that went away holds nothing back
        }
    }
}
