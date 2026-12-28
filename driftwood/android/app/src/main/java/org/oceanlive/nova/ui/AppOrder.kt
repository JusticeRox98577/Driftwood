package org.oceanlive.nova.ui

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.oceanlive.nova.car.DriveConfirm
import org.oceanlive.nova.icc.CoastPlaySwap

/**
 * Pure: the driver's own order of the apps in Apps: the starred ones first, in the order they were starred, the hidden ones
 * left out, the rest from A to Z. What is hidden is still found by the search and by voice, and stands in "Arrange".
 */
object AppOrder {
    /** So many stars at most: a screenful to look for one app in helps nobody. */
    const val MOST_FIRST = 8

    /** [first]: the starred apps' packages in their order; [hidden]: the ones left out. */
    data class Arranged(val first: List<String> = emptyList(), val hidden: Set<String> = emptySet())

    /** Android's settings and its own store: without them a car can end up with no way back. */
    private val STAY = setOf("com.android.settings", "com.android.vending")

    /** Whether [pkg] can't be hidden: CoastPlay, AutoKit, the stores and Android's settings. */
    fun stays(pkg: String): Boolean = pkg in STAY || pkg in CoastPlaySwap.PACKAGES || DriveConfirm.isProjectionApp(pkg) || pkg.startsWith("org.oceanlive.")

    /** [apps] (A to Z) as the grid shows them. */
    fun <T> grid(apps: List<T>, a: Arranged, pkg: (T) -> String): List<T> {
        val at = a.first.withIndex().associate { (i, p) -> p to i }
        return apps.filter { pkg(it) !in a.hidden || stays(pkg(it)) }.sortedBy { at[pkg(it)] ?: Int.MAX_VALUE }
    }

    /** [apps] as "Arrange" lists them: the starred ones first, then all the others, hidden or not. */
    fun <T> all(apps: List<T>, a: Arranged, pkg: (T) -> String): List<T> = grid(apps, a.copy(hidden = emptySet()), pkg)

    /** The star of [pkg] on or off; one that was hidden comes back with it. Null: there are [MOST_FIRST] already. */
    fun star(a: Arranged, pkg: String): Arranged? = when {
        pkg in a.first -> a.copy(first = a.first - pkg)
        a.first.size >= MOST_FIRST -> null
        else -> Arranged(a.first + pkg, a.hidden - pkg)
    }

    /** [pkg] hidden, or back again; a hidden one loses its star. Null: it can't be hidden ([stays]). */
    fun hide(a: Arranged, pkg: String): Arranged? = when {
        pkg in a.hidden -> a.copy(hidden = a.hidden - pkg)
        stays(pkg) -> null
        else -> Arranged(a.first - pkg, a.hidden + pkg)
    }

    /** Without the apps that aren't [installed] any more: one that is put on the car again is a new one, and never hidden. */
    fun clean(a: Arranged, installed: Set<String>): Arranged = if (installed.isEmpty()) a else Arranged(a.first.filter { it in installed }, a.hidden.filter { it in installed }.toSet())
}

/** What the driver arranged, kept on this car (and for each driver, profile/ProfileModel.kt), live. */
object AppsArranged {
    const val FILE = "nova"
    /** The starred packages in their order, a comma between them. */
    const val FIRST = "appsFirst"
    const val HIDDEN = "appsHidden"

    private var flow: MutableStateFlow<AppOrder.Arranged>? = null
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** Pure: the saved list of starred apps. */
    fun first(text: String?): List<String> = text.orEmpty().split(',').filter { it.isNotBlank() }.distinct().take(AppOrder.MOST_FIRST)

    private fun load(c: Context) = runCatching { AppOrder.Arranged(first(prefs(c).getString(FIRST, null)), prefs(c).getStringSet(HIDDEN, null)?.toSet().orEmpty()) }.getOrDefault(AppOrder.Arranged())

    @Synchronized fun flow(c: Context): StateFlow<AppOrder.Arranged> = flow ?: MutableStateFlow(load(c)).also { flow = it }

    @Synchronized fun save(c: Context, a: AppOrder.Arranged) {
        prefs(c).edit().putString(FIRST, a.first.joinToString(",")).putStringSet(HIDDEN, HashSet(a.hidden)).apply()
        (flow(c) as MutableStateFlow).value = a
    }

    /** Another driver's own were just put in place (profile/Profiles.kt). */
    fun reload(c: Context) { (flow(c) as MutableStateFlow).value = load(c) }

    /** The apps that are on the car now, as just read. */
    fun installed(c: Context, packages: Set<String>) {
        val now = flow(c).value
        AppOrder.clean(now, packages).let { if (it != now) save(c, it) }
    }
}
