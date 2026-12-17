package org.oceanlive.nova.icc

import org.oceanlive.nova.nav.guide.ClusterTurn

/**
 * The ICC cluster proxy's navigation event (docs/icc-cluster-nav.md §1): the interoperability constants, and the
 * event's values as plain typed data.
 * Pure: the Android Bundle is built from [Value]s by the transport ([IccClusterNav]), so tests check keys and types.
 */
object ClusterEvent {
    /** The system Binder service the Harman cluster renderer registers. */
    const val SERVICE = "clusterproxyservice"
    const val INTERFACE = "com.harman.car.cluster.IClusterProxyInterface"
    /** sendEvent(int, Bundle). The only transaction Nova ever makes (1 to 3 register listeners or post notices). */
    const val TX_SEND_EVENT = 4
    /** Vendor navigation event; the only event type Nova sends. */
    const val EVENT_NAVIGATION = 1026

    const val KEY_ROUTE_STATE = "navRouteState"
    /** (sic) The receiver's own spelling. */
    const val KEY_TURN = "navTrunEvent"
    const val KEY_DISTANCE = "navDistanceNextTurn"
    const val KEY_UNIT = "navDistanceNextTurnUnit"
    const val KEY_ROAD = "navRoadName"
    const val KEY_EXIT = "navExitInfo"

    const val ROUTE_ACTIVE: Byte = 1
    const val ROUTE_INACTIVE: Byte = 0

    /** A value as the receiver reads it: a byte (Bundle.putByte) or a String (putString). Nothing else is ever sent. */
    sealed class Value {
        data class B(val v: Byte) : Value()
        data class S(val v: String) : Value()
    }

    /** Every update is the full snapshot (a missing key reverts to the receiver's default). */
    fun snapshot(t: ClusterTurn): LinkedHashMap<String, Value> = linkedMapOf<String, Value>(
        KEY_ROUTE_STATE to Value.B(ROUTE_ACTIVE),
        KEY_TURN to Value.B(t.code),
        KEY_DISTANCE to Value.S(t.distance),
        KEY_UNIT to Value.B(t.unit),
        KEY_ROAD to Value.S(t.road),
    ).apply { t.exit?.takeIf { it.isNotEmpty() }?.let { put(KEY_EXIT, Value.S(it)) } }

    /** The clear: route state 0 only. */
    fun clear(): LinkedHashMap<String, Value> = linkedMapOf(KEY_ROUTE_STATE to Value.B(ROUTE_INACTIVE))
}
