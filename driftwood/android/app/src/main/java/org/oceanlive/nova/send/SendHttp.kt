package org.oceanlive.nova.send

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/*
 * The tiny bit of HTTP/1.1 and multipart/form-data that Send to car's local server needs, written to be read in one
 * sitting and tested without Android (SendHttpTest). Everything streams with fixed buffers: a 500 MB file never sits
 * in memory, and every limit is counted on the bytes as they arrive, never taken from what the phone says.
 */

/** A request too big, malformed or cut short; [status] is what the server answers. */
class SendHttpException(val status: Int, message: String) : IOException(message)

/** A request's first line and headers (names lower-cased). */
data class SendRequestHead(val method: String, val target: String, val headers: Map<String, String>) {
    fun header(name: String): String? = headers[name.lowercase()]
    /** The body's declared length, or null when there is none or it isn't a plain number. */
    val contentLength: Long? get() = header("content-length")?.trim()?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) && it.length <= 15 }?.toLong()
}

object SendHttp {
    /** Reads one line ending in CRLF (or LF), at most [budget] bytes in all; null at a clean end of stream. */
    private fun readLine(inp: InputStream, budget: IntArray): String? {
        val sb = StringBuilder()
        while (true) {
            val b = inp.read()
            if (b < 0) { if (sb.isEmpty()) return null; throw SendHttpException(400, "Cut short") }
            if (--budget[0] < 0) throw SendHttpException(431, "Headers too large")
            if (b == '\n'.code) return sb.toString().removeSuffix("\r")
            sb.append(b.toChar())
        }
    }

    /** Reads the request line and headers, at most [max] bytes. Null when the connection closed before a request. */
    fun readHead(inp: InputStream, max: Int = SendLimits.MAX_HEAD): SendRequestHead? {
        val budget = intArrayOf(max)
        val first = readLine(inp, budget) ?: return null
        val parts = first.split(' ')
        if (parts.size != 3 || !parts[2].startsWith("HTTP/1.") || parts[0].isEmpty() || !parts[0].all { it in 'A'..'Z' }) {
            throw SendHttpException(400, "Bad request line")
        }
        val headers = HashMap<String, String>()
        while (true) {
            val line = readLine(inp, budget) ?: throw SendHttpException(400, "Cut short")
            if (line.isEmpty()) break
            val i = line.indexOf(':')
            if (i <= 0) throw SendHttpException(400, "Bad header")
            headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
        }
        return SendRequestHead(parts[0], parts[1], headers)
    }

    /** Pure: the boundary from a multipart/form-data Content-Type, or null (then the upload is refused). */
    fun boundary(contentType: String?): String? {
        if (contentType == null) return null
        val parts = contentType.split(';').map { it.trim() }
        if (!parts[0].equals("multipart/form-data", ignoreCase = true)) return null
        val b = parts.drop(1).firstOrNull { it.lowercase().startsWith("boundary=") }?.substringAfter('=')?.trim()?.removeSurrounding("\"")
        return b?.takeIf { it.length in 1..70 && it.all { c -> c.code in 0x20..0x7e } }
    }

    /** Pure: the filename from a part's Content-Disposition (filename*=UTF-8''... preferred), or null for a plain field. */
    fun filename(disposition: String?): String? {
        if (disposition == null) return null
        val star = Regex("""filename\*\s*=\s*(?:UTF-8|utf-8)''([^;]+)""").find(disposition)?.groupValues?.get(1)
        if (star != null) return runCatching { java.net.URLDecoder.decode(star.replace("+", "%2B"), "UTF-8") }.getOrNull()
        val m = Regex("""(?:^|;)\s*filename\s*=\s*(?:"((?:[^"\\]|\\.)*)"|([^;]*))""").find(disposition) ?: return null
        return (m.groupValues[1].ifEmpty { m.groupValues[2] }).replace("\\\"", "\"").trim()
    }

