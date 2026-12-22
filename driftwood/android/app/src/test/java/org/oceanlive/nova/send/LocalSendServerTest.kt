package org.oceanlive.nova.send

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Socket
import java.nio.file.Files

/** The local server end to end, over loopback (the car binds its Wi-Fi address the same way). */
class LocalSendServerTest {
    private lateinit var dir: File
    private var now = 1_000L
    private val received = ArrayList<File>()
    private lateinit var server: LocalSendServer

    @Before fun up() {
        dir = Files.createTempDirectory("send").toFile()
        server = LocalSendServer({ dir }, listOf(byteArrayOf(127, 0, 0, 1)), carName = "Test <car>", clock = { now },
            onReceived = { received += it }, keepFree = 0, headDeadlineMs = 1_500)
        assertTrue(server.start())
    }

    @After fun down() { server.stop("test"); dir.deleteRecursively() }

    private fun raw(request: ByteArray): Pair<Int, String> {
        Socket("127.0.0.1", server.port).use { s ->
            s.soTimeout = 10_000
            s.getOutputStream().write(request); s.getOutputStream().flush()
            s.shutdownOutput()                      // the request is all there is (a cut-short upload ends here)
            val text = runCatching { s.getInputStream().readBytes() }.getOrDefault(ByteArray(0)).toString(Charsets.UTF_8)
            val status = text.substringAfter(' ', "").take(3).toIntOrNull() ?: -1
            return status to text
        }
    }

