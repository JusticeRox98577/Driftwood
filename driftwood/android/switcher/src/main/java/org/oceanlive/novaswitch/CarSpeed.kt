package org.oceanlive.novaswitch

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log

/**
 * Is the car known to be moving? Through the Car API (android.car, by reflection, the same way Nova's icc/HeadUnit.kt
 * reads it): the speed sensor only. The Car API's gear is not used: on this car it reads 0 or the last gear while
 * standing in Park (see HeadUnit.gearOf), so it can't tell Park apart from Drive; Nova trusts the car's log for that,
 * which needs ADB, and Nova Switch has no ADB. So test Nova starts the switch only in Park (its own gear check), and
 * this is the helper's own last check: never ask for anything, and never bring the screen back, while the car moves.
 * Unknown (no Car API, no permission, no reading yet) counts as "not known to be moving".
 */
object CarSpeed {
    private const val SPEED = 2      // CarSensorManager SENSOR_TYPE_CAR_SPEED, float m/s
    @Volatile private var car: Any? = null
    @Volatile private var sensors: Any? = null

    /** Starts the connection once (the first answer comes a moment later). */
    fun connect(c: Context) {
        if (car != null) return
        runCatching {
            val cls = Class.forName("android.car.Car")
            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    sensors = runCatching { cls.getMethod("getCarManager", String::class.java).invoke(car, "sensor") }.getOrNull()
                }
                override fun onServiceDisconnected(name: ComponentName?) { sensors = null }
            }
            car = cls.getMethod("createCar", Context::class.java, ServiceConnection::class.java).invoke(null, c.applicationContext, conn)
            cls.getMethod("connect").invoke(car)
        }.onFailure { car = null; Log.i("NovaSwitch", "no Car API: ${it.javaClass.simpleName}") }
    }

    /** Speed in m/s, or null when not known. */
    fun speed(): Float? {
        val s = sensors ?: return null
        return runCatching {
            val e = s.javaClass.methods.first { it.name == "getLatestSensorEvent" }.invoke(s, SPEED) ?: return null
            (e.javaClass.getField("floatValues").get(e) as FloatArray).firstOrNull()
        }.getOrNull()
    }

    /** True only when the car is known to be moving (over 0.5 m/s, as Nova's HeadUnit counts it). */
    fun moving(c: Context): Boolean { connect(c); return (speed() ?: 0f) > 0.5f }
}
