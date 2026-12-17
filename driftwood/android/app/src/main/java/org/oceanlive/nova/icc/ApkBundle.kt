package org.oceanlive.nova.icc

import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.util.Locale
import java.util.zip.ZipFile

/**
 * Split-app bundles for "Install from file": .apks (SAI), .xapk (APKPure) and .apkm (APKMirror, when it is a plain
 * zip). Many apps (Prime Video among them) ship as a base APK plus splits; the base alone installs but is incomplete
 * (Prime crashed on play: its playback activity lives in a split). This picks the base plus the splits that fit the car
 * (its ABI, one density, its languages, every feature split) and checks they belong together before they go to Android
 * in one install session. Everything here is plain Java/zip work, so it runs in unit tests.
 */
object ApkBundle {
    /** What a bundle APK's manifest says. [split] null: the base APK. */
    data class Manifest(val pkg: String, val versionCode: Long, val split: String?)

    /** One APK inside a bundle: [name] its entry name, [signers] SHA-256s of its signing certificates. */
    data class Part(val name: String, val manifest: Manifest, val signers: Set<String> = emptySet(), val size: Long = 0)

    /** The parts to install ([base] first in [install]) and what was left out. */
    data class Choice(val base: Part, val install: List<Part>, val skipped: List<Part>) {
        /** Pure: the splits picked, for the confirmation ("x86_64, mdpi, en"). */
        val splitText: String get() = install.drop(1).joinToString(", ") { describe(it.manifest.split!!) }
    }

    const val APKM_ENCRYPTED = "This .apkm file is locked (APKMirror's own format) and can't be installed here. " +
        "Download the app as an .apks or .xapk file instead (or APKMirror's \"APK bundle\" another way), then pick that."
    const val NO_BASE = "That bundle has no base APK, so it can't be installed."
    const val OBB_NOTE = "This bundle also carries extra game data (OBB) that Driftwood doesn't copy; the app may download it itself."

    val ABIS = setOf("armeabi", "armeabi_v7a", "arm64_v8a", "x86", "x86_64", "mips", "mips64")
    val DENSITIES = linkedMapOf("ldpi" to 120, "mdpi" to 160, "tvdpi" to 213, "hdpi" to 240, "xhdpi" to 320,
        "xxhdpi" to 480, "xxxhdpi" to 640)
    /** The car's ABIs, best first, when the device doesn't say. */
    val CAR_ABIS = listOf("x86_64", "x86")
    /** The density to aim for when the device doesn't say (xhdpi). */
    const val FALLBACK_DPI = 320

    /** Pure: the bundle kind from a file name: "apks", "xapk", "apkm", or null for anything else (an APK, unknown). */
    fun bundleExt(name: String?): String? = name?.lowercase(Locale.US)?.substringAfterLast('.', "")?.takeIf { it in setOf("apks", "xapk", "apkm") }

    /** Pure: whether a zip entry is a bundle's APK (any folder; not a nested OBB or other data). */
    fun isApkEntry(name: String): Boolean = name.lowercase(Locale.US).endsWith(".apk") && !name.endsWith("/")

    /** Pure: whether a zip entry is OBB game data (APKPure puts it under Android/obb/<package>/). */
    fun isObbEntry(name: String): Boolean = name.lowercase(Locale.US).endsWith(".obb")

    /** Pure: an ABI as split names spell it ("arm64-v8a" -> "arm64_v8a"). */
    fun abiName(abi: String): String = abi.lowercase(Locale.US).replace('-', '_')

    /** A config split's group (its feature, "" for the base) and qualifier: "config.x86_64" -> ("", "x86_64"). */
    private fun configOf(split: String): Pair<String, String>? = when {
        split.startsWith("config.") -> "" to split.removePrefix("config.")
        split.contains(".config.") -> split.substringBefore(".config.") to split.substringAfter(".config.")
        else -> null
    }

    /** Pure: a language qualifier's language ("en", "pt_BR" -> "pt", "b+sr+Latn" -> "sr"); null when it isn't one. */
    fun languageOf(q: String): String? {
        val l = q.removePrefix("b+").split('_', '-', '+').first().lowercase(Locale.US)
        return l.takeIf { it.length in 2..3 && it.all { c -> c in 'a'..'z' } && q !in ABIS && q !in DENSITIES }
    }

