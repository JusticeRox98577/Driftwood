package org.oceanlive.nova.send

import java.net.Inet4Address
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer

/*
 * "Send to car" (docs/send-to-car.md): a file from the owner's phone into the car's Downloads. The pure rules, tested
 * without Android (SendRulesTest): the link's token, its expiry, the limits, which address the little web server may
 * listen on, file names and the upload page. The server itself is LocalSendServer.kt, the screen ui/SendToCarActivity.kt.
 */

/** The limits of one Send to car screen session (local mode). */
object SendLimits {
    /** Per file. Enforced while the upload streams in, not from what the phone claims. */
    const val MAX_FILE = 500L * 1024 * 1024
    /** Files per screen session. */
    const val MAX_FILES = 10
    /** The link works for this long after the screen opened... */
    const val TOKEN_TTL_MS = 15 * 60_000L
    /** ...and the server stops after this long without a request. */
    const val IDLE_MS = 15 * 60_000L
    /** A request's first line and headers together. */
    const val MAX_HEAD = 16 * 1024
    /** A multipart part's headers. */
    const val MAX_PART_HEAD = 8 * 1024
    /** Requests served at the same time; more wait their turn (the phone sends one file at a time). */
    const val MAX_CONNECTIONS = 4
    /** A connection that sends nothing for this long is closed. */
    const val READ_TIMEOUT_MS = 30_000
    /** From accepting a connection to the end of its headers, at most (a phone sends them at once; drip-feeders are cut). */
    const val HEAD_DEADLINE_MS = 15_000L
    /** Never fill the car's storage: an upload is refused (507) unless this much stays free after it. */
    const val KEEP_FREE = 1024L * 1024 * 1024
    /** The port range the server picks from at random (high, unprivileged). */
    val PORTS = 20000..60999
}

/** The secret in the link: 128 random bits as 32 hex digits, compared in constant time. */
object SendToken {
    private val random = SecureRandom()

    fun generate(): String {
        val b = ByteArray(16).also(random::nextBytes)
        return b.joinToString("") { "%02x".format(it) }
    }

    /** Pure: whether [s] has the shape of a token (anything else is a 404 without comparing). */
    fun wellFormed(s: String?): Boolean = s != null && s.length == 32 && s.all { it in '0'..'9' || it in 'a'..'f' }

    /** Pure: [a] == [b] in time that doesn't depend on where they differ. */
    fun matches(expected: String, given: String?): Boolean {
        if (given == null) return false
        return MessageDigest.isEqual(expected.toByteArray(Charsets.UTF_8), given.toByteArray(Charsets.UTF_8))
    }
}

/**
 * One screen session's clock and counts: the link expires [SendLimits.TOKEN_TTL_MS] after it was made, the server stops
 * after [SendLimits.IDLE_MS] without a request, and at most [SendLimits.MAX_FILES] files are taken. Times in ms (any
 * monotonic clock). Thread-safe.
 */
class SendSession(val token: String, val startedAt: Long) {
    @Volatile var lastSeenAt: Long = startedAt; private set
    private var received = 0
    private var reserved = 0

    fun expired(now: Long): Boolean = now - startedAt >= SendLimits.TOKEN_TTL_MS || now < startedAt
    fun idle(now: Long): Boolean = now - lastSeenAt >= SendLimits.IDLE_MS
    fun touch(now: Long) { if (now > lastSeenAt) lastSeenAt = now }

    /** Takes a place for one more file; false when [SendLimits.MAX_FILES] are received or on their way. */
    @Synchronized fun reserve(): Boolean {
        if (received + reserved >= SendLimits.MAX_FILES) return false
        reserved++; return true
    }
    /** The file reserved with [reserve] arrived ([ok]) or didn't. */
    @Synchronized fun release(ok: Boolean) { reserved = (reserved - 1).coerceAtLeast(0); if (ok) received++ }
    @get:Synchronized val count: Int get() = received
}

