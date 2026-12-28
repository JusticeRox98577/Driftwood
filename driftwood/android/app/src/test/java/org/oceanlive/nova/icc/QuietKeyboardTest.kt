package org.oceanlive.nova.icc

import android.widget.EditText
import android.widget.FrameLayout
import app.cash.paparazzi.Paparazzi
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Home pressed, and the keyboard opened by itself. */
class QuietKeyboardTest {
    @get:Rule val paparazzi = Paparazzi()

    private fun page(held: Boolean): Pair<FrameLayout, EditText> {
        val field = EditText(paparazzi.context).apply { isFocusable = true; isFocusableInTouchMode = true }
        val frame = FrameLayout(paparazzi.context).apply { if (held) QuietKeyboard.hold(this); addView(FrameLayout(paparazzi.context).apply { addView(field) }) }
        return frame to field
    }

    /** What Android does with a window that comes to the front: it asks its root to take the focus. */
    @Test fun theFieldDoesNotGetTheFocusByItself() {
        val (bare, itsField) = page(held = false)
        bare.requestFocus(); assertTrue("without the frame's help the field takes it", itsField.isFocused)
        val (frame, field) = page(held = true)
        frame.requestFocus(); assertFalse(field.isFocused); assertTrue(frame.isFocused)
    }

    @Test fun aTapStillReachesTheFieldAndLeavingLetsGo() {
        val (frame, field) = page(held = true)
        frame.requestFocus()
        field.requestFocus(); assertTrue(field.isFocused)
        QuietKeyboard.rest(frame); assertFalse(field.isFocused); assertTrue(frame.isFocused)
    }

    @Test fun otherScreensAreLeftAlone() {
        val (frame, field) = page(held = false)
        field.requestFocus(); QuietKeyboard.rest(frame); assertTrue(field.isFocused)
    }

    @Test fun bothWindowsAreHeld() {
        fun src(p: String) = File("src/main/$p").readText()
        val main = src("java/org/oceanlive/nova/ui/MainActivity.kt")
        assertTrue(main.contains("if (platform == org.oceanlive.nova.Platform.ICC) page?.let { org.oceanlive.nova.icc.QuietKeyboard.hold(it) }"))
        assertTrue(main.split("QuietKeyboard.rest(it)").size == 3)          // Home pressed, and the page left
        assertTrue(src("java/org/oceanlive/nova/icc/DriveOverlay.kt").contains("QuietKeyboard.hold(this)"))
        val home = src("AndroidManifest.xml").substringAfter("android:name=\".ui.MainActivity\"").substringBefore("</activity>")
        assertTrue(home.contains("stateAlwaysHidden|adjustResize"))
    }
}
