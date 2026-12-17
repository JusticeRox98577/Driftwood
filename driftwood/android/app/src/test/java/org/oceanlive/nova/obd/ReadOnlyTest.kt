package org.oceanlive.nova.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier

/** The launcher's OBD path only reads: what the transport lets through, and what the code even offers. */
class ReadOnlyTest {
    @Test fun everythingThePollerSendsIsAllowed() {
        for (c in Elm.initCommands) assertTrue(c, ReadOnly.allowed(c))
        assertTrue(ReadOnly.allowed(Elm.READ_VOLTAGE))
        for (did in Pids.fast + Pids.slow + Pids.odometer) {
            assertTrue(did.command, ReadOnly.allowed(did.command))
            assertTrue(ReadOnly.allowed("ATSH${did.ecu.request}"))
            assertTrue(ReadOnly.allowed("ATCRA${did.ecu.response}"))
        }
    }

    @Test fun writesAndActionsAreRefused() {
        val refused = listOf(
            "14FFFFFF",       // clear all fault codes
            "04",             // OBD mode 04: clear codes
            "1101", "1103",   // ECU reset (module restart)
            "1003", "1002",   // extended / programming session
            "8502", "8501",   // DTC setting off / on
            "2701",           // security access
            "2EF19001",       // WriteDataByIdentifier
            "3101FF00",       // RoutineControl
            "3E00",           // tester present (keeps modules awake)
            "2F123403",       // InputOutputControl
            "3D1234",         // WriteMemoryByAddress
            "22205",          // malformed read
            "222050 1101",    // a read with something tacked on
            "ATMA",           // monitor all
            "ATBD", "ATWM8172F1013E", "ATSD12", // buffer dump, wake-up message, save data
            "ATSHXYZ",
            "", " ",
        )
        for (c in refused) assertFalse("\"$c\" should be refused", ReadOnly.allowed(c))
    }

    @Test fun checkThrowsOnAWrite() {
        val e = runCatching { ReadOnly.check("14FFFFFF") }.exceptionOrNull()
        assertTrue(e is RefusedWrite)
        ReadOnly.check("222050") // a read passes
    }

    /** No function on the OBD side offers to clear, restart, write or send something raw. Checked without loading Bluetooth. */
    @Test fun noWritePathInTheApi() {
        val forbidden = Regex("clear|restart|reset|write|erase|flash|raw|frame|ecureset|session|tester|routine|security|actuat", RegexOption.IGNORE_CASE)
        val loader = javaClass.classLoader
        for (name in listOf("Obd", "ElmTransport")) {
            val cls = Class.forName("org.oceanlive.nova.obd.$name", false, loader)
            val public = cls.declaredMethods.filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic }.map { it.name }
            // runSession/endSession are private; the public API must have none of these words.
            val bad = public.filter { forbidden.containsMatchIn(it) && it != "setForPreview" }
            assertEquals("$name offers $bad", emptyList<String>(), bad)
        }
        // Ocean Live's write side was not ported.
        for (name in listOf("Uds", "UdsResult", "Dtcs", "ChangeGuard", "ChangeEvidence")) {
            assertTrue("$name must not exist in the launcher", runCatching { Class.forName("org.oceanlive.nova.obd.$name", false, loader) }.isFailure)
        }
    }

    /** No UDS write or action request appears anywhere in the OBD sources. */
    @Test fun noWriteRequestsInTheSource() {
        val dir = listOf("src/main/java/org/oceanlive/nova/obd", "app/src/main/java/org/oceanlive/nova/obd").map(::File).first { it.isDirectory }
        val requests = Regex("\"(14FF|04\"|11\\d\\d|10\\d\\d|85\\d\\d|27\\d\\d|2E|2F|3D|31\\d\\d|3E)")
        for (f in dir.listFiles()!!.filter { it.extension == "kt" }) {
            val hits = requests.findAll(f.readText()).map { it.value }.toList()
            assertEquals("${f.name} has $hits", emptyList<String>(), hits)
        }
    }
}