/** Pure: whether a file of [incoming] bytes fits in [usable] bytes and still leaves [keepFree] free (SendLimits.KEEP_FREE). */
object SendSpace {
    fun fits(usable: Long, incoming: Long, keepFree: Long = SendLimits.KEEP_FREE): Boolean =
        usable >= 0 && incoming >= 0 && keepFree >= 0 && usable - keepFree >= incoming
}

/** What the server does with one request. */
enum class SendRoute { PAGE, UPLOAD, NOT_FOUND, EXPIRED }

object SendRouter {
    /**
     * Pure: [method] [target] (the request line's path, maybe with a query) against the session's [token] at [now].
     * Only exactly /s/<token> exists: GET is the page, POST the upload. Any other path, any other token, a token of the
     * wrong shape or any other method is [SendRoute.NOT_FOUND] (no listing, nothing to tell paths apart); the right
     * token after its time is [SendRoute.EXPIRED].
     */
    fun route(method: String, target: String, session: SendSession, now: Long): SendRoute {
        val path = target.substringBefore('?').substringBefore('#')
        if (!path.startsWith("/s/")) return SendRoute.NOT_FOUND
        val given = path.removePrefix("/s/")
        if (!SendToken.wellFormed(given) || !SendToken.matches(session.token, given)) return SendRoute.NOT_FOUND
        if (session.expired(now)) return SendRoute.EXPIRED
        return when (method) {
            "GET", "HEAD" -> SendRoute.PAGE
            "POST" -> SendRoute.UPLOAD
            else -> SendRoute.NOT_FOUND
        }
    }
}

/** File names for the car's Downloads: no folders, no hidden or odd names, nothing a path could escape with. */
object SendNames {
    private const val MAX = 120
    private val RESERVED = setOf("con", "prn", "aux", "nul", "com1", "com2", "com3", "com4", "lpt1", "lpt2", "lpt3")

    /**
     * Pure: a safe name from what the phone sent: the last path part only, letters, digits, space and . _ - ( ) +
     * (anything else becomes "_"), no leading dots or spaces (no hidden files, no "..": never a path), at most 120
     * characters with the extension kept; "file" when nothing is left.
     */
    fun sanitize(raw: String?): String {
        var s = (raw ?: "").replace('\u0000', ' ').split('/', '\\').last()
        s = Normalizer.normalize(s, Normalizer.Form.NFKC)
        s = s.map { c -> if (c.isLetterOrDigit() && c.code < 128 || c in " ._()+-") c else '_' }.joinToString("")
        s = s.replace(Regex("\\s+"), " ").trim().trimStart('.', ' ', '-').trimEnd('.', ' ')
        if (s.length > MAX) {
            val dot = s.lastIndexOf('.')
            val ext = if (dot > 0 && s.length - dot <= 10) s.substring(dot) else ""
            s = s.take(MAX - ext.length).trimEnd('.', ' ') + ext
        }
        if (s.isEmpty()) return "file"
        if (s.substringBefore('.').lowercase() in RESERVED) return "file_$s"
        return s
    }

    /** Pure: [name], or "name (2).ext", "name (3).ext"... the first one [exists] says is free. */
    fun unique(name: String, exists: (String) -> Boolean): String {
        if (!exists(name)) return name
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        for (i in 2..9999) { val n = "$stem ($i)$ext"; if (!exists(n)) return n }
        return "$stem-${System.nanoTime()}$ext"
    }

    /** Pure: whether the file is an Android app (only those get Install). */
    fun isApk(name: String): Boolean = name.lowercase().endsWith(".apk")

    private val PARK_ONLY = setOf(
        "mp4", "m4v", "mkv", "webm", "mov", "avi", "3gp", "3g2", "ts", "m2ts", "mts", "mpg", "mpeg", "wmv", "flv", "ogv", "m3u8", "vob",
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif", "svg",
        "html", "htm", "xhtml", "mht", "mhtml",
    )

    /** Pure: films, photos and web pages: opened only in Park, whichever app shows them. */
    fun isParkOnly(name: String): Boolean = name.contains('.') && name.substringAfterLast('.').lowercase() in PARK_ONLY
}

