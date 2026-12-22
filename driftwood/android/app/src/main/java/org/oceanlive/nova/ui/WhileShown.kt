package org.oceanlive.nova.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CoroutineScope

/**
 * Runs [block] only while the screen is in front: cancelled at ON_STOP (another app, the screen off), started again at
 * the next ON_START. For every loop that polls: a plain LaunchedEffect with delay() keeps running behind other apps,
 * because only Compose's frames stop there. A change of [keys] restarts it, as with LaunchedEffect.
 */
@Composable
fun WhileShown(vararg keys: Any?, block: suspend CoroutineScope.() -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, *keys) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED, block) }
}

/**
 * How long a page that reads the car through the vehicle-data bridge waits for its next read: [ms], or half a minute
 * while the bridge isn't there (each try would only knock on a closed door).
 */
fun bridgeWait(ms: Long): Long = if (org.oceanlive.nova.icc.VhalBridge.availableCached() == false) 30_000L else ms
