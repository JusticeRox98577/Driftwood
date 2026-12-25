package org.oceanlive.nova.phone

import org.oceanlive.nova.phone.CallRules.Command

/** What [CallDesk] needs besides the phone itself; the tests give their own. */
internal interface CallsEnv {
    /** Whether the car's hands-free link has answered at all; until then nothing is known of what it can do. */
    fun linked(): Boolean
    /** Milliseconds since boot. */
    fun now(): Long
    fun isEmergency(number: String): Boolean
    /** Whether Android itself knows of a call; null: can't be read. */
    fun carKnows(): Boolean?
    fun muted(): Boolean?
    /** The phone to call with, of [connected] ones. */
    fun chosen(connected: List<String>): String?
}

/** What the driver asked the phone to do about an emergency number. */
data class EmergencyAsk(val number: String, val step: Step, val at: Long) {
    /** [TOLD]: "Call 911 on your phone" is on screen and nothing was sent. */
    enum class Step { TOLD, ASKING, CALLING, FAILED }
    override fun toString() = "emergency($step)"
}

/** The calls as the screens draw them. */
data class CallsUi(
    val on: Boolean = false,
    /** Whether this car has what calls need; null: not known yet. */
    val able: Boolean? = null,
    /** The phone a call would go out with; the connected ones. */
    val phone: String? = null, val phones: List<String> = emptyList(),
    val calls: List<PhoneCall> = emptyList(),
    val soundInCar: Boolean? = null, val muted: Boolean? = null,
    /** The car muted the microphone, not the driver. */
    val mutedByCar: Boolean = false,
    /** Since when the front call runs; null: not running, or it already ran when Driftwood first saw it. */
    val activeSinceMs: Long? = null,
    /** Android's own call state isn't idle. */
    val carKnows: Boolean? = null,
    /** One line for the driver: what didn't work. */
    val note: String? = null,
    /** What there is to say of the sound ([CallRules.soundLine]). */
    val sound: String? = null,
    /** The calls to emergency numbers. */
    val emergencies: Set<String> = emptySet(),
    /** This emergency call's red key was tapped once: "Tap again to end". */
    val sure: String? = null,
    val emergency: EmergencyAsk? = null,
    /** The digits after a comma of the number that was called, for the keypad. */
    val rest: String? = null,
) {
    val front: PhoneCall? get() = CallRules.front(calls)
    fun may(c: Command, call: PhoneCall): Boolean = CallRules.may(c, call, calls) { n -> calls.any { it.number == n && it.id in emergencies } }
    override fun toString() = "calls($calls)"
}

/**
 * The one place that sends anything to the phone, without Android (CallsTest; [Calls] runs it on a thread of its own). The
 * phone's list is the truth: an event only makes [read] look at it again, and every command reads it once more first and
 * sends nothing unless that very call still is where the driver saw it ([CallRules.may]). Nothing here answers, declines or
 * ends a call by itself, or tries one a second time.
 */
internal class CallDesk(private val hf: HandsFree, private val env: CallsEnv) {
    companion object {
        const val DIDNT_START = "Your phone didn't start the call"
        const val DIDNT_END = "Your phone didn't end it. Use the phone"
        const val DIDNT_DO = "Your phone didn't do it. Use the phone"
        const val LOST = "The car lost your phone. The call goes on there"
        const val UNABLE = "This car can't make calls for Driftwood"
        const val WAITS = "Answer or decline the new call first"
        const val NOTE_MS = 10_000L
        const val SURE_MS = 5_000L
        /** The same command for the same call isn't sent twice within this: the phone needs a moment. */
        const val AGAIN_MS = 1_500L
        const val END_MS = 3_000L
        const val EMERGENCY_MS = 8_000L
        /** The car gives up a call that the phone never confirms after 10 to 12 s. */
        const val START_MS = 14_000L
        private const val SEEN_MS = 3_000L
        /** This many readings in a row may fail before the calls of a phone that is still connected count as gone. */
        private const val FAILED_READS = 5
    }

    var ui = CallsUi(on = true); private set

    private var phonesBefore: List<String>? = null
    private var raw: List<PhoneCall> = emptyList()
    private val failed = HashMap<String, Int>()
    /** Calls that were ended while the phone hadn't confirmed them: gone from the screen, though the car keeps them a while. */
    private val dropped = HashSet<String>()
    /** Since when each call runs; null: it already ran when it was first seen. */
    private val since = HashMap<String, Long?>()
    private var soundWas: Triple<String?, Boolean?, Boolean?>? = null
    private var soundAt = 0L
    private var note: Pair<String, Long>? = null
    private var sure: Pair<String, Long>? = null
    private var ending: Pair<String, Long>? = null
    private val sent = HashMap<Pair<Command, String>, Long>()
    private class Dialed(val phone: String, val at: Long, val before: Set<String>, var seen: Boolean = false)
    private var dialed: Dialed? = null
    private var emergency: EmergencyAsk? = null
    private var asked: Dialed? = null
    private var rest: String? = null
    private var able: Boolean? = null