/** Which of the car's addresses the server may listen on. */
object SendInterfaces {
    /** One network interface as Java sees it (pure, so the choice is tested). */
    data class Iface(val name: String, val up: Boolean, val loopback: Boolean, val virtual: Boolean, val ipv4: List<ByteArray>)

    /** Mobile data and tunnels: never listened on (names Android and the car's modem use). */
    private val CELLULAR = listOf("rmnet", "ccmni", "pdp", "ppp", "wwan", "radio", "ccinet", "clat", "v4-", "tun", "ipsec", "dummy", "ims", "seth", "veth", "lte", "qmi", "mhi")
    /** Wi-Fi (the car on a phone's hotspot or a Wi-Fi network), the car's own hotspot, Ethernet/USB tethering. */
    private val LOCAL = listOf("wlan", "swlan", "ap", "softap", "wifi", "p2p", "eth", "rndis", "usb", "bt-pan", "br")

    /** Pure: a private (RFC 1918) or link-local IPv4 address: never a public, carrier-assigned one. */
    fun privateV4(a: ByteArray): Boolean {
        if (a.size != 4) return false
        val b0 = a[0].toInt() and 0xff; val b1 = a[1].toInt() and 0xff
        return b0 == 10 || (b0 == 172 && b1 in 16..31) || (b0 == 192 && b1 == 168) || (b0 == 169 && b1 == 254)
    }

    /**
     * Pure: how likely a phone reaches this interface, lower first: Wi-Fi client (wlan, wifi), then the car's own hotspot
     * (ap, swlan, softap, p2p), then Ethernet (eth), then USB / bridges (usb, rndis, br, bt-pan). A USB LTE dongle in
     * HiLink/RNDIS mode shows up as eth0/usb0 with a private 192.168.8.x address: it never comes before Wi-Fi.
     */
    fun rank(name: String): Int {
        val n = name.lowercase()
        return when {
            n.startsWith("wlan") || n.startsWith("wifi") -> 0
            n.startsWith("ap") || n.startsWith("swlan") || n.startsWith("softap") || n.startsWith("p2p") -> 1
            n.startsWith("eth") -> 2
            else -> 3
        }
    }

    /**
     * Pure: the addresses to listen on, best first ([rank]): up, not loopback, a Wi-Fi/hotspot/Ethernet name (never
     * mobile data or a tunnel), private IPv4 only. The QR code shows the first; the screen offers the others. Never
     * 0.0.0.0.
     */
    fun pick(ifaces: List<Iface>): List<ByteArray> {
        val ok = ifaces.filter { i ->
            val n = i.name.lowercase()
            i.up && !i.loopback && CELLULAR.none { n.startsWith(it) } && LOCAL.any { n.startsWith(it) }
        }
        val ordered = ok.sortedBy { rank(it.name) }   // stable: same rank keeps the system's order
        return ordered.flatMap { i -> i.ipv4.filter { privateV4(it) && !(it.all { b -> b.toInt() == 0 }) } }
    }

    /** The car's interfaces right now. */
    fun current(): List<Iface> = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().map { ni ->
            Iface(ni.name ?: "", runCatching { ni.isUp }.getOrDefault(false), runCatching { ni.isLoopback }.getOrDefault(true),
                ni.isVirtual, ni.inetAddresses.toList().filterIsInstance<Inet4Address>().map { it.address })
        }
    }.getOrDefault(emptyList())

    /** Pure: "192.168.43.1". */
    fun text(a: ByteArray): String = a.joinToString(".") { (it.toInt() and 0xff).toString() }
}

/** The page the phone opens from the QR code, and the short answers. */
object SendPage {
    /** Pure: [s] safe inside HTML text and attributes. */
    fun escape(s: String): String = buildString(s.length) {
        for (c in s) when (c) {
            '&' -> append("&amp;"); '<' -> append("&lt;"); '>' -> append("&gt;"); '"' -> append("&quot;"); '\'' -> append("&#39;")
            else -> append(c)
        }
    }

