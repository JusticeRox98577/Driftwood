package org.oceanlive.nova.nav

import android.content.Context
import android.content.Intent
import android.net.Uri
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.ui.DockTabs
import org.oceanlive.nova.ui.Tab

/**
 * The copilot's navigate_to, offered to Nova's own navigation: the Navigate tab opens with the route planned, and
 * guidance starts by itself a few seconds later (a voice request needs no tap while driving; Cancel stops it), plus
 * "Open in <maps app>" for the external app (the old behaviour, kept). Used only when Nova
 * navigation can work here: signed in to Ocean Live and the Navigate tab is in the dock on this device.
 */
object NavHandoff {
    fun available(c: Context, hardware: Boolean): Boolean {
        val tabs = DockTabs.filter(DockTabs.platformTabs(hardware, org.oceanlive.nova.Platform.get(c)), DockTabs.flow(c).value)
        return Tab.NAVIGATE in tabs && NavApi.signedIn(c)
    }

    /**
     * Plans to [lat]/[lon] (or the free-text [query]) and shows the preview on the Navigate tab, which then starts. [externalUri] (a geo:
     * link) and [externalApp] become the "Open in …" button. [autoStart] false (another
     * app asked, see [NavigateProvider]): the preview waits for the driver's tap, and a trip under way, a route on the
     * preview or one being planned is never replaced, only a notice says how. Returns false when Nova navigation isn't available.
     */
    fun offer(c: Context, label: String, lat: Double?, lon: Double?, query: String?, externalUri: String?, externalApp: String?,
              autoStart: Boolean = true): Boolean {
        val app = c.applicationContext
        if (!available(app, org.oceanlive.nova.Demo.hardwarePresent(app))) return false
        if (!autoStart) inTheWay(NavSession.ui.value)?.let { what ->
            NavSession.notice("$what first to go to $label.")
            show(app)
            return true
        }
        val place = if (lat != null && lon != null) NavPlace(label, "", lat, lon) else null
        NavSession.plan(app, place, if (place == null) query ?: label else null,
            external = if (externalUri != null) (externalApp ?: mapsAppLabel(app, externalUri) ?: "maps app") to externalUri else null,
            autoStart = autoStart)
        if (autoStart) org.oceanlive.nova.voice.VoiceActions.openTab(app, Tab.NAVIGATE) else show(app)
        return true
    }

    /**
     * The Navigate tab to the front for another app's request, which may come while that app is in front, also while
     * driving: as the swap button brings Driftwood back (CoastPlay's drive window goes, Driftwood's comes over the car's
     * lock), else (the floating buttons aren't on) as an app.
     */
    fun show(c: Context) {
        org.oceanlive.nova.voice.VoiceNav.open(Tab.NAVIGATE)
        if (!org.oceanlive.nova.icc.BackButtonService.backToNova()) org.oceanlive.nova.voice.VoiceActions.openTab(c, Tab.NAVIGATE)
    }

    /** Pure: what the driver has to do before another app's destination may be planned ([NavSession.plan] would replace it), or null. */
    internal fun inTheWay(ui: NavUi): String? = when {
        ui.phase == NavPhase.GUIDING -> "End this trip"
        ui.phase == NavPhase.PREVIEW || ui.phase == NavPhase.PLANNING -> "Close this route"
        else -> null
    }

    private fun mapsAppLabel(c: Context, uri: String): String? = runCatching {
        val pm = c.packageManager
        val pkg = pm.resolveActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)), 0)?.activityInfo?.packageName
            ?.takeIf { it != "android" && it != c.packageName } ?: return null
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrNull()

    /** "Open in Google Maps": the geo: link in the installed maps app, only if that app may open now (driving list). */
    fun openExternal(c: Context, uri: String): String? {
        val geo = Intent(Intent.ACTION_VIEW, Uri.parse(uri))
        val pm = c.packageManager
        val maps = pm.resolveActivity(geo, 0)?.activityInfo?.packageName?.takeIf { it != "android" && it != c.packageName }
            ?: pm.queryIntentActivities(geo, 0).firstOrNull()?.activityInfo?.packageName?.takeIf { it != c.packageName }
            ?: return "No maps app is installed."
        if (!Driving.mayOpen(maps, Hub.state.value.vehicle)) return "That maps app only opens in Park."
        geo.setPackage(maps).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (runCatching { c.startActivity(geo) }.isSuccess) null else "The maps app didn't open."
    }
}
