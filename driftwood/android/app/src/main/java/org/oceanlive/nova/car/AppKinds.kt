package org.oceanlive.nova.car

/**
 * What kind of app a package is, for the CarPlay-style driving rule (Driving.mayOpen, DriveConfirm.coverVideo): every
 * app may open at any speed except video, games, photo viewers and web browsers, which wait for Park.
 *
 * The classifier ([classify]) is pure. The installed apps' kinds sit in [cache], filled off the main thread by
 * [AppKindsLoader] at start and again whenever an app is installed, updated or removed, so the driving checks are a
 * map lookup and never ask PackageManager on the main thread. Until the cache is filled ([cache] null) the old rule
 * holds: only always-allowed apps open outside Park, and only the [DriveConfirm] video list is covered.
 */
object AppKinds {
    enum class Kind {
        /** On DriveConfirm's video list (prefix-matched, [DriveConfirm.isVideoApp]). */
        VIDEO_LIST,
        /** ApplicationInfo.category CATEGORY_VIDEO. */
        CATEGORY_VIDEO,
        /** ApplicationInfo.category CATEGORY_GAME (also set by the old isGame flag). */
        CATEGORY_GAME,
        /** ApplicationInfo.category CATEGORY_IMAGE (photo and image viewers). */
        CATEGORY_IMAGE,
        /** Opens any web page: answers a plain http(s) link with CATEGORY_BROWSABLE. */
        BROWSER,
        /** Anything else, unclassified included: allowed at any speed. */
        OTHER;

        /** Whether this kind waits for Park (and is covered while driving is confirmed). */
        val blockedWhileDriving: Boolean get() = this != OTHER
    }

    /** ApplicationInfo.CATEGORY_* (API 26), as plain numbers so the pure code needs no Android classes. */
    const val CATEGORY_GAME = 0
    const val CATEGORY_VIDEO = 2
    const val CATEGORY_IMAGE = 3

    /** Pure: one installed package's kind from its declared [category] (-1: undefined) and whether it is a [browser]. */
    fun classify(pkg: String, category: Int, browser: Boolean): Kind = when {
        DriveConfirm.isVideoApp(pkg) -> Kind.VIDEO_LIST
        category == CATEGORY_VIDEO -> Kind.CATEGORY_VIDEO
        category == CATEGORY_GAME -> Kind.CATEGORY_GAME
        category == CATEGORY_IMAGE -> Kind.CATEGORY_IMAGE
        browser -> Kind.BROWSER
        else -> Kind.OTHER
    }

    /** One installed app as PackageManager reports it. */
    data class Installed(val pkg: String, val category: Int)

    /** Pure: the kinds of all [installed] apps; [browsers] are the packages that answer a plain web link. */
    fun build(installed: Collection<Installed>, browsers: Set<String>): Map<String, Kind> =
        installed.associate { it.pkg to classify(it.pkg, it.category, it.pkg in browsers) }

    /** Installed apps' kinds; null until [AppKindsLoader] has read them once. A package missing here isn't installed. */
    @Volatile var cache: Map<String, Kind>? = null
}
