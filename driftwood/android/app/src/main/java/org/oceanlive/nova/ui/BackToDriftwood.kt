package org.oceanlive.nova.ui

import android.app.Activity
import android.content.Intent
import org.oceanlive.nova.icc.NovaLaunch

/**
 * One of Driftwood's own full pages (dog mode, a video) that the driver closes leads back to Driftwood. Android shows what lies under
 * it in the same stack, and with CoastPlay's window in Driftwood's screen that screen is in another one: an old page of Android's
 * Settings came up instead (seen on a car, 2026-12-30).
 */
internal object BackToDriftwood {
    /** Pure: only where Driftwood's screen is apart ([panel]), and only while the page is what the driver sees ([seen]): never over an app opened meanwhile. */
    fun due(panel: Boolean, seen: Boolean): Boolean = panel && seen

    /** From the page's finish(), before it goes. */
    fun from(page: Activity) {
        if (page.isFinishing || !due(HomeProjection.localPanel(), page.hasWindowFocus())) return
        runCatching { NovaLaunch.start(page.applicationContext, Intent(page, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)) }
    }
}
