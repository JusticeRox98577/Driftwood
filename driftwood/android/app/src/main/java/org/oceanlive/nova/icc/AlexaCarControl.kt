package org.oceanlive.nova.icc

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import org.json.JSONObject
import java.util.UUID

/**
 * Car controls through Fisker's own Alexa car-control handler, the way "Alexa, open California Mode" works.
 * Fisker's app (FiskerHome) takes Alexa's car-control messages as broadcasts to its AacsMessageReceiver; Nova
 * sends the same messages. Fisker's software still decides and acts, with all its own checks; Nova sends nothing
 * on the car's wiring itself.
 *
 * The controls Fisker offers (its assets/config/aacs_customcarcontrol_config.json):
 *   default.california_mode  power (all windows down / up)
 *   default.air_recirculation, default.car  toggle "recirculate"
 *   default.light  power + range "brightness" 1..10 (ambient light)
 *   default.passenger_seat  range "passenger" 1..4
 */
object AlexaCarControl {
    const val FISKER = "com.tomtom.ivi.fisker.product.fiskerapp"
    const val RECEIVER = "com.tomtom.ivi.platform.alexa.plugin.service.alexa.handlers.AacsMessageReceiver"
    private const val AASB = "com.amazon.aacs.aasb."

    /** Pure: the AASB message Alexa's client would send. */
    fun message(action: String, payload: JSONObject): String = JSONObject()
        .put("header", JSONObject()
            .put("version", "4.0").put("messageType", "Publish").put("id", UUID.randomUUID().toString())
            .put("messageDescription", JSONObject().put("topic", "CarControl").put("action", action)))
        .put("payload", payload).toString()

    fun power(endpoint: String, on: Boolean) = JSONObject().put("controllerType", "POWER").put("endpointId", endpoint).put("turnOn", on)
    fun toggle(endpoint: String, id: String, on: Boolean) =
        JSONObject().put("controllerType", "TOGGLE").put("endpointId", endpoint).put("controllerId", id).put("turnOn", on)
    fun range(endpoint: String, id: String, value: Double) =
        JSONObject().put("controllerType", "RANGE").put("endpointId", endpoint).put("controllerId", id).put("value", value)
    fun adjust(endpoint: String, id: String, delta: Double) =
        JSONObject().put("controllerType", "RANGE").put("endpointId", endpoint).put("controllerId", id).put("delta", delta)

    /** Sends one message to Fisker's handler (the way Alexa's client delivers it: a "payload" bundle holding "message"). */
    fun send(context: Context, action: String, payload: JSONObject): String {
        val json = message(action, payload)
        val i = Intent(AASB + action).addCategory(AASB + "CarControl")
            .setComponent(ComponentName(FISKER, RECEIVER))
            .putExtra("payload", Bundle().apply { putString("message", json) })
            .putExtra("message", json)
        return runCatching { context.sendBroadcast(i); "Sent $action ${payload.optString("endpointId")}" }
            .getOrElse { "Couldn't send: ${it.message}" }
    }

    fun californiaMode(c: Context, on: Boolean) = send(c, "SetControllerValue", power("default.california_mode", on))
    fun recirculate(c: Context, on: Boolean) = send(c, "SetControllerValue", toggle("default.air_recirculation", "recirculate", on))
    fun ambient(c: Context, on: Boolean) = send(c, "SetControllerValue", power("default.light", on))
    fun ambientBrightness(c: Context, level: Int) = send(c, "SetControllerValue", range("default.light", "brightness", level.coerceIn(1, 10).toDouble()))
    fun passengerSeat(c: Context, level: Int) = send(c, "SetControllerValue", range("default.passenger_seat", "passenger", level.coerceIn(1, 4).toDouble()))
    // Experimental: climate endpoints that are only in Fisker's Alexa test files; its handler may still act on them.
    fun climate(c: Context, zone: String, on: Boolean) = send(c, "SetControllerValue", power("$zone.climate", on))
    fun temperature(c: Context, zone: String, celsius: Double) = send(c, "SetControllerValue", range("$zone.heater", "temperature", celsius))
    fun temperatureStep(c: Context, zone: String, delta: Double) = send(c, "AdjustControllerValue", adjust("$zone.heater", "temperature", delta))

    fun passengerSeatStep(c: Context, delta: Int) = send(c, "AdjustControllerValue", adjust("default.passenger_seat", "passenger", delta.toDouble()))
}
