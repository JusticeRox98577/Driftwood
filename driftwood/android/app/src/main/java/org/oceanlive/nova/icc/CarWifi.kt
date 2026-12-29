package org.oceanlive.nova.icc

import org.oceanlive.nova.OwnerPreview

/**
 * The hotspot the car's own modem joins for its internet. It isn't the screen's Wi-Fi (icc/Wifi.kt), so Android's Wi-Fi
 * page neither shows nor changes it. The name and the password go to the modem in numbered pieces of seven bytes
 * ([pieces]), and it says in [STATUS] whether it got in. Never tried in a car yet: the owner's car alone ([offered]).
 *
 * The password is kept nowhere and stands in no log: not here, not in VhalBridge.writeCarWifi, not in an error.
 */
object CarWifi {
    /** ICC_WIFIOnOffSig: 1 on, 2 off. */
    const val ON_OFF = "FISKER_BUS1_ICC_WIFIONOFFSIG"
    /** The kind of lock: 0 none, 1 WPA, 2 WPA2. Phones and homes have the last, and only that is sent. */
    const val LOCK = "FISKER_BUS1_ICC_WIFIAPAUTHENTMECHANISM"
    const val NAME = "FISKER_BUS1_ICC_5B5"
    const val PASSWORD = "FISKER_BUS1_ICC_5BA"
    /** The modem's answer: 0 nothing yet, 1 joined, 2 not joined. */
    const val STATUS = "FISKER_BUS1_TBOX_WIFI_CONNECTSTS"

    const val WPA2 = 2
    /** Between two pieces. */
    const val GAP_MS = 50L
    /** How long the modem may take to join. */
    const val WAIT_MS = 70_000L
    private const val PIECE = 7

    val offered: Boolean get() = OwnerPreview.untriedCommands

    /** Pure: why [name] and [password] can't be sent, or null. */
    fun check(name: String, password: String): String? = when {
        name.isBlank() -> "Pick a hotspot or type its name."
        name.toByteArray().size > 32 -> "That name is too long for a Wi-Fi."
        name.any { it.isISOControl() } || password.any { it.isISOControl() } -> "There's a character in it that Wi-Fi doesn't have."
        password.length < 8 -> "A hotspot's password has at least 8 characters."
        password.toByteArray().size > 63 -> "That password is too long for a Wi-Fi."
        else -> null
    }

    /**
     * Pure: [text] as the messages that carry it: first the piece's number and how many there are (four bits each), then
     * seven bytes of it, the last one filled up with zeros. A text that fills its last piece gets an empty one behind it,
     * so its end is always seen.
     */
    fun pieces(text: String): List<ByteArray> {
        val b = text.toByteArray()
        val n = b.size / PIECE + 1
        require(n <= 15) { "too long" }
        return (0 until n).map { i ->
            ByteArray(PIECE + 1).also { m ->
                m[0] = ((i + 1 shl 4) or n).toByte()
                b.copyInto(m, 1, i * PIECE, minOf(b.size, (i + 1) * PIECE))
            }
        }
    }

    /** Pure: the bridge's lines for [name] and [password], in their order. */
    internal fun commands(name: String, password: String): List<String> {
        fun id(p: String) = VhalProps.byName.getValue(p).id
        fun lines(p: String, text: String) = pieces(text).map { m -> "SETBY ${id(p)} " + m.joinToString(",") { "%02x".format(it.toInt() and 0xFF) } }
        return listOf("SETI ${id(ON_OFF)} 1", "SETI ${id(LOCK)} $WPA2") + lines(NAME, name) + lines(PASSWORD, password)
    }

    enum class Answer { WAITING, JOINED, FAILED, STILL }

    /**
     * Pure: what the modem's answers so far mean. [before]: what it said before anything was sent. A 1 that was there all
     * along may still be the old hotspot's, so it only counts once it was gone in between ([STILL] when the time is up).
     * A 2 isn't final before the time is up: the modem says it while it lets go of the old one.
     */
    fun answer(before: Int?, seen: List<Int?>, timeUp: Boolean): Answer {
        val known = seen.filterNotNull()
        val fresh = if (before == 1) known.dropWhile { it == 1 } else known
        return when {
            fresh.lastOrNull() == 1 -> Answer.JOINED
            !timeUp -> Answer.WAITING
            before == 1 && known.isNotEmpty() && fresh.isEmpty() -> Answer.STILL
            else -> Answer.FAILED
        }
    }

    /** Pure: the modem's last answer in words. */
    fun words(status: Int?): String = when (status) {
        1 -> "The car is connected to a hotspot"
        2 -> "The car isn't connected to a hotspot"
        else -> "The car doesn't say whether it is on a hotspot"
    }

    /** Pure: why it may not be sent now, or null. */
    fun refusal(r: GatedWrites.Readings): String? = when {
        r.demo -> "not in Demo"
        else -> GatedWrites.flashReason(r) ?: GatedWrites.parkReason(r) ?: GatedWrites.stationaryReason(r)
    }

    /** The modem's answer now. Off the main thread. */
    fun status(): Int? = (VhalBridge.read(STATUS) as? VhalBridge.Result.Ok)?.value?.toDoubleOrNull()?.toInt()

    /** Sends [name] and [password] after a tap. Null when all of it went out, otherwise why not. Off the main thread. */
    fun send(name: String, password: String): String? {
        check(name, password)?.let { return it }
        if (!offered) return "This isn't in this version yet."
        refusal(GatedWrites.read())?.let { return "Not now: $it." }
        return when (val r = VhalBridge.writeCarWifi(name, password)) {
            is VhalBridge.Result.Ok -> null
            is VhalBridge.Result.Err -> when {
                r.message == VhalBridge.OLD_BRIDGE || "unknown" in r.message -> "The car data bridge is too old for this. Restart the screen and try again."
                r.message.startsWith("refused") -> "Not now: ${r.message.removePrefix("refused: ")}."
                else -> "The car didn't take it. Try again."
            }
        }
    }
}