    private fun get(path: String) = raw("GET $path HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray())

    private fun post(path: String, vararg files: Pair<String, ByteArray>, length: Long? = null, cut: Int = 0): Pair<Int, String> {
        val b = "b0undary"
        val body = ByteArrayOutputStream().apply {
            for ((n, d) in files) {
                write("--$b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$n\"\r\nContent-Type: application/vnd.android.package-archive\r\n\r\n".toByteArray())
                write(d); write("\r\n".toByteArray())
            }
            write("--$b--\r\n".toByteArray())
        }.toByteArray().let { it.copyOf(it.size - cut) }
        val h = "POST $path HTTP/1.1\r\nHost: x\r\nContent-Type: multipart/form-data; boundary=$b\r\nContent-Length: ${length ?: body.size}\r\n\r\n"
        return raw(h.toByteArray() + body)
    }

    private val path get() = "/s/${server.session.token}"

    @Test fun urlUsesTheBoundAddress() {
        assertEquals("http://127.0.0.1:${server.port}/s/${server.session.token}", server.url)
        assertTrue(server.port in SendLimits.PORTS)
    }

    @Test fun servesThePageOnlyForTheToken() {
        val (code, text) = get(path)
        assertEquals(200, code)
        assertTrue(text.contains("Content-Security-Policy: default-src 'none'"))
        assertTrue(text.contains("Send to Test &lt;car&gt;"))
        assertFalse(text.contains(server.session.token))             // the token isn't written into the page
        assertEquals(404, get("/").first)
        assertEquals(404, get("/s/").first)
        assertEquals(404, get("/s/${SendToken.generate()}").first)
        assertEquals(404, get("/s/../../etc").first)
        assertEquals(404, get("$path/x").first)
        assertEquals(404, raw("DELETE $path HTTP/1.1\r\n\r\n".toByteArray()).first)
        assertEquals(400, raw("NONSENSE\r\n\r\n".toByteArray()).first)
    }

    @Test fun savesUploadsWithSafeUniqueNames() {
        assertEquals(200, post(path, "../../evil.apk" to byteArrayOf(80, 75, 3, 4)).first)
        assertEquals(200, post(path, "evil.apk" to byteArrayOf(1, 2)).first)
        assertEquals(200, post(path, ".hidden" to byteArrayOf(9)).first)
        val names = dir.list()!!.sorted()
        assertEquals(listOf("evil (2).apk", "evil.apk", "hidden"), names)
        assertEquals(3, received.size)
        assertEquals(4L, File(dir, "evil.apk").length())
        assertEquals(3, server.session.count)
    }

    @Test fun refusesTooBigAndTooMany() {
        assertEquals(413, post(path, "big.bin" to byteArrayOf(1), length = SendLimits.MAX_FILE + 1_000_000).first)
        assertEquals(411, raw("POST $path HTTP/1.1\r\nContent-Type: multipart/form-data; boundary=x\r\n\r\n".toByteArray()).first)
        assertEquals(415, raw("POST $path HTTP/1.1\r\nContent-Type: application/octet-stream\r\nContent-Length: 3\r\n\r\nabc".toByteArray()).first)
        repeat(SendLimits.MAX_FILES) { assertEquals(200, post(path, "f$it.txt" to byteArrayOf(1)).first) }
        assertEquals(429, post(path, "one-more.txt" to byteArrayOf(1)).first)
        assertEquals(SendLimits.MAX_FILES, dir.list()!!.size)
        assertTrue(dir.list()!!.none { it.startsWith(".") })          // no half files left behind
    }

    @Test fun cutShortUploadLeavesNothing() {
        val (code, _) = post(path, "x.bin" to ByteArray(100_000), length = 200_000, cut = 30)    // stops early, then closes
        assertTrue(code == 400 || code == -1)
        Thread.sleep(200)
        assertTrue(dir.list()!!.isEmpty())
    }

    @Test fun expiresAfter15MinutesEvenWhileUsed() {
        // in use all along (never idle), yet the link ends 15 minutes after the screen opened: the server stops
        val port = server.port
        now += SendLimits.TOKEN_TTL_MS - 1
        assertEquals(200, get(path).first)
        now += 1
        val end = System.currentTimeMillis() + 5_000
        while (server.running && System.currentTimeMillis() < end) Thread.sleep(50)
        assertFalse(server.running)
        assertNotNull(runCatching { Socket("127.0.0.1", port).close() }.exceptionOrNull())
        assertTrue(dir.list()!!.isEmpty())
    }

    @Test fun expiredTokenAnswersGone() {
        // the moment between expiry and the server stopping (SendRouter decides; checked here through the server)
        val head = SendRequestHead("GET", path, emptyMap())
        val out = ByteArrayOutputStream()
        now += SendLimits.TOKEN_TTL_MS
        server.handle(head, java.io.ByteArrayInputStream(ByteArray(0)), out)
        assertTrue(out.toString(Charsets.UTF_8.name()).startsWith("HTTP/1.1 410"))
    }

    @Test fun stopsWhenIdleAndClosesThePort() {
        val port = server.port
        now += SendLimits.IDLE_MS
        val end = System.currentTimeMillis() + 5_000
        while (server.running && System.currentTimeMillis() < end) Thread.sleep(50)
        assertFalse(server.running)
        assertNotNull(runCatching { Socket("127.0.0.1", port).close() }.exceptionOrNull())
    }

    @Test fun stopMidUploadSavesNothing() {
        // an upload already streaming when the screen closes: its connection ends and no file is saved
        val s = Socket("127.0.0.1", server.port)
        s.soTimeout = 5_000
        val b = "b0undary"
        val start = "--$b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"late.apk\"\r\n\r\n"
        val end = "\r\n--$b--\r\n"
        val data = ByteArray(10_000) { 7 }
        val len = start.length + data.size + end.length
        val o = s.getOutputStream()
        o.write("POST $path HTTP/1.1\r\nContent-Type: multipart/form-data; boundary=$b\r\nContent-Length: $len\r\n\r\n$start".toByteArray())
        o.write(data, 0, 5_000); o.flush()
        val until = System.currentTimeMillis() + 3_000
        while (server.openConnections == 0 && System.currentTimeMillis() < until) Thread.sleep(20)
        Thread.sleep(100)
        server.stop("closed")
        runCatching { o.write(data, 5_000, 5_000); o.write(end.toByteArray()); o.flush() }
        runCatching { s.getInputStream().readBytes() }
        s.close()
        Thread.sleep(200)
        assertTrue(dir.list()!!.isEmpty())
        assertTrue(received.isEmpty())
        assertEquals(0, server.session.count)
    }

    @Test fun stopClosesOpenConnections() {
        // a connection that opened while the screen was up (and sent nothing yet) is closed when it stops
        val s = Socket("127.0.0.1", server.port)
        s.soTimeout = 5_000
        s.getOutputStream().write("GET $path HTTP/1.1\r\n".toByteArray())
        val until = System.currentTimeMillis() + 3_000
        while (server.openConnections == 0 && System.currentTimeMillis() < until) Thread.sleep(20)
        assertEquals(1, server.openConnections)
        val t0 = System.currentTimeMillis()
        server.stop("closed")
        val r = runCatching { s.getInputStream().read() }.getOrDefault(-1)
        assertEquals(-1, r)
        assertTrue(System.currentTimeMillis() - t0 < 2_000)
        s.close()
    }

    @Test fun headersThatDripAreCut() {
        // one byte every 200 ms never hits the 30 s read timeout, but the headers' overall deadline ends it
        val s = Socket("127.0.0.1", server.port)
        s.soTimeout = 6_000
        val t0 = System.currentTimeMillis()
        val drip = "GET $path HTTP/1.1\r\nX-Slow: " + "a".repeat(200)
        var cut = false
        for (c in drip) {
            if (runCatching { s.getOutputStream().write(c.code); s.getOutputStream().flush() }.isFailure) { cut = true; break }
            if (System.currentTimeMillis() - t0 > 4_000) break
            Thread.sleep(50)
        }
        val text = runCatching { s.getInputStream().readBytes().toString(Charsets.UTF_8) }.getOrDefault("")
        s.close()
        assertTrue(cut || text.startsWith("HTTP/1.1 408"))
        assertTrue(System.currentTimeMillis() - t0 < 5_000)
    }

    @Test fun handleAfterStopIsNotFound() {
        server.stop("closed")
        val out = ByteArrayOutputStream()
        server.handle(SendRequestHead("GET", path, emptyMap()), java.io.ByteArrayInputStream(ByteArray(0)), out)
        assertTrue(out.toString(Charsets.UTF_8.name()).startsWith("HTTP/1.1 404"))
    }

    @Test fun refusesWhenTheCarIsShortOfSpace() {
        val full = LocalSendServer({ dir }, listOf(byteArrayOf(127, 0, 0, 1)), clock = { now }, keepFree = Long.MAX_VALUE / 4)
        assertTrue(full.start())
        try {
            val out = ByteArrayOutputStream()
            val e = runCatching {
            val body = "--b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.bin\"\r\n\r\nx\r\n--b--\r\n".toByteArray()
            full.handle(SendRequestHead("POST", "/s/${full.session.token}", mapOf("content-type" to "multipart/form-data; boundary=b",
                "content-length" to body.size.toString())), java.io.ByteArrayInputStream(body), out)
            }.exceptionOrNull()
            assertEquals(507, (e as SendHttpException).status)
        } finally { full.stop("test") }
        assertTrue(dir.list()!!.isEmpty())
    }

    @Test fun listsEveryBoundAddress() {
        assertEquals(listOf(server.url), server.urls)
        server.stop("test")
        assertTrue(server.urls.isEmpty())
        assertEquals(null, server.url)
    }

    @Test fun noAddressNoServer() {
        assertFalse(LocalSendServer({ dir }, emptyList()).start())
    }

    @Test fun anUploadRunningWhenTheLinkExpiresIsFinished() {
        val s = Socket("127.0.0.1", server.port)
        s.soTimeout = 5_000
        val b = "b0undary"
        val start = "--$b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"late.bin\"\r\n\r\n"
        val end = "\r\n--$b--\r\n"
        val data = ByteArray(10_000) { 7 }
        val o = s.getOutputStream()
        o.write(("POST $path HTTP/1.1\r\nContent-Type: multipart/form-data; boundary=$b\r\n" +
            "Content-Length: ${start.length + data.size + end.length}\r\n\r\n$start").toByteArray())
        o.write(data, 0, 5_000); o.flush()
        val until = System.currentTimeMillis() + 3_000
        while (dir.list()!!.isEmpty() && System.currentTimeMillis() < until) Thread.sleep(20)
        now += SendLimits.TOKEN_TTL_MS
        Thread.sleep(1_500)                                            // the watch looks once a second
        assertTrue(server.running)
        assertEquals(410, get(path).first)                             // nothing new is taken
        val (code, text) = post(path, "new.bin" to byteArrayOf(1))
        assertEquals(410, code); assertTrue(text.endsWith(SendPage.EXPIRED_TEXT))
        o.write(data, 5_000, 5_000); o.write(end.toByteArray()); o.flush()
        assertTrue(s.getInputStream().readBytes().toString(Charsets.UTF_8).startsWith("HTTP/1.1 200"))
        s.close()
        assertEquals(10_000L, File(dir, "late.bin").length())
        val stop = System.currentTimeMillis() + 5_000
        while (server.running && System.currentTimeMillis() < stop) Thread.sleep(50)
        assertFalse(server.running)
    }

    @Test fun aRefusalReachesAPhoneThatIsStillSending() {
        Socket("127.0.0.1", server.port).use { s ->
            s.soTimeout = 5_000
            val o = s.getOutputStream()
            o.write(("POST $path HTTP/1.1\r\nContent-Type: multipart/form-data; boundary=b\r\n" +
                "Content-Length: ${SendLimits.MAX_FILE + 1_000_000}\r\n\r\n").toByteArray())
            o.flush()
            val piece = ByteArray(64 * 1024)
            repeat(48) { o.write(piece); Thread.sleep(5) }              // 3 MB, long after the answer was written
            assertTrue(s.getInputStream().readBytes().toString(Charsets.UTF_8).startsWith("HTTP/1.1 413"))
        }
    }

    @Test fun silentConnectionsFromOneAddressLeaveRoom() {
        val silent = List(SendLimits.MAX_PER_ADDRESS) { Socket("127.0.0.1", server.port) }
        val until = System.currentTimeMillis() + 1_000
        while (server.openConnections < silent.size && System.currentTimeMillis() < until) Thread.sleep(10)
        assertEquals(silent.size, server.openConnections)
        val more = Socket("127.0.0.1", server.port).apply { soTimeout = 1_000 }
        assertEquals("one more from the same address is closed", -1, runCatching { more.getInputStream().read() }.getOrDefault(-1))
        assertEquals(silent.size, server.openConnections)
        more.close()
        // they are cut at the headers' deadline; then there is room again
        val free = System.currentTimeMillis() + 4_000
        while (server.openConnections > 0 && System.currentTimeMillis() < free) Thread.sleep(20)
        assertEquals(200, get(path).first)
        silent.forEach { it.close() }
    }

    @Test fun aSecondPhoneIsToldToScanANewCode() {
        fun ask(method: String, from: String) = ByteArrayOutputStream().also {
            server.handle(SendRequestHead(method, path, emptyMap()), java.io.ByteArrayInputStream(ByteArray(0)), it, from)
        }.toString(Charsets.UTF_8.name())
        assertTrue(ask("GET", "192.168.1.5").startsWith("HTTP/1.1 200"))
        assertTrue(ask("GET", "192.168.1.6").let { it.startsWith("HTTP/1.1 403") && it.contains("text/html") })
        assertTrue(ask("POST", "192.168.1.6").let { it.startsWith("HTTP/1.1 403") && it.endsWith(SendPage.IN_USE_TEXT) })
        assertTrue(ask("GET", "192.168.1.5").startsWith("HTTP/1.1 200"))
    }

    @Test fun aFileThatWasntKeptIsNotCalledSent() {
        val (code, text) = post(path, "empty.txt" to ByteArray(0))
        assertEquals(422, code); assertTrue(text.contains("empty.txt"))
        assertEquals(422, post(path, "a.txt" to byteArrayOf(1), "b.txt" to ByteArray(0)).first)
        assertEquals(listOf("a.txt"), dir.list()!!.toList())            // the good one is kept
        assertEquals(1, server.session.count)
    }

    @Test fun aFileTheCarCantWriteIsSaidAndTakesNoPlace() {
        // the folder can't be made (a file is in its place), so no file in it can be opened
        val blocker = File(dir, "blocker").apply { writeText("x") }
        val broken = object : File(blocker, "Download") { override fun getUsableSpace(): Long = 100_000_000 }
        val s = LocalSendServer({ broken }, listOf(byteArrayOf(127, 0, 0, 1)), clock = { now }, keepFree = 0)
        assertTrue(s.start())
        try {
            val body = "--b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.bin\"\r\n\r\nx\r\n--b--\r\n".toByteArray()
            repeat(SendLimits.MAX_FILES + 1) {                          // the last one would be a 429 if a failure took a place
                val e = runCatching {
                    s.handle(SendRequestHead("POST", "/s/${s.session.token}", mapOf("content-type" to "multipart/form-data; boundary=b",
                        "content-length" to body.size.toString())), java.io.ByteArrayInputStream(body), ByteArrayOutputStream())
                }.exceptionOrNull() as SendHttpException
                assertEquals(500, e.status); assertTrue(e.message!!.contains("a.bin"))
            }
        } finally { s.stop("test") }
        assertEquals(0L, SendSpace.promised)
    }

    @Test fun stopsWritingWhenTheCarFillsUpMeanwhile() {
        var looks = 0
        // room at the start and at the first byte; then something else takes it
        val filling = object : File(dir.path) { override fun getUsableSpace(): Long = if (++looks <= 2) 100_000_000 else 500 }
        val s = LocalSendServer({ filling }, listOf(byteArrayOf(127, 0, 0, 1)), clock = { now }, keepFree = 1_000)
        assertTrue(s.start())
        try {
            val body = "--b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.bin\"\r\n\r\n".toByteArray() +
                ByteArray((SendLimits.RECHECK_BYTES + 1_000_000).toInt()) + "\r\n--b--\r\n".toByteArray()
            val e = runCatching {
                s.handle(SendRequestHead("POST", "/s/${s.session.token}", mapOf("content-type" to "multipart/form-data; boundary=b",
                    "content-length" to body.size.toString())), java.io.ByteArrayInputStream(body), ByteArrayOutputStream())
            }.exceptionOrNull()
            assertEquals(507, (e as SendHttpException).status)
        } finally { s.stop("test") }
        assertTrue(dir.list()!!.isEmpty())
        assertEquals(0L, SendSpace.promised)
    }
}
