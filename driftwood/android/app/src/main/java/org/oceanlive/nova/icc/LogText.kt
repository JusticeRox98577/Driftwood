package org.oceanlive.nova.icc

/**
 * The car's log as text, cut into lines where logcat ends them: at a newline and nowhere else. An app may put a lone
 * carriage return into what it logs, and readLine(), forEachLine, useLines, lines() and lineSequence() all end a line there
 * too: what follows would then read as a line of its own, with the time, tag and writer that app made up. So whatever goes
 * by a line's writer (the gear, icc/HeadUnit.kt; the car's keys, icc/CarKeyLog.kt) reads the log through here only.
 */
object LogText {
    /** Longer than any line logcat writes (logd keeps about 4,000 bytes of a message). */
    private const val LONGEST = 8_192

    /** Pure: [text]'s lines. The carriage return that ends one (the car's ADB may send both) is not part of it. */
    fun lines(text: String): List<String> = text.split('\n').map { it.trimEnd('\r') }

    /** Pure: whether nothing inside [line] could pass for the end of one. */
    fun whole(line: String): Boolean = '\r' !in line

    /** The lines of a stream that comes in pieces. */
    class Cutter {
        private val part = StringBuilder()
        /** In the middle of a line that got too long: the rest of it is nothing either. */
        private var tooLong = false

        /** A new stream: half a line of the last one is nothing. */
        fun fresh() { part.setLength(0); tooLong = false }

        fun add(piece: String, line: (String) -> Unit) {
            var from = 0
            while (true) {
                val end = piece.indexOf('\n', from)
                if (end < 0) break
                if (tooLong) tooLong = false
                else { part.append(piece, from, end); val l = part.toString().trimEnd('\r'); part.setLength(0); line(l) }
                from = end + 1
            }
            if (!tooLong) part.append(piece, from, piece.length)
            if (part.length > LONGEST) { part.setLength(0); tooLong = true }
        }
    }

    /** Hands on what [input] gives, as it comes, until it ends. Blocking. */
    fun pieces(input: java.io.InputStream, on: (String) -> Unit) {
        val r = input.reader(); val buf = CharArray(4_096)
        while (true) { val n = r.read(buf); if (n < 0) return; if (n > 0) on(String(buf, 0, n)) }
    }

    /** Hands on [input]'s lines, as they come, until it ends. Blocking. */
    fun follow(input: java.io.InputStream, line: (String) -> Unit) { val cut = Cutter(); pieces(input) { cut.add(it, line) } }
}
