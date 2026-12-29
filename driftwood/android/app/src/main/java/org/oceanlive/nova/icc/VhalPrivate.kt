package org.oceanlive.nova.icc

/**
 * Car properties whose values identify the car, its keys or its owner's phones, or hold a Wi-Fi password: never put in
 * a copied car data list ([VhalCatalog.snapshot]) nor sent back by a remote command ([VhalRemote]).
 */
internal object VhalPrivate {
    /** What stands in a list instead of the value. */
    const val HIDDEN = "(hidden: private)"
    private val PARTS = listOf("VIN_BYTE", "VINCOD", "KEYSERIALNUMBER", "NFCSERIALNUMBER", "KEYID", "WIFI_PW", "WIFI_SSID",
        "WIFI_NET_CHARACTER", "WIFI_NET_NAMEID", "MACWIFI", "PHONEADVNAME", "PHNPAIRQR",
        // the Wi-Fi name and password as they go to the modem
        "ICC_5B5", "ICC_5BA")

    /** Pure: whether the property [name] is one of them. */
    fun hidden(name: String): Boolean = PARTS.any { it in name }
}
