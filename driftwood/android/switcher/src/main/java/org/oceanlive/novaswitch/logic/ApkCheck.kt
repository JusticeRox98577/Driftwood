package org.oceanlive.novaswitch.logic

/** What Nova promised about the public APK. */
data class ApkExpected(val sha256: String, val size: Long)

/** What the copied file actually is. [signers]: SHA-256 of each signing certificate (null when unreadable). */
data class ApkFacts(
    val sha256: String,
    val size: Long,
    val packageName: String?,
    val signers: List<String>?,
    val versionCode: Long,
)

sealed class ApkVerdict {
    object Ok : ApkVerdict() { override fun toString() = "Ok" }
    data class Refused(val why: String) : ApkVerdict()
}

/** Decides whether a file may be installed as public Nova. Every check must pass; nothing is trusted from Nova but the hash it gave. */
object ApkCheck {
    private val HEX64 = Regex("[0-9a-f]{64}")

    fun verify(expected: ApkExpected, f: ApkFacts): ApkVerdict {
        val want = expected.sha256.trim().lowercase()
        if (!HEX64.matches(want)) return ApkVerdict.Refused("The test copy (Nova) didn't say which file to expect.")
        if (expected.size <= 0 || expected.size > Pins.MAX_APK_BYTES) return ApkVerdict.Refused("The test copy (Nova) gave a wrong file size.")
        if (f.size != expected.size) return ApkVerdict.Refused("The file is the wrong size (cut off?).")
        if (f.sha256.lowercase() != want) return ApkVerdict.Refused("The file doesn't match what the test copy (Nova) downloaded.")
        if (f.packageName == null) return ApkVerdict.Refused("That file isn't an Android app.")
        if (f.packageName != Pins.NOVA) return ApkVerdict.Refused("That file isn't Driftwood (formerly Nova).")
        val s = f.signers
        if (s == null || s.size != 1) return ApkVerdict.Refused("Driftwood's signature couldn't be read.")
        if (s[0].lowercase() != Pins.PUBLIC_CERT) return ApkVerdict.Refused("That Driftwood isn't signed by Ocean Live. Not installing it.")
        if (f.versionCode < Pins.MIN_PUBLIC_VERSION_CODE) return ApkVerdict.Refused("That isn't the public Driftwood (formerly Nova) 1.0.0 or later.")
        return ApkVerdict.Ok
    }

    /** True when an installed Nova with these certificates is the public one. */
    fun isPublic(signers: List<String>?): Boolean = signers != null && signers.size == 1 && signers[0].lowercase() == Pins.PUBLIC_CERT
}
