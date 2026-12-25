package org.oceanlive.nova.ui

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember

/**
 * When a tap may count, where calls make the screen change by itself: a call that ends puts the recent calls where "Hang up"
 * was, and one that comes in puts Answer and Decline where a contact was. So a finger that is on its way as that happens
 * calls nobody and answers nothing: what is on screen has to have been there for [MS] first. (SteadyTapsTest)
 */
internal class SteadyTaps(private val now: () -> Long) {
    private var what: Any? = null
    private var at: Long? = null

    /** What is on screen now. */
    fun shows(w: Any?) { if (at == null || w != what) { what = w; at = now() } }
    val ok: Boolean get() = at?.let { now() - it >= MS } == true

    companion object { const val MS = 1_000L }
}

/** Whether a tap counts now; asked by the keys that call, answer or end something. */
internal val LocalTapCounts = compositionLocalOf<() -> Boolean> { { true } }

/** [content] with keys that count only once [what] has been on screen for a second, and what is around it too. */
@Composable
internal fun Steady(what: Any?, content: @Composable () -> Unit) {
    val taps = remember { SteadyTaps(SystemClock::elapsedRealtime) }
    taps.shows(what)
    val around = LocalTapCounts.current
    CompositionLocalProvider(LocalTapCounts provides remember(around) { { taps.ok && around() } }, content = content)
}

/** [onClick], where a tap counts. */
@Composable
internal fun steady(onClick: () -> Unit): () -> Unit { val counts = LocalTapCounts.current; return { if (counts()) onClick() } }
