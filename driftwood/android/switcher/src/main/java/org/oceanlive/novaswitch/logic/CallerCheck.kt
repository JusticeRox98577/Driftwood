package org.oceanlive.novaswitch.logic

/** Who may give and who may take the settings. Package names alone prove nothing: every check pins a certificate. */
object CallerCheck {
    enum class Read { OK, NOT_NOVA, SHARED_UID, WRONG_SIGNER, NOT_NOW }

    /**
     * May the app calling the settings provider take the settings? [packages]: Android's packages for the caller's uid;
     * [signers]: SHA-256 of that package's signing certificates.
     */
    fun mayRead(packages: List<String>?, signers: List<String>?, step: Step): Read = when {
        packages.isNullOrEmpty() || Pins.NOVA !in packages -> Read.NOT_NOVA
        packages.size != 1 -> Read.SHARED_UID
        !ApkCheck.isPublic(signers) -> Read.WRONG_SIGNER
        !Flow.canServe(step) -> Read.NOT_NOW
        else -> Read.OK
    }

    /**
     * Is a hand-over URI (the APK or the settings) in the only form accepted: content:// and exactly test Nova's
     * FileProvider authority ([Pins.NOVA_FILES])? A file:// URI is refused whatever its "authority" says: Android
     * ignores the authority there and opens the path, so any app could point it at its own world-readable file.
     */
    fun uriOk(scheme: String?, authority: String?): Boolean = scheme == "content" && authority == Pins.NOVA_FILES

    /**
     * Is this installed Nova the test build the switch may replace (and take the APK and settings from)? [owner]: the
     * package (the one serving the hand-over URI's authority, or the installed Nova); [signers] its certificates.
     * [testCerts]: the pinned test certificates (from the build; a release build can't be made without them). With
     * none pinned, only a debug build of the switch ([lenient]) accepts any non-system Nova that isn't Ocean Live's.
     */
    fun isTestNova(owner: String?, signers: List<String>?, ownerIsSystem: Boolean, testCerts: Set<String>, lenient: Boolean): Boolean {
        if (owner != Pins.NOVA || ownerIsSystem) return false
        if (signers == null || signers.size != 1) return false
        val c = signers[0].lowercase()
        if (c == Pins.PUBLIC_CERT) return false
        return if (testCerts.isNotEmpty()) c in testCerts else lenient
    }

    /** May the hand-over (APK and settings) come from this URI: [uriOk] and served by the pinned test Nova. */
    fun sourceOk(scheme: String?, authority: String?, owner: String?, signers: List<String>?, ownerIsSystem: Boolean,
                 testCerts: Set<String>, lenient: Boolean): Boolean =
        uriOk(scheme, authority) && isTestNova(owner, signers, ownerIsSystem, testCerts, lenient)
}
