package org.oceanlive.nova.phone

/** Where a call stands. [ASKED]: Driftwood asked the phone for it, and the phone hasn't confirmed it yet. */
enum class CallState { RINGING, WAITING, ASKED, DIALING, ACTIVE, HELD }

/**
 * One call, as the car's hands-free link lists it. [id]: the link's own mark of this very call; [phone]: the address of the
 * phone it is on; [number]: "" when the caller hides it; [group]: joined with another one on the phone. The time the link
 * gives a call is left out on purpose: it is made up anew at every reading. Never logged: toString says its state only.
 */
data class PhoneCall(val id: String, val phone: String, val number: String, val state: CallState, val outgoing: Boolean, val group: Boolean = false) {
    val rings: Boolean get() = state == CallState.RINGING || state == CallState.WAITING
    override fun toString(): String = "call($state)"
}

/** Pure: what is done with a call, and what is on screen for it (CallRulesTest). */
object CallRules {
    enum class Command { ANSWER, DECLINE, HANG_UP, HOLD, RESUME, TONE }

    /** The link's own numbers for a call's state, [hfpId] -1: nothing from the phone yet. Null: over, or a number nobody knows. */
    fun state(hfpState: Int, hfpId: Int): CallState? = when (hfpState) {
        0 -> CallState.ACTIVE
        1, 6 -> CallState.HELD
        2, 3 -> if (hfpId == -1) CallState.ASKED else CallState.DIALING
        4 -> CallState.RINGING
        5 -> CallState.WAITING
        else -> null
    }

    /**
     * The list as it is shown: an [CallState.ASKED] call goes as soon as its phone lists another outgoing one that came after
     * it. They are the same call, which the phone reports with its number written in another way. [after]: whether the first
     * one came after the second, by what [CallDesk] saw itself.
     */
    fun clean(calls: List<PhoneCall>, after: (PhoneCall, PhoneCall) -> Boolean): List<PhoneCall> = calls.filterNot { a ->
        a.state == CallState.ASKED && calls.any { it.phone == a.phone && it.outgoing && it.state != CallState.ASKED && after(it, a) }
    }

    /**
     * Whether two readings of a caller's number can be the same caller: one of them may be hidden or not there yet, and the
     * phone may write it with or without the country.
     */
    fun sameCaller(a: String, b: String): Boolean {
        val x = a.filter { it in '0'..'9' }; val y = b.filter { it in '0'..'9' }
        return x.isEmpty() || y.isEmpty() || x == y || (x.length >= 7 && y.length >= 7 && x.takeLast(7) == y.takeLast(7))
    }

    private val ORDER = listOf(CallState.RINGING, CallState.WAITING, CallState.ASKED, CallState.DIALING, CallState.ACTIVE, CallState.HELD)

    /** The call that matters most now. */
    fun front(calls: List<PhoneCall>): PhoneCall? = calls.minByOrNull { ORDER.indexOf(it.state) }

    /**
     * Whether [c] may be sent for [call], with [calls] as they are at this moment. The car's own link acts on whichever call
     * fits, not on the one that is meant: "answer" with nothing ringing takes up a held call, "hold" while a call waits answers
     * that one, and "hang up" with a call held and another one waiting answers the waiting one too. So nothing is sent unless
     * the outcome can only be the one asked for.
     */
    fun may(c: Command, call: PhoneCall, calls: List<PhoneCall>, isEmergency: (String) -> Boolean = { false }): Boolean {
        if (calls.none { it.id == call.id && it.phone == call.phone && it.state == call.state }) return false
        val own = calls.filter { it.phone == call.phone }
        val waits = own.count { it.rings }
        fun has(s: CallState) = own.any { it.state == s }
        return when (c) {
            // the other phone keeps the voice link while its call runs: a call taken here would have no sound
            Command.ANSWER -> call.rings && waits == 1 && calls.none { it.phone != call.phone && !it.rings } &&
                !(has(CallState.ACTIVE) && has(CallState.HELD)) && calls.none { !it.rings && isEmergency(it.number) }
            Command.DECLINE -> call.rings && waits == 1
            Command.HANG_UP -> !call.rings && (waits == 0 || (call.state != CallState.HELD && !call.group && !has(CallState.HELD) && !has(CallState.RINGING)))
            Command.HOLD -> call.state == CallState.ACTIVE && !isEmergency(call.number) && own.count { it.state == CallState.ACTIVE } == 1 && own.all { it.state == CallState.ACTIVE || it.state == CallState.HELD }
            Command.RESUME -> call.state == CallState.HELD && calls.size == 1
            Command.TONE -> call.state == CallState.ACTIVE
        }
    }

    /** Whether hanging up [call] ends every joined call at once: the phone has them as one. */
    fun endsAll(call: PhoneCall, calls: List<PhoneCall>): Boolean =
        call.group && call.state == CallState.ACTIVE && calls.count { it.phone == call.phone && it.state == CallState.ACTIVE } >= 2

    /** Whether hanging up [call] ends an emergency call: it is one, or one of the joined calls that go with it is. */
    fun endsEmergency(call: PhoneCall, calls: List<PhoneCall>, isEmergency: (String) -> Boolean): Boolean = isEmergency(call.number) ||
        (endsAll(call, calls) && calls.any { it.phone == call.phone && it.state == CallState.ACTIVE && isEmergency(it.number) })

    enum class Key { ANSWER, HANG_UP, NONE }

