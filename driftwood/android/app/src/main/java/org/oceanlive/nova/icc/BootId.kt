package org.oceanlive.nova.icc

import android.os.SystemClock

/**
 * This start of Android (the car's screen): the kernel's boot id, for what may run once per car start. Never the wall
 * clock minus the time since boot: the car's clock is often set by the network some time after it started.
 */
internal object BootId {
    val now: String by lazy {
        runCatching { java.io.File("/proc/sys/kernel/random/boot_id").readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: ((System.currentTimeMillis() - SystemClock.elapsedRealtime()) / 60_000).toString()
    }
}
