package org.oceanlive.nova.icc

/**
 * What is taken out of every diagnostic text before it is saved or leaves the car (CarProbe.save and upload, whichever
 * button sent it): VINs and serial numbers (cut to their last 4 characters), hardware addresses (Wi-Fi, Bluetooth: to
 * their last 2), email addresses, phone numbers with a +, phone SIM numbers and login codes.
 * Best effort: the log of an app can hold anything, so the buttons still say what is sent. Pure, so tested.
 */
object Redact {
    private val MAC = Regex("""(?i)\b(?:[0-9a-f]{2}[:-]){5}([0-9a-f]{2})\b""")
    private val EMAIL = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,}\b""")
    private val BEARER = Regex("""(?i)\b(Bearer|Basic)\s+[A-Za-z0-9._~+/=-]{8,}""")
    /** "[ro.serialno]: [abc]", "serial=abc", "serialNumber: abc", "Serial Number: abc", "serial no.: abc". */
    private val SERIAL = Regex("""(?i)(serial(?:[ _-]?(?:number|num|no))?\.?\]?["']?\s*[:=]\s*\[?["']?)([^\s\]"',;]+)""")
    private val SECRET = Regex("""(?i)\b((?:access_?|refresh_?|auth_?|id_?|api_?)?(?:token|key|password|passwd|passphrase|psk|secret)["']?\s*[:=]\s*["']?)([^\s"',;&]{6,})""")
    private val SIM = Regex("""(?i)\b((?:imei|imsi|iccid|meid)[^0-9A-Fa-f\n]{1,12})([0-9A-F]{14,22})\b""")
    /** "tel:5550100", and any number written with its country's +. */
    private val TEL = Regex("""(?i)\btel:[+0-9().*#;,%-]+""")
    private val PHONE = Regex("""(?<![\w.+])\+[1-9](?:[ ().-]{0,2}[0-9]){6,14}(?![\w])""")
    /** A line of a picture (base64): left as it is, or it couldn't be read any more. */
    private val PICTURE = Regex("""^[A-Za-z0-9+/]{60,}={0,2}$""")

    fun text(s: String): String = s.lineSequence().joinToString("\n") { l -> if (PICTURE.matches(l.trimEnd('\r'))) l else line(l) }

    private fun line(l: String): String {
        var t = FeatureCheck.redactVin(l)
        t = MAC.replace(t) { "…" + it.groupValues[1] }
        t = EMAIL.replace(t, "(email)")
        t = BEARER.replace(t) { "${it.groupValues[1]} (removed)" }
        // a short one goes whole: its last 4 characters would be most of it
        t = SERIAL.replace(t) { it.groupValues[1] + if (it.groupValues[2].length >= 8) "…" + it.groupValues[2].takeLast(4) else "(removed)" }
        t = TEL.replace(t, "tel:(removed)")
        t = PHONE.replace(t, "(phone number)")
        t = SIM.replace(t) { "${it.groupValues[1]}(removed)" }
        return SECRET.replace(t) { "${it.groupValues[1]}(removed)" }
    }
}