    /** The steering wheel's phone button: it answers what rings and hangs up any other call, but never an emergency call. */
    fun phoneKey(calls: List<PhoneCall>, isEmergency: (String) -> Boolean): Key {
        val f = front(calls) ?: return Key.NONE
        if (calls.any { isEmergency(it.number) }) return Key.NONE
        return when {
            f.rings -> if (may(Command.ANSWER, f, calls, isEmergency)) Key.ANSWER else Key.NONE
            may(Command.HANG_UP, f, calls, isEmergency) -> Key.HANG_UP
            else -> Key.NONE
        }
    }

    /** The pill also has Answer and Decline while it rings. */
    enum class Show { NOTHING, RING_CARD, PILL }

    /**
     * What lies over the screen. [reverse]: nothing at all, the camera has it; [gearRead] false: the car can't say when it is in
     * Reverse, so only the small pill; [projection]: CarPlay or Android Auto is in front; [fiskerFront]: Fisker's own
     * screen is, which shows the call itself; [pageSeen]: the Phone page can really be seen.
     */
    fun show(calls: List<PhoneCall>, reverse: Boolean, gearRead: Boolean, projection: Boolean, fiskerFront: Boolean, pageSeen: Boolean): Show {
        val f = front(calls) ?: return Show.NOTHING
        return when {
            reverse || fiskerFront || pageSeen -> Show.NOTHING
            f.rings && gearRead && !projection -> Show.RING_CARD
            else -> Show.PILL
        }
    }

    /** Below this the car counts as standing, where it gives no gear. */
    const val STANDS_KMH = 3.0
    const val ROWS_DRIVING = 3

    /** Contacts, the keypad and the whole list: in Park, or, in a car that gives no gear, while its speed says that it stands. */
    fun open(parked: Boolean, gearRead: Boolean, speedKmh: Double?): Boolean = parked || (!gearRead && speedKmh != null && speedKmh < STANDS_KMH)

    fun rows(all: Int, open: Boolean): Int = if (open) all else all.coerceAtMost(ROWS_DRIVING)

    const val ON_PHONE = "Sound is on your phone"
    const val NO_SOUND = "No sound? Use the phone"

    /** What is said of the sound: [inCar] and [carKnows] have been as they are for [sinceMs]; null: nothing to say, or unknown. */
    fun soundLine(active: PhoneCall?, inCar: Boolean?, carKnows: Boolean?, sinceMs: Long): String? = when {
        active == null || active.state != CallState.ACTIVE -> null
        inCar == false && sinceMs >= 3_000 -> ON_PHONE
        inCar == true && carKnows == false && sinceMs >= 5_000 -> NO_SOUND
        else -> null
    }
}

/** What becomes of a number somebody wants to call. [Go.rest]: what stood after a comma, for the keypad in the call. */
sealed interface DialCheck {
    data class Go(val number: String, val rest: String?) : DialCheck { override fun toString() = "go" }
    data class Emergency(val number: String) : DialCheck { override fun toString() = "emergency" }
    data class No(val why: String) : DialCheck
}

/** Pure: every way to call goes through here (DialRulesTest). */
object DialRules {
    const val EMPTY = "Type a number first"
    const val NOT_A_NUMBER = "That isn't a phone number"
    const val CODES = "Codes with * or # only on the phone"
    const val NO_PHONE = "Connect your phone first"
    const val CALL_ON = "A call is on. Hang up first"
    private const val LONGEST = 32
    private val EXTENSION = Regex("""(?i)(?<=[0-9)])\s*(?:ext\.?|extension|x)\s*([0-9]+)\s*$""")

    /**
     * An emergency number comes first, whatever else is in the way: the driver is told at once to call it on the phone. A
     * refused number is never sent in part.
     */
    fun check(raw: String, phone: String?, calls: List<PhoneCall>, isEmergency: (String) -> Boolean): DialCheck {
        val text = EXTENSION.replace(raw.trim()) { "," + it.groupValues[1] }
        val at = text.indexOfFirst { it == ',' || it == ';' }
        val first = if (at < 0) text else text.substring(0, at)
        val rest = if (at < 0) null else text.substring(at).filter { it in '0'..'9' || it == '*' }.ifEmpty { null }
        val number = clean(first)
        if (number != null) number.filter { it in '0'..'9' || it == '+' }.let { if (it.isNotEmpty() && isEmergency(it)) return DialCheck.Emergency(it) }
        return when {
            text.isEmpty() -> DialCheck.No(EMPTY)
            '#' in text || '*' in first -> DialCheck.No(CODES)
            number == null || number.none { it in '0'..'9' } || number.length > LONGEST -> DialCheck.No(NOT_A_NUMBER)
            phone == null -> DialCheck.No(NO_PHONE)
            calls.isNotEmpty() -> DialCheck.No(CALL_ON)
            else -> DialCheck.Go(number, rest)
        }
    }

    /** "(555) 010-0123" as the phone wants it: digits only, a + at its front, letters as the keypad has them. Null: other signs in it. */
    internal fun clean(s: String): String? {
        val out = StringBuilder()
        for (ch in s) when {
            Character.digit(ch, 10) >= 0 -> out.append(Character.digit(ch, 10))
            ch.lowercaseChar() in 'a'..'z' -> out.append("22233344455566677778889999"[ch.lowercaseChar() - 'a'])
            ch == '+' -> if (out.isEmpty()) out.append(ch) else return null
            ch == '*' || ch == '#' -> out.append(ch)
            ch.isWhitespace() || ch.category == CharCategory.SPACE_SEPARATOR || ch.category == CharCategory.DASH_PUNCTUATION || ch.category == CharCategory.FORMAT || ch in "()./" -> Unit
            else -> return null
        }
        return out.toString()
    }
}
