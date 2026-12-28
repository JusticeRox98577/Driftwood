package org.oceanlive.nova.icc

import android.view.View
import android.view.ViewTreeObserver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Collections
import java.util.WeakHashMap

/**
 * Whether the car's keys (icc/CarKeys.kt) reach Driftwood's windows now: the car sends them to the focused window only,
 * so a window sees them just while one of Driftwood's that hands keys to CarButtonsRunner.onKey has the focus. Each of
 * those windows is [watch]ed (its root view); SettingsProvider's /claimed is told when it changes. With another app in
 * front the presses come from the car's log instead (icc/CarKeyLog.kt).
 */
object KeyFocus {
    private val roots: MutableSet<View> = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap()))
    private val state = MutableStateFlow(false)
    val held: StateFlow<Boolean> get() = state

    /** When [held] last changed (since boot; 0: never): a press around that time may have gone either way (CarKeyOnce). */
    @Volatile var changedAtMs = 0L
        private set

    /** Main thread, once per window. */
    fun watch(root: View) {
        if (!roots.add(root)) return
        val onFocus = ViewTreeObserver.OnWindowFocusChangeListener { look() }
        root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { v.viewTreeObserver.addOnWindowFocusChangeListener(onFocus); look() }
            // a window taken away with the focus on it isn't always told it lost it
            override fun onViewDetachedFromWindow(v: View) = look(except = v)
        })
        if (root.isAttachedToWindow) { root.viewTreeObserver.addOnWindowFocusChangeListener(onFocus); look() }
    }

    private fun look(except: View? = null) {
        val now = synchronized(roots) { roots.any { it !== except && it.isAttachedToWindow && it.hasWindowFocus() } }
        if (now != state.value) changedAtMs = android.os.SystemClock.elapsedRealtime()
        state.value = now
    }
}
