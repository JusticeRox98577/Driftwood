package org.oceanlive.nova.nav

import android.content.Context
import org.oceanlive.nova.route.Place
import org.oceanlive.nova.route.RoutePrefs

/**
 * Favourites and recents for the Navigate screen: the route planner's own list (route/RoutePrefs.kt), so a place saved
 * in either tab shows in both. Blocking (SharedPreferences): call off the main thread.
 */
object NavPlaces {
    fun favourites(c: Context): List<NavPlace> = RoutePrefs(c).favourites.map(::toNav)
    fun recents(c: Context): List<NavPlace> = RoutePrefs(c).recents.map(::toNav)
    fun addRecent(c: Context, p: NavPlace) = RoutePrefs(c).addRecent(Place(p.name, p.lat, p.lon, p.label.ifBlank { null }))

    private fun toNav(p: Place) = NavPlace(p.name, p.detail.orEmpty(), p.lat, p.lon)
}
