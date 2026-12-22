package org.oceanlive.nova

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.oceanlive.nova.link.BootHello
import org.oceanlive.nova.link.Card
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.update.NrfLine
import org.oceanlive.nova.update.Policy
import org.oceanlive.nova.update.Release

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

    /** A supervisor update was cut off and the app has restarted since: only the bootloader's HELLO is there, no gear. */
    @Test fun aSupervisorWithoutFirmwareIsRepairedWithoutAGear() {
        val waiting = NovaState(linkUp = true, bootHello = hello(1, dev = false, valid = false))
        assertEquals("supervisor", Policy.next(setOf("card", "supervisor", "app"), waiting))
        assertNull(Policy.next(setOf("card", "app"), waiting))                                   // nothing else without Park
        assertNull(Policy.next(setOf("supervisor"), waiting.copy(linkUp = false)))
        assertNull(Policy.next(setOf("supervisor"), waiting.copy(bootHello = hello(1, false))))   // it has firmware: wait for the gear
        assertNull(Policy.next(setOf("supervisor"), waiting.copy(bootHello = hello(1, dev = true, valid = false))))
        assertNull(Policy.next(setOf("supervisor"), state(Gear.D).copy(bootHello = hello(1, dev = false, valid = false))))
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
