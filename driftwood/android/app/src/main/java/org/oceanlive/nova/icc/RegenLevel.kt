package org.oceanlive.nova.icc

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.*

object RegenLevel {
    private const val PROP_REGEN = "557843914"
    private const val PROP_REGEN_FB = "557846549"

    const val OFF_LOW = 0
    const val NORMAL = 1
    const val HIGH = 2
    const val DISABLED = -1

    private fun prefs(ctx: Context): SharedPreferences = ctx.getSharedPreferences("regen", Context.MODE_PRIVATE)

    fun savedLevel(ctx: Context): Int = prefs(ctx).getInt("level", DISABLED)

    fun save(ctx: Context, level: Int) {
        prefs(ctx).edit().putInt("level", level).apply()
    }

    fun label(level: Int): String = when (level) {
        OFF_LOW -> "Off / Low"
        NORMAL -> "Normal"
        HIGH -> "High"
        else -> "Car default"
    }

    fun readCurrent(): Int? {
        val result = VhalBridge.sendNow("GETI $PROP_REGEN_FB")
        val reply = (result as? VhalBridge.Result.Ok)?.value ?: return null
        val parts = reply.split(" ")
        if (parts.size < 2 || parts[0] != "OK") return null
        return parts[1].toIntOrNull()
    }

    fun apply(level: Int) {
        if (level == DISABLED) return
        VhalBridge.sendNow("SETI $PROP_REGEN $level")
    }

    private var applyJob: Job? = null

    fun applyOnStart(ctx: Context) {
        val level = savedLevel(ctx)
        if (level == DISABLED) return
        applyJob?.cancel()
        applyJob = CoroutineScope(Dispatchers.IO).launch {
            repeat(6) {
                apply(level)
                delay(5000)
            }
        }
    }
}
