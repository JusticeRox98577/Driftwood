package org.oceanlive.nova.route

import org.oceanlive.nova.charge.Charger
import org.oceanlive.nova.charge.LatLon
import org.oceanlive.nova.charge.Plug

/** Small recorded and synthetic replies for the route tests. */
object RouteTestData {
    /** A real Valhalla reply (Chicago Loop, 1.9 km), maneuvers trimmed to the fields Nova reads. */
    val VALHALLA = """{"trip":{"locations":[{"type":"break","lat":41.8781,"lon":-87.6298,"original_index":0},{"type":"break","lat":41.865,"lon":-87.624,"side_of_street":"left","original_index":1}],"legs":[{"maneuvers":[{"type":1,"time":0.929,"length":0.008,"begin_shape_index":0,"end_shape_index":1},{"type":10,"time":57.984,"length":0.442,"begin_shape_index":1,"end_shape_index":21},{"type":10,"time":176.541,"length":1.477,"begin_shape_index":21,"end_shape_index":81},{"type":6,"time":0.0,"length":0.0,"begin_shape_index":81,"end_shape_index":81}],"elevation_interval":1000.0,"elevation":[181.0,181.0,181.0],"summary":{"has_time_restrictions":false,"has_toll":false,"has_highway":false,"has_ferry":false,"min_lat":41.864998,"min_lon":-87.629773,"max_lat":41.878294,"max_lon":-87.624099,"time":235.455,"length":1.927,"cost":549.532},"shape":"id`{nAt{ncfDqCBGqN?yDAiB?mDCsEM_YEaPMo_@C{FUuHY}Hg@id@[_j@GoHEgHWid@GiEYwi@?{@?{FfEGlu@]hKM|@AhDKng@]zAAfZ]t@?`G@`FBpQKxJGr[OxDErFErDCli@i@~SKtBA|@?zDClC@bcAs@pAAdDK`DDxd@Y|^WdDCbDEbPMxFEvj@c@hECbD@zVFzE?tRFl@@~J?nKKpD?jO@xA?lA?pCArEgBnDEp@?tPMvKMtHIlAAl]_@fNEzCCpBAhNIz]Q"}],"summary":{"has_time_restrictions":false,"has_toll":false,"has_highway":false,"has_ferry":false,"min_lat":41.864998,"min_lon":-87.629773,"max_lat":41.878294,"max_lon":-87.624099,"time":235.455,"length":1.927,"cost":549.532},"status_message":"Found route between points","status":0,"units":"kilometers","language":"en-US"}}"""

    const val VALHALLA_TOO_FAR = """{"error_code":154,"error":"Path distance exceeds the max distance limit: 1500000 meters","status_code":400,"status":"Bad Request"}"""
    const val VALHALLA_NO_PATH = """{"error_code":442,"error":"No path could be found for input","status_code":400,"status":"Bad Request"}"""

    /** A real Nominatim jsonv2 reply (two results, trimmed). */
    const val NOMINATIM = """[{"place_id":371322179,"osm_type":"relation","osm_id":135028,"lat":"42.2917070","lon":"-85.5872286","category":"boundary","type":"administrative","name":"Kalamazoo","display_name":"Kalamazoo, Kalamazoo County, Michigan, United States"},{"place_id":371459700,"lat":"42.2494968","lon":"-85.5372797","name":"","display_name":"Kalamazoo County, Michigan, United States"}]"""

    /** A real Open-Meteo forecast reply for two points. */
    const val FORECAST = """[{"latitude":41.879498,"longitude":-87.64974,"utc_offset_seconds":0,"timezone":"GMT","elevation":265.0,"hourly":{"time":[1797148800,1797152400],"temperature_2m":[3.2,2.5],"wind_speed_10m":[21.3,16.9],"wind_direction_10m":[278,277]}},{"latitude":42.296413,"longitude":-85.61013,"elevation":244.0,"location_id":1,"hourly":{"time":[1797148800,1797152400],"temperature_2m":[7.8,7.2],"wind_speed_10m":[26.3,22.0],"wind_direction_10m":[235,259]}}]"""

    const val ELEVATION = """{"elevation":[265.0, 244.0]}"""

    /** A straight road east along 45 N: [km] long, a point every km, [kmh] everywhere, climbing [climbM] in total. */
    fun straightRoute(km: Int, kmh: Float = 100f, climbM: Float = 0f): RawRoute {
        val dLon = 1.0 / (111.195 * Math.cos(Math.toRadians(45.0)))
        val pts = List(km + 1) { LatLon(45.0, 5.0 + it * dLon) }
        val elev = FloatArray(km + 1) { 200f + climbM * it / km }
        return RawRoute(pts, FloatArray(km) { kmh }, elev, 1.0, 0.0, 0.0, "test")
    }

    fun profile(km: Int, kmh: Float = 100f, climbM: Float = 0f) = ProfileBuilder.build(straightRoute(km, kmh, climbM))

    /** A charger [offKm] north of the straight road at [km]. */
    fun chargerAt(km: Double, kw: Double? = 150.0, offKm: Double = 0.3, id: String = "c$km", plugs: List<Plug> = listOf(Plug.CCS)): Charger {
        val dLon = 1.0 / (111.195 * Math.cos(Math.toRadians(45.0)))
        return Charger(id, 45.0 + offKm / 111.195, 5.0 + km * dLon, "Charger at $km", maxKw = kw, plugs = plugs)
    }
}