    /** Headers on every page: nothing loads from anywhere else, nothing frames it, nothing is cached. */
    fun securityHeaders(nonce: String): Map<String, String> = mapOf(
        "Content-Security-Policy" to "default-src 'none'; style-src 'unsafe-inline'; script-src 'nonce-$nonce'; connect-src 'self'; " +
            "img-src 'none'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'",
        "X-Content-Type-Options" to "nosniff",
        "X-Frame-Options" to "DENY",
        "Referrer-Policy" to "no-referrer",
        "Cache-Control" to "no-store",
    )

    /**
     * Pure: the upload page: pick files, send them one at a time with a progress bar. [carName] is the only text from
     * outside and it is escaped. The page posts to its own address (the token stays in the path, never in the page).
     */
    fun upload(carName: String, nonce: String): String {
        val maxMb = SendLimits.MAX_FILE / (1024 * 1024)
        return """<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Send to car</title><style>
body{font:17px/1.45 system-ui,sans-serif;margin:0;padding:24px 16px;background:#f4f1ea;color:#1d2b33}
@media (prefers-color-scheme:dark){body{background:#0f1a20;color:#e8eef0}.bar{background:#24343c}}
main{max-width:520px;margin:0 auto}h1{font-size:26px;margin:0 0 12px}input,button{font:inherit;display:block;width:100%;margin:12px 0;box-sizing:border-box}
button{padding:14px;border:0;border-radius:999px;background:#127c8a;color:#fff;font-weight:700}button:disabled{opacity:.45}
.bar{height:10px;border-radius:5px;background:#ddd;overflow:hidden}.bar i{display:block;height:100%;width:0;background:#127c8a}
li{margin:4px 0}</style></head><body><main><h1>Send to ${escape(carName)}</h1>
<p>Pick files (up to $maxMb MB each, ${SendLimits.MAX_FILES} at most). They go straight to the car over its Wi-Fi and land in its Downloads. Nothing opens by itself.</p>
<form id="form" method="post" enctype="multipart/form-data"><input id="f" name="file" type="file" multiple><button id="go">Send</button></form>
<div class="bar"><i id="bar"></i></div><p id="msg" role="status"></p><ul id="done"></ul></main>
<script nonce="$nonce">
(function(){
var MAX=${SendLimits.MAX_FILE};
var form=document.getElementById('form'),f=document.getElementById('f'),go=document.getElementById('go'),bar=document.getElementById('bar'),msg=document.getElementById('msg'),done=document.getElementById('done');
function say(t){msg.textContent=t;}
function item(t){var li=document.createElement('li');li.textContent=t;done.appendChild(li);}
form.onsubmit=function(ev){ev.preventDefault();var list=[].slice.call(f.files);if(!list.length){say('Pick a file first.');return;}
go.disabled=true;f.disabled=true;(function next(i){if(i>=list.length){go.disabled=false;f.disabled=false;f.value='';say('Done.');return;}
var x=list[i];if(x.size>MAX){item(x.name+': over the size limit, not sent');return next(i+1);}
var d=new FormData();d.append('file',x,x.name);var r=new XMLHttpRequest();r.open('POST',location.pathname);
r.upload.onprogress=function(e){if(e.lengthComputable){var p=Math.round(100*e.loaded/e.total);bar.style.width=p+'%';say('Sending '+x.name+'… '+p+' %');}};
r.onload=function(){item(x.name+(r.status==200?': sent':r.status==404?': not sent. The car closed Send to car or made a new code: scan the code on the car again.':': not sent ('+(r.responseText||r.status)+')'));if(r.status==200||r.status==413)next(i+1);else{go.disabled=false;f.disabled=false;say('Stopped.');}};
r.onerror=function(){item(x.name+': connection lost');go.disabled=false;f.disabled=false;};r.send(d);})(0);};
})();
</script></body></html>"""
    }

    /** Pure: the page once the link is no longer valid. */
    fun expired(): String = """<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Send to car</title></head><body style="font:17px system-ui,sans-serif;padding:24px 16px"><h1>This link has expired</h1>
<p>On the car, open Send to car again for a new QR code.</p></body></html>"""
}