    /** Whether to look again in a second by itself. */
    val busy: Boolean get() = raw.isNotEmpty() || dialed != null || emergency?.step == EmergencyAsk.Step.ASKING || note != null || sure != null

    private fun say(text: String) { note = text to env.now() }

    private fun list(phones: List<String>): List<PhoneCall> = phones.flatMap { p ->
        val got = hf.calls(p)
        if (got != null) { failed.remove(p); got } else {
            val n = (failed[p] ?: 0) + 1; failed[p] = n
            if (n < FAILED_READS) raw.filter { it.phone == p } else emptyList()
        }
    }

    /** Looks at the phones now. */
    fun read(): CallsUi {
        val now = env.now()
        able = if (env.linked()) able.takeIf { it == true } ?: hf.ready() else null
        val phones = if (able == true) hf.phones() else emptyList()
        val was = raw
        raw = list(phones)
        val gone = was.filter { c -> c.phone !in phones }
        if (gone.any { !it.rings && it.id !in dropped }) say(LOST)
        dropped.retainAll(raw.filter { it.state == CallState.ASKED }.map { it.id }.toSet())
        for (c in raw) when {
            // seen before it ran: the clock can start with it. One that is already held has run before
            c.state != CallState.ACTIVE -> if (c.id !in since) since[c.id] = if (c.state == CallState.HELD) null else 0L
            c.id !in since -> since[c.id] = if (phonesBefore?.contains(c.phone) == true && was.none { it.id == c.id }) now else null
            since[c.id] == 0L -> since[c.id] = now
        }
        since.keys.retainAll(raw.map { it.id }.toSet())
        phonesBefore = phones
        followDial(now); followEmergency(now)
        ending?.let { (id, at) -> if (shown().none { it.id == id }) ending = null else if (now - at >= END_MS) { ending = null; say(DIDNT_END) } }
        return publish(phones, now)
    }

    private fun shown(): List<PhoneCall> = CallRules.clean(raw).filter { it.id !in dropped }

    private fun started(d: Dialed) = raw.any { it.phone == d.phone && it.outgoing && it.state != CallState.ASKED && it.id !in d.before }

    private fun followDial(now: Long) {
        val d = dialed ?: return
        val waits = raw.any { it.phone == d.phone && it.state == CallState.ASKED && it.id !in d.before }
        if (waits) d.seen = true
        when {
            started(d) -> dialed = null
            waits && now - d.at < START_MS -> Unit
            waits || d.seen || now - d.at >= SEEN_MS -> {
                dropped += raw.filter { it.phone == d.phone && it.state == CallState.ASKED && it.id !in d.before }.map { it.id }
                dialed = null; rest = null; say(DIDNT_START)
            }
        }
    }

    private fun followEmergency(now: Long) {
        val e = emergency ?: return
        val d = asked ?: return
        if (e.step == EmergencyAsk.Step.ASKING || e.step == EmergencyAsk.Step.FAILED) {
            if (started(d)) emergency = e.copy(step = EmergencyAsk.Step.CALLING)
            else if (now - d.at >= EMERGENCY_MS) emergency = e.copy(step = EmergencyAsk.Step.FAILED)
        } else if (e.step == EmergencyAsk.Step.CALLING && raw.none { it.outgoing && it.id !in d.before }) { emergency = null; asked = null }
    }

    private fun publish(phones: List<String>, now: Long): CallsUi {
        val calls = shown()
        val active = calls.firstOrNull { it.state == CallState.ACTIVE }
        val one = active ?: CallRules.front(calls.filter { !it.rings })
        val inCar = one?.let { hf.soundInCar(it.phone) }
        val knows = if (calls.isEmpty()) null else env.carKnows()
        val is3 = Triple(active?.id, inCar, knows)
        if (is3 != soundWas) { soundWas = is3; soundAt = now }
        if (note?.let { now - it.second >= NOTE_MS } == true) note = null
        if (sure?.let { s -> now - s.second >= SURE_MS || calls.none { it.id == s.first } } == true) sure = null
        sent.values.removeAll { now - it >= AGAIN_MS }
        if (calls.isEmpty() && dialed == null) rest = null
        ui = CallsUi(on = true, able = able, phone = env.chosen(phones), phones = phones, calls = calls, soundInCar = inCar,
            muted = if (calls.isEmpty()) null else env.muted(), activeSinceMs = active?.let { since[it.id] }, carKnows = knows,
            note = note?.first ?: UNABLE.takeIf { able == false }, sound = CallRules.soundLine(active, inCar, knows, now - soundAt),
            emergencies = calls.filter { env.isEmergency(it.number) }.map { it.id }.toSet(), sure = sure?.first, emergency = emergency, rest = rest)
        return ui
    }

    // ---- what the driver taps ----