    /** Writes a small complete response and flushes it. */
    fun respond(out: OutputStream, status: Int, contentType: String, body: ByteArray, extra: Map<String, String> = emptyMap(), head: Boolean = false) {
        val reason = when (status) {
            200 -> "OK"; 400 -> "Bad Request"; 403 -> "Forbidden"; 404 -> "Not Found"; 408 -> "Request Timeout"; 410 -> "Gone"; 411 -> "Length Required"; 413 -> "Payload Too Large"
            415 -> "Unsupported Media Type"; 422 -> "Unprocessable Content"; 429 -> "Too Many Requests"; 431 -> "Request Header Fields Too Large"; 500 -> "Internal Server Error"
            507 -> "Insufficient Storage"
            else -> "Error"
        }
        val sb = StringBuilder("HTTP/1.1 $status $reason\r\n")
        sb.append("Content-Type: $contentType\r\nContent-Length: ${body.size}\r\nConnection: close\r\n")
        sb.append("X-Content-Type-Options: nosniff\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\n")
        for ((k, v) in extra) if (k.lowercase() !in setOf("content-type", "content-length", "connection")) sb.append("$k: $v\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        if (!head) out.write(body)
        out.flush()
    }
}

/** An InputStream that gives at most [limit] bytes of [inner], then end of stream (the body ends where Content-Length says). */
class BoundedInput(private val inner: InputStream, private var limit: Long) : InputStream() {
    override fun read(): Int {
        if (limit <= 0) return -1
        val b = inner.read()
        if (b >= 0) limit--
        return b
    }
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (limit <= 0) return -1
        val n = inner.read(b, off, minOf(len.toLong(), limit).toInt())
        if (n > 0) limit -= n
        return n
    }
}

/**
 * An InputStream with an overall deadline (the per-read socket timeout restarts on every byte, so a client dripping
 * one byte at a time could hold a connection forever). Before each read [beforeRead] gets the ms left (the server sets
 * the socket timeout to it); past [deadline] (on [now]'s clock) reads throw 408.
 */
class DeadlineInput(
    private val inner: InputStream,
    private val deadline: Long,
    private val now: () -> Long,
    private val beforeRead: (left: Int) -> Unit = {},
) : InputStream() {
    private fun check() {
        val left = deadline - now()
        if (left <= 0) throw SendHttpException(408, "Too slow")
        beforeRead(minOf(left, Int.MAX_VALUE.toLong()).toInt())
    }
    override fun read(): Int { check(); return inner.read() }
    override fun read(b: ByteArray, off: Int, len: Int): Int { check(); return inner.read(b, off, len) }
}

/**
 * An InputStream that stops the moment [live] says no (the server stopped: the screen closed or the time ran out), and
 * calls [onRead] on every read (the server marks the session in use, so a long upload isn't cut by the idle stop).
 */
class LiveInput(private val inner: InputStream, private val live: () -> Boolean, private val onRead: () -> Unit = {}) : InputStream() {
    private fun check() { if (!live()) throw SendHttpException(404, "Not found"); onRead() }
    override fun read(): Int { check(); return inner.read() }
    override fun read(b: ByteArray, off: Int, len: Int): Int { check(); return inner.read(b, off, len) }
}

/**
 * A streaming multipart/form-data reader. For each file part it asks [Sink.open] where to write (null skips the part),
 * copies the bytes with a fixed buffer, and stops with 413 the moment a file passes [maxFile]. Plain fields are read
 * and dropped (at most [maxField] bytes each). At most [maxFiles] file parts are taken: the next one is a 413.
 */
