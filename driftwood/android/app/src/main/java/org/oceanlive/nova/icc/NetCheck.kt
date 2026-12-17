package org.oceanlive.nova.icc

import java.io.DataInputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Network check for head units: the unit's own addresses, whether ADB answers on its TCP ports when
 * asked from the unit itself (so Wi-Fi isolation can't hide it), and whether another machine (the
 * owner's computer) is reachable from here. Blocking: call off the UI thread.
 */
object NetCheck {
    private const val CNXN = 0x4e584e43
    private val NAMES = mapOf(0x4e584e43 to "CNXN (connected, no login needed)", 0x48545541 to "AUTH (asks for a key: the car shows Allow)",
        0x534c5453 to "STLS (wants TLS)")

    fun run(target: String): String {
        val out = StringBuilder()
        out.append("Addresses:\n")
        runCatching {
            NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp }.forEach { ni ->
                ni.inetAddresses.toList().filterIsInstance<Inet4Address>().forEach { a ->
                    out.append("  ").append(ni.name).append("  ").append(a.hostAddress).append('\n')
                }
            }
        }.onFailure { out.append("  (").append(it.javaClass.simpleName).append(")\n") }

        out.append("\nADB on this unit (asked locally):\n")
        for (port in listOf(9250, 5555)) out.append("  port ").append(port).append(": ").append(adb("127.0.0.1", port)).append('\n')
        val own = runCatching {
            NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>().map { it.hostAddress }
        }.getOrDefault(emptyList())
        for (ip in own) out.append("  ").append(ip).append(":9250: ").append(adb(ip, 9250)).append('\n')

        if (target.isNotBlank()) {
            out.append("\nReaching ").append(target).append(":\n")
            out.append("  ping: ").append(runCatching { if (InetAddress.getByName(target).isReachable(3000)) "answers" else "no answer" }
                .getOrElse { it.javaClass.simpleName }).append('\n')
            for (port in listOf(22, 80, 445, 5000, 8000)) {
                val r = runCatching { Socket().use { it.connect(InetSocketAddress(target, port), 1500) }; "open" }
                    .getOrElse { if (it is java.net.ConnectException) "closed (but the computer answered)" else "no answer" }
                out.append("  tcp ").append(port).append(": ").append(r).append('\n')
            }
        }
        return out.toString()
    }

    /** Sends an ADB CNXN and reports what comes back. */
    private fun adb(host: String, port: Int): String = try {
        Socket().use { s ->
            s.connect(InetSocketAddress(host, port), 1500)
            s.soTimeout = 2500
            val data = "host::nova\u0000".toByteArray()
            val b = ByteBuffer.allocate(24 + data.size).order(ByteOrder.LITTLE_ENDIAN)
            b.putInt(CNXN).putInt(0x01000000).putInt(4096).putInt(data.size)
            b.putInt(data.sumOf { it.toInt() and 0xff }).putInt(CNXN xor -1).put(data)
            s.getOutputStream().write(b.array())
            val h = ByteArray(24)
            DataInputStream(s.getInputStream()).readFully(h)
            val cmd = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN).int
            "ADB ANSWERS: " + (NAMES[cmd] ?: "reply 0x" + Integer.toHexString(cmd))
        }
    } catch (e: java.net.ConnectException) { "nothing listening"
    } catch (e: java.net.SocketTimeoutException) { "open but no ADB reply"
    } catch (e: Throwable) { e.javaClass.simpleName + (e.message?.let { ": $it" } ?: "") }
}
