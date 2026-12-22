package org.oceanlive.nova.icc

/**
 * Remote diagnostics' in-app VHAL commands (icc/RemoteDiag.kt): the owner's bridge refuses writes from the shell, so
 * these run inside Driftwood, under exactly the same rules as the Set button (VhalBridge.writeProp: settable head-unit
 * commands only, Park only, never Demo) and the same reads as the Car data list, without the private ones
 * ([VhalPrivate]). "set" works only while the owner also allows changes (Developer options, off by default).
 *
 *   nova-vhal get NAME[,NAME…]              reads each property
 *   nova-vhal set NAME=VALUE[,NAME=VALUE…]  writes them in order (paced by the bridge), stopping at the first refusal
 *   nova-vhal wait MS                       waits (at most 10 s)
 *   nova-vhal log                           Fisker's own property writes since the command started (from logcat)
 * Steps chain with ';', e.g. "nova-vhal set A=1,B=1; wait 1500; get C; log". A set step that fails in any way, or a
 * step that can't be read, ends the chain.
 *
 * NAME is a VhalProps name, with or without the FISKER_ prefix.
 */
object VhalRemote {
    const val COMMAND = "nova-vhal"
    const val READ_ONLY = "refused: remote changes are off on this car (Developer options, Remote diagnostics)"

    /** Pure: [name] as a VhalProps entry, or null. */
    fun prop(name: String): VhalProps.Prop? {
        val n = name.trim().uppercase()
        return VhalProps.byName[n] ?: VhalProps.byName["FISKER_$n"]
    }

    /** Pure: the parsed command ("get"/"set" and its items), or null when it isn't one. */
    fun parse(cmd: String): Pair<String, List<Pair<String, String?>>>? {
        val rest = cmd.trim().removePrefix(COMMAND).trim()
        val verb = rest.substringBefore(' ').lowercase()
        val args = rest.substringAfter(' ', "").split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (args.isEmpty()) return null
        return when (verb) {
            "get" -> verb to args.map { it to null }
            "set" -> if (args.all { '=' in it }) verb to args.map { it.substringBefore('=').trim() to it.substringAfter('=').trim() } else null
            else -> null
        }
    }

    /** Pure: the logcat command for Fisker's property writes since [sinceMs] (wall clock). */
    fun logCommand(sinceMs: Long): String {
        val t = java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date(sinceMs))
        return "logcat -d -T '$t' | grep -E 'setGlobalProperty|VhalBridge' | tail -40"
    }

    /**
     * Runs [cmd] (off the main thread): steps separated by ';' (get, set, wait, log), and returns the text for the
     * remote result. [log] runs a shell command (the log step only reads logcat). [maySet]: the owner allows changes.
     */
    fun run(cmd: String, read: (VhalProps.Prop) -> VhalBridge.Result = { VhalBridge.read(it) },
            write: (VhalProps.Prop, String) -> VhalBridge.Result = { p, v -> VhalBridge.writeProp(p, v) },
            log: (String) -> String = { "" }, sleep: (Long) -> Unit = { Thread.sleep(it) },
            now: () -> Long = { System.currentTimeMillis() }, maySet: Boolean = false): String {
        val started = now()
        val steps = cmd.trim().removePrefix(COMMAND).split(';').map { it.trim() }.filter { it.isNotEmpty() }
        return buildString {
            for (step in steps) {
                when {
                    step.startsWith("wait") -> {
                        val ms = step.removePrefix("wait").trim().toLongOrNull()?.coerceIn(0, 10_000) ?: 1_000
                        sleep(ms); append("(waited ").append(ms).append(" ms)\n")
                    }
                    step == "log" -> append("--- log ---\n").append(log(logCommand(started - 1_000)).trim()).append('\n')
                    else -> {
                        val (out, ok) = runStep("$COMMAND $step", read, write, maySet)
                        append(out)
                        if (!ok) break
                    }
                }
            }
        }
    }

    /** One get or set step: its text, and whether the chain may go on. */
    private fun runStep(cmd: String, read: (VhalProps.Prop) -> VhalBridge.Result,
                        write: (VhalProps.Prop, String) -> VhalBridge.Result, maySet: Boolean): Pair<String, Boolean> {
        val (verb, items) = parse(cmd) ?: return "usage: $COMMAND get NAME[,NAME] | set NAME=VALUE[,NAME=VALUE] | wait MS | log\n" to false
        if (verb == "set" && !maySet) return "$READ_ONLY\n" to false
        var ok = true
        val text = buildString {
            for ((name, value) in items) {
                val p = prop(name)
                if (p == null) { append(name).append(": not in VhalProps\n"); if (verb == "set") { ok = false; break } else continue }
                if (verb == "get") append(p.name).append(" = ").append(if (VhalPrivate.hidden(p.name)) VhalPrivate.HIDDEN else read(p).text()).append('\n')
                else {
                    val r = write(p, value!!)
                    append(p.name).append(" <- ").append(value).append(": ").append(r.text()).append('\n')
                    if (r is VhalBridge.Result.Err) { ok = false; break }
                }
            }
        }
        return text to ok
    }
}
