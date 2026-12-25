package org.oceanlive.nova.phone

/**
 * A hands-free link that behaves as the car's own does, awkward sides included: "answer" with nothing ringing takes up a held
 * call, "hold" while a call waits answers that one, "hang up" with one held and one waiting answers the waiting one. Times in
 * milliseconds; [now] is the tests' to move.
 */
internal class FakePhone : HandsFree {
    class C(val id: String, val number: String, var state: Int, val out: Boolean, var nr: Int, val at: Long, var group: Boolean = false)

    var now = 1_000L
    var able = true
    val connected = linkedMapOf<String, MutableList<C>>()
    /** The phones that don't answer when they are asked for their calls. */
    val silent = HashSet<String>()
    val sent = ArrayList<String>()
    var audio: Boolean? = true
    /** What the phone does with a call it is asked for. */
    var takesDial = true
    var obeys = true
    private var next = 1

    fun phone(a: String) = connected.getOrPut(a) { ArrayList() }
    fun add(phone: String, state: Int, number: String = "555-0100", out: Boolean = false, nr: Int = next, group: Boolean = false): C =
        C("id${next++}", number, state, out, nr, now, group).also { phone(phone) += it }
    private fun of(phone: String, vararg s: Int) = s.asSequence().mapNotNull { x -> connected[phone]?.firstOrNull { it.state == x } }.firstOrNull()

    override fun ready() = able
    override fun phones() = connected.keys.toList()
    override fun calls(phone: String): List<PhoneCall>? = if (phone in silent) null else connected[phone]?.mapNotNull { c ->
        CallRules.state(c.state, c.nr)?.let { PhoneCall(c.id, phone, c.number, it, c.out, c.at, c.group) } }

    override fun dial(phone: String, number: String): Boolean { sent += "dial $number"; if (takesDial) add(phone, 2, number, out = true, nr = -1); return true }
    override fun answer(phone: String): Boolean { sent += "answer"; if (obeys) accept(phone, 0); return true }
    override fun resume(phone: String): Boolean { sent += "resume"; if (obeys) accept(phone, 1); return true }
    private fun accept(phone: String, flag: Int) {
        val ring = of(phone, 4, 5)
        if (ring != null) { if (ring.state == 4 && flag != 0) return; connected[phone]!!.filter { it.state == 0 }.forEach { it.state = 1 }; ring.state = 0; return }
        val held = of(phone, 1) ?: return
        val active = of(phone, 0)
        if (active != null) held.group = true.also { active.group = true }
        held.state = 0
    }
    override fun decline(phone: String): Boolean { sent += "decline"; if (obeys) connected[phone]?.remove(of(phone, 4, 5, 1)); return true }
    override fun hold(phone: String): Boolean {
        sent += "hold"; if (!obeys) return true
        val was = connected[phone]!!.filter { it.state == 0 }; val other = of(phone, 5, 1)
        was.forEach { it.state = 1 }; other?.state = 0
        return true
    }
    override fun hangUp(phone: String, id: String?): Boolean {
        sent += "hangUp ${id ?: "all"}"; if (!obeys) return true
        val l = connected[phone] ?: return false
        if (id == null) { l.removeAll { it.state == 0 }; of(phone, 5, 1)?.state = 0; return true }
        val c = l.firstOrNull { it.id == id } ?: return false
        if (c.state == 4 || c.state == 5) return true
        val next = c.state == 0 && (of(phone, 1) != null || c.group)
        l.remove(c)
        if (next) of(phone, 5, 1)?.state = 0
        return true
    }
    override fun tone(phone: String, c: Char): Boolean { sent += "tone $c"; return true }
    override fun soundInCar(phone: String) = audio
    override fun sound(phone: String, inCar: Boolean): Boolean { sent += "sound $inCar"; audio = inCar; return true }
}

internal class FakeEnv(private val p: FakePhone) : CallsEnv {
    var knows: Boolean? = true
    var mute: Boolean? = false
    var pick: String? = null
    var there = true
    override fun linked() = there
    override fun now() = p.now
    override fun isEmergency(number: String) = number == "911" || number == "112"
    override fun carKnows() = knows
    override fun muted() = mute
    override fun chosen(connected: List<String>) = Calls.pick(connected, pick, null)
}
