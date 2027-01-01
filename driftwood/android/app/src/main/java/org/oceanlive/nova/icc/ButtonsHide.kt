package org.oceanlive.nova.icc

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import org.oceanlive.nova.Platform

/**
 * How long the floating buttons stay after the last touch (Settings, "Floating buttons"): hidden then, and back with the next
 * touch anywhere, which reaches the app as always. The rules are pure (ButtonsHideTest); BackButtonService.kt hides and shows.
 */
object ButtonsHide {
    const val OFF = 0
    const val ALWAYS = 10
    const val DEFAULT = 3
    private const val KEY = "hideAfter"

    /** [OFF], the seconds, or [ALWAYS]. State, so a page that reads it follows. */
    var after by mutableIntStateOf(DEFAULT)
        private set

    private fun prefs(c: Context) = c.getSharedPreferences("back_button", Context.MODE_PRIVATE)
    /** (Only the Ocean's own screen has the setting: elsewhere they always stay.) */
    fun load(c: Context) { after = if (Platform.get(c) != Platform.ICC) ALWAYS else clean(runCatching { prefs(c).getInt(KEY, DEFAULT) }.getOrDefault(DEFAULT)) }
    fun set(c: Context, v: Int) {
        after = clean(v)
        prefs(c).edit().putInt(KEY, after).apply()
        BackButtonService.hideAfterChanged()
    }

    /** Pure: a saved value that means nothing is the default. */
    fun clean(v: Int): Int = if (v in OFF..ALWAYS) v else DEFAULT

    /** Pure: how long a button still stays, [since] ms after the last touch; 0: hidden. */
    fun left(after: Int, since: Long): Long = when (after) {
        OFF -> 0L
        ALWAYS -> Long.MAX_VALUE
        else -> (after * 1000L - since).coerceAtLeast(0L)
    }

    /** Pure: the setting for the button [tag]. With Off, Home stays where nothing else leads back to Driftwood ([wayHome]: it is in front, or the car's Home button opens it). */
    fun of(tag: String, after: Int, wayHome: Boolean): Int = if (after == OFF && tag == "home_" && !wayHome) DEFAULT else after

    /** Pure: whether the button [tag] leads out of Driftwood's full-screen CoastPlay, hidden for now or not. [leftOut]: the look doesn't show it. */
    fun leadsBack(tag: String, after: Int, leftOut: Boolean): Boolean =
        (tag == "home_" || tag == "swap_") && !leftOut && of(tag, after, wayHome = true) != OFF      // (Driftwood is in front there)

    /** Pure: the words on the setting. */
    fun label(v: Int): String = when (v) { OFF -> "Off"; ALWAYS -> "Always"; else -> "${v}s" }
}