    /** Pure: a split for people: "x86_64", "mdpi", "en", or a feature's name. */
    fun describe(split: String): String = configOf(split)?.let { (g, q) -> if (g.isEmpty()) q else "$g $q" } ?: split

    /**
     * Pure: the parts to install from [parts]: the base, every feature split, and per group (base or feature) the config
     * splits that fit: the first of [abis] (best first) that has a split, the density split nearest [dpi] (ties go to
     * the higher one), and the splits of [languages]. Fails when there is no single base, or the app has native code
     * splits but none for this car's processor.
     */
    fun choose(parts: List<Part>, abis: List<String> = CAR_ABIS, dpi: Int = FALLBACK_DPI, languages: Set<String> = setOf("en")): Result<Choice> = runCatching {
        val bases = parts.filter { it.manifest.split.isNullOrEmpty() }
        require(bases.isNotEmpty()) { NO_BASE }
        require(bases.size == 1) { "That bundle has ${bases.size} base APKs, so it isn't one app." }
        val base = bases[0]
        val want = abis.map(::abiName)
        val langs = languages.map { it.lowercase(Locale.US) }.toSet()
        val keep = ArrayList<Part>(); val skip = ArrayList<Part>()
        val configs = parts.filter { it !== base }.groupBy { configOf(it.manifest.split!!)?.first }
        // feature splits (not config): all of them
        configs[null]?.let { keep += it }
        for ((group, list) in configs) {
            if (group == null) continue
            val byQ = list.associateBy { configOf(it.manifest.split!!)!!.second }
            val picked = HashSet<String>()
            // ABI
            val abiSplits = byQ.keys.filter { it in ABIS }
            if (abiSplits.isNotEmpty()) {
                val abi = want.firstOrNull { it in abiSplits }
                    ?: throw IllegalArgumentException("That bundle has no part for this car's processor (${want.firstOrNull() ?: "x86_64"}; " +
                        "it has ${abiSplits.sorted().joinToString(", ")}), so the app can't run here.")
                picked += abi
            }
            // density: nearest to dpi, ties to the higher one
            byQ.keys.filter { it in DENSITIES }.minWithOrNull(compareBy<String>({ Math.abs(DENSITIES[it]!! - dpi) }, { -DENSITIES[it]!! }))
                ?.let { picked += it }
            // languages
            byQ.keys.filter { it !in ABIS && it !in DENSITIES }.filter { languageOf(it) in langs }.forEach { picked += it }
            for ((q, p) in byQ) if (q in picked) keep += p else skip += p
        }
        // base first, then a stable order (features, then configs as they came)
        val order = parts.withIndex().associate { (i, p) -> p to i }
        Choice(base, listOf(base) + keep.sortedBy { order[it] }, skip.sortedBy { order[it] })
    }

    /**
     * Pure: the reason [choice]'s parts don't belong together, or null when they do: every part must name the base's
     * package and version code, and be signed by the base's signer (a shared signing certificate). Android checks the
     * signatures themselves when it installs.
     */
    fun mismatch(choice: Choice): String? {
        val b = choice.base
        if (b.signers.isEmpty()) return "Couldn't read the signature of the base APK in that bundle."
        for (p in choice.install.drop(1)) {
            val what = p.manifest.split?.let(::describe) ?: p.name
            if (p.manifest.pkg != b.manifest.pkg) return "The part $what is for another app (${p.manifest.pkg}, not ${b.manifest.pkg})."
            if (p.manifest.versionCode != b.manifest.versionCode)
                return "The part $what is from another version (${p.manifest.versionCode}, not ${b.manifest.versionCode})."
            if (p.signers.none { it in b.signers }) return "The part $what isn't signed by the same developer as the app."
        }
        return null
    }

    /* ---- reading an APK ---- */

    /** The manifest of the APK in [f] (package, version code, split), or null when it has none readable. */
    fun manifestOf(f: File): Manifest? = runCatching {
        ZipFile(f).use { z ->
            val e = z.getEntry("AndroidManifest.xml") ?: return null
            parseManifest(z.getInputStream(e).use { it.readBytes() })
        }
    }.getOrNull()

