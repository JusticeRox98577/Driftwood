package org.oceanlive.iccsim.core

/** The last [capacity] commands the bridge received, with their replies, for the control panel's log view. */
class CommandLog(private val capacity: Int = 300, private val clock: () -> Long = System::currentTimeMillis) {
    data class Entry(val atMs: Long, val command: String, val reply: String)

    private val entries = ArrayDeque<Entry>()
    @Volatile var total = 0L; private set

    @Synchronized fun add(command: String, reply: String) {
        entries.addLast(Entry(clock(), command.take(200), reply.take(200)))
        while (entries.size > capacity) entries.removeFirst()
        total++
    }

    @Synchronized fun snapshot(): List<Entry> = entries.toList()

    @Synchronized fun clear() { entries.clear() }
}
