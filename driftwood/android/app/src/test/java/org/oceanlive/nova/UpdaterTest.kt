package org.oceanlive.nova

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.link.BootHello
import org.oceanlive.nova.link.Card
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.update.NrfLine
import org.oceanlive.nova.update.Policy
import org.oceanlive.nova.update.Release
import org.oceanlive.nova.update.isDowngrade
import org.oceanlive.nova.update.nrfVersion

class UpdaterTest {
    private fun hello(target: Int, dev: Boolean, valid: Boolean = true) =
        BootHello(target, "00", valid, 0, 0x00010000, dev, 0, 0, 0, 0, ByteArray(35))

    private fun state(gear: Gear, supDev: Boolean = false, cardDev: Boolean = false) = NovaState(
        linkUp = true, vehicle = Vehicle(gear, 0, true), card = Card(1, 0, 0, 0),
        bootHello = hello(1, supDev), cardBootHello = hello(2, cardDev),
    )

    @Test fun installsOnlyInPark_cardFirst() {
        val all = setOf("supervisor", "card", "app")
        assertNull(Policy.next(all, state(Gear.D)))
        assertNull(Policy.next(all, state(Gear.UNKNOWN)))
        assertEquals("card", Policy.next(all, state(Gear.P)))
        assertEquals("supervisor", Policy.next(setOf("supervisor", "app"), state(Gear.P)))
        assertEquals("app", Policy.next(setOf("app"), state(Gear.P)))
    }

    /** A supervisor update was cut off: only the bootloader's HELLO is there, so no gear can ever come. */
    @Test fun aSupervisorWithoutFirmwareIsRepairedWithoutAGear() {
        val empty = NovaState(linkUp = true, bootHello = hello(1, dev = false, valid = false))
        assertEquals("supervisor", Policy.next(setOf("card", "supervisor", "app"), empty))
        assertNull(Policy.next(setOf("card", "app"), empty))                                       // nothing else without Park
        assertNull(Policy.next(setOf("supervisor"), empty.copy(vehicle = Vehicle(Gear.D, 0, true))))
        assertNull(Policy.next(setOf("supervisor"), empty.copy(vehicle = Vehicle(Gear.UNKNOWN, 0, true))))
        // its firmware answers by now: the HELLO is an old one
        val status = org.oceanlive.nova.link.Status.parse(ByteArray(6))!!
        assertNull(Policy.next(setOf("supervisor"), empty.copy(status = status)))
        assertNull(Policy.next(setOf("supervisor"), empty.copy(linkUp = false)))
        assertNull(Policy.next(setOf("supervisor"), empty.copy(bootHello = hello(1, false))))      // its app runs: the gear will come
        assertNull(Policy.next(setOf("supervisor"), empty.copy(bootHello = hello(1, dev = true, valid = false))))
    }

    @Test fun theNrfsVersionComesFromWhatRunsThere() {
        val status = org.oceanlive.nova.link.NrfStatus(0x00020000, 2, -90, false, 0.0, 0.0, 0, 0, 0, 0, 0, 0)
        assertNull(nrfVersion(NovaState(linkUp = true)))                                          // unknown: not asked for
        assertEquals(0x00020000L, nrfVersion(NovaState(nrf = status)))                            // it started before the app
        assertEquals(0x00010000L, nrfVersion(NovaState(bootHello = hello(3, false))))
        assertEquals(0L, nrfVersion(NovaState(nrf = status, bootHello = hello(3, dev = false, valid = false))))
        assertNull(nrfVersion(NovaState(nrf = status, bootHello = hello(3, true))))               // a developer's
    }

    @Test fun olderFirmwareIsNeverPutBack() {
        assertTrue(isDowngrade("supervisor", 0x00020000, 0x00010009))
        assertTrue(isDowngrade("nrf-nova", 0x00020000, 0x00020000))
        assertFalse(isDowngrade("card", 0x00020000, 0x00020001))
        assertFalse(isDowngrade("card", 0, 0x00010000))                                           // nothing works there
        assertFalse(isDowngrade("coastplay-icc", 20, 10))                                         // Android decides that
    }

    @Test fun neverReplacesADevelopersFirmware() {
        assertNull(Policy.next(setOf("supervisor"), state(Gear.P, supDev = true)))
        assertEquals("supervisor", Policy.next(setOf("card", "supervisor"), state(Gear.P, cardDev = true)))
    }

    @Test fun nrfUpdatesNeedItsLinkAndNoDeveloperBuild() {
        val nrfUp = NovaState(linkUp = true, bootHello = hello(3, false))
        assertEquals("nrf-nova", Policy.next(setOf("nrf-nova", "app"), state(Gear.P), nrfUp))
        assertEquals("app", Policy.next(setOf("nrf-nova", "app"), state(Gear.P), NovaState()))
        assertEquals("app", Policy.next(setOf("nrf-nova", "app"), state(Gear.P), nrfUp.copy(bootHello = hello(3, true))))
    }

    @Test fun nrfLineFollowsTheProductCombo() {
        assertNull(NrfLine.of("flare"))           // a separate Nova Light isn't on this box's link
        assertNull(NrfLine.of("quasar"))
        assertNull(NrfLine.of(""))
        assertEquals("nova", NrfLine.of("supernova")) // always the SuperNova build (the Light build's pins differ)
    }

    @Test fun readsTheServerOffer() {
        val r = Release.parse("""{"update":{"id":4,"target":"android","version":1795000000,"label":"Nova OS","size":900,
            "sha256":"","url":"/api/updates/file/4","payload":{"offset":120,"size":700,"headers":["FILE_HASH=x","FILE_SIZE=700"]}}}""",
            "https://hardware.oceanlive.org")!!
        assertEquals("https://hardware.oceanlive.org/api/updates/file/4", r.url)
        assertEquals(120L, r.payloadOffset)
        assertEquals(listOf("FILE_HASH=x", "FILE_SIZE=700"), r.headers)
        assertNull(Release.parse("""{"update":null}""", ""))
    }
}