    private const val RES_XML_TYPE = 0x0003
    private const val RES_STRING_POOL_TYPE = 0x0001
    private const val RES_XML_RESOURCE_MAP_TYPE = 0x0180
    private const val RES_XML_START_ELEMENT_TYPE = 0x0102
    private const val ATTR_VERSION_CODE = 0x0101021b
    private const val TYPE_STRING = 0x03
    private const val TYPE_INT_DEC = 0x10
    private const val TYPE_INT_HEX = 0x11

    /** Pure: package, versionCode and split from a binary (compiled) AndroidManifest.xml; null when it isn't one. */
    fun parseManifest(axml: ByteArray): Manifest? = runCatching {
        val b = ByteBuffer.wrap(axml).order(ByteOrder.LITTLE_ENDIAN)
        if (b.getShort(0).toInt() and 0xffff != RES_XML_TYPE) return null
        var pos = b.getShort(2).toInt() and 0xffff
        var strings: List<String> = emptyList()
        var resIds = IntArray(0)
        while (pos + 8 <= axml.size) {
            val type = b.getShort(pos).toInt() and 0xffff
            val headerSize = b.getShort(pos + 2).toInt() and 0xffff
            val size = b.getInt(pos + 4)
            if (size < 8) return null
            when (type) {
                RES_STRING_POOL_TYPE -> strings = stringPool(b, pos)
                RES_XML_RESOURCE_MAP_TYPE -> resIds = IntArray((size - headerSize) / 4) { b.getInt(pos + headerSize + it * 4) }
                RES_XML_START_ELEMENT_TYPE -> {
                    val ext = pos + headerSize
                    val name = strings.getOrNull(b.getInt(ext + 4))
                    if (name != "manifest") return null
                    val attrStart = b.getShort(ext + 8).toInt() and 0xffff
                    val attrSize = b.getShort(ext + 10).toInt() and 0xffff
                    val count = b.getShort(ext + 12).toInt() and 0xffff
                    var pkg: String? = null; var code: Long? = null; var split: String? = null
                    for (i in 0 until count) {
                        val a = ext + attrStart + i * attrSize
                        val ni = b.getInt(a + 4)
                        val an = strings.getOrNull(ni).orEmpty()
                        val rid = if (ni in resIds.indices) resIds[ni] else 0
                        val raw = b.getInt(a + 8)
                        val dataType = b.get(a + 15).toInt() and 0xff
                        val data = b.getInt(a + 16)
                        val str = if (dataType == TYPE_STRING) strings.getOrNull(data) else strings.getOrNull(raw)
                        when {
                            rid == ATTR_VERSION_CODE || (rid == 0 && an == "versionCode") ->
                                code = if (dataType == TYPE_INT_DEC || dataType == TYPE_INT_HEX) data.toLong() and 0xffffffffL
                                    else str?.trim()?.toLongOrNull()
                            an == "package" -> pkg = str
                            an == "split" -> split = str
                        }
                    }
                    return Manifest(pkg ?: return null, code ?: 0L, split?.takeIf { it.isNotEmpty() })
                }
            }
            pos += size
        }
        null
    }.getOrNull()

    private fun stringPool(b: ByteBuffer, at: Int): List<String> {
        val count = b.getInt(at + 8)
        val utf8 = b.getInt(at + 16) and 0x100 != 0
        val start = at + b.getInt(at + 20)
        val headerSize = b.getShort(at + 2).toInt() and 0xffff
        return (0 until count).map { i ->
            var p = start + b.getInt(at + headerSize + i * 4)
            if (utf8) {
                p += if (b.get(p).toInt() and 0x80 != 0) 2 else 1           // UTF-16 length (skipped)
                var n = b.get(p).toInt() and 0xff
                if (n and 0x80 != 0) { n = ((n and 0x7f) shl 8) or (b.get(p + 1).toInt() and 0xff); p += 2 } else p += 1
                String(ByteArray(n) { b.get(p + it) }, Charsets.UTF_8)
            } else {
                var n = b.getShort(p).toInt() and 0xffff
                if (n and 0x8000 != 0) { n = ((n and 0x7fff) shl 16) or (b.getShort(p + 2).toInt() and 0xffff); p += 4 } else p += 2
                String(CharArray(n) { b.getShort(p + it * 2).toInt().toChar() })
            }
        }
    }

