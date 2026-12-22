package org.oceanlive.nova.copilot

import android.content.Context
import java.security.MessageDigest

/**
 * The name this install goes by on the Ocean Live API (the copilot, sign-in): a one-way hash of the app library's ID.
 * The library ID itself is what hardware.oceanlive.org accepts for the files sent to this car, so it never goes to
 * another server, where it could end up in a log.
 */
object CopilotDevice {
    fun id(c: Context): String = of(org.oceanlive.nova.icc.AppLibrary.id(c))

    /** Pure: 32 hex characters, always the same for one [libraryId]. */
    internal fun of(libraryId: String): String =
        MessageDigest.getInstance("SHA-256").digest("driftwood-copilot:$libraryId".toByteArray(Charsets.UTF_8))
            .take(16).joinToString("") { "%02x".format(it) }
}
