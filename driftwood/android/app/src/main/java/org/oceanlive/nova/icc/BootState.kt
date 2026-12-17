package org.oceanlive.nova.icc

import android.os.Build

/**
 * Boot lock check: whether this head unit's bootloader is locked or unlocked, read from the verified-boot
 * properties the bootloader hands to Android. Read-only.
 *
 * Why it matters: a changed system or vendor image only boots when the bootloader is unlocked (it then accepts
 * a vbmeta that isn't the car maker's). On a locked unit, any change to those images stops it booting, so
 * owners check this before anyone tries a modified image on their car.
 *
 * The properties:
 *  - `ro.boot.verifiedbootstate`: green = locked, car maker's key; yellow = locked, another key the owner set;
 *    orange = unlocked; red = verification failed.
 *  - `ro.boot.flash.locked`: 1 locked, 0 unlocked.
 *  - `ro.boot.vbmeta.device_state`: locked / unlocked.
 *  - `ro.boot.veritymode`: enforcing / eio / logging / disabled (whether partitions are checked while running).
 */
object BootState {

    enum class Lock { UNLOCKED, LOCKED, MIXED, UNKNOWN }

    data class Reading(
        val verifiedBootState: String,
        val flashLocked: String,
        val deviceState: String,
        val verityMode: String,
        val slot: String,
        val build: String,
    )

    data class Verdict(val lock: Lock, val title: String, val detail: String)

    val PROPS = listOf(
        "ro.boot.verifiedbootstate", "ro.boot.flash.locked", "ro.boot.vbmeta.device_state",
        "ro.boot.veritymode", "ro.boot.slot_suffix",
    )

    /** Pure: the verdict from the properties. Each property votes locked or unlocked; a missing one doesn't vote. */
    fun classify(r: Reading): Verdict {
        val vbs = r.verifiedBootState.trim().lowercase()
        val votes = listOfNotNull(
            when (vbs) { "orange" -> false; "green", "yellow" -> true; else -> null },
            when (r.flashLocked.trim()) { "0" -> false; "1" -> true; else -> null },
            when (r.deviceState.trim().lowercase()) { "unlocked" -> false; "locked" -> true; else -> null },
        )
        val lock = when {
            votes.isEmpty() -> Lock.UNKNOWN
            votes.all { !it } -> Lock.UNLOCKED
            votes.all { it } -> Lock.LOCKED
            else -> Lock.MIXED
        }
        val red = if (vbs == "red") " The boot state is \"red\": verification failed on this boot." else ""
        return when (lock) {
            Lock.UNLOCKED -> Verdict(lock, "Unlocked",
                "The bootloader accepts images that aren't the car maker's. A modified Android image can boot on this car.$red")
            Lock.LOCKED -> Verdict(lock, "Locked",
                (if (vbs == "yellow") "Locked to a key other than the car maker's. "
                else "Locked to the car maker's key. ") +
                    "Only images signed with that key boot: a modified image would not start on this car.$red")
            Lock.MIXED -> Verdict(lock, "Unclear",
                "The boot properties disagree, so don't rely on either answer. Send the result so it can be looked at.$red")
            Lock.UNKNOWN -> Verdict(lock, "Unknown",
                "This unit doesn't report its boot lock to apps. Send the result so it can be looked at.$red")
        }
    }

    /** Pure: the result as text, for the screen and for sending. */
    fun format(r: Reading, v: Verdict = classify(r)): String = buildString {
        append("Boot lock: ").append(v.title).append('\n').append(v.detail).append('\n')
        fun line(k: String, value: String) { append("  ").append(k).append(": ").append(value.ifBlank { "(not reported)" }).append('\n') }
        line("verified boot state", r.verifiedBootState)
        line("flash locked", r.flashLocked)
        line("vbmeta device state", r.deviceState)
        line("verity mode", r.verityMode)
        line("slot", r.slot)
        line("build", r.build)
    }

    /** Reads the properties: through Android first, then through Nova's ADB link if Android hides them from apps. */
    fun read(): Reading {
        val values = PROPS.associateWith { prop(it) }.toMutableMap()
        if (values.values.all { it.isBlank() }) runCatching {
            val text = LocalAdb.exec(PROPS.joinToString("; ") { "echo \"$it=\$(getprop $it)\"" }, 10_000, waitMs = 5_000)
            text.lineSequence().forEach { l ->
                val k = l.substringBefore('=', "").trim()
                if (k in values) values[k] = l.substringAfter('=').trim()
            }
        }
        return Reading(
            values.getValue("ro.boot.verifiedbootstate"), values.getValue("ro.boot.flash.locked"),
            values.getValue("ro.boot.vbmeta.device_state"), values.getValue("ro.boot.veritymode"),
            values.getValue("ro.boot.slot_suffix"), Build.DISPLAY.orEmpty(),
        )
    }

    private fun prop(name: String): String = runCatching {
        val sp = Class.forName("android.os.SystemProperties")
        (sp.getMethod("get", String::class.java).invoke(null, name) as String).trim()
    }.getOrDefault("")
}
