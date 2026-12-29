package org.oceanlive.nova.ui

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.BuildConfig
import org.oceanlive.nova.Platform
import org.oceanlive.nova.icc.LocalAdb

internal object CoastPlayWindowSetting {
    private const val FREEFORM = "enable_freeform_support"
    private const val KEY = "enabled"
    private fun prefs(c: Context) = c.getSharedPreferences("coastplay_window", Context.MODE_PRIVATE)
    fun eligible(sdk: Int, icc: Boolean, build: String) = sdk == 27 && icc &&
        (build == "iccPublic" || build == "iccTester" || build == "iccLocal")
    fun supported(c: Context) = eligible(Build.VERSION.SDK_INT, Platform.isIcc(c), BuildConfig.BUILD_TYPE)
    fun defaultOn(build: String) = build == "iccLocal"

    fun saved(c: Context) = prefs(c).getBoolean(KEY, defaultOn(BuildConfig.BUILD_TYPE))
    fun freeform(c: Context) = Build.VERSION.SDK_INT == 27 &&
        Settings.Global.getInt(c.contentResolver, FREEFORM, 0) == 1

    // Window transparency is chosen before setContent. Keep the host, overlay
    // and every theme on the same mode until the process next starts.
    private var startup: Boolean? = null
    val running get() = startup == true
    fun active(c: Context) = startup ?: (supported(c) && saved(c) && freeform(c)).also { startup = it }

    suspend fun save(c: Context, on: Boolean): String? = withContext(Dispatchers.IO) {
        if (!supported(c) || !canChange()) return@withContext "Park and close the camera first."
        if (on && !freeform(c)) {
            // Android reads this at boot. Never disable a shared system feature
            // when the owner turns off only Driftwood's use of it.
            try {
                LocalAdb.exec("settings put global $FREEFORM 1", timeoutMs = 3000, waitMs = 300, retry = false)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { return@withContext "Check ADB on this car and try again." }
            if (!freeform(c)) return@withContext "Android did not enable freeform windows."
        }
        if (!prefs(c).edit().putBoolean(KEY, on).commit()) "Couldn't save the setting." else null
    }

    fun canChange() = if (HomeProjection.emulator) OreoPanel.entry() != OreoPanel.Entry.BLOCKED else OreoPanel.parked()
}

@Composable
internal fun CoastPlayWindowTools(context: Context) {
    val setting = CoastPlayWindowSetting
    if (!setting.supported(context)) return
    Group("CoastPlay window") {
        val scope = rememberCoroutineScope()
        var on by remember { mutableStateOf(setting.saved(context)) }
        var busy by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        SettingSwitch("Show CoastPlay above Driftwood", "Experimental · Android 8.1", on, { want ->
            if (!busy) {
                busy = true
                scope.launch {
                    try {
                        error = setting.save(context.applicationContext, want)
                        on = setting.saved(context)
                    } finally { busy = false }
                }
            }
        }, enabled = !busy)
        Text("In Park, turn this on to enable Android freeform windows via local ADB. Restart the center screen to apply changes. Turning this off leaves Android freeform enabled for other apps.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary)
        val status = error ?: when {
            busy -> "Saving…"
            on && !setting.freeform(context) -> "Freeform is off. Switch this off and on again to retry."
            on != setting.active(context) -> "Restart the center screen to apply."
            on -> "Choose Open CoastPlay here on Home."
            else -> null
        }
        if (status != null) Text(status, color = if (error == null) NovaColors.Muted else NovaColors.Warn, fontSize = NovaType.Secondary)
    }
}
