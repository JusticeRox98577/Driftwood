// Ported from Fisker-Ocean-Apps: android/app/src/main/java/com/justicemw/oceanlive/car/AdapterHelp.kt (at 3a41b91)
// and the matching texts in its res/values/strings.xml (connect_*, scan_*). Keep them in sync. Changes here:
// package, plain-text messages ("tap Connect" as on Nova's adapter picker), and [looksLikeObd] moved in from
// Car.kt so the picker can sort the list.
package org.oceanlive.nova.obd

/** Why the first connect of a session failed, when that says more than the error itself. */
enum class ConnectFailure {
    /** The Bluetooth link never came up: the adapter is asleep, out of range or held by another app. */
    Unreachable,

    /** The link came up but the adapter didn't answer its set-up commands. */
    NoAnswer,
}

/**
 * What to tell the user when the adapter can't be used, and how to spot the saved adapter
 * at a new Bluetooth address (a vLinker MC+ gets a new one each time it is plugged in).
 * Pure logic so it can be unit tested.
 */
object AdapterHelp {
    /** The one search for the saved adapter at a new address stops after this long. */
    const val MOVED_SEARCH_MS = 8_000L

    const val FALLBACK_NAME = "Adapter"

    const val UNREACHABLE = "Can't reach the adapter. It may be asleep or connected to another app. " +
        "Close other OBD apps, press the adapter's button or replug it, then tap Connect."
    const val NO_ANSWER = "The adapter connected but didn't answer. Unplug it for a few seconds, plug it back in, then tap Connect."
    const val VLINKER_FIRMWARE = "vLinker adapters need firmware 2.2.82 or newer to wake up on their own in an electric car."
    const val SCAN_HINT = "Make sure the adapter is plugged in and the car is on."
    const val SCAN_HINT_ASLEEP = "If it's asleep, press its button or replug it, and close other apps that use it."
    fun scanFailed(code: Int) = "Couldn't search for adapters (error $code). Turn Bluetooth off and on, then try again."
    const val SCAN_ENDED = "Stopped looking after a minute. Tap Find adapters to look again."
    const val SCAN_LOCATION_OFF = "Turn on Location to search for adapters. Android 11 and older need it for Bluetooth searches."

    /**
     * What a failed first connect means. [linkUp]: the Bluetooth link was ready before it failed.
     * Null when the error's own message says it better: not an OBD adapter, or Bluetooth off.
     */
    fun failure(linkUp: Boolean, notObd: Boolean, bluetoothOn: Boolean): ConnectFailure? = when {
        notObd || !bluetoothOn -> null
        linkUp -> ConnectFailure.NoAnswer
        else -> ConnectFailure.Unreachable
    }

    /** vLinkers only wake up by themselves in an electric car with newer firmware. */
    fun isVlinker(adapterName: String?): Boolean = adapterName?.contains("vlinker", ignoreCase = true) == true

    /** The message for [failure], with the vLinker firmware note under it when the saved adapter is one. */
    fun message(failure: ConnectFailure, adapterName: String?): String {
        val text = when (failure) {
            ConnectFailure.Unreachable -> UNREACHABLE
            ConnectFailure.NoAnswer -> NO_ANSWER
        }
        return if (isVlinker(adapterName)) text + "\n" + VLINKER_FIRMWARE else text
    }

    /** Whether the saved name is specific enough to look for: not blank and not the generic fallback name. */
    fun canLookForMoved(savedName: String?, fallbackName: String = FALLBACK_NAME): Boolean {
        val saved = savedName?.trim()
        return !saved.isNullOrEmpty() && saved != fallbackName.trim()
    }

    /**
     * Whether an adapter seen in a search looks like the saved one at a new Bluetooth address:
     * the same name (trimmed, exact, case-sensitive) at a different address. Only ever offered
     * to the user, never used by itself: another Ocean's adapter can have the same name.
     */
    fun isMoved(savedName: String?, savedAddress: String, fallbackName: String, name: String?, address: String): Boolean =
        canLookForMoved(savedName, fallbackName) &&
            !address.equals(savedAddress, ignoreCase = true) &&
            name?.trim() == savedName?.trim()

    /** The picker's list: OBD adapters first, otherwise in the order they were first seen, so rows don't jump under the finger. */
    fun order(seen: List<FoundAdapter>): List<FoundAdapter> = seen.sortedByDescending { looksLikeObd(it.name) }

    /** Names OBD adapters advertise, to list them first (from Ocean Live's Car.looksLikeObd). */
    fun looksLikeObd(name: String): Boolean {
        val n = name.lowercase()
        return listOf("obd", "elm", "vlink", "vgate", "obdlink", "ios-vlink", "android-vlink", "konnwei", "veepeak", "carista").any { it in n }
    }
}
