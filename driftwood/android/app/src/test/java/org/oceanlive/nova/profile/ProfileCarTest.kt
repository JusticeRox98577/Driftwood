package org.oceanlive.nova.profile

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.CarProfileModel
import org.oceanlive.nova.icc.CarProfileModel.Climate
import org.oceanlive.nova.icc.CarProfileModel.Seat
import org.oceanlive.nova.icc.CarProfileModel.Vent
import org.oceanlive.nova.icc.PositionAxis
import org.oceanlive.nova.icc.StockClimate

/** The driver's climate and positions in their profile: on the account when it is linked, and back in another car. */
class ProfileCarTest {
    private val mine = CarProfileModel.Profile("c1", "Jane", fobSlot = 1, autoApply = true, climate = Climate(acStatus = 1, autoStatus = 1, fanLevel = 3, driverC = 21.5, passengerC = 20.0, airflow = 2,
        vents = StockClimate.Vent.entries.associateWith { Vent(4, 6) }), seat = Seat(30, 40, 50), autoSeatsOn = true, autoSeatsLevel = 2,
        mirrorAndWheel = PositionAxis.values().filter { it.group != org.oceanlive.nova.icc.PositionGroup.SEAT }.associateWith { 42 })
    private fun data(car: JSONObject?, t: Long) = ProfileData(mapOf("look" to JSONObject().put("theme", "Ember").put("_updated", 5L)) + if (car == null) emptyMap() else mapOf("car" to JSONObject(car.toString()).put("_updated", t)))

    @Test fun goesThereAndComesBack() {
        val s = ProfileCar.of(mine)
        assertEquals(setOf("climate", "seat", "positions"), s.keySet()); assertTrue("the server takes 4 KB", s.toString().toByteArray().size < 4096)
        for (w in listOf("fob", "auto\"", "aSeats", "Jane", "c1")) assertFalse(w, w in s.toString())
        // another car, with nothing of theirs yet
        val there = ProfileCar.into(s, null, "n1", "Jane"); assertEquals("n1", there.id); assertEquals(mine.climate, there.climate); assertEquals(mine.seat, there.seat); assertEquals(mine.mirrorAndWheel, there.mirrorAndWheel)
        assertEquals(null, there.fobSlot); assertFalse(there.autoApply); assertTrue(ProfileCar.same(s, ProfileCar.of(there)))
        // one that is there keeps its key and its heated seats
        val own = mine.copy(climate = Climate(fanLevel = 1), seat = Seat()); val got = ProfileCar.into(s, own, "x", "x"); assertEquals(mine, got)
        assertEquals("deleted", 0, ProfileCar.of(null).length()); assertTrue(ProfileCar.into(JSONObject(), mine, "x", "x").let { it.climate.isEmpty && it.seat.isEmpty && it.fobSlot == 1 })
    }

    @Test fun isSentAndMergedLikeTheRest() {
        val s = ProfileCar.of(mine); val kv = MapKv()
        val p = Profile("abcdef12", "Jane", version = 2, token = "t", email = "j@x", data = data(s, 10), phone = "AA:01", phoneName = "Pixel", climate = "c1")
        val body = ProfileWire.putBody(p).toString(); assertTrue("\"car\"" in body); for (w in listOf("AA:01", "Pixel")) assertFalse(w, w in body)
        assertTrue(ProfileCar.same(s, Profile.fromJson(p.toJson())!!.data.section("car")))
        // a setting that changes in the app leaves it alone
        kv.put(listOf(ProfileKeys.ALL.first { it.key == "theme" } to "Aurora")); assertTrue(ProfileCar.same(s, ProfileCodec.capture(p.data, kv, 20)!!.section("car")))
        // the newer one counts; a copy from a Driftwood that doesn't know it takes nothing away, and gets it again
        val other = ProfileCar.of(mine.copy(climate = Climate(fanLevel = 5)))
        assertTrue(ProfileCar.same(other, ProfileWire.mergeRemote(p.copy(dirty = true), RemoteProfile(3, 30, "Jane", 0, data(other, 30))).data.section("car")))
        assertTrue(ProfileCar.same(s, ProfileWire.mergeRemote(p.copy(dirty = true), RemoteProfile(3, 30, "Jane", 0, data(other, 3))).data.section("car")))
        for (v in listOf(0, 2)) ProfileWire.mergeRemote(p.copy(version = v), RemoteProfile(3, 30, "Jane", 0, data(null, 0), "")).let { assertTrue(ProfileCar.same(s, it.data.section("car"))); assertTrue("saved again", it.dirty) }
        // a new driver starts without, and a guest has none
        assertFalse("car" in ProfileMigration.newDriver("aaaaaa", "B", 0, p.data, 1).data.sections); assertTrue(Profile.guest(true).data.sections.isEmpty())
    }
}
