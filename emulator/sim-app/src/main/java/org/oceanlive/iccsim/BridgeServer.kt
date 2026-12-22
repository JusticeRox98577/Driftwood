package org.oceanlive.iccsim

import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.Executors

/**
 * The bridge socket: 127.0.0.1:[port], one reply line per command line. A client may send several lines on one
 * connection (Driftwood reads its live values that way); it closes when the client does, or after [IDLE_MS] without a
 * line. Only the device itself can connect (a computer uses "adb forward tcp:8899 tcp:8899").
 */
class BridgeServer(
    private val port: Int,
    private val handle: (String) -> String,
    private val onCommand: (String, String) -> Unit,
) {
    @Volatile private var server: ServerSocket? = null
    private val workers = Executors.newCachedThreadPool()   // one per open connection, so an idle one never blocks another
    @Volatile var error: String? = null; private set
    val running: Boolean get() = server?.isClosed == false
    /** The port listened on (for tests that start on port 0), or null when not running. */
    val localPort: Int? get() = server?.takeIf { !it.isClosed }?.localPort

    /** Starts listening; does nothing when it already is. When the port is taken, [error] says so: call it again later. */
    fun start() {
        if (running) return
        val s = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
            }
        } catch (e: Exception) {
            error = "can't listen on 127.0.0.1:$port: ${e.message}"
            Log.w(TAG, error!!)
            return
        }
        error = null
        server = s
        Thread({ acceptLoop(s) }, "bridge-accept").apply { isDaemon = true }.start()
        Log.i(TAG, "bridge listening on 127.0.0.1:$port")
    }

    fun stop() {
        runCatching { server?.close() }
        server = null
    }

    private fun acceptLoop(s: ServerSocket) {
        while (!s.isClosed) {
            val c = try { s.accept() } catch (e: SocketException) { break } catch (e: Exception) { continue }
            workers.execute { serve(c) }
        }
        runCatching { s.close() }       // however it ended, "running" tells the truth (and start() can try again)
    }

    private fun serve(c: Socket) = c.use {
        runCatching {
            c.soTimeout = IDLE_MS
            c.tcpNoDelay = true
            val input = BufferedReader(InputStreamReader(c.getInputStream(), Charsets.US_ASCII))
            val out = c.getOutputStream()
            while (true) {
                val line = input.readLine() ?: break
                val reply = handle(line)
                onCommand(line, reply)
                out.write((reply + "\n").toByteArray(Charsets.UTF_8))
                out.flush()
            }
        }
    }

    companion object {
        private const val TAG = "IccSim"
        private const val IDLE_MS = 1500
        const val PORT = 8899
    }
}