    /**
     * SHA-256s (hex) of the signing certificates of the APK in [f]: from its APK Signature Scheme v2/v3 block, or else
     * its v1 (JAR) signature. Empty when it has none readable. The signatures aren't verified here (Android does that
     * at install); this only tells whether parts come from the same signer.
     */
    fun signersOf(f: File): Set<String> {
        val block = runCatching { RandomAccessFile(f, "r").use { sigBlockCerts(it) } }.getOrDefault(emptyList())
        if (block.isNotEmpty()) return block.map(::sha256).toSet()
        return runCatching { v1Certs(f) }.getOrDefault(emptyList()).map(::sha256).toSet()
    }

    private const val SIG_V2 = 0x7109871a
    private const val SIG_V3 = 0xf05368c0.toInt()
    private val MAGIC = "APK Sig Block 42".toByteArray(Charsets.US_ASCII)

    /** The first certificate of each signer in the APK Signing Block (v2 and v3), or empty when there is none. */
    fun sigBlockCerts(raf: RandomAccessFile): List<ByteArray> {
        val len = raf.length()
        if (len < 22) return emptyList()
        // end of central directory: the last "PK\5\6" within the final 64 KB + 22 bytes
        val tailLen = minOf(len, 65_557L).toInt()
        val tail = ByteArray(tailLen); raf.seek(len - tailLen); raf.readFully(tail)
        val tb = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)
        var eocd = -1
        for (i in tailLen - 22 downTo 0) if (tb.getInt(i) == 0x06054b50) { eocd = i; break }
        if (eocd < 0) return emptyList()
        val cdOffset = tb.getInt(eocd + 16).toLong() and 0xffffffffL
        if (cdOffset < 32) return emptyList()
        val footer = ByteArray(24); raf.seek(cdOffset - 24); raf.readFully(footer)
        if (!footer.copyOfRange(8, 24).contentEquals(MAGIC)) return emptyList()
        val blockSize = ByteBuffer.wrap(footer).order(ByteOrder.LITTLE_ENDIAN).getLong(0)
        if (blockSize < 24 || blockSize > cdOffset - 8 || blockSize > 64L * 1024 * 1024) return emptyList()
        val block = ByteArray(blockSize.toInt() - 24)
        raf.seek(cdOffset - blockSize); raf.readFully(block)    // the pairs: after the leading size, before the footer
        val bb = ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN)
        val out = ArrayList<ByteArray>()
        while (bb.remaining() >= 12) {
            val pairLen = bb.long
            if (pairLen < 4 || pairLen > bb.remaining()) break
            val next = bb.position() + pairLen.toInt()
            val id = bb.int
            if (id == SIG_V2 || id == SIG_V3) {
                val v = slice(bb, next - bb.position())
                runCatching {
                    val signers = prefixed(v)
                    while (signers.remaining() >= 4) {
                        val signer = prefixed(signers)
                        val signedData = prefixed(signer)
                        prefixed(signedData)                       // digests
                        val certs = prefixed(signedData)
                        if (certs.remaining() >= 4) { val c = prefixed(certs); out += ByteArray(c.remaining()).also { c.get(it) } }
                    }
                }
            }
            bb.position(next)
        }
        return out
    }

    private fun slice(b: ByteBuffer, n: Int): ByteBuffer {
        require(n in 0..b.remaining()) { "bad length" }
        val s = b.slice().order(ByteOrder.LITTLE_ENDIAN); s.limit(n); b.position(b.position() + n); return s
    }
    private fun prefixed(b: ByteBuffer): ByteBuffer = slice(b, b.int)

    private fun v1Certs(f: File): List<ByteArray> = ZipFile(f).use { z ->
        val e = z.entries().asSequence().firstOrNull { n ->
            val u = n.name.uppercase(Locale.US)
            u.startsWith("META-INF/") && (u.endsWith(".RSA") || u.endsWith(".DSA") || u.endsWith(".EC"))
        } ?: return emptyList()
        val pkcs7 = z.getInputStream(e).use { it.readBytes() }
        CertificateFactory.getInstance("X.509").generateCertificates(ByteArrayInputStream(pkcs7)).take(1).map { it.encoded }
    }

    private fun sha256(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
}
