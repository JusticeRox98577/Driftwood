package org.oceanlive.nova.media

/** What a paired Bluetooth device is, for its picture in the lists. [words]: for TalkBack. */
enum class BtKind(val words: String) {
    IPHONE("iPhone"), ANDROID("Android phone"),
    /** A phone, and anything nothing is known about. */
    PHONE("Phone"),
    PULSE("Pulse"),
    /** Another screen in the car, or whatever else says that it is no phone. */
    UNIT("Car screen");

    companion object {
        /** iAP2 and Apple's wireless accessory service: only Apple's phones list them. */
        private val APPLE = listOf("00000000-deca-fade-deca-deafdecacafe", "02030302-1d19-415f-86f2-22a2106a0a77")
        /** The names Android phones carry from their maker, as whole words. */
        private val ANDROIDS = Regex("""\b(pixel|galaxy|android|oneplus|xiaomi|redmi|poco|huawei|honor|oppo|realme|vivo|motorola|moto|xperia|nothing phone|fairphone)\b""", RegexOption.IGNORE_CASE)
        /**
         * The Bluetooth address of a Pulse, which calls itself what its owner likes ("Device4837"). It makes its own at its
         * first start: 22:22, three pairs by chance, 00. Some are set up with one that starts with CA:B5:74.
         */
        private val PULSE_ADDRESS = Regex("22:22(:[0-9A-F]{2}){3}:00|CA:B5:74(:[0-9A-F]{2}){3}", RegexOption.IGNORE_CASE)
        private const val PHONE_CLASS = 0x0200
        /** Classes that say nothing: "miscellaneous" and "uncategorized". */
        private val SILENT = setOf(0x0000, 0x1F00)

        /**
         * Pure: what a device is by what Bluetooth says: its [name], its [major] class, its services ([uuids]) and its [address]. In doubt
         * a plain phone. CoastPlay's word for it (media/CoastPlayPhones.kt) goes first, see BtWords.kind.
         */
        fun of(name: String, major: Int?, uuids: List<String>, address: String = ""): BtKind = when {
            PULSE_ADDRESS.matches(address) || name.trim().startsWith("Pulse", ignoreCase = true) -> PULSE
            uuids.any { u -> APPLE.any { it.equals(u, ignoreCase = true) } } -> IPHONE
            major != null && major != PHONE_CLASS && major !in SILENT -> UNIT
            name.contains("iPhone", ignoreCase = true) -> IPHONE
            ANDROIDS.containsMatchIn(name) -> ANDROID
            else -> PHONE
        }
    }
}
