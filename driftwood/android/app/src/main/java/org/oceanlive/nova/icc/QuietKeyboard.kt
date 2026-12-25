package org.oceanlive.nova.icc

import android.content.Context
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager

/**
 * The keyboard comes up for a tapped field and for nothing else. Android 8 gives a window's focus to something inside it
 * whenever the window comes to the front or what had the focus goes away. On a touch screen buttons don't take it, text
 * fields do: so the search field of the page got it, and the keyboard opened by itself (Home pressed with Apps open).
 * Here the frame around the page takes it instead; a tap on a field still moves it there.
 *
 * Only on the car's own screen ([hold] is called there alone): with a remote or a keyboard the focus has to walk through
 * the page.
 */
object QuietKeyboard {
    /** [frame]: what the page's Compose view stands in. Once per window, before it has the focus. Main thread. */
    fun hold(frame: ViewGroup) {
        frame.isFocusable = true
        frame.isFocusableInTouchMode = true
        frame.defaultFocusHighlightEnabled = false
        frame.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
    }

    /** The page is left or Home was pressed: a field that was typed in lets go, the keyboard with it. Main thread. */
    fun rest(frame: ViewGroup) {
        if (!frame.isFocusableInTouchMode) return            // not held: another kind of screen
        frame.requestFocus()
        runCatching {
            (frame.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(frame.windowToken, 0)
        }
    }
}
