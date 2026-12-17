package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ApkBundleTest {
    @get:Rule val tmp = TemporaryFolder()

    /* ---- synthetic APKs: a binary manifest, a zip, an APK Signing Block ---- */

    private fun le(n: Int) = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)

    /** A compiled AndroidManifest.xml with <manifest package versionCode [split]>. [obfuscated]: versionCode named by resource id only. */
    private fun axml(pkg: String, code: Int, split: String?, utf8: Boolean = false, obfuscated: Boolean = false): ByteArray {
        val strings = listOf(if (obfuscated) "" else "versionCode", "package", "split", "manifest", pkg, split ?: "")
        // string pool
        val data = ByteArrayOutputStream(); val offs = ArrayList<Int>()
        for (s in strings) {
            offs += data.size()
            if (utf8) { val b = s.toByteArray(); data.write(s.length); data.write(b.size); data.write(b); data.write(0) }
            else { data.write(s.length and 0xff); data.write(s.length shr 8); s.forEach { c -> data.write(c.code and 0xff); data.write(c.code shr 8) }; data.write(0); data.write(0) }
        }
        while (data.size() % 4 != 0) data.write(0)
        val spHeader = 28; val spStrStart = spHeader + strings.size * 4
        val sp = le(spStrStart + data.size())
        sp.putShort(1).putShort(spHeader.toShort()).putInt(spStrStart + data.size()).putInt(strings.size).putInt(0)
            .putInt(if (utf8) 0x100 else 0).putInt(spStrStart).putInt(0)
        offs.forEach { sp.putInt(it) }; sp.put(data.toByteArray())
        // resource map: string 0 is versionCode
        val rm = le(12).putShort(0x0180).putShort(8).putInt(12).putInt(0x0101021b)
        // start element <manifest>
        val attrs = ArrayList<IntArray>()       // ns, name, raw, type, data
        attrs += intArrayOf(-1, 0, -1, 0x10, code)
        attrs += intArrayOf(-1, 1, 4, 0x03, 4)
        if (split != null) attrs += intArrayOf(-1, 2, 5, 0x03, 5)
        val elSize = 16 + 20 + attrs.size * 20
        val el = le(elSize).putShort(0x0102).putShort(16).putInt(elSize).putInt(1).putInt(-1)
            .putInt(-1).putInt(3).putShort(20).putShort(20).putShort(attrs.size.toShort()).putShort(0).putShort(0).putShort(0)
        for (a in attrs) el.putInt(a[0]).putInt(a[1]).putInt(a[2]).putShort(8).put(0).put(a[3].toByte()).putInt(a[4])
        val body = sp.array() + rm.array() + el.array()
        return le(8).putShort(3).putShort(8).putInt(8 + body.size).array() + body
    }

    private fun zip(entries: Map<String, ByteArray>): ByteArray {
        val bo = ByteArrayOutputStream()
        ZipOutputStream(bo).use { z -> entries.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
        return bo.toByteArray()
    }

    /** [apkZip] with an APK Signing Block (v2) naming [cert] as its signer's certificate, inserted before the central directory. */
    private fun signed(apkZip: ByteArray, cert: ByteArray): ByteArray {
        val b = ByteBuffer.wrap(apkZip).order(ByteOrder.LITTLE_ENDIAN)
        var eocd = apkZip.size - 22
        while (b.getInt(eocd) != 0x06054b50) eocd--
        val cd = b.getInt(eocd + 16)
        fun pre(x: ByteArray) = le(4 + x.size).putInt(x.size).put(x).array()
        val signedData = pre(ByteArray(0)) + pre(pre(cert)) + pre(ByteArray(0))
        val signer = pre(signedData) + pre(ByteArray(0)) + pre(ByteArray(0))
        val v2 = pre(pre(signer))
        val pair = le(8 + 4 + v2.size).putLong(4L + v2.size).putInt(0x7109871a).put(v2).array()
        val size = pair.size + 24L
        val block = le(8).putLong(size).array() + pair + le(8).putLong(size).array() + "APK Sig Block 42".toByteArray()
        val out = apkZip.copyOfRange(0, cd) + block + apkZip.copyOfRange(cd, apkZip.size)
        ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).putInt(eocd + block.size + 16, cd + block.size)
        return out
    }

    private fun apk(pkg: String, code: Int, split: String?, cert: String = "dev-A"): ByteArray =
        signed(zip(mapOf("AndroidManifest.xml" to axml(pkg, code, split), "classes.dex" to ByteArray(64))), cert.toByteArray())

    private fun file(bytes: ByteArray, name: String = "x.apk"): File = tmp.newFile(name).apply { writeBytes(bytes) }

    private fun part(split: String?, pkg: String = "com.amazon.avod.thirdpartyclient", code: Long = 30417, signer: String = "A") =
        ApkBundle.Part(split ?: "base.apk", ApkBundle.Manifest(pkg, code, split), setOf(signer))

    /* ---- reading ---- */

    @Test fun readsManifestUtf16AndUtf8() {
        assertEquals(ApkBundle.Manifest("com.x", 42, null), ApkBundle.parseManifest(axml("com.x", 42, null)))
        assertEquals(ApkBundle.Manifest("com.x", 42, "config.x86_64"), ApkBundle.parseManifest(axml("com.x", 42, "config.x86_64", utf8 = true)))
        assertEquals(ApkBundle.Manifest("com.x", 7, "config.en"), ApkBundle.parseManifest(axml("com.x", 7, "config.en", obfuscated = true)))
        assertNull(ApkBundle.parseManifest("<manifest/>".toByteArray()))
    }

    @Test fun readsManifestAndSignerFromAnApk() {
        val f = file(apk("com.x", 5, "config.mdpi", cert = "dev-A"))
        assertEquals(ApkBundle.Manifest("com.x", 5, "config.mdpi"), ApkBundle.manifestOf(f))
        val a = ApkBundle.signersOf(f)
        assertEquals(1, a.size)
        assertEquals(a, ApkBundle.signersOf(file(apk("com.x", 5, null, cert = "dev-A"), "b.apk")))
        assertTrue(ApkBundle.signersOf(file(apk("com.x", 5, null, cert = "dev-B"), "c.apk")) != a)
        // unsigned zip: no signer
        assertTrue(ApkBundle.signersOf(file(zip(mapOf("AndroidManifest.xml" to axml("com.x", 5, null))), "u.apk")).isEmpty())
    }

    @Test fun bundleKinds() {
        assertEquals("apks", ApkBundle.bundleExt("Prime.APKS"))
        assertEquals("xapk", ApkBundle.bundleExt("a.b.xapk"))
        assertEquals("apkm", ApkBundle.bundleExt("prime_3.0.417.apkm"))
        assertNull(ApkBundle.bundleExt("prime.apk"))
        assertNull(ApkBundle.bundleExt(null))
        assertTrue(ApkBundle.isApkEntry("split_config.x86_64.apk"))
        assertTrue(ApkBundle.isObbEntry("Android/obb/com.game/main.5.com.game.obb"))
        assertEquals(ApkBundle.APKM_ENCRYPTED, ApkFile.notZipMessage("prime.apkm"))
        assertEquals(ApkFile.NOT_APK, ApkFile.notZipMessage("prime.apks"))
        assertEquals("Prime Video", ApkFile.titleOf("Prime Video.xapk"))
        assertEquals("App from file", ApkFile.titleOf(null))
    }

    /* ---- choosing ---- */

    private val prime = listOf(
        part(null), part("config.arm64_v8a"), part("config.armeabi_v7a"), part("config.x86"), part("config.x86_64"),
        part("config.ldpi"), part("config.mdpi"), part("config.hdpi"), part("config.xhdpi"), part("config.xxhdpi"),
        part("config.en"), part("config.de"), part("config.fr"), part("playback"), part("playback.config.x86_64"),
        part("playback.config.arm64_v8a"), part("playback.config.xhdpi"))

    @Test fun picksWhatFitsTheCar() {
        val c = ApkBundle.choose(prime, listOf("x86_64", "x86"), 160, setOf("en")).getOrThrow()
        assertEquals(listOf(null, "config.x86_64", "config.mdpi", "config.en", "playback", "playback.config.x86_64", "playback.config.xhdpi"),
            c.install.map { it.manifest.split })
        assertEquals("x86_64, mdpi, en, playback, playback x86_64, playback xhdpi", c.splitText)
        assertEquals(prime.size - c.install.size, c.skipped.size)
        assertNull(ApkBundle.mismatch(c))
    }

    @Test fun x86WhenNoX8664AndNearestDensity() {
        val parts = listOf(part(null), part("config.x86"), part("config.arm64_v8a"), part("config.hdpi"), part("config.xxhdpi"))
        val c = ApkBundle.choose(parts, listOf("x86_64", "x86"), 160, setOf("en")).getOrThrow()
        assertEquals(listOf(null, "config.x86", "config.hdpi"), c.install.map { it.manifest.split })
        // a tie (tvdpi 213 vs... mdpi 160 / hdpi 240 around 200): the higher one
        val t = ApkBundle.choose(listOf(part(null), part("config.mdpi"), part("config.hdpi")), dpi = 200).getOrThrow()
        assertEquals("config.hdpi", t.install[1].manifest.split)
        // device ABIs as Android names them ("x86-64" is never used; "arm64-v8a" is)
        val arm = ApkBundle.choose(parts, listOf("arm64-v8a"), 480).getOrThrow()
        assertEquals(listOf(null, "config.arm64_v8a", "config.xxhdpi"), arm.install.map { it.manifest.split })
    }

    @Test fun languagesAndPlainApk() {
        val parts = listOf(part(null), part("config.en"), part("config.pt_BR"), part("config.b+sr+Latn"), part("config.de"))
        val c = ApkBundle.choose(parts, dpi = 160, languages = setOf("pt", "sr")).getOrThrow()
        assertEquals(listOf(null, "config.pt_BR", "config.b+sr+Latn"), c.install.map { it.manifest.split })
        // a bundle of only the base: just it
        assertEquals("", ApkBundle.choose(listOf(part(null))).getOrThrow().splitText)
    }

    @Test fun refusesWithoutBaseOrCarAbi() {
        assertEquals(ApkBundle.NO_BASE, ApkBundle.choose(listOf(part("config.x86_64"))).exceptionOrNull()?.message)
        assertTrue(ApkBundle.choose(listOf(part(null), part(null))).isFailure)
        val e = ApkBundle.choose(listOf(part(null), part("config.arm64_v8a"), part("config.armeabi_v7a")), listOf("x86_64", "x86")).exceptionOrNull()
        assertNotNull(e); assertTrue(e!!.message!!.contains("processor"))
    }

    @Test fun validation() {
        fun check(vararg extra: ApkBundle.Part) = ApkBundle.mismatch(ApkBundle.choose(listOf(part(null)) + extra, dpi = 160).getOrThrow())
        assertNull(check(part("config.x86_64")))
        assertTrue(check(part("config.x86_64", pkg = "com.other"))!!.contains("another app"))
        assertTrue(check(part("config.x86_64", code = 30416))!!.contains("another version"))
        assertTrue(check(part("config.x86_64", signer = "B"))!!.contains("signed"))
        // a split left out isn't checked (an ARM split of another version doesn't matter)
        assertNull(check(part("config.x86_64"), part("config.arm64_v8a", code = 1)))
        val unsigned = ApkBundle.Choice(part(null).copy(signers = emptySet()), listOf(part(null).copy(signers = emptySet())), emptyList())
        assertTrue(ApkBundle.mismatch(unsigned)!!.contains("signature"))
    }

    @Test fun endToEndFromSyntheticBundleFiles() {
        val apks = mapOf(
            "base.apk" to apk("com.app", 9, null), "split_config.x86_64.apk" to apk("com.app", 9, "config.x86_64"),
            "split_config.arm64_v8a.apk" to apk("com.app", 9, "config.arm64_v8a"),
            "split_config.mdpi.apk" to apk("com.app", 9, "config.mdpi"),
            "split_config.en.apk" to apk("com.app", 9, "config.en", cert = "dev-EVIL"))
        val parts = apks.map { (n, b) -> val f = file(b, n); ApkBundle.Part(n, ApkBundle.manifestOf(f)!!, ApkBundle.signersOf(f), f.length()) }
        val c = ApkBundle.choose(parts, listOf("x86_64"), 160, setOf("en")).getOrThrow()
        assertEquals(listOf("base.apk", "split_config.x86_64.apk", "split_config.mdpi.apk", "split_config.en.apk"), c.install.map { it.name })
        assertTrue(ApkBundle.mismatch(c)!!.contains("en isn't signed"))
        assertNull(ApkBundle.mismatch(ApkBundle.choose(parts, listOf("x86_64"), 160, setOf("de")).getOrThrow()))
    }
}
