package org.oceanlive.nova.phone

/**
 * The car's side of a hands-free Bluetooth link: the car is the headset, the phone makes and takes the calls. Everything here
 * waits for the Bluetooth service, so only [Calls]' own thread asks it. What each command may be used for, and when, is in
 * [CallRules.may]; nobody but [CallDesk] sends one.
 */
interface HandsFree {
    /** Every method below is there on this car. */
    fun ready(): Boolean
    /** The addresses of the phones connected for calls. */
    fun phones(): List<String>
    /** Null: not read, or not connected. */
    fun calls(phone: String): List<PhoneCall>?
    fun dial(phone: String, number: String): Boolean
    /** Takes the call that rings; one that runs is put on hold. */
    fun answer(phone: String): Boolean
    fun decline(phone: String): Boolean
    /** Ends the call [id]; null: every running one of calls joined on the phone. */
    fun hangUp(phone: String, id: String?): Boolean
    /** Puts the running call on hold; with one held already, the two change places. */
    fun hold(phone: String): Boolean
    fun resume(phone: String): Boolean
    fun tone(phone: String, c: Char): Boolean
    /** Whether the call's sound is in the car; null: unknown. */
    fun soundInCar(phone: String): Boolean?
    fun sound(phone: String, inCar: Boolean): Boolean
}

/**
 * [HandsFree] over Android's hidden hands-free client (media/BtDevices.kt holds it): its methods are looked up by name, and
 * without one of them [ready] is false and the page stays off. [device]: the phone at an address, as that service wants it;
 * [address]: the other way round. No failure gets out of here, and none is logged: it could name a number.
 */
class CarHandsFree(private val proxy: () -> Any?, private val device: (String) -> Any?, private val address: (Any) -> String?) : HandsFree {
    // Not a bridge method: Java gives them in any order, and theirs names a wider return type
    private fun method(on: Class<*>, name: String, args: Int) = on.methods.firstOrNull { it.name == name && it.parameterTypes.size == args && !it.isBridge }

    private fun ask(name: String, vararg args: Any?): Any? = runCatching {
        val p = proxy() ?: return null
        method(p.javaClass, name, args.size)?.apply { isAccessible = true }?.invoke(p, *args)
    }.getOrNull()

    private fun tell(name: String, phone: String, vararg more: Any?): Boolean = device(phone)?.let { ask(name, it, *more) } == true

    override fun ready(): Boolean {
        val c = proxy()?.javaClass ?: return false
        if (!METHODS.all { (name, args) -> method(c, name, args) != null }) return false
        // a call that can't be read could be started, but neither shown nor ended
        val call = method(c, "dial", 2)?.returnType ?: return false
        return CALL.all { method(call, it, 0) != null }
    }

    override fun phones(): List<String> = (ask("getConnectedDevices") as? List<*>).orEmpty().mapNotNull { d -> d?.let(address) }

    private fun raw(phone: String): List<Any>? {
        val d = device(phone) ?: return null
        return (ask("getCurrentCalls", d) as? List<*>)?.filterNotNull()
    }

    private fun get(call: Any, name: String): Any? = runCatching { method(call.javaClass, name, 0)?.apply { isAccessible = true }?.invoke(call) }.getOrNull()

    override fun calls(phone: String): List<PhoneCall>? = raw(phone)?.mapNotNull { c ->
        val id = get(c, "getUUID")?.toString() ?: return null
        val state = get(c, "getState") as? Int ?: return null
        val nr = get(c, "getId") as? Int ?: return null
        PhoneCall(id, phone, get(c, "getNumber") as? String ?: "", CallRules.state(state, nr) ?: return@mapNotNull null,
            outgoing = get(c, "isOutgoing") == true, group = get(c, "isMultiParty") == true)
    }

    override fun dial(phone: String, number: String): Boolean = device(phone)?.let { ask("dial", it, number) }.let { it != null && it != false }
    override fun answer(phone: String) = tell("acceptCall", phone, 0)
    override fun decline(phone: String) = tell("rejectCall", phone)
    override fun hangUp(phone: String, id: String?): Boolean {
        val call = if (id == null) null else raw(phone)?.firstOrNull { get(it, "getUUID")?.toString() == id } ?: return false
        return tell("terminateCall", phone, call)
    }
    override fun hold(phone: String) = tell("holdCall", phone)
    override fun resume(phone: String) = tell("acceptCall", phone, 1)
    override fun tone(phone: String, c: Char) = (c in '0'..'9' || c == '*' || c == '#') && tell("sendDTMF", phone, c.code.toByte())
    override fun soundInCar(phone: String): Boolean? = device(phone)?.let { ask("getAudioState", it) as? Int }?.let { it == 2 }
    override fun sound(phone: String, inCar: Boolean) = tell(if (inCar) "connectAudio" else "disconnectAudio", phone)

    private companion object {
        /** What is asked of a call itself; dialing gives one back, so its class is known before there is any. */
        val CALL = listOf("getUUID", "getId", "getState", "getNumber", "isOutgoing", "isMultiParty")
        val METHODS = listOf("getConnectedDevices" to 0, "getCurrentCalls" to 1, "dial" to 2, "acceptCall" to 2, "rejectCall" to 1, "holdCall" to 1, "terminateCall" to 2,
            "sendDTMF" to 2, "getAudioState" to 1, "connectAudio" to 1, "disconnectAudio" to 1)
    }
}
