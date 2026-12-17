package org.oceanlive.nova.icc

import android.content.Context
import java.util.zip.ZipFile

/**
 * Blocked features check: finds, without changing anything, where the ICC keeps its list of features that are
 * switched off and the car-coding values behind them. Fisker built adaptive cruise and switched it off through
 * car coding, with the ICC holding a list of blocked features (owners' reports, Dec 2026). This finds that
 * list on this car so it can be read before anything else is decided.
 *
 * Looks in: the configuration files and code strings of the car makers' apps on the ICC, system properties,
 * Android settings, file names under the system's config folders, and the vehicle HAL's properties.
 * Read-only: it lists and reads, it never sets a value, writes a file or sends anything to the car.
 * VINs are cut to their last 4 characters before the report leaves the car.
 */
object FeatureCheck {
    /** Packages whose files are searched. */
    private val VENDOR = Regex("fisker|tomtom|harman", RegexOption.IGNORE_CASE)

    /** Words that point at a feature list or car coding. */
    private val WORDS = Regex(
        "(?i)blocked_?feature|feature_?block|disabled_?feature|feature_?(list|flag|toggle|enable|config|mask|set)|" +
            "car_?coding|vehicle_?coding|variant_?cod|coding_?(value|data|string|byte)|vehicle_?config|vehicle_?variant|" +
            "adaptive_?cruise|\\bacc_?(enable|feature|available|config|variant|block)|highway_?(driving|assist)|\\bhda\\b"
    )

    /** Pure: whether a string from an app's files is worth reporting. */
    fun interesting(s: String): Boolean = WORDS.containsMatchIn(s)

    private val VIN = Regex("""\b([A-HJ-NPR-Z0-9]{13})([A-HJ-NPR-Z0-9]{4})\b""")

    /** Pure: VINs (17 characters, no I, O or Q, with at least one digit and letter) cut to "…" + their last 4. */
    fun redactVin(text: String): String = VIN.replace(text) { m ->
        val v = m.value
        if (v.any { it.isDigit() } && v.any { it.isLetter() }) "…" + m.groupValues[2] else v
    }

    /** ADB shell commands: properties, settings and config file names that mention features or coding. Only reads. */
    val commands: List<String> = listOf(
        "getprop | grep -iE 'feature|coding|variant|vehicle\\.config|acc|adas|cruise' | head -200",
        "for t in global system secure; do echo \"== settings \$t\"; settings list \$t | grep -iE 'feature|coding|variant|acc_|adas|cruise' | head -80; done",
        "find /vendor/etc /system/etc /odm/etc /product/etc /oem /data/vendor 2>/dev/null " +
            "\\( -iname '*feature*' -o -iname '*coding*' -o -iname '*variant*' -o -iname '*adas*' -o -iname '*vehicle*conf*' \\) | head -150",
        "lshal debug android.hardware.automotive.vehicle@2.0::IVehicle/default 2>&1 | grep -iE 'feature|coding|variant|config|adas|acc|cruise' | head -200",
        "dumpsys package com.tomtom.ivi.fisker.product.fiskerapp | grep -iE 'provider|authority|feature' | head -60",
    )

    /** Strings in the car makers' apps that mention features or coding, then the shell checks. */
    fun report(context: Context): String = redactVin(buildString {
        val pm = context.packageManager
        val apps = runCatching { pm.getInstalledApplications(0) }.getOrDefault(emptyList())
            .filter { VENDOR.containsMatchIn(it.packageName) }
        append("Packages searched: ").append(apps.joinToString { it.packageName }).append('\n')
        for (info in apps) {
            val files = listOfNotNull(info.sourceDir) + info.splitSourceDirs.orEmpty()
            for (path in files) runCatching {
                ZipFile(path).use { zip ->
                    val entries = zip.entries().toList()
                    append("\n== ").append(info.packageName).append(": ").append(path).append('\n')
                    for (e in entries) {
                        val n = e.name
                        if (e.isDirectory || e.size > 2_000_000) continue
                        val config = n.endsWith(".json") || n.endsWith(".conf") || n.endsWith(".properties") ||
                            n.endsWith(".yaml") || n.endsWith(".yml") || (n.endsWith(".xml") && n.startsWith("assets"))
                        if (config && interesting(n)) append("-- file ").append(n).append('\n')
                        if (!config) continue
                        val text = zip.getInputStream(e).use { String(it.readBytes(), Charsets.UTF_8) }
                        val hits = text.lineSequence().filter { interesting(it) }.take(60).toList()
                        if (hits.isNotEmpty()) {
                            append("-- ").append(n).append(" (").append(hits.size).append(" lines) --\n")
                            hits.forEach { append(it.trim().take(300)).append('\n') }
                        }
                    }
                    for (e in entries.filter { it.name.matches(Regex("classes\\d*\\.dex")) }) {
                        val bytes = zip.getInputStream(e).use { it.readBytes() }
                        val hits = Regex("[\\x20-\\x7e]{5,160}").findAll(String(bytes, Charsets.ISO_8859_1))
                            .map { it.value }.filter { interesting(it) }.distinct().take(300).toList()
                        if (hits.isNotEmpty()) {
                            append("-- strings in ").append(e.name).append(" (").append(hits.size).append(") --\n")
                            hits.forEach { append(it).append('\n') }
                        }
                    }
                }
            }.onFailure { append("Can't read ").append(path).append(": ").append(it.message).append('\n') }
        }
        for (c in commands) {
            append("\n$ ").append(c).append('\n')
            append(runCatching { LocalAdb.exec(c, 30_000) }.getOrElse { "(failed: ${it.message})" })
        }
    }.take(200_000))
}
