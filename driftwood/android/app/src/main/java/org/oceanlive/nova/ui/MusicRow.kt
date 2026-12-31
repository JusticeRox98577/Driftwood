package org.oceanlive.nova.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Pure: which apps stand in Media's row, by package. Until the driver changes it, it fills itself with the installed apps that
 * offer music; from the first change on it is the driver's own list, which may be empty.
 */
object MusicRow {
    /** Music apps that don't all say so to Android ([MusicFound]). */
    val KNOWN = setOf("com.spotify.music", "com.apple.android.music", "com.amazon.mp3", "com.google.android.apps.youtube.music",
        "com.pandora.android", "au.com.shiftyjelly.pocketcasts", "tunein.player")

    /** The row. [installed]: the apps on this screen, A to Z; [music]: those that offer music; [own]: the driver's list, null: none yet. */
    fun row(installed: List<String>, music: Set<String>, own: List<String>?): List<String> =
        own?.filter { it in installed } ?: installed.filter { it in music }.distinct()

    /** What "+" offers: every app that isn't in [row] yet, those that offer music first. */
    fun more(installed: List<String>, music: Set<String>, row: List<String>): List<String> =
        (installed.distinct() - row.toSet()).sortedBy { it !in music }

    /** [row] with [pkg] at [to], the others closing up. */
    fun move(row: List<String>, pkg: String, to: Int): List<String> =
        if (pkg !in row) row else (row - pkg).toMutableList().apply { add(to.coerceIn(0, size), pkg) }

    /** The place under a tile whose middle is at [x], [y], among [count] places of [w] x [h], [across] in a line. */
    fun place(x: Float, y: Float, w: Float, h: Float, across: Int, count: Int): Int {
        val col = (x / w).toInt().coerceIn(0, across - 1); val line = (y / h).toInt().coerceAtLeast(0)
        return (line * across + col).coerceIn(0, maxOf(0, count - 1))
    }

    /** Without the apps that aren't [installed] any more, as AppOrder.clean does it. */
    fun clean(own: List<String>?, installed: Set<String>): List<String>? = if (installed.isEmpty()) own else own?.filter { it in installed }

    /** As it is kept: a comma between them. Nothing kept is the row that fills itself, an empty text the empty row. */
    fun write(own: List<String>?): String? = own?.joinToString(",")
    fun read(text: String?): List<String>? = text?.split(',')?.filter { it.isNotBlank() }?.distinct()
}

/** The driver's own row, kept on this car (and for each driver, profile/ProfileModel.kt), live. Null: it fills itself. */
object MusicRowKept {
    const val FILE = "nova"
    const val KEY = "musicApps"

    private var flow: MutableStateFlow<List<String>?>? = null
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private fun load(c: Context) = runCatching { MusicRow.read(prefs(c).getString(KEY, null)) }.getOrNull()

    @Synchronized fun flow(c: Context): StateFlow<List<String>?> = flow ?: MutableStateFlow(load(c)).also { flow = it }

    @Synchronized fun save(c: Context, own: List<String>?) {
        prefs(c).edit().putString(KEY, MusicRow.write(own)).apply()
        (flow(c) as MutableStateFlow).value = own
    }

    /** Another driver's own was just put in place (profile/Profiles.kt). */
    fun reload(c: Context) { (flow(c) as MutableStateFlow).value = load(c) }

    /** The apps that are on the car now, as just read. */
    fun installed(c: Context, packages: Set<String>) {
        val now = flow(c).value
        MusicRow.clean(now, packages).let { if (it != now) save(c, it) }
    }
}

/** The installed apps that offer music: those with a media library for Android to browse, as every player for the car has, and [MusicRow.KNOWN]. */
object MusicFound {
    private const val LIBRARY = "android.media.browse.MediaBrowserService"

    /** As last read (null: not yet in this process). */
    @Volatile var last: Set<String>? = null
        private set

    /** For the picture tests. */
    internal fun setForPreview(music: Set<String>?) { last = music }

    /** Blocking: call off the main thread. */
    fun load(pm: PackageManager): Set<String> =
        (runCatching { pm.queryIntentServices(Intent(LIBRARY), 0).map { it.serviceInfo.packageName } }.getOrDefault(emptyList()) + MusicRow.KNOWN).toSet().also { last = it }
}
