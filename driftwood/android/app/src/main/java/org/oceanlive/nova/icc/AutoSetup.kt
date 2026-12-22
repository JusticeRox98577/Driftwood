package org.oceanlive.nova.icc

import android.content.Context
import android.util.Log
import kotlin.concurrent.thread

/**
 * Sets a car up without the owner having to do anything (it runs with the start-up chores, 30 s after Nova opens):
 * the voice map apps need (eSpeak, from Nova's store, made the default), the floating Back/Home buttons, and music
 * access. Each item is done once and remembered, so anything the owner switches off later stays off (a voice whose
 * install screen was shown counts too: the owner may have declined it). The voice goes last: it can wait a long time
 * for Park. Making Nova
 * the home screen stays the owner's choice (the tour). Needs the car's own ADB; without it, it waits for next time.
 */
object AutoSetup {
    private const val TAG = "AutoSetup"
    private fun prefs(c: Context) = c.getSharedPreferences("autoSetup", Context.MODE_PRIVATE)

    /** Pure: which items still need doing, given what's done before and what's already on. */
    fun todo(done: Set<String>, on: Map<String, Boolean>): List<String> =
        ITEMS.filter { it !in done && on[it] != true }

    val ITEMS = listOf("backButton", "media", "voice")

    /** Pure: whether [item] is done for good after an attempt that ended with [err] (null: it worked). */
    fun finished(item: String, err: String?): Boolean = err == null || (item == "voice" && err == AppInstaller.OPENED)

    @Volatile private var running = false

    fun run(context: Context) {
        val app = context.applicationContext
        if (running) return
        running = true
        thread(name = "auto-setup", isDaemon = true) {
            try {
                val p = prefs(app)
                val done = ITEMS.filter { p.getBoolean(it, false) }.toSet()
                val on = mapOf(
                    "voice" to Setup.voiceInstalled(app),
                    "backButton" to Setup.backButtonOn(app),
                    "media" to Setup.mediaAccessOn(app),
                )
                // Already on (by the tour or the owner): remember it, so it's never redone.
                on.filterValues { it }.keys.forEach { p.edit().putBoolean(it, true).apply() }
                val todo = todo(done, on)
                if (todo.isEmpty() || !Setup.adbWorks()) return@thread
                for (item in todo) {
                    val err = runCatching {
                        when (item) {
                            "voice" -> Setup.installVoice(app) { Log.i(TAG, "voice: $it") }
                            "backButton" -> Setup.turnOnBackButton(app)
                            "media" -> Setup.turnOnMediaAccess(app)
                            else -> null
                        }
                    }.getOrElse { it.message ?: "failed" }
                    if (finished(item, err)) p.edit().putBoolean(item, true).apply() else Log.i(TAG, "$item: $err")
                }
                Grants.ensureVoice(app)   // the default voice, whichever free one is there
            } finally { running = false }
        }
    }
}
