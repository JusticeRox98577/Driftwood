package org.oceanlive.nova.icc

import android.content.Context
import java.util.zip.ZipFile

/**
 * Reads, without changing anything, how Fisker's app describes the car controls it offers Alexa (the
 * "CarControl" endpoints: climate, fan, seat heat, ...). Fisker's app receives Alexa's car-control messages
 * as ordinary broadcasts, so Nova can send the same ones; this finds the names those messages must use.
 * The app's file is readable by any app (system apps' files are).
 */
object FiskerCarControl {
    const val FISKER = "com.tomtom.ivi.fisker.product.fiskerapp"
    private val KEYS = listOf("endpointId", "CarControl", "controllerId", "capabilities", "climate", "hvac", "fan", "defrost",
        "temperature", "seat", "heater", "assets.", "Alexa.Automotive")

    /** A report of every place in the app's files that mentions car control (JSON configs, and strings in the code). */
    fun report(context: Context): String = buildString {
        val info = runCatching { context.packageManager.getApplicationInfo(FISKER, 0) }.getOrNull()
            ?: return "Fisker's app not found"
        val files = listOfNotNull(info.sourceDir) + info.splitSourceDirs.orEmpty()
        append("Files: ").append(files.joinToString()).append('\n')
        for (path in files) runCatching {
            ZipFile(path).use { zip ->
                val entries = zip.entries().toList()
                append("== ").append(path).append(" (").append(entries.size).append(" entries)\n")
                // configuration files that mention car control
                for (e in entries) {
                    val n = e.name
                    if (e.isDirectory || e.size > 2_000_000) continue
                    if (!(n.endsWith(".json") || n.endsWith(".xml") && n.startsWith("assets") || n.startsWith("res/raw") || n.endsWith(".conf"))) continue
                    val text = zip.getInputStream(e).use { String(it.readBytes(), Charsets.UTF_8) }
                    if (KEYS.take(3).any { it in text }) append("-- ").append(n).append(" --\n").append(text.take(12000)).append('\n')
                }
                // strings in the code near car control
                for (e in entries.filter { it.name.matches(Regex("classes\\d*\\.dex")) }) {
                    val bytes = zip.getInputStream(e).use { it.readBytes() }
                    val strings = Regex("[\\x20-\\x7e]{6,160}").findAll(String(bytes, Charsets.ISO_8859_1)).map { it.value }
                    val hits = strings.filter { s -> KEYS.any { s.contains(it, ignoreCase = true) } &&
                        (s.contains("endpoint", true) || s.contains("controller", true) || s.contains("CarControl") ||
                         s.contains("Automotive") || s.contains("climate", true) || s.contains("default.", true)) }
                        .distinct().take(400).toList()
                    append("-- strings in ").append(e.name).append(" (").append(hits.size).append(") --\n")
                    hits.forEach { append(it).append('\n') }
                }
            }
        }.onFailure { append("Can't read ").append(path).append(": ").append(it.message).append('\n') }
        // whether the receiver asks senders for a permission
        append("\n").append(runCatching {
            LocalAdb.exec("dumpsys package $FISKER | grep -B2 -A4 'AacsMessageReceiver' | grep -iE 'permission|exported|AacsMessageReceiver' | head -20", 20_000)
        }.getOrElse { "dumpsys: ${it.message}" })
    }.take(120_000)
}
