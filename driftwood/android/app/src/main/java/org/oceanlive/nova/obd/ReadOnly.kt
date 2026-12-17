package org.oceanlive.nova.obd

/**
 * The launcher's OBD path is read-only, and this is where that is enforced: [ElmTransport.send] refuses any
 * command this doesn't allow. Allowed are the ELM327's own settings (none reaches the car), choosing which
 * module to talk to, the adapter's voltage reading, and UDS ReadDataByIdentifier (22 + one DID).
 *
 * Never allowed: clearing codes (14), module restarts (11), session changes (10), security access (27),
 * writes (2E, 3D), routines (31), DTC setting (85), tester present (3E), OBD mode 04, raw CAN sends, and any
 * AT command not listed. Ocean Live's clear/restart code (Uds.kt, Car.clearCodes, Car.restartModule) is
 * deliberately not ported.
 */
object ReadOnly {
    private val adapterSettings = (Elm.initCommands + Elm.READ_VOLTAGE).toSet()
    private val selectModule = Regex("^AT(SH|CRA)[0-9A-F]{3}$")
    private val readDid = Regex("^22[0-9A-F]{4}$")

    fun allowed(command: String): Boolean {
        val c = command.trim().uppercase()
        return c in adapterSettings || selectModule.matches(c) || readDid.matches(c)
    }

    /** Throws if [command] isn't a read. Called for every command before it goes to the adapter. */
    fun check(command: String) {
        if (!allowed(command)) throw RefusedWrite(command)
    }
}

/** A command that isn't a read reached the transport. A bug, never shown to the car. */
class RefusedWrite(command: String) : IllegalStateException("Nova only reads from the car; refused \"$command\"")
