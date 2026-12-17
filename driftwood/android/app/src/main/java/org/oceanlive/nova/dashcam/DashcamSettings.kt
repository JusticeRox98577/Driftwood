package org.oceanlive.nova.dashcam

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The dashcam's settings (one prefs file) and its live status for the Settings screen. */
object DashcamSettings {
    const val PREFS = "dashcam"
    private const val ENABLED = "enabled"
    private const val CLIP_MIN = "clipMinutes"
    private const val CAMERA = "camera"
    private const val LOOP_GB = "loopGb"

    private const val STORAGE = "storage"
    private const val LOOP_GB_INTERNAL = "loopGbInternal"

    /** Where clips go: the car's own storage (the default for now) or a USB stick ([DashcamStore]). */
    enum class Storage { INTERNAL, USB }

    /** Space the loop may use on the stick, and what it always leaves free. */
    val LOOP_GB_CHOICES = listOf(4, 8, 16, 32, 64)
    const val DEFAULT_LOOP_GB = 8
    const val RESERVE_BYTES = 500L * 1024 * 1024

    /**
     * The car's own storage is shared with Fisker's software and maps, so the loop stays small and always leaves
     * [INTERNAL_RESERVE_BYTES] free (the owner's car had about 8 GB free of 17).
     */
    val INTERNAL_LOOP_GB_CHOICES = listOf(1, 2, 3, 4)
    const val DEFAULT_INTERNAL_LOOP_GB = 2
    const val INTERNAL_RESERVE_BYTES = 3L * 1024 * 1024 * 1024
    /** Saved clips on the car's own storage stop at this; copy them off (adb pull) and delete them in Settings. */
    const val INTERNAL_SAVED_MAX_BYTES = 2L * 1024 * 1024 * 1024

    /** How far back "Save" reaches: the current clip and the one before cover at least this. */
    const val SAVE_WINDOW_MS = 60_000L

    private fun p(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** On only while Developer mode is on too: the dashcam is a test feature until it's proven on a car. */
    fun enabled(c: Context) = p(c).getBoolean(ENABLED, false) &&
        c.applicationContext.getSharedPreferences("nova", Context.MODE_PRIVATE).getBoolean("devMode", false)
    fun setEnabled(c: Context, on: Boolean) = p(c).edit().putBoolean(ENABLED, on).apply()

    fun clipMinutes(c: Context) = p(c).getInt(CLIP_MIN, DashcamPlan.DEFAULT_CLIP_MINUTES)
        .takeIf { it in DashcamPlan.CLIP_MINUTES } ?: DashcamPlan.DEFAULT_CLIP_MINUTES
    fun setClipMinutes(c: Context, m: Int) = p(c).edit().putInt(CLIP_MIN, m).apply()

    fun camera(c: Context): String? = p(c).getString(CAMERA, null)
    fun setCamera(c: Context, id: String?) = p(c).edit().putString(CAMERA, id).apply()

    fun storage(c: Context): Storage = if (p(c).getString(STORAGE, null) == Storage.USB.name) Storage.USB else Storage.INTERNAL
    fun setStorage(c: Context, s: Storage) = p(c).edit().putString(STORAGE, s.name).apply()

    /** The loop's budget and reserve for the storage in use. */
    fun loopGbChoices(c: Context) = if (storage(c) == Storage.INTERNAL) INTERNAL_LOOP_GB_CHOICES else LOOP_GB_CHOICES
    fun loopGb(c: Context): Int = if (storage(c) == Storage.INTERNAL)
        p(c).getInt(LOOP_GB_INTERNAL, DEFAULT_INTERNAL_LOOP_GB).takeIf { it in INTERNAL_LOOP_GB_CHOICES } ?: DEFAULT_INTERNAL_LOOP_GB
    else p(c).getInt(LOOP_GB, DEFAULT_LOOP_GB)
    fun setLoopGb(c: Context, gb: Int) =
        p(c).edit().putInt(if (storage(c) == Storage.INTERNAL) LOOP_GB_INTERNAL else LOOP_GB, gb).apply()
    fun reserveBytes(c: Context) = if (storage(c) == Storage.INTERNAL) INTERNAL_RESERVE_BYTES else RESERVE_BYTES

    /** What the recorder is doing, shown in Settings ("Recording to NOVA_…", "Choose a USB stick first", …). */
    private val _status = MutableStateFlow("Off")
    val status: StateFlow<String> = _status.asStateFlow()
    fun setStatus(s: String) { _status.value = s }
}
