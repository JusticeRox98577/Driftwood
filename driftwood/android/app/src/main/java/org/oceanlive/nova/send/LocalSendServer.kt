package org.oceanlive.nova.send

import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Send to car's local mode: a tiny web server that runs only while the Send to car screen is open. It listens on the
 * car's Wi-Fi / hotspot addresses only ([SendInterfaces.pick]: never mobile data, never 0.0.0.0), on one random high
 * port, and answers exactly two requests: GET /s/<token> (the upload page) and POST /s/<token> (files, multipart).
 * Everything else is a bare 404, with no listing. The token is 128 random bits, valid for this session only and for
 * [SendLimits.TOKEN_TTL_MS]; the server stops by itself then, or after [SendLimits.IDLE_MS] without a request, once no
 * upload is running any more. The link belongs to the first phone that opens it ([SendSession.claim]).
 *
 * Files are streamed to [dir] under a temporary hidden name and renamed to their sanitised, unique name only once whole
 * (a cut-short or too-big upload leaves nothing). Nothing is ever opened or run: [onReceived] only tells the screen.
 * Plain JVM (no Android), so it is tested end to end over loopback (LocalSendServerTest).
 */
private const val NO_ROOM = "Not enough free space on the car for that file (it keeps 1 GB free)"

class LocalSendServer(
    /** Where files go (the car's Downloads). */
    private val dir: () -> File,
    /** The addresses to listen on; tests pass loopback. */
    private val addresses: List<ByteArray>,
    private val carName: String = "your car",
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val onReceived: (File) -> Unit = {},
    private val onStopped: (reason: String) -> Unit = {},
    private val ports: IntRange = SendLimits.PORTS,
    /** Free space that must remain after an upload (tests pass 0). */
    private val keepFree: Long = SendLimits.KEEP_FREE,
    /** From accept to the end of the headers, at most (wall clock; tests shorten it). */
    private val headDeadlineMs: Long = SendLimits.HEAD_DEADLINE_MS,
) {
    val session = SendSession(SendToken.generate(), clock())
    @Volatile var port: Int = -1; private set
    @Volatile var running = false; private set
    private val sockets = ArrayList<ServerSocket>()
    private val pool = Executors.newFixedThreadPool(SendLimits.MAX_CONNECTIONS) { r -> Thread(r, "send-to-car-conn").apply { isDaemon = true } }
    private val slots = SendSlots()
    /** Uploads being received: a link that runs out meanwhile lets them finish. */
    private val uploads = AtomicInteger()
    private val wall: () -> Long = { System.nanoTime() / 1_000_000 }
    private val lock = Any()
    /** Connections being served: closed by [stop], so nothing already open outlives the screen. */
    private val clients: MutableSet<Socket> = java.util.Collections.synchronizedSet(HashSet())

    /** The links on every bound address, best first (empty before [start] worked or after [stop]). */
    val urls: List<String> get() = if (!running) emptyList() else addresses.map { "http://${SendInterfaces.text(it)}:$port/s/${session.token}" }

    /** The link for the QR code (first address), or null before [start] worked. */
    val url: String? get() = urls.firstOrNull()

    /** Opens the sockets. False when there is no address to listen on or no port could be had. */
    fun start(): Boolean = synchronized(lock) {
        if (running) return true
        if (addresses.isEmpty()) return false
        val random = java.security.SecureRandom()
        repeat(20) {
            val p = ports.first + random.nextInt(ports.last - ports.first + 1)
            val opened = ArrayList<ServerSocket>()
            try {
                for (a in addresses) {
                    val s = ServerSocket()
                    s.reuseAddress = false
                    s.bind(InetSocketAddress(InetAddress.getByAddress(a), p), 16)
                    opened += s
                }
                sockets += opened; port = p; running = true
                for (s in opened) thread(isDaemon = true, name = "send-to-car-accept") { accept(s) }
                thread(isDaemon = true, name = "send-to-car-idle") { watch() }
                return true
            } catch (_: Exception) {
                opened.forEach { runCatching { it.close() } }
            }
        }
        false
    }

    /** Closes everything (the screen closed, or the time ran out). */
    fun stop(reason: String = "closed") {
        synchronized(lock) {
            if (!running) return
            running = false
            sockets.forEach { runCatching { it.close() } }
            sockets.clear()
        }
        // connections already open end now too (a blocked read only returns when its socket closes)
        synchronized(clients) { clients.toList() }.forEach { runCatching { it.close() } }
        pool.shutdownNow()
        onStopped(reason)
    }

    private fun watch() {
        while (running) {
            val now = clock()
            // an upload still running ends first (new ones get "expired"); one that stalls is cut by its read timeout
            if (uploads.get() == 0) {
                if (session.idle(now)) { stop("idle"); return }
                if (session.expired(now)) { stop("expired"); return }
            }
            Thread.sleep(1_000)
        }
    }

    private fun accept(s: ServerSocket) {
        while (running) {
            val c = try { s.accept() } catch (_: SocketException) { return } catch (_: Exception) { continue }
            val at = wall()
            val from = c.inetAddress?.hostAddress ?: ""
            if (!running || !slots.take(from)) { runCatching { c.close() }; continue }
            clients += c
            if (!running) { clients -= c; slots.release(from); runCatching { c.close() }; continue }   // stop() raced the accept
            try {
                pool.execute { try { serve(c, from, at) } finally { clients -= c; slots.release(from) } }
            } catch (_: Exception) { clients -= c; slots.release(from); runCatching { c.close() } }
        }
    }

    private fun serve(c: Socket, from: String, acceptedAt: Long) {
        c.use { sock ->
            runCatching {
                sock.soTimeout = SendLimits.READ_TIMEOUT_MS
                val inp = BufferedInputStream(sock.getInputStream(), 64 * 1024)
                val out = sock.getOutputStream()
                var upload = false
                try {
                    // the headers must all be there within headDeadlineMs of the accept (waiting for a turn included),
                    // however slowly they drip
                    val headIn = DeadlineInput(inp, acceptedAt + headDeadlineMs, wall) { left ->
                        sock.soTimeout = minOf(left, SendLimits.READ_TIMEOUT_MS)
                    }
                    val head = SendHttp.readHead(headIn) ?: return@use
                    upload = head.method == "POST"
                    sock.soTimeout = SendLimits.READ_TIMEOUT_MS
                    handle(head, inp, out, from)
                } catch (e: SendHttpException) {
                    runCatching { SendHttp.respond(out, e.status, "text/plain; charset=utf-8", (e.message ?: "Error").toByteArray()) }
                }
                if (upload) drain(sock, inp)
            }
        }
    }

    /**
     * After the answer to an upload: a refused one is still being sent, and closing with bytes unread resets the
     * connection, which can lose the answer. Reads on until the phone is done, [SendLimits.DRAIN_MS] at most.
     */
    private fun drain(sock: Socket, inp: java.io.InputStream) {
        sock.shutdownOutput()
        val end = wall() + SendLimits.DRAIN_MS
        val buf = ByteArray(64 * 1024)
        while (running) {
            val left = end - wall()
            if (left <= 0) return
            sock.soTimeout = left.toInt()
            if (inp.read(buf) < 0) return
        }
    }

    private fun notFound(out: OutputStream) = SendHttp.respond(out, 404, "text/plain; charset=utf-8", "Not found".toByteArray())

    /** A refusal with its reason: a page when one was asked for, plain text for an upload (the page shows it). */
    private fun refuse(out: OutputStream, status: Int, head: SendRequestHead, page: String, text: String) =
        if (head.method == "POST") SendHttp.respond(out, status, "text/plain; charset=utf-8", text.toByteArray())
        else SendHttp.respond(out, status, "text/html; charset=utf-8", page.toByteArray(), head = head.method == "HEAD")

    /** Answers one request [from] an address. */
    internal fun handle(head: SendRequestHead, inp: java.io.InputStream, out: OutputStream, from: String = "") {
        if (!running) { notFound(out); return }   // stopped (screen closed, time up): nothing more is served
        val now = clock()
        val route = SendRouter.route(head.method, head.target, session, now)
        if ((route == SendRoute.PAGE || route == SendRoute.UPLOAD) && !session.claim(from)) {
            refuse(out, 403, head, SendPage.inUse(), SendPage.IN_USE_TEXT)
            return
        }
        when (route) {
            SendRoute.NOT_FOUND -> notFound(out)
            SendRoute.EXPIRED -> refuse(out, 410, head, SendPage.expired(), SendPage.EXPIRED_TEXT)
            SendRoute.PAGE -> {
                session.touch(now)
                val nonce = SendToken.generate()
                SendHttp.respond(out, 200, "text/html; charset=utf-8", SendPage.upload(carName, nonce).toByteArray(),
                    SendPage.securityHeaders(nonce), head = head.method == "HEAD")
            }
            SendRoute.UPLOAD -> {
                session.touch(now)
                uploads.incrementAndGet()
                try { upload(head, inp, out); session.touch(clock()) } finally { uploads.decrementAndGet() }
            }
        }
    }

    private fun upload(head: SendRequestHead, inp: java.io.InputStream, out: OutputStream) {
        val len = head.contentLength ?: throw SendHttpException(411, "Content-Length, please")
        // a whole request can't be more than one file plus its multipart wrapping (the real limit is counted below)
        if (len > SendLimits.MAX_FILE + 64 * 1024) throw SendHttpException(413, "Files can be up to ${SendLimits.MAX_FILE / (1024 * 1024)} MB")
        val boundary = SendHttp.boundary(head.header("content-type")) ?: throw SendHttpException(415, "Send it as a form upload")
        if (session.count >= SendLimits.MAX_FILES) throw SendHttpException(429, "That's ${SendLimits.MAX_FILES} files: open Send to car again for more")
        val d = runCatching { dir().apply { mkdirs() } }.getOrNull() ?: throw SendHttpException(507, NO_ROOM)
        val hold = SendSpace.hold(d.usableSpace, len, keepFree) ?: throw SendHttpException(507, NO_ROOM)
        hold.use { receive(d, len, boundary, it, inp) }
        SendHttp.respond(out, 200, "text/plain; charset=utf-8", "OK".toByteArray())
    }

    /** The files of one upload into [d]; throws when one of them can't be kept. */
    private fun receive(d: File, len: Long, boundary: String, hold: SendSpace.Hold, inp: java.io.InputStream) {
        val got = ArrayList<File>()
        val empty = ArrayList<String>()                 // files that came whole but weren't kept, by name
        val failed = ArrayList<String>()
        val sink = object : MultipartReader.Sink {
            var tmp: File? = null
            var name: String = ""
            var reserved = false
            override fun open(rawName: String): OutputStream? {
                if (!session.reserve()) throw SendHttpException(429, "That's ${SendLimits.MAX_FILES} files: open Send to car again for more")
                reserved = true
                name = SendNames.sanitize(rawName)
                tmp = File(d, SendParts.name())
                val file = try { FileOutputStream(tmp!!) } catch (_: IOException) { close(false, 0); throw notSaved(name) }
                return RoomOutput(file, name, d, hold)
            }
            override fun close(ok: Boolean, bytes: Long) {
                val t = tmp ?: return
                tmp = null
                var done = false
                // a file finished after the server stopped is dropped: nothing is saved once the screen closed
                if (ok && bytes > 0 && running) synchronized(LocalSendServer::class.java) {
                    val final = File(d, SendNames.unique(name) { File(d, it).exists() })
                    // never outside the folder, whatever the name
                    if (final.canonicalFile.parentFile == d.canonicalFile && t.renameTo(final)) { got += final; done = true }
                }
                if (!done) t.delete()
                if (ok && !done) { if (bytes == 0L) empty += name else failed += name }
                if (reserved) { session.release(done); reserved = false }
            }
        }
        // the body stops the moment the server does, and keeps the session from going idle while it streams
        val body = LiveInput(BoundedInput(inp, len), live = { running }, onRead = { session.touch(clock()) })
        val n = try { MultipartReader(body, boundary).readAll(sink) } finally { got.forEach { runCatching { onReceived(it) } } }
        if (n == 0) throw SendHttpException(400, "No file came")
        if (failed.isNotEmpty()) throw notSaved(failed.joinToString(", "))
        if (empty.isNotEmpty()) throw SendHttpException(422, "Empty, not saved: ${empty.joinToString(", ")}")
    }

    private fun notSaved(names: String) = SendHttpException(500, "The car couldn't save $names")

    /**
     * The file [name] being written into [d]: counts it off [hold], stops (507) when less than [keepFree] is left
     * meanwhile, and says so (500) when the car can't write it.
     */
    private inner class RoomOutput(private val file: OutputStream, private val name: String, private val d: File,
                                   private val hold: SendSpace.Hold) : OutputStream() {
        private var unchecked = SendLimits.RECHECK_BYTES    // looked at before the first byte too
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (unchecked >= SendLimits.RECHECK_BYTES) {
                if (d.usableSpace < keepFree) throw SendHttpException(507, NO_ROOM)
                unchecked = 0
            }
            try { file.write(b, off, len) } catch (_: IOException) { throw notSaved(name) }
            unchecked += len
            hold.wrote(len.toLong())
        }
        override fun flush() = file.flush()
        override fun close() = file.close()
    }

    /** For tests: connections open right now. */
    internal val openConnections: Int get() = clients.size

    /** For tests: waits until the accept threads are gone. */
    internal fun awaitStopped(ms: Long) { pool.awaitTermination(ms, TimeUnit.MILLISECONDS) }
}
