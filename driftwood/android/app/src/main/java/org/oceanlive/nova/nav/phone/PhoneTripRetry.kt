package org.oceanlive.nova.nav.phone

import org.oceanlive.nova.nav.NavApi
import java.io.IOException

/**
 * A trip from the phone whose route couldn't be planned: the car has already claimed it, so no poll brings it again.
 * Whether another try can help, and when it comes. Pure.
 */
object PhoneTripRetry {
    /** The gateway's answers that stay the same however often it's asked. */
    private val FINAL = setOf("no_route", "route_rejected", "not_found", "bad_request", "too_big", "not_enabled")
    /** The waits before each new try; after the last one the trip is given up (about 10 minutes with a connection). */
    private val WAITS_S = longArrayOf(10, 20, 30, 60, 60, 60, 60, 60, 60, 60, 60, 60)

    /** No connection, or a gateway that is busy or in trouble: yes. No route there, or not signed in: no. */
    fun canHelp(e: IOException): Boolean = e !is NavApi.NavError || (!e.signIn && e.code !in FINAL)

    /** The wait before the next try after [tried] tries, or null to give up. */
    fun waitMs(tried: Int): Long? = WAITS_S.getOrNull(tried)?.times(1000)
}
