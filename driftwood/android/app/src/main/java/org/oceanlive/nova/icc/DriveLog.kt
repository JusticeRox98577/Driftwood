package org.oceanlive.nova.icc

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The last screen changes and what Nova did about each (Drive overlay, CoastPlay's window, Nova to the front), for
 * the Drive check page. Kept in a small file so it survives Nova restarting. Holds app and screen names only.
 */
object DriveLog {
    const val MAX = 120
    private val lines = ArrayDeque<String>()
    @Volatile private var file: File? = null
    private val stamp = SimpleDateFormat("HH:mm:ss", Locale.US)

    /** Last class name of the car's driving lock, and when it was seen (0 = never since install). */
    @Volatile var lockClass: String? = null; private set
    @Volatile var lockSeenAt = 0L; private set
    @Volatile var lastOverlayError: String? = null

    /** Reads what was kept, once. Any thread: the service and the floating buttons' one both ask for it at a start. */
    @Synchronized fun init(context: Context) {
        if (file != null) return
        val f = File(context.filesDir, "drive-log.txt")
        val old = runCatching { f.readLines() }.getOrDefault(emptyList())
        synchronized(lines) {                          // before what this run already said
            for (l in old.takeLast(MAX - lines.size).asReversed()) lines.addFirst(l)
        }
        file = f
        val p = context.getSharedPreferences("drive_log", Context.MODE_PRIVATE)
        lockClass = p.getString("lockClass", null); lockSeenAt = p.getLong("lockSeenAt", 0)
    }

    fun add(text: String) {
        synchronized(lines) {
            lines.addLast("${stamp.format(Date())} $text")      // in the lock: SimpleDateFormat isn't thread-safe
            while (lines.size > MAX) lines.removeFirst()
        }
        if (file == null || writeQueued.getAndSet(true)) return
        // one writer thread, in order; lines added within WRITE_DELAY_MS go out in the same write
        writer.schedule({
            writeQueued.set(false)
            val snapshot = synchronized(lines) { lines.joinToString("\n") }
            runCatching { file?.writeText(snapshot + "\n") }
        }, WRITE_DELAY_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
    }
    private const val WRITE_DELAY_MS = 500L
    private val writeQueued = java.util.concurrent.atomic.AtomicBoolean(false)
    private val writer = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "DriveLog").apply { isDaemon = true }
    }

    /** Pure: one line per start of the service: how long the car's screen has been up, and why it woke, as the car says it (its code, null: it doesn't). */
    fun startLine(upMs: Long, wakeReason: String?): String {
        val s = upMs / 1000
        return "service started, screen up ${if (s < 120) "${s}s" else if (s < 7200) "${s / 60}min" else "${s / 3600}h"}" +
            (wakeReason?.takeIf { it.isNotBlank() }?.let { ", wake reason ${it.trim()}" } ?: "")
    }

    fun lockSeen(context: Context, className: String) {
        lockClass = className; lockSeenAt = System.currentTimeMillis()
        context.getSharedPreferences("drive_log", Context.MODE_PRIVATE).edit()
            .putString("lockClass", className).putLong("lockSeenAt", lockSeenAt).apply()
    }

    fun recent(): List<String> = synchronized(lines) { lines.toList() }

    /** Pure: a short label for a window class (the part after the last dot). */
    fun short(className: String?): String = className?.substringAfterLast('.') ?: "?"
}
