package org.oceanlive.novaswitch.logic

/** The fixed facts the switch checks against. Certificate hashes are public, not keys. */
object Pins {
    /** The app being switched. The switch never installs or removes any other package (except itself, at the end). */
    const val NOVA = "org.oceanlive.nova"
    const val SELF = "org.oceanlive.novaswitch"
    /**
     * Test Nova's FileProvider (exported=false, grantUriPermissions=true, paths: only its switch/ folder). The APK and
     * the settings are taken only as content:// URIs of exactly this authority (see docs/nova-switch.md).
     */
    const val NOVA_FILES = "org.oceanlive.nova.files"
    /** SHA-256 of Ocean Live's release certificate: public Nova (Fisker-Ocean-Apps hardware/src/releases.ts NOVA_MANIFEST_TARGETS). */
    const val PUBLIC_CERT = "b291a3d8389cf9b05338a49ce4774bf80caf3141aa91cea52ec63038569c2cdd"
    /** Public Nova 1.0.0 and later. */
    const val MIN_PUBLIC_VERSION_CODE = 10_000_000L
    /** The biggest Nova APK the switch accepts (today's is ~100 MB with Vosk). */
    const val MAX_APK_BYTES = 400L * 1024 * 1024

    /** The comma-separated certificate list from the build (BuildConfig.TEST_CERTS), cleaned up. */
    fun parseCerts(s: String): Set<String> =
        s.split(',').map { it.trim().lowercase() }.filter { it.matches(Regex("[0-9a-f]{64}")) }.toSet()
}

fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }
