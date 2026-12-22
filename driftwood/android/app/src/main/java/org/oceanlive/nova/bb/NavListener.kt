package org.oceanlive.nova.bb

import android.content.Context
import android.graphics.Bitmap

/** What the navigation notification (Google Maps or CoastPlay) says right now, for the Navigation card in Layout 2. */
object NavState {
    @Volatile var active = false
    @Volatile var distance = ""        // e.g. "200 yd"
    @Volatile var instruction = ""     // e.g. "Turn left onto High Street"
    @Volatile var eta = ""             // e.g. "12 min · 3.1 mi"
    @Volatile var arrow: Bitmap? = null
    @Volatile var onChange: (() -> Unit)? = null
    val MAPS = "com.google.android.apps.maps"
    val NAV_APPS = setOf(MAPS, "com.coastplay")
    @Volatile var pkg = MAPS          // which of them the current guidance comes from (the card opens that one when tapped)
    @Volatile var own = false         // Nova port: it is Driftwood's own turn-by-turn (the card opens the Navigate tab)
}

/**
 * Nova port: BatteryBuddy's own notification listener service is not used (Nova adds no new components). Nova already
 * reads the navigation apps' guidance notifications (nav/NavGuidance.kt, allowed by the driver in Nova's Settings);
 * [fromNova] copies that guidance into [NavState] for the Navigation card.
 */
object NavListener {
    /** Nova's own navigation listener, which is what has to be allowed for the card to show guidance. */
    fun component(ctx: Context) = org.oceanlive.nova.nav.NavNotifications.component(ctx).flattenToString()

    private var last: org.oceanlive.nova.nav.Maneuver? = null
    private var lastActive = false

    /** Called on the main thread with Nova's current maneuver (null = no guidance). */
    fun fromNova(m: org.oceanlive.nova.nav.Maneuver?) {
        if (m == last && (m != null) == lastActive) return
        last = m; lastActive = m != null
        if (m == null) { NavState.active = false; NavState.arrow = null }
        else {
            NavState.distance = m.distance ?: ""
            NavState.instruction = m.street.ifEmpty { m.turn.name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() } }
            NavState.eta = m.app
            NavState.arrow = null
            NavState.pkg = if (m.app.contains("waze", true)) "com.waze" else NavState.MAPS
            NavState.own = m.app == org.oceanlive.nova.nav.NavSession.APP
            NavState.active = true
        }
        NavState.onChange?.invoke()
    }
}
