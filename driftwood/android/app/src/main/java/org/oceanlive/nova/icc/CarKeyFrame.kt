package org.oceanlive.nova.icc

import android.content.Context
import android.view.KeyEvent
import android.view.Window
import android.widget.FrameLayout

/**
 * The root of a focusable window Driftwood adds itself (the driving overlay, icc/DriveOverlay.kt). A window added
 * through WindowManager has no activity, so no dispatchKeyEvent of MainActivity: while it holds focus, the car's keys
 * (icc/CarKeys.kt, injected by the car to the focused window) reach only this view. It hands them to
 * CarButtonsRunner.onKey first, exactly as MainActivity does, and passes every key Driftwood doesn't take on to its
 * content (text fields, Back) untouched.
 *
 * Dialog windows are the same case: a focusable dialog (BbDashboard's AlertDialogs, the dashboard's search and radio
 * dialogs that clear FLAG_NOT_FOCUSABLE, Compose's Dialog / AlertDialog in MainActivity) takes focus, and its keys go to
 * Dialog.dispatchKeyEvent, never to MainActivity or this frame. [routeDialog] puts the same handler in front of such a
 * window's callback (BbDashboard.fixDialog, ui/SafeDialogs.kt). Still not covered: Compose DropdownMenu popups and any
 * other window added without CarKeyFrame; while one of those holds focus the car log shows no "received" line.
 */
class CarKeyFrame(context: Context, private val where: String) : FrameLayout(context) {
    init { KeyFocus.watch(this) }

    /** Back that nothing in the window took, as an activity's onBackPressed: true when something closed for it. */
    var onBack: (() -> Boolean)? = null

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        handle(context, event, where) || super.dispatchKeyEvent(event) ||
            (isBackPress(event.action, event.keyCode, event.isCanceled) && onBack?.invoke() == true)

    companion object {
        /** Whether Driftwood took [event] (CarButtonsRunner.onKey, failures logged and not taken). */
        fun handle(context: Context, event: KeyEvent, where: String): Boolean =
            carKeyTaken(event.action, event.keyCode, event.repeatCount) { code, down, repeat ->
                runCatching { CarButtonsRunner.onKey(context, code, down, repeat, where, event.eventTime) }
                    .onFailure { CarButtonsRunner.keyLog("$where: key $code failed: $it") }.getOrDefault(false)
            }

        /**
         * Routes the car's keys reaching [window] (a dialog's: it has focus while open) through [handle] first, like
         * MainActivity.dispatchKeyEvent; on the ICC only (MainActivity's own check), once per window.
         */
        fun routeDialog(window: Window?, context: Context, where: String = "dialog") {
            val w = window ?: return
            val orig = w.callback ?: return
            if (orig is Routed) return
            val icc = runCatching { org.oceanlive.nova.Platform.get(context) == org.oceanlive.nova.Platform.ICC }.getOrDefault(false)
            if (!icc) return
            w.callback = Routed(orig, context.applicationContext ?: context, where)
            w.peekDecorView()?.let { KeyFocus.watch(it) }
        }
    }

    /** [orig] with the car's keys handed to CarButtonsRunner first; everything else, and every key it leaves, unchanged. */
    internal class Routed(private val orig: Window.Callback, private val context: Context, private val where: String) : Window.Callback by orig {
        override fun dispatchKeyEvent(event: KeyEvent): Boolean = handle(context, event, where) || orig.dispatchKeyEvent(event)
    }
}

/** Pure: the release of the Back key, which is when Back counts. */
internal fun isBackPress(action: Int, code: Int, canceled: Boolean): Boolean =
    action == KeyEvent.ACTION_UP && code == KeyEvent.KEYCODE_BACK && !canceled

/** Pure (no View): only down and up go to [onKey], as (code, down, repeatCount); other actions pass on, not taken. */
internal fun carKeyTaken(action: Int, code: Int, repeat: Int, onKey: (Int, Boolean, Int) -> Boolean): Boolean {
    val down = action == KeyEvent.ACTION_DOWN
    if (!down && action != KeyEvent.ACTION_UP) return false
    return onKey(code, down, repeat)
}
