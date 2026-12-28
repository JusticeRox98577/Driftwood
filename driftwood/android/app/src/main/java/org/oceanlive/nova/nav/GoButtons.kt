package org.oceanlive.nova.nav

/** What a button beside a place does. */
enum class GoKind {
    /** The way there with Driftwood's own navigation, right here. */
    GO,
    /** The installed maps app. */
    MAPS,
    /** No Ocean Live account on this car yet: where to sign in. */
    SIGN_IN,
    /** The driver hid Navigate from the menu: where it comes back. */
    SHOW_NAVIGATE,
}

/** One of them: its words, and whether it is the first one, filled. */
data class GoButton(val kind: GoKind, val text: String, val main: Boolean)

/** What leads to a place on this device: a charger, a planned trip, Home and Work (GoButtonsTest). */
data class GoWays(
    /** This device has the Navigate page at all; an AI box has a maps app instead. */
    val offered: Boolean = false,
    /** It isn't hidden from the menu. */
    val shown: Boolean = false,
    val signedIn: Boolean = false,
    /** The maps app a geo: link opens, by its name; null: none is installed. */
    val maps: String? = null,
) {
    /** Driftwood's own navigation works here. */
    val own: Boolean get() = offered && shown && signedIn

    /** Pure: the buttons beside a place, the main one first; none where nothing would lead there. */
    fun buttons(): List<GoButton> = when {
        own -> listOfNotNull(GoButton(GoKind.GO, "Go", true), maps?.let { GoButton(GoKind.MAPS, openIn(it), false) })
        maps != null -> listOf(GoButton(GoKind.MAPS, "Navigate", true))
        !offered -> emptyList()
        !shown -> listOf(GoButton(GoKind.SHOW_NAVIGATE, "Turn on Navigate", true))
        else -> listOf(GoButton(GoKind.SIGN_IN, "Sign in to navigate", true))
    }

    companion object {
        fun openIn(app: String): String = "Open in $app"
    }
}
