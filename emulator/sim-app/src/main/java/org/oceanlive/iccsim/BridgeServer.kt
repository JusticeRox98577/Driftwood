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
 * The bridge socket: 127.0.0.1:[port], one command line per connection, one reply line, then the connection closes.
 * Only the device itself can connect (a computer uses "adb forward tcp:8899 tcp:8899").
 */
class BridgeServer(
    private val port: Int,
    private val handle: (String) -> String,
    private val onCommand: (String, String) -> Unit,
) {
    @Volatile private var server: ServerSocket? = null
    private val workers = Executors.newFixedThreadPool(4)
    @Volatile var error: String? = null; private set
    val running: Boolean get() = server?.isClosed == false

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
    }

    private fun serve(c: Socket) = c.use {
        runCatching {
            c.soTimeout = 1500
            c.tcpNoDelay = true
            val line = BufferedReader(InputStreamReader(c.getInputStream(), Charsets.US_ASCII)).readLine() ?: return@runCatching
            val reply = handle(line)
            onCommand(line, reply)
            c.getOutputStream().apply { write((reply + "\n").toByteArray(Charsets.UTF_8)); flush() }
        }
    }

    companion object {
        private const val TAG = "IccSim"
        const val PORT = 8899
    }
}