    /**
     * Sends [c] for the call [id], if it still stands as [CallRules.may] wants it at this very moment. An unconfirmed call
     * that the phone has reported meanwhile is the same call under another mark.
     */
    private fun command(c: Command, id: String, send: (PhoneCall) -> Boolean): Boolean {
        val was = ui.calls.firstOrNull { it.id == id }
        read()
        val calls = ui.calls
        val call = calls.firstOrNull { it.id == id }
            ?: was?.takeIf { it.state == CallState.ASKED && c == Command.HANG_UP }?.let { w -> calls.filter { it.phone == w.phone && it.outgoing && it.state == CallState.DIALING }.singleOrNull() }
            ?: return false
        if (!CallRules.may(c, call, calls, env::isEmergency)) return false
        val key = c to call.id
        if (c != Command.TONE && sent[key]?.let { env.now() - it < AGAIN_MS } == true) return false
        if (c != Command.TONE) sent[key] = env.now()
        val ok = send(call)
        if (!ok) say(DIDNT_DO)
        read()
        return ok
    }

    fun answer(id: String): Boolean = command(Command.ANSWER, id) { hf.answer(it.phone) }
    fun decline(id: String): Boolean = command(Command.DECLINE, id) { hf.decline(it.phone) }
    fun hold(id: String): Boolean = command(Command.HOLD, id) { hf.hold(it.phone) }
    fun resume(id: String): Boolean = command(Command.RESUME, id) { hf.resume(it.phone) }

    fun tone(c: Char): Boolean {
        if (c !in '0'..'9' && c != '*' && c != '#') return false
        val id = ui.calls.firstOrNull { it.state == CallState.ACTIVE }?.id ?: return false
        return command(Command.TONE, id) { hf.tone(it.phone, c) }
    }

    /** Ends the call [id]. An emergency call only on the second tap within [SURE_MS]; one that rings is declined. */
    fun hangUp(id: String): Boolean {
        val call = ui.calls.firstOrNull { it.id == id } ?: return false
        if (call.rings) return decline(id)
        if (env.isEmergency(call.number) && sure?.let { it.first == id && env.now() - it.second < SURE_MS } != true) { sure = id to env.now(); read(); return false }
        sure = null
        return command(Command.HANG_UP, id) { now ->
            val all = CallRules.endsAll(now, ui.calls)
            if (now.state == CallState.ASKED) { dropped += now.id; dialed = null }
            else ending = now.id to env.now()
            hf.hangUp(now.phone, if (all) null else now.id)
        }.also { ok -> if (!ok && ui.calls.any { it.rings }) { say(WAITS); read() } }
    }

    /** The steering wheel's phone button. */
    fun phoneKey(): Boolean {
        read()
        val f = ui.front ?: return false
        return when (CallRules.phoneKey(ui.calls, env::isEmergency)) {
            CallRules.Key.ANSWER -> answer(f.id)
            CallRules.Key.HANG_UP -> hangUp(f.id)
            CallRules.Key.NONE -> false
        }
    }

    fun dial(raw: String): DialCheck {
        read()
        val check = DialRules.check(raw, ui.phone, ui.calls, env::isEmergency).let { if (it is DialCheck.Go && dialed != null) DialCheck.No(DialRules.CALL_ON) else it }
        when (check) {
            is DialCheck.Emergency -> { emergency = EmergencyAsk(check.number, EmergencyAsk.Step.TOLD, env.now()); asked = null }
            is DialCheck.No -> say(check.why)
            is DialCheck.Go -> {
                val phone = ui.phone!!
                emergency = null; note = null; rest = check.rest
                dialed = Dialed(phone, env.now(), this.raw.map { it.id }.toSet())
                if (!hf.dial(phone, check.number)) { dialed = null; rest = null; say(DIDNT_START) }
            }
        }
        read()
        return check
    }

    /** The driver can't reach the phone: it is asked to call the emergency number that is on screen, and no other. Other calls don't matter now. */
    fun askPhoneForEmergency(number: String): Boolean {
        read()
        val phone = ui.phone ?: return false
        val e = emergency?.takeIf { it.number == number && env.isEmergency(number) } ?: return false
        if (e.step == EmergencyAsk.Step.ASKING || e.step == EmergencyAsk.Step.CALLING) return false
        asked = Dialed(phone, env.now(), raw.map { it.id }.toSet())
        val ok = hf.dial(phone, number)
        emergency = e.copy(step = if (ok) EmergencyAsk.Step.ASKING else EmergencyAsk.Step.FAILED, at = env.now())
        read()
        return ok
    }

    fun closeEmergency() { emergency = null; asked = null; read() }

    /** Moves the sound of the running call. The car refuses it for an emergency call, so that one isn't asked for. */
    fun useCar(inCar: Boolean): Boolean {
        read()
        val c = ui.calls.firstOrNull { it.state == CallState.ACTIVE } ?: ui.calls.firstOrNull { it.state == CallState.DIALING } ?: return false
        if (inCar && c.id in ui.emergencies) return false
        val ok = hf.sound(c.phone, inCar)
        if (!ok) say(DIDNT_DO)
        read()
        return ok
    }
}
