package org.oceanlive.nova.icc

import android.view.View
import android.view.ViewTreeObserver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Collections
import java.util.WeakHashMap

/**
 * Whether the car's keys (icc/CarKeys.kt) reach Driftwood now: the car sends them to the focused window only, so
 * Driftwood sees them just while one of its windows that hands keys to CarButtonsRunner.onKey has the focus. Each of
 * those windows is [watch]ed (its root view); SettingsProvider's /claimed is told when it changes.
 */
object KeyFocus {
    private val roots: MutableSet<View> = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap()))
    private val state = MutableStateFlow(false)
    val held: StateFlow<Boolean> get() = state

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
        state.value = synchronized(roots) { roots.any { it !== except && it.isAttachedToWindow && it.hasWindowFocus() } }
    }
}