class MultipartReader(
    private val input: InputStream,
    boundary: String,
    private val maxFile: Long = SendLimits.MAX_FILE,
    private val maxFiles: Int = SendLimits.MAX_FILES,
    private val maxField: Int = 64 * 1024,
    bufferSize: Int = 64 * 1024,
) {
    /** Where file parts go. */
    interface Sink {
        /** A file part named [rawName] (as the phone sent it, unsanitised) begins; null skips it. */
        fun open(rawName: String): OutputStream?
        /** The part ended: [ok] with [bytes] written, or not (too big, cut short; the sink deletes what it wrote). */
        fun close(ok: Boolean, bytes: Long)
    }

    private val first = "--$boundary".toByteArray(Charsets.ISO_8859_1)
    private val delim = "\r\n--$boundary".toByteArray(Charsets.ISO_8859_1)
    private val buf = ByteArray(maxOf(bufferSize, delim.size * 2 + 4))
    private var start = 0
    private var end = 0
    private var eof = false

    private fun fill(): Boolean {
        if (eof) return false
        if (start > 0) { System.arraycopy(buf, start, buf, 0, end - start); end -= start; start = 0 }
        if (end == buf.size) return true
        val n = input.read(buf, end, buf.size - end)
        if (n < 0) { eof = true; return false }
        end += n
        return true
    }

    private fun ensure(n: Int) { while (end - start < n) if (!fill()) throw SendHttpException(400, "Cut short") }

    private fun indexOf(pat: ByteArray, from: Int, to: Int): Int {
        var i = from
        outer@ while (i <= to - pat.size) {
            for (j in pat.indices) if (buf[i + j] != pat[j]) { i++; continue@outer }
            return i
        }
        return -1
    }

    /** Reads a CRLF-terminated line from the buffer (part headers), at most [budget] bytes. */
    private fun line(budget: IntArray): String {
        while (true) {
            val i = indexOf(byteArrayOf(13, 10), start, end)
            if (i >= 0) {
                val s = String(buf, start, i - start, Charsets.UTF_8)
                budget[0] -= i - start + 2
                if (budget[0] < 0) throw SendHttpException(431, "Part headers too large")
                start = i + 2
                return s
            }
            if (end - start > budget[0]) throw SendHttpException(431, "Part headers too large")
            if (!fill()) throw SendHttpException(400, "Cut short")
        }
    }

    /**
     * Copies the part's body to [out] (null: dropped) up to the next delimiter; returns the bytes. Throws 413 past
     * [limit]. Leaves the buffer right after the delimiter.
     */
    private fun body(out: OutputStream?, limit: Long, status: Int): Long {
        var total = 0L
        while (true) {
            val i = indexOf(delim, start, end)
            val upto = if (i >= 0) i else maxOf(start, end - delim.size + 1)
            val n = upto - start
            if (n > 0) {
                total += n
                if (total > limit) throw SendHttpException(status, "Too large")
                out?.write(buf, start, n)
                start = upto
            }
            if (i >= 0) { start = i + delim.size; return total }
            if (!fill()) throw SendHttpException(400, "Cut short")
        }
    }

    /** Reads the whole body. Returns the number of files written whole. */
    fun readAll(sink: Sink): Int {
        // the preamble (normally empty) up to the first boundary
        ensure(first.size)
        val f = indexOf(first, start, end)
        if (f != start) {
            // a preamble: skip to the first delimiter (CRLF--boundary)
            body(null, maxField.toLong(), 400)
        } else start += first.size
        var files = 0
        var taken = 0
        while (true) {
            ensure(2)
            val a = buf[start].toInt(); val b = buf[start + 1].toInt()
            if (a == '-'.code && b == '-'.code) return files                       // the closing boundary
            if (a != 13 || b != 10) throw SendHttpException(400, "Bad boundary")
            start += 2
            val budget = intArrayOf(SendLimits.MAX_PART_HEAD)
            var disposition: String? = null
            while (true) {
                val l = line(budget)
                if (l.isEmpty()) break
                val c = l.indexOf(':')
                if (c > 0 && l.substring(0, c).trim().equals("content-disposition", ignoreCase = true)) disposition = l.substring(c + 1).trim()
                // Content-Type is ignored on purpose: what the phone says a file is never decides anything
            }
            val name = SendHttp.filename(disposition)
            if (name == null || name.isEmpty()) { body(null, maxField.toLong(), 413); continue }   // a plain field, or no file picked
            if (taken >= maxFiles) throw SendHttpException(429, "Too many files")
            taken++
            val out = sink.open(name)
            var ok = false
            var written = 0L
            try {
                written = body(out, maxFile, 413)
                ok = out != null
            } finally {
                runCatching { out?.close() }
                sink.close(ok, written)
            }
            if (ok) files++
        }
    }
}
