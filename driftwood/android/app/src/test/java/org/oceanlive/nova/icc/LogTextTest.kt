package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Where a line of the car's log ends: at a newline, never where an app put a carriage return into its own message. */
class LogTextTest {
    private fun follow(text: String) = ArrayList<String>().also { l -> LogText.follow(text.byteInputStream()) { l += it } }

    @Test fun aLineEndsAtANewlineOnly() {
        assertEquals(listOf("a", "b\rc", "", "d"), LogText.lines("a\r\nb\rc\n\nd"))
        assertEquals(listOf("a", "b\rc", ""), follow("a\r\nb\rc\n\nd"))              // a stream's last piece isn't a line yet
        assertTrue(LogText.whole("a b")); assertFalse(LogText.whole("b\rc"))
        // cut anywhere, the same lines
        val text = "one\r\ntwo\rx\nthree\n"
        for (n in 1..text.length) {
            val cut = LogText.Cutter(); val got = ArrayList<String>()
            for (p in text.chunked(n)) cut.add(p) { got += it }
            assertEquals("$n", listOf("one", "two\rx", "three"), got)
        }
    }

    /** A line longer than logcat writes is dropped to its end: what follows its first part is not a new line. */
    @Test fun theRestOfALineTooLongIsNoLine() {
        val cut = LogText.Cutter(); val got = ArrayList<String>()
        for (p in ("x".repeat(20_000) + "made up\nreal\n").chunked(4_096)) cut.add(p) { got += it }
        assertEquals(listOf("real"), got)
        cut.add("half") { got += it }; cut.fresh(); cut.add("whole\n") { got += it }
        assertEquals(listOf("real", "whole"), got)
    }

    /** What reads the log for the gear and the keys uses nothing that ends a line at a carriage return too. */
    @Test fun nothingElseCutsTheLog() {
        val dir = "src/main/java/org/oceanlive/nova/icc"
        for (f in listOf("HeadUnit.kt", "CarKeyLogReader.kt", "LogText.kt")) {
            val code = File("$dir/$f").readLines().filter { !it.trim().startsWith("*") && !it.trim().startsWith("//") && !it.trim().startsWith("/**") }.joinToString("\n")
            for (other in listOf("lineSequence()", ".lines()", "readLine", "forEachLine", "useLines", "bufferedReader", "splitToSequence"))
                assertFalse("$f: $other", code.contains(other) && !(f == "HeadUnit.kt" && other == "bufferedReader" && code.split(other).size == 2 && code.contains("bufferedReader().readText()")))
        }
        assertTrue(File("$dir/CarKeyLogReader.kt").readText().contains("LogText.pieces(p.inputStream) { t -> take(c, intake) { intake.text(t) } }"))
        assertTrue(File("$dir/HeadUnit.kt").readText().contains("LogText.follow(p.inputStream) { line ->"))
    }
}
