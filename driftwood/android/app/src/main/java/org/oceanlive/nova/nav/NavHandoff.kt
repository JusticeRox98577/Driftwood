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
    fun available(c: Context, hardware: Boolean): Boolean = inDock(c, hardware) && NavApi.signedIn(c)

    /** Whether the Navigate tab is offered on this device and not hidden from the dock. */
    fun inDock(c: Context, hardware: Boolean): Boolean =
        Tab.NAVIGATE in DockTabs.filter(DockTabs.platformTabs(hardware, org.oceanlive.nova.Platform.get(c)), DockTabs.flow(c).value)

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

    /** What leads to a place here (the buttons beside a charger and a planned trip). Asks Android: off the main thread. */
    fun ways(c: Context, hardware: Boolean): GoWays = GoWays(
        offered = Tab.NAVIGATE in DockTabs.platformTabs(hardware, org.oceanlive.nova.Platform.get(c)),
        shown = inDock(c, hardware), signedIn = NavApi.signedIn(c), maps = mapsApp(c)?.second,
    )

    /**
     * A tap on "Go" in Driftwood itself: plans the way to [lat]/[lon]; the caller opens the Navigate tab. As a destination
     * picked there it takes the place of a trip under way once its route is known. [byItself]: it starts after a few
     * seconds, with Cancel; else the route waits for Start ([startsByItself]).
     */
    fun go(c: Context, label: String, lat: Double, lon: Double, byItself: Boolean) {
        val app = c.applicationContext ?: c
        val uri = org.oceanlive.nova.ui.RouteText.geoUri(lat, lon, label)
        NavSession.plan(app, NavPlace(label, "", lat, lon), external = mapsApp(app)?.let { it.second to uri }, autoStart = byItself)
    }

    /** Pure: in Park the driver has time to look at the route and taps Start; else it starts by itself, as for a voice command. */
    fun startsByItself(v: org.oceanlive.nova.link.Vehicle?): Boolean = !Driving.parked(v)

    /**
     * The Navigate tab to the front for another app's request, which may come while that app is in front, also while
     * driving: as the swap button brings Driftwood back (CoastPlay's drive window goes, Driftwood's comes over the car's
     * lock), else (the floating buttons aren't on) as an app. Never over the camera: the floating buttons' service waits for
     * the end of Reverse by itself, and as an app it stays behind (the route waits on the tab).
     */
    fun show(c: Context) {
        // a Driftwood that comes up only later (after Reverse, in Park) opens on it too: VoiceNav's request counts for 8 s
        org.oceanlive.nova.ui.OpenTab.flow.value = Tab.NAVIGATE
        // the message for people looking in on the pet stays (Dog mode is Park only): the route waits on the tab
        if (org.oceanlive.nova.icc.DogMode.busy) return
        org.oceanlive.nova.voice.VoiceNav.open(Tab.NAVIGATE)
        if (opensAsApp(org.oceanlive.nova.icc.BackButtonService.backToNova(), Driving.reversing(Hub.state.value.vehicle)))
            org.oceanlive.nova.voice.VoiceActions.openTab(c, Tab.NAVIGATE)
    }

    /**
     * The Navigate tab to the front for a trip that comes and starts by itself (sent from the owner's phone): as an app, but
     * as little over Dog mode's message or the camera as in [show]. In Reverse the floating buttons' service brings it up
     * once out of it; without that service the trip waits on the tab.
     */
    fun showTrip(c: Context) {
        org.oceanlive.nova.ui.OpenTab.flow.value = Tab.NAVIGATE
        if (org.oceanlive.nova.icc.DogMode.busy) return
        if (Driving.reversing(Hub.state.value.vehicle)) { org.oceanlive.nova.icc.BackButtonService.backToNova(); return }
        org.oceanlive.nova.voice.VoiceActions.openTab(c, Tab.NAVIGATE)
    }

    /** Pure: whether [show] opens Driftwood as an app: the floating buttons' service didn't take it ([taken]), and never in Reverse. */
    internal fun opensAsApp(taken: Boolean, reversing: Boolean): Boolean = !taken && !reversing

    /** Pure: what the driver has to do before another app's destination may be planned ([NavSession.plan] would replace it), or null. */
    internal fun inTheWay(ui: NavUi): String? = when {
        ui.phase == NavPhase.GUIDING -> "End this trip"
        ui.phase == NavPhase.PREVIEW || ui.phase == NavPhase.PLANNING -> "Cancel this route"   // the button's word
        else -> null
    }

    /** Pure: the notice the preview keeps from while its route was planned (while [NavPhase.PLANNING] it can only be [offer]'s). */
    internal fun noticeKept(ui: NavUi): String? = ui.notice?.takeIf { ui.phase == NavPhase.PLANNING }

    private fun mapsAppLabel(c: Context, uri: String): String? = mapsApp(c, uri)?.second

    /** The maps app that opens [uri], its package and its name; null: none ("android" is the chooser, not an app). */
    fun mapsApp(c: Context, uri: String = "geo:0,0"): Pair<String, String>? = runCatching {
        val pm = c.packageManager
        val geo = Intent(Intent.ACTION_VIEW, Uri.parse(uri))
        val pkg = pm.resolveActivity(geo, 0)?.activityInfo?.packageName?.takeIf { it != "android" && it != c.packageName }
            ?: pm.queryIntentActivities(geo, 0).firstOrNull()?.activityInfo?.packageName?.takeIf { it != c.packageName }
            ?: return null
        pkg to runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault("maps app")
    }.getOrNull()

    /** "Open in Google Maps": the geo: link in the installed maps app, only if that app may open now (driving list). */
    fun openExternal(c: Context, uri: String): String? {
        val geo = Intent(Intent.ACTION_VIEW, Uri.parse(uri))
        val maps = mapsApp(c, uri)?.first ?: return "No maps app is installed."
        if (!Driving.mayOpen(maps, Hub.state.value.vehicle)) return "That maps app only opens in Park."
        geo.setPackage(maps).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (runCatching { c.startActivity(geo) }.isSuccess) null else "The maps app didn't open."
    }
}
