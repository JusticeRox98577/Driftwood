package org.oceanlive.nova.profile

import org.json.JSONObject
import org.oceanlive.nova.icc.CarProfileModel

/**
 * What a driver saved of the car ([ProfileSections.CAR]), between their profile and the car's own list (icc/CarProfiles.kt): the
 * climate and the positions alone. The key, the automatic heated seats and the phone are this car's and never leave it. Pure.
 */
internal object ProfileCar {
    private val PARTS = listOf("climate", "seat", "positions")

    /** [p] as the profile carries it; empty: nothing saved. */
    fun of(p: CarProfileModel.Profile?): JSONObject = JSONObject().apply {
        val all = p?.let { CarProfileModel.toJson(it) } ?: return@apply
        for (k in PARTS) all.optJSONObject(k)?.takeIf { it.length() > 0 }?.let { put(k, it) }
    }

    /** What the account has ([section]) in this car's list: [own] with it, else a new one. */
    fun into(section: JSONObject, own: CarProfileModel.Profile?, newId: String, name: String): CarProfileModel.Profile {
        val base = own ?: CarProfileModel.Profile(newId, CarProfileModel.cleanName(name))
        val o = JSONObject().put("id", base.id).put("name", base.name)
        for (k in PARTS) section.optJSONObject(k)?.let { o.put(k, it) }
        val got = CarProfileModel.fromJson(o) ?: return base
        return base.copy(climate = got.climate, seat = got.seat, mirrorAndWheel = got.mirrorAndWheel)
    }

    fun same(a: JSONObject, b: JSONObject): Boolean = ProfileData.sameSection(a, b)
}
