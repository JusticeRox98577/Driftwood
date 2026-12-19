package org.oceanlive.nova.send

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

class SendHttpTest {
    private fun head(s: String) = SendHttp.readHead(ByteArrayInputStream(s.toByteArray()))

    @Test fun readsARequestHead() {
        val h = head("POST /s/abc HTTP/1.1\r\nHost: x\r\nContent-Length: 12\r\nContent-Type: multipart/form-data; boundary=XyZ\r\n\r\nbody")!!
        assertEquals("POST", h.method); assertEquals("/s/abc", h.target)
        assertEquals(12L, h.contentLength)
        assertEquals("XyZ", SendHttp.boundary(h.header("Content-Type")))
        assertNull(head(""))
    }

    @Test fun refusesBadOrHugeHeads() {
        fun status(s: String, max: Int = SendLimits.MAX_HEAD): Int = try {
            SendHttp.readHead(ByteArrayInputStream(s.toByteArray()), max); 0 } catch (e: SendHttpException) { e.status }
        assertEquals(400, status("GARBAGE\r\n\r\n"))
        assertEquals(400, status("get / HTTP/1.1\r\n\r\n"))
        assertEquals(400, status("GET / HTTP/1.1\r\nNoColon\r\n\r\n"))
        assertEquals(400, status("GET / HTTP/1.1\r\nA: b\r\n"))
        assertEquals(431, status("GET / HTTP/1.1\r\nX: ${"a".repeat(20_000)}\r\n\r\n"))
        assertNull(head("GET / HTTP/1.1\r\nContent-Length: -5\r\n\r\n")!!.contentLength)
        assertNull(head("GET / HTTP/1.1\r\nContent-Length: 1e9\r\n\r\n")!!.contentLength)
    }

    @Test fun boundariesAndFilenames() {
        assertEquals("abc", SendHttp.boundary("multipart/form-data; boundary=\"abc\""))
        assertNull(SendHttp.boundary("application/octet-stream"))
        assertNull(SendHttp.boundary("multipart/form-data"))
        assertNull(SendHttp.boundary("multipart/form-data; boundary=${"a".repeat(71)}"))
        assertEquals("a b.jpg", SendHttp.filename("form-data; name=\"file\"; filename=\"a b.jpg\""))
        assertEquals("x.apk", SendHttp.filename("form-data; name=\"file\"; filename=x.apk"))
        assertEquals("ü.txt", SendHttp.filename("form-data; name=\"file\"; filename*=UTF-8''%C3%BC.txt"))
        assertNull(SendHttp.filename("form-data; name=\"note\""))
        assertEquals("", SendHttp.filename("form-data; name=\"file\"; filename=\"\""))
    }

    private fun multipart(boundary: String, vararg parts: Pair<String?, ByteArray>): ByteArray {
        val o = ByteArrayOutputStream()
        for ((name, data) in parts) {
            o.write("--$boundary\r\n".toByteArray())
            if (name != null) o.write("Content-Disposition: form-data; name=\"file\"; filename=\"$name\"\r\nContent-Type: text/html\r\n\r\n".toByteArray())
            else o.write("Content-Disposition: form-data; name=\"note\"\r\n\r\n".toByteArray())
            o.write(data); o.write("\r\n".toByteArray())
        }
        o.write("--$boundary--\r\n".toByteArray())
        return o.toByteArray()
    }

    private class Collect : MultipartReader.Sink {
        val files = LinkedHashMap<String, ByteArray>()
        val closed = ArrayList<Pair<Boolean, Long>>()
        private var cur: Pair<String, ByteArrayOutputStream>? = null
        override fun open(rawName: String): OutputStream = ByteArrayOutputStream().also { cur = rawName to it }
        override fun close(ok: Boolean, bytes: Long) { closed += ok to bytes; cur?.let { if (ok) files[it.first] = it.second.toByteArray() }; cur = null }
    }

    /** Hands out at most [n] bytes per read, to cross every buffer edge. */
    private class Trickle(private val inner: InputStream, private val n: Int) : InputStream() {
        override fun read() = inner.read()
        override fun read(b: ByteArray, off: Int, len: Int) = inner.read(b, off, minOf(len, n))
    }

    @Test fun streamsFilesAcrossBufferEdges() {
        val b = "----WebKitFormBoundary7MA4YWxkTrZu0gW"
        // data that looks like the boundary but isn't, CRs and LFs, and binary
        val tricky = ("--$b-not\r\n\r--" + "\r\n--" + b.dropLast(1)).toByteArray() + ByteArray(300_000) { (it * 31).toByte() }
        val body = multipart(b, "one.bin" to tricky, null to "hello".toByteArray(), "two.txt" to "x".toByteArray())
        for (chunk in listOf(1, 7, 64, 4096, 1 shl 20)) for (buf in listOf(64, 1000, 65536)) {
            val c = Collect()
            val n = MultipartReader(Trickle(ByteArrayInputStream(body), chunk), b, bufferSize = buf).readAll(c)
            assertEquals("chunk $chunk buf $buf", 2, n)
            assertArrayEquals(tricky, c.files["one.bin"])
            assertArrayEquals("x".toByteArray(), c.files["two.txt"])
        }
    }

    @Test fun stopsAtTheSizeLimitWhileStreaming() {
        val b = "bnd"
        val body = multipart(b, "big.bin" to ByteArray(10_001))
        val c = Collect()
        try {
            MultipartReader(ByteArrayInputStream(body), b, maxFile = 10_000).readAll(c); fail()
        } catch (e: SendHttpException) { assertEquals(413, e.status) }
        assertEquals(listOf(false to 0L), c.closed.map { it.first to 0L })
        assertTrue(c.files.isEmpty())
        // exactly at the limit is fine
        assertEquals(1, MultipartReader(ByteArrayInputStream(multipart(b, "ok.bin" to ByteArray(10_000))), b, maxFile = 10_000).readAll(Collect()))
    }

    @Test fun limitsTheNumberOfFiles() {
        val b = "bnd"
        val body = multipart(b, *Array(3) { "f$it" to byteArrayOf(1) })
        try { MultipartReader(ByteArrayInputStream(body), b, maxFiles = 2).readAll(Collect()); fail() }
        catch (e: SendHttpException) { assertEquals(429, e.status) }
    }

    @Test fun cutShortUploadsKeepNothing() {
        val b = "bnd"
        val body = multipart(b, "a.bin" to ByteArray(5000))
        val c = Collect()
        try { MultipartReader(ByteArrayInputStream(body.copyOf(body.size - 20)), b).readAll(c); fail() }
        catch (e: SendHttpException) { assertEquals(400, e.status) }
        assertTrue(c.files.isEmpty())
        assertEquals(false, c.closed.single().first)
    }

    @Test fun boundedInputStopsAtContentLength() {
        val inp = BoundedInput(ByteArrayInputStream(ByteArray(100)), 10)
        assertEquals(10, inp.readBytes().size)
    }
}
